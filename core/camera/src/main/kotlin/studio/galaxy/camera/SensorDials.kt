package studio.galaxy.camera

import android.content.Context
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.CaptureResult as R
import android.os.Build
import android.util.Range
import kotlinx.coroutines.*
import studio.galaxy.model.*

suspend fun rearSpecs(context:Context,report:Report?)=withContext(Dispatchers.IO) {
    val manager=context.getSystemService(CameraManager::class.java)
    manager.cameraIdList.mapNotNull { id->
        runCatching {
            val cc=manager.getCameraCharacteristics(id)
            if(cc[C.LENS_FACING]!=C.LENS_FACING_BACK || gpuGate(GpuPlan(id,1080,Master.PREVIEW),report,emptyList())!=null)
                return@runCatching null
            val approved=eligibleRates(report,id)
            spec(cc,id).let{it.copy(rates=it.rates.intersect(approved.toSet()).toList())}.takeIf{30 in it.rates}
        }.getOrNull()
    }
}

// Standard CameraX capture resolves public rear IDs independently of Cinema certification.
suspend fun standardLenses(context:Context)=withContext(Dispatchers.IO){
    val m=context.getSystemService(CameraManager::class.java)
    m.cameraIdList.mapNotNull{id->runCatching{
        val c=m.getCameraCharacteristics(id)
        if(c[C.LENS_FACING]==C.LENS_FACING_BACK)spec(c,id) else null
    }.getOrNull()}
}

