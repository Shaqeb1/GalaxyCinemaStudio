package studio.galaxy.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.*
import android.hardware.camera2.CaptureResult as R
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaCodecInfo.CodecProfileLevel
import android.os.Debug
import android.os.SystemClock
import androidx.camera.core.ExperimentalSessionConfig
import android.os.Environment
import android.os.StatFs
import android.os.PowerManager
import android.util.Range
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit

private class Samples: CameraCaptureSession.CaptureCallback() {
    private val frames=mutableListOf<JsonObject>()
    private var count=0
    @Synchronized fun snapshot()=frames.toList()
    @Synchronized override fun onCaptureCompleted(session: CameraCaptureSession,request: CaptureRequest,result: TotalCaptureResult) {
        if(count++ % 15 != 0 || frames.size>=32) return
        val keys=listOf(R.SENSOR_TIMESTAMP,R.SENSOR_EXPOSURE_TIME,R.SENSOR_SENSITIVITY,R.SENSOR_FRAME_DURATION,
            R.SENSOR_ROLLING_SHUTTER_SKEW,R.SENSOR_NOISE_PROFILE,R.SENSOR_DYNAMIC_BLACK_LEVEL,R.SENSOR_DYNAMIC_WHITE_LEVEL,
            R.LENS_FOCAL_LENGTH,R.LENS_FOCUS_DISTANCE,R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID,R.SCALER_CROP_REGION,
            R.CONTROL_AWB_STATE,R.CONTROL_AE_TARGET_FPS_RANGE,R.COLOR_CORRECTION_GAINS,R.COLOR_CORRECTION_TRANSFORM,
            R.EDGE_MODE,R.NOISE_REDUCTION_MODE,R.LENS_OPTICAL_STABILIZATION_MODE,R.CONTROL_VIDEO_STABILIZATION_MODE,
            R.STATISTICS_LENS_SHADING_MAP_MODE,R.CONTROL_ZOOM_RATIO)
        frames+=buildJsonObject { for(key in keys) field(key.name){result.get(key)} }
    }
}

private fun MediaFormat.intOrNull(k:String) = if(containsKey(k)) getInteger(k) else null
internal fun inspect(file:File,p:Candidate,mic:Boolean):JsonObject {
    val ex=MediaExtractor()
    try {
        ex.setDataSource(file.absolutePath)
        fun track(type:String)=(0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(type)==true
        }
        val vi=checkNotNull(track("video/"))
        val ai=track("audio/")
        val vf=ex.getTrackFormat(vi)
        val w=vf.getInteger(MediaFormat.KEY_WIDTH)
        val h=vf.getInteger(MediaFormat.KEY_HEIGHT)
        val duration=if(vf.containsKey(MediaFormat.KEY_DURATION)) vf.getLong(MediaFormat.KEY_DURATION) else 0L
        val video=mutableListOf<Long>()
        var audioCount=0
        var firstAudio=Long.MAX_VALUE
        var lastAudio=Long.MIN_VALUE
        ex.selectTrack(vi)
        ai?.let {ex.selectTrack(it)}
        while(ex.sampleTime>=0 && video.size<150000 && audioCount<200000) {
            if(ex.sampleTrackIndex==vi) video+=ex.sampleTime else {
                firstAudio=minOf(firstAudio,ex.sampleTime); lastAudio=maxOf(lastAudio,ex.sampleTime);audioCount++
            }
            if(!ex.advance()) break
        }
        val stats=timing(video,p.requestedFps)
        val fps=stats["fps"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        val transfer=vf.intOrNull(MediaFormat.KEY_COLOR_TRANSFER)
        val hdr=transfer==MediaFormat.COLOR_TRANSFER_HLG || transfer==MediaFormat.COLOR_TRANSFER_ST2084
        val hlg=p.dynamicRange=="HLG10"
        val main10=vf.intOrNull(MediaFormat.KEY_PROFILE) in setOf(CodecProfileLevel.HEVCProfileMain10,
            CodecProfileLevel.HEVCProfileMain10HDR10,CodecProfileLevel.HEVCProfileMain10HDR10Plus)
        val colorPass=if(hlg) transfer==MediaFormat.COLOR_TRANSFER_HLG &&
            vf.intOrNull(MediaFormat.KEY_COLOR_STANDARD)==MediaFormat.COLOR_STANDARD_BT2020 &&
            vf.getString(MediaFormat.KEY_MIME)=="video/hevc" && main10 else !hdr
        val pass=maxOf(w,h)==p.width && minOf(w,h)==p.height && cadenceOk(p,duration,stats) &&
            colorPass && (mic==(audioCount>0)) && ex.sampleTime<0
        return buildJsonObject {
            put("baselinePass",pass);put("width",w);put("height",h);put("durationUs",duration)
            put("clip",file.name);put("bytes",file.length());put("mime",vf.getString(MediaFormat.KEY_MIME))
            put("audioTrack",audioCount>0)
            put("main10",main10);put("colorPass",colorPass)
            put("summary","$w × $h · ${java.lang.String.format(java.util.Locale.US,"%.2f",fps)} fps · ${duration/1000000}s")
            field("audioMime"){ ai?.let { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) } }
            field("audioRate"){ ai?.let { ex.getTrackFormat(it).intOrNull(MediaFormat.KEY_SAMPLE_RATE) } }
            if(audioCount>0 && video.isNotEmpty()) {
                put("firstAudioMinusVideoPtsUs",firstAudio-video.min())
                put("lastAudioMinusVideoPtsUs",lastAudio-video.max())
            }
            for (k in listOf(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.KEY_COLOR_RANGE,MediaFormat.KEY_COLOR_TRANSFER,
                MediaFormat.KEY_ROTATION,MediaFormat.KEY_PROFILE,MediaFormat.KEY_LEVEL,MediaFormat.KEY_FRAME_RATE))
                field(k) { vf.intOrNull(k) }
            stats.forEach { (k,v)->put(k,v) }
            put("reviewRequired","Playback, colour, A/V sync and endurance remain unverified")
        }
    } finally { ex.release() }
}

