package studio.galaxy.model

import kotlin.math.hypot

/** Detector coordinates after rotation, mirroring and projection into the actual preview, in px. */
data class AfPoint(val x:Float,val y:Float)

/** Normalized rear stream position to the fitted view. No tracking ID leaves the detector. */
fun AfTarget.inView(turn:Int,zoom:Float=1f,fit:Fit=Fit(0,0,1,1),width:Int=1,height:Int=1):AfTarget?{
    if(width<=0 || height<=0 || zoom<=0f)return null
    val u=(x-.5f)*zoom+.5f
    val v=(y-.5f)*zoom+.5f
    if(u !in 0f..1f || v !in 0f..1f)return null
    val (a,b)=when(turn){
        0->u to v
        90->1f-v to u
        180->1f-u to 1f-v
        270->v to 1f-u
        else->return null
    }
    return AfTarget(null,eye,(fit.x+a*fit.width)/width,(fit.y+b*fit.height)/height,estimated)
}
enum class FocusState(val label:String) {
    IDLE("Normal autofocus"),
    SEARCHING("Searching"),
    FACE_DETECTED("Face detected"),
    EYE_DETECTED("Eye detected"),
    FOCUSING("Focusing"),
    CONFIRMED("Focus confirmed"),
    PINNED("Metering point pinned"),
    LOST("Subject lost"),
    MANUAL("Manual focus"),
    TAP_OVERRIDE("Tap override"),
    UNSUPPORTED("Unsupported")
}

enum class EyeSide(val label:String) {
    AUTO("Auto"),
    LEFT("Left"),
    RIGHT("Right")
}

/** Calibrated 35 mm equivalent focal length. Returns null when sensor metadata is absent. */
fun equivalentFocalMm(focalMm:Float,sensorWidthMm:Float,zoomRatio:Float=1f):Int? {
    if(!focalMm.isFinite() || !sensorWidthMm.isFinite() || !zoomRatio.isFinite())return null
    if(focalMm<=0f || sensorWidthMm<=0f || zoomRatio<=0f)return null
    // Full-frame 36 mm sensor width equivalence (horizontal).
    return kotlin.math.round(focalMm*(36f/sensorWidthMm)*zoomRatio).toInt().takeIf{it in 8..2000}
}

data class AfFace(val id:Int?,val score:Int,val centre:AfPoint,val area:Float,val eyes:List<AfPoint>,
                  val halfWidth:Float=0f,val halfHeight:Float=0f,val estimated:Boolean=false)

/** Hit-test in displayed pixels, independent of sensor orientation and mirroring. */
fun tappedFace(faces:List<AfFace>,x:Float,y:Float):AfFace? =
    faces.filter{it.score>=50 && it.area>0 && it.halfWidth>0 && it.halfHeight>0 &&
        kotlin.math.abs(x-it.centre.x)<=it.halfWidth && kotlin.math.abs(y-it.centre.y)<=it.halfHeight}
        .minByOrNull{hypot(x-it.centre.x,y-it.centre.y)}

/** FULL supplies a transient ID. SIMPLE must stay close to the last observed centre. */
class SubjectChoice {
    private var chosen:AfFace?=null
    private var seen=0L
    val active get()=chosen!=null
    fun select(face:AfFace,now:Long){chosen=face;seen=now}
    fun clear(){chosen=null}
    fun candidates(faces:List<AfFace>,now:Long):List<AfFace>{
        val last=chosen?:return faces
        if(now-seen>=900){clear();return faces}
        val next=if(last.id!=null)faces.firstOrNull{it.id==last.id}
            else faces.filter{it.id==null}.map{it to hypot((it.centre.x-last.centre.x)/last.halfWidth,
                (it.centre.y-last.centre.y)/last.halfHeight)}.minByOrNull{it.second}?.takeIf{it.second<=1f}?.first
        if(next==null)return emptyList()
        select(next,now)
        return listOf(next)
    }
}

enum class LockReading { OFF, REQUESTED, CONFIRMED, UNCONFIRMED }
fun lockReading(requestedAt:Long?,now:Long,latestAt:Long?,confirmed:Boolean):LockReading=when{
    requestedAt==null -> LockReading.OFF
    latestAt!=null && latestAt>requestedAt && now-latestAt in 0L..650L && confirmed -> LockReading.CONFIRMED
    now-requestedAt>=1800 -> LockReading.UNCONFIRMED
    else -> LockReading.REQUESTED
}
data class CameraLocks(val ae:LockReading=LockReading.OFF,val af:LockReading=LockReading.OFF){
    private fun label(name:String,value:LockReading)=when(value){
        LockReading.OFF->null
        LockReading.REQUESTED->"$name pending"
        LockReading.CONFIRMED->"$name locked"
        LockReading.UNCONFIRMED->"$name unconfirmed"
    }
    val text get()=listOfNotNull(label("AE",ae),label("AF",af)).joinToString(" · ")
}
data class AfTarget(val face:Int?,val eye:Boolean,val x:Float,val y:Float,val estimated:Boolean=false) {
    fun distance(other:AfTarget)=hypot(other.x-x,other.y-y)
    fun covers(other:AfTarget)=face==other.face && eye==other.eye && estimated==other.estimated &&
        distance(other)<=if(eye).035f else .065f
}