internal fun spec(cc:C,id:String):LensSpec {
    val keys=cc.availableCaptureRequestKeys
    val manual=C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in (cc[C.REQUEST_AVAILABLE_CAPABILITIES]?:intArrayOf()) &&
        Q.CONTROL_AE_MODE_OFF in (cc[C.CONTROL_AE_AVAILABLE_MODES]?:intArrayOf()) &&
        listOf(Q.CONTROL_AE_MODE,Q.SENSOR_SENSITIVITY,Q.SENSOR_EXPOSURE_TIME,Q.SENSOR_FRAME_DURATION).all{it in keys}
    val iso=cc[C.SENSOR_INFO_SENSITIVITY_RANGE]
    val exposure=cc[C.SENSOR_INFO_EXPOSURE_TIME_RANGE]
    val focus=if(Q.LENS_FOCUS_DISTANCE in keys && Q.CONTROL_AF_MODE in keys &&
        Q.CONTROL_AF_MODE_OFF in (cc[C.CONTROL_AF_AVAILABLE_MODES]?:intArrayOf()))
        cc[C.LENS_INFO_MINIMUM_FOCUS_DISTANCE]?:0f else 0f
    val step=cc[C.CONTROL_AE_COMPENSATION_STEP]?.toFloat()?:0f
    val ev=cc[C.CONTROL_AE_COMPENSATION_RANGE]
    val wb=cc[C.CONTROL_AWB_AVAILABLE_MODES]?.toList()?:listOf(1)
    val kelvin=if(Build.VERSION.SDK_INT>=36 && 0 in wb && Q.CONTROL_AWB_MODE in keys &&
        Q.COLOR_CORRECTION_COLOR_TEMPERATURE in keys && Q.COLOR_CORRECTION_MODE in keys &&
        Q.COLOR_CORRECTION_MODE_CCT in (cc[C.COLOR_CORRECTION_AVAILABLE_MODES]?:intArrayOf()))
        cc[C.COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE]?.let{it.lower..it.upper} else null
    return LensSpec(id,cc[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()?:0f,
        if(manual && iso!=null)iso.lower..iso.upper else null,
        if(manual && exposure!=null)exposure.lower..exposure.upper else null,focus,
        if(step>0 && ev!=null && Q.CONTROL_AE_EXPOSURE_COMPENSATION in keys)ev.lower..ev.upper else 0..0,
        step,cc[C.CONTROL_AE_LOCK_AVAILABLE]==true && Q.CONTROL_AE_LOCK in keys,
        if(Q.CONTROL_AWB_MODE in keys)wb.filter{it!=0} else listOf(1),
        cc[C.CONTROL_AWB_LOCK_AVAILABLE]==true && Q.CONTROL_AWB_LOCK in keys,kelvin,
        listOf(30,24).filter{Range(it,it) in cc[C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()},
        if(Q.CONTROL_ZOOM_RATIO in keys)(cc[C.CONTROL_ZOOM_RATIO_RANGE]?.upper?:1f).coerceIn(1f,10f) else 1f,
        if(Q.CONTROL_AE_ANTIBANDING_MODE in keys)cc[C.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES]?.toList().orEmpty() else emptyList(),
        if(Q.STATISTICS_FACE_DETECT_MODE in keys && (cc[C.STATISTICS_INFO_MAX_FACE_COUNT]?:0)>0 &&
            (cc[C.CONTROL_MAX_REGIONS_AF]?:0)>0 && Q.CONTROL_AF_REGIONS in keys &&
            Q.CONTROL_AF_MODE in keys && (cc[C.LENS_INFO_MINIMUM_FOCUS_DISTANCE]?:0f)>0f &&
            Q.CONTROL_AF_MODE_CONTINUOUS_VIDEO in (cc[C.CONTROL_AF_AVAILABLE_MODES]?:intArrayOf()))
            cc[C.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES]?.filter{it==1 || it==2}?.maxOrNull()?:0 else 0)
}

internal fun Q.Builder.applyDials(recipe:Recipe,spec:LensSpec) {
    spec.issue(recipe)?.let{error(it)}
    if(!recipe.dials.manual)recipe.dials.flicker?.let{set(Q.CONTROL_AE_ANTIBANDING_MODE,it)}
    val d=recipe.dials
    if(spec.zoomMax>1f)set(Q.CONTROL_ZOOM_RATIO,d.zoom)
    if(d.manual) {
        set(Q.CONTROL_AE_MODE,Q.CONTROL_AE_MODE_OFF)
        set(Q.SENSOR_SENSITIVITY,d.iso)
        set(Q.SENSOR_EXPOSURE_TIME,d.exposureNs)
        set(Q.SENSOR_FRAME_DURATION,frameNs(recipe.fps))
    } else {
        if(spec.evRange!=0..0)set(Q.CONTROL_AE_EXPOSURE_COMPENSATION,d.ev)
        if(spec.aeLock)set(Q.CONTROL_AE_LOCK,d.aeLock)
    }
    d.focus?.let {
        set(Q.CONTROL_AF_MODE,Q.CONTROL_AF_MODE_OFF)
        set(Q.LENS_FOCUS_DISTANCE,it)
    }
    if(d.wbMode!=1)set(Q.CONTROL_AWB_MODE,d.wbMode)
    if(spec.wbLock && d.wbMode==1)set(Q.CONTROL_AWB_LOCK,d.wbLock)
    if(Build.VERSION.SDK_INT>=36 && d.kelvin!=null) {
        set(Q.COLOR_CORRECTION_MODE,Q.COLOR_CORRECTION_MODE_CCT)
        set(Q.COLOR_CORRECTION_COLOR_TEMPERATURE,d.kelvin)
    }
}

internal fun R.observed()=Observed(get(R.SENSOR_SENSITIVITY),get(R.SENSOR_EXPOSURE_TIME),
    get(R.LENS_FOCUS_DISTANCE),get(R.CONTROL_AE_EXPOSURE_COMPENSATION),get(R.CONTROL_AE_MODE),
    get(R.CONTROL_AF_MODE),get(R.CONTROL_AWB_MODE),get(R.CONTROL_AE_LOCK),get(R.CONTROL_AWB_LOCK),
    if(Build.VERSION.SDK_INT>=36)get(R.COLOR_CORRECTION_COLOR_TEMPERATURE) else null)
