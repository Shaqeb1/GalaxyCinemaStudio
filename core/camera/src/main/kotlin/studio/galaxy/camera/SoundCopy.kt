package studio.galaxy.camera

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.media.*
import android.os.*
import java.io.File
import java.nio.ByteBuffer
import kotlinx.serialization.json.*
import studio.galaxy.model.*

data class AudioSetup(val device:Int?=null,val channels:Int=1,val bitrate:Int=128000,val advanceMs:Int=0){
    init {require(channels in 1..2 && bitrate in listOf(96000,128000,192000,256000) && advanceMs in -250..250)}
}
fun audioInputs(ctx:Context)=ctx.getSystemService(AudioManager::class.java)
    .getDevices(AudioManager.GET_DEVICES_INPUTS).filter{it.type in listOf(
        AudioDeviceInfo.TYPE_BUILTIN_MIC,AudioDeviceInfo.TYPE_USB_DEVICE,AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,AudioDeviceInfo.TYPE_BLUETOOTH_SCO,AudioDeviceInfo.TYPE_LINE_ANALOG)}
// An explicitly armed take keeps its GPU master independent of the optional audio track.
internal class SoundCopy(private val ctx:Context,private val stem:String,private val setup:AudioSetup) {
    private val audio=File(ctx.cacheDir,"$stem.m4a")
    private var recorder:MediaRecorder?=null
    private var started=0L
    private var stopped=false
    private var peak=0
    private var routeOk=true
    private var observed=false
    private var input="Unreported"
    val warning:String? get()=if(!routeOk)"Microphone route changed · check sound copy" else null
    private var timing="arrival"
    fun origin(cameraStamp:Long,arrived:Long,realtime:Boolean):Long{
        val useSensor=realtime && cameraStamp>=started && arrived-cameraStamp in 0L..250_000_000L
        timing=if(useSensor)"realtime sensor" else "arrival estimate"
        return if(useSensor)cameraStamp else arrived
    }
    fun start(){
        check(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){"Microphone permission required"}
        check(audio.createNewFile())
        val mic=MediaRecorder(ctx)
        recorder=mic
        mic.setAudioSource(MediaRecorder.AudioSource.MIC)
        mic.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mic.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mic.setAudioChannels(setup.channels)
        mic.setAudioSamplingRate(48000)
        mic.setAudioEncodingBitRate(setup.bitrate)
        mic.setOutputFile(audio)
        mic.prepare()
        setup.device?.let{id->
            val route=checkNotNull(audioInputs(ctx).firstOrNull{it.id==id}){"Selected microphone disconnected"}
            check(mic.setPreferredDevice(route)){"Input refused"}
        }
        val before=SystemClock.elapsedRealtimeNanos()
        mic.start()
        started=before+(SystemClock.elapsedRealtimeNanos()-before)/2
    }
    fun level():Int {
        val value=runCatching {recorder?.maxAmplitude?:0}.getOrDefault(0)
        peak=maxOf(peak,value)
        input=runCatching{recorder?.routedDevice?.let{observed=true;if(setup.device!=null && it.id!=setup.device)routeOk=false;"Android input ${it.type}"}?:input}.getOrDefault(input)
        return value.coerceIn(0,32767)
    }
    fun stop(){
        val mic=recorder?:return
        level()
        stopped=runCatching{mic.stop()}.isSuccess
        runCatching{mic.release()}
        recorder=null
    }
    fun discard(){stop();audio.delete()}

    fun mux(video:File,plan:GpuPlan,rotation:Int,firstFrame:Long,span:Long,frames:Int):String {
        check(stopped && audio.length()>0){"No microphone track"}
        val offset=audioOffsetUs(started,firstFrame)+setup.advanceMs*1000L
        val folder=studioDirectory(ctx)
        check(StatFs(folder.path).availableBytes>video.length()+audio.length()+plan.reserve){"Insufficient space for sound copy"}
        val dest=File(folder,"sound-${newTag()}.mp4")
        val temp=File(folder,dest.name+".pending")
        val v=MediaExtractor();val a=MediaExtractor()
        try {
            v.setDataSource(video.path);a.setDataSource(audio.path)
            check(v.trackCount==1 && a.trackCount==1 && a.getTrackFormat(0).getString(MediaFormat.KEY_MIME)=="audio/mp4a-latm")
            val channels=a.getTrackFormat(0).getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val sampleRate=a.getTrackFormat(0).getInteger(MediaFormat.KEY_SAMPLE_RATE)
            v.selectTrack(0);a.selectTrack(0)
            val base=a.sampleTime+offset
            while(a.sampleTime>=0 && a.sampleTime<base)if(!a.advance())break
            val mux=MediaMuxer(temp.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                mux.setOrientationHint(rotation)
                val vi=mux.addTrack(v.getTrackFormat(0))
                val ai=mux.addTrack(a.getTrackFormat(0))
                val buf=ByteBuffer.allocateDirect(8*1024*1024)
                val info=MediaCodec.BufferInfo()
                mux.start()
                var lastAudio=-1L
                while(true){
                    val tv=v.sampleTime
                    val ta=if(a.sampleTime<0){-1L}else{a.sampleTime-base}
                    val useAudio=ta in 0..span/1000 && (tv<0 || ta<=tv)
                    if(tv<0 && !useAudio)break
                    val src=if(useAudio)a else v
                    if(useAudio){check(ta>lastAudio);lastAudio=ta}
                    buf.clear()
                    check(src.sampleSize in 1..buf.capacity().toLong())
                    val size=src.readSampleData(buf,0)
                    check(size>0)
                    val flag=if(src.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0,size,if(useAudio)ta else tv,flag)
                    mux.writeSampleData(if(useAudio)ai else vi,buf,info)
                    src.advance()
                }
                check(lastAudio>0)
                mux.stop()
            }finally{mux.release()}
            val track=inspect(temp,plan.candidate().copy(seconds=(span/1_000_000_000L).toInt()),true)
            check(track["baselinePass"]==JsonPrimitive(true) && track["frames"]==JsonPrimitive(frames) &&
                track["mime"]==JsonPrimitive(plan.video.mime) && (track["rotation-degrees"]?.jsonPrimitive?.intOrNull?:0)==rotation)
            check(!dest.exists() && temp.renameTo(dest))
            writeInfo(dest,buildJsonObject{
                put("version","1.1.0-rc10");put("kind","Cinema + AAC");put("source",video.name);put("audio",true)
                put("input",input);put("peak",peak/32767.0);put("estimatedTrimUs",offset);put("syncReference",timing)
                put("channels",channels);put("sampleRate",sampleRate);put("requestedBitrate",setup.bitrate)
                put("routeMatched",routeOk && observed);put("advanceMs",setup.advanceMs)
                put("checked",track.audioEndpointsAligned() && channels==setup.channels && sampleRate==48000 &&
                    (setup.device==null || routeOk && observed) && peak in 1..32600)
                put("track",JsonObject(track+("clip" to JsonPrimitive(dest.name))))
            })
            return dest.name
        }finally{v.release();a.release();temp.delete()}
    }
}