data class AfSelection(val target:AfTarget,val eyeSide:EyeSide=EyeSide.AUTO,val confidence:Int=0,val estimated:Boolean=false)

fun prioritySelection(faces:List<AfFace>,width:Int,height:Int,crop:Int,previous:AfTarget?,
                      preferredEye:EyeSide=EyeSide.AUTO,preferredFaceId:Int?=null):AfSelection? {
    if(width<=0 || height<=0)return null
    val bounds=frames[crop].crop(width,height)
    fun visible(p:AfPoint)=p.x>=bounds.left && p.x<bounds.left+bounds.width &&
        p.y>=bounds.top && p.y<bounds.top+bounds.height
    fun distance(p:AfPoint)=hypot(p.x/width-.5f,p.y/height-.5f)
    val visibleFaces=faces.filter{candidate->
        candidate.score>=50 && candidate.area>0 && candidate.area.isFinite() &&
            (visible(candidate.centre) || candidate.eyes.any(::visible))
    }
    val pinned=if(preferredFaceId!=null)visibleFaces.firstOrNull{it.id==preferredFaceId} else null
    // SIMPLE has no IDs. Keep a nearby subject through small changes in detection score.
    val retained=if(pinned==null && previous!=null && previous.face==null && !previous.eye){
        fun separation(f:AfFace)=hypot(f.centre.x/width-previous.x,f.centre.y/height-previous.y)
        visibleFaces.filter{it.id==null}.minByOrNull(::separation)?.takeIf{separation(it)<=.09f}
    }else null
    val face=pinned?:retained?:visibleFaces.maxByOrNull { candidate->
        if(candidate.id!=null && previous?.face==candidate.id) Float.MAX_VALUE
        else candidate.area/(1f+distance(candidate.centre))*candidate.score/100f
    } ?: return null
    val visibleEyes=face.eyes.filter(::visible)
    val eye=when {
        visibleEyes.size>=2 && preferredEye==EyeSide.LEFT -> visibleEyes.minByOrNull{it.x}
        visibleEyes.size>=2 && preferredEye==EyeSide.RIGHT -> visibleEyes.maxByOrNull{it.x}
        else -> visibleEyes.minByOrNull { point->
            if(previous!=null && previous.eye && previous.face==face.id)
                hypot(point.x/width-previous.x,point.y/height-previous.y)
            else distance(point)
        }
    }
    val selectedSide=when {
        eye==null -> EyeSide.AUTO
        // Report the actual side in the displayed view even when the crop masks one eye.
        // One landmark by itself doesn't establish a side.
        face.eyes.size<2 || face.eyes.minOf{it.x}==face.eyes.maxOf{it.x} -> EyeSide.AUTO
        eye===face.eyes.minByOrNull{it.x} -> EyeSide.LEFT
        else -> EyeSide.RIGHT
    }
    val p=eye?:face.centre
    val estimated=eye!=null && face.estimated
    return AfSelection(AfTarget(face.id,eye!=null,p.x/width,p.y/height,estimated),selectedSide,face.score,estimated)
}

fun priorityTarget(faces:List<AfFace>,width:Int,height:Int,crop:Int,previous:AfTarget?,
                   preferredEye:EyeSide=EyeSide.AUTO,preferredFaceId:Int?=null):AfTarget? =
    prioritySelection(faces,width,height,crop,previous,preferredEye,preferredFaceId)?.target

/** Manual metering callbacks can arrive after a newer tap, release or session teardown. */
class MeteringRequests {
    private var revision=0L
    var pinned=false
        private set
    fun begin(pin:Boolean):Long {
        pinned=pin
        return ++revision
    }
    fun current(token:Long)=revision==token
    fun reset(){
        revision++
        pinned=false
    }
}

/** No biometric state survives a session. Only the most recent AF request position is retained. */
class PriorityGate {
    private var manualUntil=0L
    private var lastRequest=-10_000L
    private var seen=0L
    var target:AfTarget?=null
        private set
    fun manual(now:Long) {
        clear()
        manualUntil=now+4_000L
    }
    fun paused(now:Long)=now<manualUntil
    fun clear(){
        target=null
        lastRequest=-10_000L
    }
    fun lost(now:Long)=target!=null && now-seen>=600L
    fun request(next:AfTarget,now:Long):Boolean {
        if(paused(now))return false
        seen=now
        val previous=target
        if(previous!=null){
            val moved=!previous.covers(next)
            if(now-lastRequest<950 || (!moved && now-lastRequest<3_600))return false
        }
        target=next
        lastRequest=now
        return true
    }
}
