package studio.galaxy.camera

import android.graphics.Matrix
import android.graphics.RectF
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.Face
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.view.PreviewView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import studio.galaxy.model.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class EyeFocusState(
    val supported:Boolean=false, val landmarks:Boolean=false, val message:String="Open camera to check AF",
    val x:Float?=null, val y:Float?=null, val eye:Boolean=false, val confirmed:Boolean=false,
    val focusState:FocusState=FocusState.IDLE, val eyeSide:EyeSide=EyeSide.AUTO, val pinned:Boolean=false,
    val selected:Boolean=false
)

/** Main-thread control. Only the latest Camera2 result crosses the thread boundary. */
@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
internal class EyeFocus(
    private val camera:Camera, private val view:PreviewView, private val readback:LensReadback
):AutoCloseable {
    private val main=Handler(Looper.getMainLooper())
    private val gate=PriorityGate()
    private val off=CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
    private val simple=CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE
    private val full=CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL
    private val info=runCatching{Camera2CameraInfo.from(camera.cameraInfo)}.getOrNull()
    private fun <T> value(key:C.Key<T>)=runCatching{info?.getCameraCharacteristic(key)}.getOrNull()
    private val array=value(C.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
    val canLockAe=value(C.CONTROL_AE_LOCK_AVAILABLE)==true
    val canLockAf=(value(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE)?:0f)>0f &&
        (value(C.CONTROL_MAX_REGIONS_AF)?:0)>0 && value(C.CONTROL_AF_AVAILABLE_MODES)?.contains(C.CONTROL_AF_MODE_AUTO)==true
    fun movable(physical:String?)=canLockAf && (physical==null || physical !in fixedLenses)
    private val subject=SubjectChoice()
    private val images=CameraEyes()
    private var visibleFaces=emptyList<AfFace>()
    private var detectedAt=0L
    private fun forget(){visibleFaces=emptyList();subject.clear();images.reset()}
    fun select(x:Float,y:Float):Boolean{
        val now=SystemClock.elapsedRealtime()
        if(closed || pinned || mode==off || gate.paused(now) || now-detectedAt>450)return false
        val face=tappedFace(visibleFaces,x,y)?:return false
        subject.select(face,now)
        clearTarget("Following subject")
        return true
    }
    fun automatic(){
        subject.clear()
        if(!closed && mode!=off)clearTarget("Looking for faces")
    }
    private val modes=value(C.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)?:intArrayOf()
    // A zoom handoff may select a fixed-focus ultrawide behind an AF-capable logical camera.
    private val fixedLenses by lazy {
        runCatching { camera.cameraInfo.physicalCameraInfos }.getOrDefault(emptySet()).mapNotNull { physical ->
            runCatching {
                val lens=Camera2CameraInfo.from(physical)
                lens.cameraId.takeIf{lens.getCameraCharacteristic(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE)==0f}
            }.getOrNull()
        }.toSet()
    }
    private val base=when {
        value(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE)==0f -> EyeFocusState(message="Fixed focus lens")
        (value(C.CONTROL_MAX_REGIONS_AF)?:0)<1 || value(C.CONTROL_AF_AVAILABLE_MODES)?.contains(C.CONTROL_AF_MODE_AUTO)!=true ->
            EyeFocusState(message="No selectable AF area")
        array==null || (value(C.STATISTICS_INFO_MAX_FACE_COUNT)?:0)==0 || (full !in modes && simple !in modes) ->
            EyeFocusState(message="No face detection")
        else -> EyeFocusState(true,full in modes,"Normal autofocus")
    }
    private val status=MutableStateFlow(base)
    val state=status.asStateFlow()
    private var mode=off
    // This session owns only detector and AE interop options. Removing the AE override
    // restores CameraX control (including flash metering) without disabling detection.
    fun requestExposureLock(enable:Boolean):Boolean {
        if(closed || !canLockAe)return false
        return runCatching{
            val options=CaptureRequestOptions.Builder()
            if(mode!=off)options.setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE,mode)
            if(enable)options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK,true)
            Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(options.build())
            true
        }.getOrDefault(false)
    }
    private var generation=0
    private var focusSerial=0
    private var closed=false
    private var crop=0
    private var preferredEye=EyeSide.AUTO
    private var pinned=false
    private var awaitingMode=0L
    private var receivedMode=false
    private var lastFrame=0L
    private var lastZoom:Float?=null
    var savingStill=false
    private var result=AtomicReference<TotalCaptureResult?>()
    private val ticker=object:Runnable {
        override fun run(){
            if(closed || mode==off)return
            val now=SystemClock.elapsedRealtime()
            val fresh=result.getAndSet(null)
            if(fresh!=null)lastFrame=now
            when {
                pinned -> {
                    if(!receivedMode)awaitingMode=now
                }
                gate.paused(now) || savingStill -> {
                    if(!receivedMode)awaitingMode=now
                    if(gate.paused(now))status.value=base.copy(message="Tap override",focusState=FocusState.TAP_OVERRIDE,eyeSide=preferredEye)
                }
                !receivedMode && now-awaitingMode>2500L -> fallback()
                now-lastFrame>1200L -> {forget();clearTarget("Waiting for preview")}
                fresh!=null -> runCatching{process(fresh,now)}.onFailure{clearTarget("AF unavailable")}
            }
            if(!closed && mode!=off)main.postDelayed(this,150L)
        }
    }

    fun setEyeSide(side:EyeSide){
        preferredEye=side
        if(!closed && mode!=off && !pinned)clearTarget(if(side==EyeSide.AUTO)"Looking for eyes" else "Looking for ${side.label.lowercase()} eye")
    }

    fun setPinned(value:Boolean){
        pinned=value
        if(value){
            forget()
            focusSerial++
            gate.clear()
            // The previous detector marker and confirmation refer to a different AF point.
            status.value=base.copy(message=FocusState.PINNED.label,focusState=FocusState.PINNED,pinned=true)
        }else if(!closed){
            clearTarget(if(mode==full)"Looking for eyes" else if(mode==simple)"Looking for faces" else base.message)
        }
    }

    fun configure(enabled:Boolean,photoCrop:Int){
        if(closed || !base.supported)return
        if(crop!=photoCrop){
            forget()
            crop=photoCrop.takeIf{it in frames.indices}?:0
            if(mode!=off)clearTarget("Framing changed")
        }
        if(enabled==(mode!=off))return
        if(enabled){
            val slot=AtomicReference<TotalCaptureResult?>()
            result=slot
            readback.detector={slot.set(it)}
            setMode(if(base.landmarks)full else simple)
            if(mode!=off)main.post(ticker)
        }else stop(base.message)
    }

    private fun setMode(next:Int) {
        mode=next
        val token=++generation
        receivedMode=false
        awaitingMode=SystemClock.elapsedRealtime()
        lastFrame=awaitingMode
        if(next!=off)clearTarget(if(next==full)"Looking for eyes" else "Looking for faces")
        // Merge this option with the independent AE request.
        val future=runCatching{
            val options=CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE,next).build()
            Camera2CameraControl.from(camera.cameraControl).addCaptureRequestOptions(options)
        }.getOrNull()
        if(next==off)return
        if(future==null){fallback();return}
        future.addListener({
            // Another option update can supersede this future while preserving the detector.
            // The ticker checks actual result metadata and handles missing modes.
            if(!closed && generation==token && runCatching{future.get()}.isFailure && !receivedMode)
                status.value=status.value.copy(message="Waiting for detector")
        },view.context.mainExecutor)
    }

    private fun fallback() {
        if(mode==full && simple in modes)setMode(simple)
        else stop("Detector unavailable · tap to focus")
    }

    private fun project(face:Face,m:Matrix,useEyes:Boolean):AfFace? {
        val sensor=array?:return null
        val b=face.bounds
        if(face.score<50 || b.isEmpty)return null
        // Camera2 Face coordinates are relative to the active array's origin.
        val rect=RectF(b)
        rect.offset(sensor.left.toFloat(),sensor.top.toFloat())
        m.mapRect(rect)
        val eyes=if(!useEyes)emptyList() else listOfNotNull(face.leftEyePosition,face.rightEyePosition)
            .filter{b.contains(it.x,it.y)}
            .map{
                val xy=floatArrayOf(it.x.toFloat()+sensor.left,it.y.toFloat()+sensor.top)
                m.mapPoints(xy)
                AfPoint(xy[0],xy[1])
            }
        return AfFace(face.id.takeIf{it>=0},face.score,AfPoint(rect.centerX(),rect.centerY()),
            rect.width()*rect.height(),eyes,rect.width()/2f,rect.height()/2f)
    }

    private fun process(frame:TotalCaptureResult,now:Long){
        val actual=frame[CaptureResult.STATISTICS_FACE_DETECT_MODE]
        if(actual!=full && actual!=simple){
            forget()
            if(receivedMode){
                receivedMode=false
                awaitingMode=now
                clearTarget("Waiting for detector")
            }
            return
        }
        receivedMode=true
        val physical=frame[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]
        if(physical!=null && physical in fixedLenses){forget();return clearTarget("Fixed focus lens")}
        val matrix=view.sensorToViewTransform ?: return clearTarget("Waiting for preview")
        val zoom=frame[CaptureResult.CONTROL_ZOOM_RATIO]
        if(zoom!=lastZoom){
            val changing=lastZoom!=null
            lastZoom=zoom
            if(changing){forget();return clearTarget("Reframing")}
        }
        val useEyes=actual==full && mode==full
        val faces=frame[CaptureResult.STATISTICS_FACES].orEmpty().mapNotNull{project(it,matrix,useEyes)}
        val eligible=faces.filter{prioritySelection(listOf(it),view.width,view.height,crop,null)!=null}
        if(eligible.any{it.eyes.isEmpty()})images.preview(view) else images.reset()
        visibleFaces=supplementEyes(eligible,images.current().map{pair->
            pair.map{AfPoint(it.x*view.width,it.y*view.height)}
        })
        detectedAt=now
        val selection=prioritySelection(subject.candidates(visibleFaces,now),view.width,view.height,crop,gate.target,preferredEye)
        if(selection==null){
            if(subject.active)clearTarget("Subject lost")
            else if(gate.target==null || gate.lost(now))clearTarget(if(useEyes)"Looking for eyes" else "Looking for faces")
            return
        }
        val next=selection.target
        val label=(if(subject.active)"Selected · " else "")+when{
            selection.estimated->"Estimated eye"
            next.eye->"Eye AF"
            else->"Face AF"
        }
        val detectedState=if(next.eye)FocusState.EYE_DETECTED else FocusState.FACE_DETECTED
        val active=base.copy(message=label,x=next.x,y=next.y,eye=next.eye,
            focusState=detectedState,eyeSide=selection.eyeSide,selected=subject.active)
        if(!gate.request(next,now)){
            // Update the finder on detector frames even while lens requests are throttled.
            if(gate.target?.covers(next)==true && status.value.eye==next.eye){
                status.value=status.value.copy(x=next.x,y=next.y,eyeSide=selection.eyeSide)
            }else{
                focusSerial++
                status.value=active.copy(message="$label · tracking",focusState=detectedState)
            }
            return
        }
        val token=++focusSerial
        status.value=active.copy(focusState=FocusState.FOCUSING)
        val point=view.meteringPointFactory.createPoint(next.x*view.width,next.y*view.height,if(next.eye).085f else .16f)
        val action=FocusMeteringAction.Builder(point,FocusMeteringAction.FLAG_AF)
            .setAutoCancelDuration(4,TimeUnit.SECONDS).build()
        if(!camera.cameraInfo.isFocusMeteringSupported(action)){
            stop("AF area unavailable")
            return
        }
        val future=camera.cameraControl.startFocusAndMetering(action)
        future.addListener({
            if(!closed && focusSerial==token){
                val ok=runCatching{future.get().isFocusSuccessful}.getOrDefault(false)
                status.value=status.value.copy(
                    message=if(ok)"$label · acquired" else "$label · unconfirmed",
                    confirmed=ok,
                    focusState=if(ok)FocusState.CONFIRMED else detectedState
                )
            }
        },view.context.mainExecutor)
    }

    private fun clearTarget(message:String){
        focusSerial++
        if(gate.target!=null)runCatching { camera.cameraControl.cancelFocusAndMetering() }
        gate.clear()
        if(pinned)return
        val state=when{
            message=="Subject lost"->FocusState.LOST
            !base.supported->FocusState.UNSUPPORTED
            message.contains("Looking")->FocusState.SEARCHING
            else->FocusState.IDLE
        }
        status.value=base.copy(message=message,focusState=state,eyeSide=preferredEye,selected=subject.active)
    }

    fun manual(){
        forget()
        focusSerial++
        pinned=false
        gate.manual(SystemClock.elapsedRealtime())
        status.value=if(mode!=off)base.copy(message="Tap override",focusState=FocusState.TAP_OVERRIDE,eyeSide=preferredEye) else base
    }

    private fun stop(message:String){
        forget()
        readback.detector=null
        main.removeCallbacks(ticker)
        result.set(null)
        clearTarget(message)
        if(mode!=off)setMode(off)
    }

    override fun close(){
        closed=true
        images.close()
        pinned=false
        stop(base.message)
    }
}
