package studio.galaxy.camera

import android.content.Context
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.params.*
import android.util.Rational
import androidx.camera.camera2.interop.*
import kotlinx.serialization.json.*
import kotlin.math.*

data class Dial(val manual:Boolean=false,val iso:Int=100,val shutter:Int=100,
                val focus:Float=0f,val warm:Boolean=false)
data class Reading(val stamp:Long,val iso:Int,val ns:Long,val focus:Float?,val red:Float?,val blue:Float?,
                   val ae:Int?,val af:Int?,val awb:Int?,val lock:Boolean?,val skew:Long?,val ois:Int?,val eis:Int?)
internal class Readings:CameraCaptureSession.CaptureCallback() {
    private val history=linkedMapOf<Long,Reading>()
    @Synchronized fun at(time:Long)=history[time]
    @Synchronized override fun onCaptureCompleted(session:CameraCaptureSession,request:Q,r:TotalCaptureResult) {
        val time=r[R.SENSOR_TIMESTAMP]?:return
        val g=r[R.COLOR_CORRECTION_GAINS]
        history[time]=Reading(time,r[R.SENSOR_SENSITIVITY]?:0,r[R.SENSOR_EXPOSURE_TIME]?:0,
            r[R.LENS_FOCUS_DISTANCE],g?.red,g?.blue,r[R.CONTROL_AE_MODE],r[R.CONTROL_AF_MODE],r[R.CONTROL_AWB_MODE],
            r[R.CONTROL_AWB_LOCK],r[R.SENSOR_ROLLING_SHUTTER_SKEW],r[R.LENS_OPTICAL_STABILIZATION_MODE],
            r[R.CONTROL_VIDEO_STABILIZATION_MODE])
        if(history.size>24) history.remove(history.keys.first())
    }
}

class ControlLimits(context:Context,id:String) {
    private val c=context.getSystemService(CameraManager::class.java).getCameraCharacteristics(id)
    private val caps=c[C.REQUEST_AVAILABLE_CAPABILITIES]?:intArrayOf()
    private val keys=c.availableCaptureRequestKeys
    private val sensitivity=c[C.SENSOR_INFO_SENSITIVITY_RANGE]
    private val exposure=c[C.SENSOR_INFO_EXPOSURE_TIME_RANGE]
    val supported=C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps && sensitivity!=null && exposure!=null &&
        listOf(Q.CONTROL_AE_MODE,Q.SENSOR_SENSITIVITY,Q.SENSOR_EXPOSURE_TIME).all{it in keys}
    val focusMax=if(Q.LENS_FOCUS_DISTANCE in keys && Q.CONTROL_AF_MODE in keys)c[C.LENS_INFO_MINIMUM_FOCUS_DISTANCE]?:0f else 0f
    val gains=C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in caps &&
        listOf(Q.COLOR_CORRECTION_GAINS,Q.COLOR_CORRECTION_TRANSFORM,Q.COLOR_CORRECTION_MODE,Q.CONTROL_AWB_MODE).all{it in keys}
    val lock=c[C.CONTROL_AWB_LOCK_AVAILABLE]==true && Q.CONTROL_AWB_LOCK in keys
    fun iso(d:Dial)=checkNotNull(sensitivity).clamp(d.iso)
    fun shutter(d:Dial)=checkNotNull(exposure).clamp(1_000_000_000L/d.shutter)
    fun focus(d:Dial)=d.focus.coerceIn(0f,focusMax)
    private fun red(d:Dial)=if(d.warm)2f else 1.6f
    private fun blue(d:Dial)=if(d.warm)1.5f else 2f
    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    fun options(d:Dial):CaptureRequestOptions {
        val b=CaptureRequestOptions.Builder()
        if(d.manual) {
            require(supported)
            b.setCaptureRequestOption(Q.CONTROL_AE_MODE,0)
            b.setCaptureRequestOption(Q.SENSOR_SENSITIVITY,iso(d))
            b.setCaptureRequestOption(Q.SENSOR_EXPOSURE_TIME,shutter(d))
            if(focusMax>0f) {
                b.setCaptureRequestOption(Q.CONTROL_AF_MODE,0)
                b.setCaptureRequestOption(Q.LENS_FOCUS_DISTANCE,focus(d))
            }
            if(gains) {
                b.setCaptureRequestOption(Q.CONTROL_AWB_MODE,0)
                b.setCaptureRequestOption(Q.COLOR_CORRECTION_MODE,Q.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                b.setCaptureRequestOption(Q.COLOR_CORRECTION_GAINS,RggbChannelVector(red(d),1f,1f,blue(d)))
                b.setCaptureRequestOption(Q.COLOR_CORRECTION_TRANSFORM,ColorSpaceTransform(Array(9){Rational(if(it%4==0)1 else 0,1)}))
            } else if(lock) b.setCaptureRequestOption(Q.CONTROL_AWB_LOCK,true)
        }
        return b.build()
    }
    fun matches(d:Dial,r:Reading):Boolean {
        if(!d.manual) return r.ae!=null && r.ae!=0 && r.iso>0 && r.ns>0
        return r.ae==0 && abs(r.iso-iso(d))<=iso(d)*.05 && abs(r.ns-shutter(d))<=shutter(d)*.03 &&
            (focusMax==0f || r.af==0 && abs((r.focus?:-2f)-focus(d))<.25f) &&
            (if(gains) r.awb==0 && abs((r.red?:-2f)-red(d))<.06f && abs((r.blue?:-2f)-blue(d))<.06f else !lock || r.lock==true)
    }
    fun requested(d:Dial)=buildJsonObject {
        put("manual",d.manual)
        if(d.manual) {
            put("iso",iso(d));put("shutterNs",shutter(d))
            if(focusMax>0f)put("diopters",focus(d))
            if(gains){put("red",red(d));put("blue",blue(d))} else if(lock)put("awbLock",true)
        }
    }
}
