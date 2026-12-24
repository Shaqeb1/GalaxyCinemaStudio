package studio.galaxy.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.MediaRecorder
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.*
import androidx.camera.core.featuregroup.GroupableFeature
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.time.Instant
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
internal fun selector(id: String) = CameraSelector.Builder().addCameraFilter { infos ->
    infos.filter { Camera2CameraInfo.from(it).cameraId == id }
}.build()

private fun streams(map: StreamConfigurationMap) = buildJsonObject {
    field("outputs") {
        map.outputFormats.map { fmt ->
            buildJsonObject {
                put("format",fmt)
                fun entries(sizes: Array<Size>?) = sizes.orEmpty().map { s ->
                    buildJsonObject {
                        field("size"){s}
                        field("minNs"){map.getOutputMinFrameDuration(fmt,s)}
                        field("stallNs"){map.getOutputStallDuration(fmt,s)}
                    }
                }
                field("normal"){entries(map.getOutputSizes(fmt))}
                field("highResolution"){entries(map.getHighResolutionOutputSizes(fmt))}
            }
        }
    }
    field("recorderSizes"){map.getOutputSizes(MediaRecorder::class.java)}
    field("highSpeed"){map.highSpeedVideoSizes.map { s ->
        buildJsonObject { field("size"){s}; field("fps"){map.getHighSpeedVideoFpsRangesFor(s)} }
    }}
}