fun clipDirectory(c:Context) = File(c.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: c.filesDir,"Probes")

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
@OptIn(ExperimentalSessionConfig::class, ExperimentalHighSpeedVideo::class)
suspend fun runProbe(c:Context,owner:LifecycleOwner,view:PreviewView,p:Candidate,mic:Boolean,
                     progress:(String)->Unit):Trial = withContext(Dispatchers.Main.immediate) {
    require(!p.sensorTest && (!mic || p.mode=="VIDEO"))
    val time=Instant.now().toString()
    val timeline=mutableListOf<JsonObject>()
    val frames=Samples()
    var active: Recording?=null
    var provider:ProcessCameraProvider?=null
    var watcher:Job?=null
    val thermal=c.getSystemService(PowerManager::class.java)
    val startHeat=thermal.currentThermalStatus
    var sessionOpened=false
    var stage="Preparation"
    fun record(status:Evidence,reason:String?,data:JsonObject?=null) = Trial(p,mic,time,status,buildJsonObject {
        data?.forEach { (k,v)->put(k,v) }
        put("sessionOpened",sessionOpened);put("timeline",JsonArray(timeline.toList()))
        put("thermalStart",startHeat);put("thermalEnd",thermal.currentThermalStatus)
        field("captureResults"){frames.snapshot()}
    },reason)
    try {
        if (c.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED ||
            (mic && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED))
            return@withContext record(Evidence.FAILED,"Permission required")
        if(startHeat>=PowerManager.THERMAL_STATUS_SEVERE) return@withContext record(Evidence.FAILED,"Cool phone before retry")
        val file=withContext(Dispatchers.IO) {
            val folder=clipDirectory(c)
            check(folder.isDirectory || folder.mkdirs())
            val expected=p.seconds.toLong() * (if(p.height==2160 || p.requestedFps>60) 12_000_000 else 4_000_000)
            if(StatFs(folder.absolutePath).availableBytes<expected+512L*1024*1024) null else File(folder,"probe-${System.currentTimeMillis()}.mp4")
        } ?: return@withContext record(Evidence.FAILED,"Insufficient free storage for this test and reserve")
        val cp=withContext(Dispatchers.IO) { ProcessCameraProvider.getInstance(c).get(12,TimeUnit.SECONDS) }
        provider=cp
        stage="Camera configuration"
        val builder=Preview.Builder()
        Camera2Interop.Extender(builder).setSessionCaptureCallback(frames)
        val preview=builder.build()
        preview.setSurfaceProvider(view.surfaceProvider)
        val quality=if(p.height==1080) Quality.FHD else Quality.UHD
        val recorder=Recorder.Builder().setQualitySelector(QualitySelector.from(quality)).build()
        val range=Range(p.requestedFps,p.requestedFps)
        val videoBuilder=VideoCapture.Builder(recorder)
        if(p.requestedFps>=120) {
            val video=videoBuilder.build()
            val session=HighSpeedVideoSessionConfig.Builder(video).setPreview(preview)
                .setFrameRateRange(range).setSlowMotionEnabled(false).build()
            cp.bindToLifecycle(owner,selector(p.cameraId),session)
        } else {
            val video=videoBuilder.setDynamicRange(if(p.mode=="HDR") DynamicRange.HLG_10_BIT else DynamicRange.SDR)
                .setTargetFrameRate(range).setVideoStabilizationEnabled(false).build()
            cp.bindToLifecycle(owner,selector(p.cameraId),preview,video)
        }
        stage="Recording"
        val finished=CompletableDeferred<VideoRecordEvent.Finalize>()
        val pending=recorder.prepareRecording(c,FileOutputOptions.Builder(file).build())
        val configured=if(mic) {
            if(c.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
                return@withContext record(Evidence.FAILED,"Microphone permission revoked")
            pending.withAudioEnabled()
        } else pending
        var heatStop=false
        var lowSpace=false
        val startElapsed=SystemClock.elapsedRealtime()
        val free=java.util.concurrent.atomic.AtomicLong(Long.MAX_VALUE)
        watcher=launch(Dispatchers.IO) {
            while(isActive && !finished.isCompleted){
                free.set(runCatching { StatFs(file.parentFile!!.absolutePath).availableBytes }.getOrDefault(0L))
                delay(2000)
            }
        }
        finished.invokeOnCompletion { watcher?.cancel() }
        var last=-1L
        active=configured.start(c.mainExecutor) { event ->
            if(event is VideoRecordEvent.Finalize) { finished.complete(event); return@start }
            if(finished.isCompleted || !isActive) return@start
            if(event is VideoRecordEvent.Start) sessionOpened=true
            val seconds=event.recordingStats.recordedDurationNanos/1_000_000_000L
            if(seconds!=last){
                last=seconds
                heatStop=thermal.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE
                lowSpace=free.get()<256L*1024*1024
                if(seconds%5==0L || heatStop || lowSpace || seconds>=p.seconds){
                    timeline+=buildJsonObject {
                        put("recordedSec",seconds);put("elapsedMs",SystemClock.elapsedRealtime()-startElapsed)
                        put("thermal",thermal.currentThermalStatus);put("bytes",event.recordingStats.numBytesRecorded)
                        put("javaHeapBytes",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())
                        put("nativeHeapBytes",Debug.getNativeHeapAllocatedSize())
                        if(free.get()!=Long.MAX_VALUE)put("availableBytes",free.get())
                    }
                }
                progress("Recording  $seconds / ${p.seconds} s")
                if(seconds>=p.seconds || heatStop || lowSpace) { progress("Finalizing clip…");active?.stop() }
            }
        }
        val end=withTimeoutOrNull(p.seconds*1000L+22000) { finished.await() }
            ?: return@withContext record(Evidence.FAILED,"Recording timed out")
        active.close()
        active=null
        cp.unbindAll()
        provider=null
        if(lowSpace) return@withContext record(Evidence.FAILED,"Storage stop")
        if(heatStop) return@withContext record(Evidence.FAILED,"Thermal stop")
        if(end.hasError()) return@withContext record(Evidence.FAILED,"Recorder error ${end.error}")
        stage="File inspection"
        progress("Inspecting video timestamps…")
        val measured=withContext(Dispatchers.IO){inspect(file,p,mic)}
        if(measured["baselinePass"]==JsonPrimitive(true)) record(Evidence.CONFIGURED,null,measured)
        else record(Evidence.FAILED,"Check resolution, cadence, duration, colour or audio",measured)
    } catch(e:CancellationException){ throw e }
    catch(e:Exception){ record(Evidence.FAILED,"$stage • ${e.javaClass.simpleName}") }
    finally { watcher?.cancel();active?.close();provider?.unbindAll() }
}