private fun details(c: C) = buildJsonObject {
    field("physicalIds"){c.physicalCameraIds}
    field("characteristicKeys"){c.keys.map { it.name }.filter { it.startsWith("android.") }.sorted()}
    field("requestKeys"){c.availableCaptureRequestKeys.map { it.name }.filter { it.startsWith("android.") }.sorted()}
    field("resultKeys"){c.availableCaptureResultKeys.map { it.name }.filter { it.startsWith("android.") }.sorted()}
    val relevant=listOf(
        C.LENS_FACING,C.SENSOR_ORIENTATION,C.INFO_SUPPORTED_HARDWARE_LEVEL,C.REQUEST_AVAILABLE_CAPABILITIES,
        C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS,C.LENS_INFO_AVAILABLE_APERTURES,C.LENS_INFO_MINIMUM_FOCUS_DISTANCE,
        C.LENS_INFO_FOCUS_DISTANCE_CALIBRATION,C.LENS_INTRINSIC_CALIBRATION,C.LENS_DISTORTION,
        C.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION,C.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES,
        C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES,C.CONTROL_AE_COMPENSATION_RANGE,C.CONTROL_AE_COMPENSATION_STEP,
        C.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES,C.CONTROL_AF_AVAILABLE_MODES,C.CONTROL_AWB_AVAILABLE_MODES,
        C.CONTROL_AE_AVAILABLE_MODES,C.CONTROL_AWB_LOCK_AVAILABLE,C.CONTROL_AE_LOCK_AVAILABLE,C.CONTROL_ZOOM_RATIO_RANGE,
        C.SENSOR_INFO_ACTIVE_ARRAY_SIZE,C.SENSOR_INFO_PIXEL_ARRAY_SIZE,C.SENSOR_INFO_PHYSICAL_SIZE,
        C.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION,C.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION,
        C.SENSOR_INFO_EXPOSURE_TIME_RANGE,C.SENSOR_INFO_SENSITIVITY_RANGE,C.SENSOR_INFO_MAX_FRAME_DURATION,
        C.SENSOR_INFO_TIMESTAMP_SOURCE,C.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT,C.SENSOR_INFO_WHITE_LEVEL,
        C.SENSOR_COLOR_TRANSFORM1,C.SENSOR_COLOR_TRANSFORM2,C.SENSOR_FORWARD_MATRIX1,C.SENSOR_FORWARD_MATRIX2,
        C.DISTORTION_CORRECTION_AVAILABLE_MODES,C.EDGE_AVAILABLE_EDGE_MODES,C.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
        C.TONEMAP_AVAILABLE_TONE_MAP_MODES,C.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES,C.FLASH_INFO_AVAILABLE
    )
    for (key in relevant) field(key.name){c.get(key)}
    field("blackLevelPattern"){ c[C.SENSOR_BLACK_LEVEL_PATTERN]?.let { b->List(4){b.getOffsetForIndex(it%2,it/2)} } }
    val caps=c[C.REQUEST_AVAILABLE_CAPABILITIES].orEmptyInts()
    put("raw",C.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps)
    put("manualSensor",C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps)
    put("manualProcessing",C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in caps)
    put("logical",C.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps)
    put("constrainedHighSpeed",C.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO in caps)
    field("horizontalFovDegreesApprox"){
        val width=c[C.SENSOR_INFO_PHYSICAL_SIZE]?.width ?: return@field null
        c[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.filter { it>0 }?.map { Math.toDegrees(2*Math.atan(width/(2.0*it))) }
    }
    field("streams"){c[C.SCALER_STREAM_CONFIGURATION_MAP]?.let { streams(it) }}
    field("maximumResolutionStreams"){c[C.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION]?.let { streams(it) }}
}

private fun IntArray?.orEmptyInts()=this ?: intArrayOf()
private val modes=mapOf("night" to ExtensionMode.NIGHT,"hdr" to ExtensionMode.HDR,
    "bokeh" to ExtensionMode.BOKEH,"auto" to ExtensionMode.AUTO,"retouch" to ExtensionMode.FACE_RETOUCH)

private fun qualityName(q: Quality) = when(q) {
    Quality.FHD->"FHD"; Quality.UHD->"UHD"; Quality.HD->"HD"; Quality.SD->"SD"; else->q.toString()
}

@OptIn(androidx.camera.core.ExperimentalSessionConfig::class)
private fun cameraX(info: CameraInfo, extensions: ExtensionsManager?) = buildJsonObject {
    val vc=Recorder.getVideoCapabilities(info)
    field("video"){vc.supportedDynamicRanges.map { dr -> buildJsonObject {
        put("encoding",dr.encoding);put("bitDepth",dr.bitDepth);put("sdr",dr==DynamicRange.SDR)
        field("qualities"){vc.getSupportedQualities(dr).map(::qualityName)}
    }}}
    field("imageFormats"){ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats}
    field("rawPhoto"){ImageCapture.OUTPUT_FORMAT_RAW in ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats}
    field("extensions"){extensions?.let { ex -> buildJsonObject {
        for ((name,mode) in modes) field(name){ex.isExtensionAvailable(info.cameraSelector,mode)}
    }}}
    field("previewVideoGroupChecks"){
        val p=Preview.Builder().build()
        val v=VideoCapture.withOutput(Recorder.Builder().build())
        val h=GroupableFeature.HDR_HLG10
        val f=GroupableFeature.FPS_60
        val s=GroupableFeature.PREVIEW_STABILIZATION
        buildJsonObject {
            for ((label,group) in mapOf("hlg10" to setOf(h),"fps60" to setOf(f),
                "previewStabilization" to setOf(s),"hlg10Fps60" to setOf(h,f))) {
                field(label) { info.isFeatureGroupSupported(SessionConfig(listOf(p,v),requiredFeatureGroup=group)) }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
@OptIn(ExperimentalHighSpeedVideo::class)
suspend fun discover(context: Context): Report = withContext(Dispatchers.IO) {
    val c=context.applicationContext
    val warnings=mutableListOf<String>()
    val cm=c.getSystemService(CameraManager::class.java)
    val enc=runCatching { encoders() }.getOrElse { warnings+="Encoder list unavailable"; Encoders(emptyList(),emptySet()) }
    val provider=runCatching { ProcessCameraProvider.getInstance(c).get(15,TimeUnit.SECONDS) }
        .getOrElse { warnings+="CameraX provider unavailable"; null }
    val extensions=provider?.let {
        runCatching { ExtensionsManager.getInstanceAsync(c,it).get(8,TimeUnit.SECONDS) }
            .getOrElse { warnings+="Extension availability unknown"; null }
    }
    val infos=runCatching { provider?.availableCameraInfos.orEmpty().associateBy { Camera2CameraInfo.from(it).cameraId } }
        .getOrDefault(emptyMap())
    val logical=runCatching { cm.cameraIdList.toList() }.getOrElse { warnings+="Camera enumeration unavailable"; emptyList() }
    val all=(logical + logical.flatMap { runCatching { cm.getCameraCharacteristics(it).physicalCameraIds }.getOrDefault(emptySet()) }).distinct()
    val candidates=mutableListOf<Candidate>()
    val cameras=all.map { id ->
        buildJsonObject {
            put("id",id); put("publicId",id in logical)
            val cc=runCatching {cm.getCameraCharacteristics(id)}.getOrNull()
            if(cc==null) { warnings+="Camera $id metadata unavailable"; return@buildJsonObject }
            val info=infos[id]
            put("facing",when(cc[C.LENS_FACING]){C.LENS_FACING_BACK->"Rear";C.LENS_FACING_FRONT->"Front";else->"Other"})
            field("characteristics"){details(cc)}
            field("cameraX"){info?.let { cameraX(it,extensions) }}
            if (id in logical) {
                val sdr=runCatching {info?.let { Recorder.getVideoCapabilities(it).getSupportedQualities(DynamicRange.SDR) }}.getOrNull().orEmpty()
                val map=cc[C.SCALER_STREAM_CONFIGURATION_MAP]
                val streams=runCatching {map?.getOutputSizes(MediaRecorder::class.java)}.getOrNull().orEmpty()
                val ranges=cc[C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty().map {it.lower..it.upper}
                for ((w,h) in sizes) {
                    val size=Size(w,h)
                    val min=runCatching {map?.getOutputMinFrameDuration(MediaRecorder::class.java,size)}.getOrNull()
                    val quality=if(w==1920) Quality.FHD else Quality.UHD
                    val basic=candidate(id,w,h,quality in sdr,size in streams,ranges,w in enc.hardware30,min)
                    candidates+=basic
                    if(cc[C.LENS_FACING]!=C.LENS_FACING_BACK) continue
                    val hlg=runCatching {info?.let { Recorder.getVideoCapabilities(it)
                        .getSupportedQualities(DynamicRange.HLG_10_BIT)?.contains(quality) }}.getOrNull()==true
                    candidates+=basic.copy(mode="HDR",dynamicRange="HLG10",
                        reason=if(!hlg) "HLG10 quality unavailable" else basic.reason,
                        status=if(hlg) basic.status else Evidence.UNTESTED)
                    if(w!=1920) continue
                    val fast=runCatching {map?.getHighSpeedVideoFpsRangesFor(size)?.map {it.lower..it.upper} }.getOrNull().orEmpty()
                    val fastQuality=runCatching {info?.let { Recorder.getHighSpeedVideoCapabilities(it)
                        ?.getSupportedQualities(DynamicRange.SDR)?.contains(quality) }}.getOrNull()==true
                    for(rate in listOf(24,25,50,60,120,240)){
                        val problem=when {
                            !requestedRateAvailable(rate,ranges,fast) -> "No fixed $rate fps range for FHD"
                            rate>=120 && !fastQuality && enc.details.none { e->
                                e["hardware"]==JsonPrimitive(true) && e["surfaceInput"]==JsonPrimitive(true) &&
                                e["mime"]==JsonPrimitive("video/avc") && e["1920x1080@$rate"]==JsonPrimitive(true)
                            } -> "No matching high-speed recording path"
                            rate<120 && quality !in sdr -> "FHD unavailable"
                            else -> null
                        }
                        val direct=rate>=120 && !fastQuality
                        candidates+=basic.copy(mode=if(direct) "FAST" else "RATE",
                            backend=if(direct) "Camera2" else "CameraX",requestedFps=rate,seconds=6,
                            status=if(problem==null) Evidence.ADVERTISED else Evidence.UNTESTED,reason=problem)
                    }
                }
                if(cc[C.LENS_FACING]==C.LENS_FACING_BACK){
                    val caps=cc[C.REQUEST_AVAILABLE_CAPABILITIES].orEmptyInts()
                    val raw=runCatching {map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull {it.width.toLong()*it.height} }.getOrNull()
                    fun sensor(mode:String,ok:Boolean,why:String){
                        val dng=mode=="RAW"
                        candidates+=Candidate(id,if(dng) raw?.width ?: 0 else 0,if(dng) raw?.height ?: 0 else 0,0,
                            if(ok) Evidence.ADVERTISED else Evidence.UNTESTED,if(ok) null else why,
                            if(dng) "RAW" else "METADATA","Camera2",mode=mode,seconds=0)
                    }
                    sensor("LENS",cc.physicalCameraIds.isNotEmpty() && cc[C.CONTROL_ZOOM_RATIO_RANGE]!=null,"No logical zoom path")
                    sensor("MANUAL",C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps,"Manual sensor unavailable")
                    sensor("RAW",raw!=null && C.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps,"RAW sensor stream unavailable")
                }
            }
        }
    }
    val device=buildJsonObject {
        device(c).forEach { (k,v)-> put(k,v) }
        field("concurrentCameraIds"){cm.concurrentCameraIds}
    }
    Report(scannedUtc=Instant.now().toString(),device=device,cameras=cameras,encoders=enc.details,
        candidates=candidates,warnings=warnings)
}
