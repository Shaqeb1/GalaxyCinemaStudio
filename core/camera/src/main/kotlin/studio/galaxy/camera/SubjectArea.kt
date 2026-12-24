package studio.galaxy.camera

import android.graphics.Rect
import android.hardware.camera2.params.Face
import android.hardware.camera2.params.MeteringRectangle
import android.os.SystemClock
import kotlin.math.abs
import studio.galaxy.model.*

/** Camera2 face bounds and AF rectangles share the active-array coordinate system.
 * Only a request target, never a statement that the lens has acquired focus. */
internal class SubjectArea(private val sensor:Rect?,private val width:Int=0,private val height:Int=0) {
    // Match the centre crop used by the stream and by tap-to-focus.
    private val bounds=sensor?.let{a->
        if(width<=0 || height<=0)Rect(a) else {
            val scale=minOf(a.width().toFloat()/width,a.height().toFloat()/height)
            Rect(a).apply{inset(((a.width()-width*scale)/2).toInt(),((a.height()-height*scale)/2).toInt())}
        }
    }
    var marker:AfTarget?=null
        private set
    // Only the current metering target is retained. Camera2 SIMPLE has no tracking ID.
    @Volatile private var targetId:Int?=null
    @Volatile private var targetBox:Rect?=null
    // All selection runs on the camera owner thread. Face IDs and boxes never enter UI state.
    private val choice=SubjectChoice()
    private var retarget=false
    private fun candidates(faces:Array<Face>?):List<Face> {
        val area=bounds ?: return emptyList()
        return faces.orEmpty().filter { face->
            val box=face.bounds
            face.score>=65 && !box.isEmpty && (area.contains(box.centerX(),box.centerY()) ||
                listOfNotNull(face.leftEyePosition,face.rightEyePosition).any{area.contains(it.x,it.y) && box.contains(it.x,it.y)})
        }
    }
    private fun project(face:Face):AfFace{
        val b=face.bounds
        return AfFace(face.id.takeIf{it>=0},face.score,AfPoint(b.exactCenterX(),b.exactCenterY()),
            b.width().toFloat()*b.height(),emptyList(),b.width()*.5f,b.height()*.5f)
    }
    fun select(t:Touch,turn:Int,faces:Array<Face>?,now:Long=SystemClock.elapsedRealtime()):Boolean{
        val a=sensor?:return false
        if(width<=0 || height<=0 || turn !in listOf(0,90,180,270))return false
        val (x,y)=sensorPoint(t,width,height,turn,a.width(),a.height())?:return false
        val face=tappedFace(candidates(faces).map(::project),a.left+x.toFloat(),a.top+y.toFloat())?:return false
        choice.select(face,now)
        retarget=true
        return true
    }
    fun bestFace(faces:Array<Face>?,now:Long=SystemClock.elapsedRealtime()):Face? {
        val candidates=candidates(faces)
        if(choice.active){
            val projected=candidates.map(::project)
            val match=choice.candidates(projected,now).firstOrNull()
            if(choice.active)return match?.let{candidates[projected.indexOf(it)]}
        }
        val current=targetId
        if(current!=null)candidates.firstOrNull{it.id==current}?.let{return it}
        val previous=targetBox
        if(previous!=null && current==null){
            candidates.filter{previous.contains(it.bounds.centerX(),it.bounds.centerY())}
                .minByOrNull{abs(it.bounds.centerX()-previous.centerX())+abs(it.bounds.centerY()-previous.centerY())}
                ?.let{return it}
        }
        return candidates.maxByOrNull { it.score }
    }
    var region:MeteringRectangle?=null
        private set
    @Volatile var label:String?=null
        private set
    private var last:Long?=null

    fun update(enabled:Boolean,face:Face?,now:Long=SystemClock.elapsedRealtime(),
               estimates:List<EyePair> = emptyList(),turn:Int=0):Boolean {
        val old=region
        if(!enabled)choice.clear()
        val changed=retarget
        retarget=false
        if(enabled && old!=null && !changed && !(choice.active && face==null) &&
            last?.let{now-it<500}==true)return false
        last=now.takeIf{enabled}
        val a=bounds
        if(!enabled || face==null || face.score<65 || a==null || face.bounds.isEmpty ||
            minOf(a.width(),a.height())<24 || !Rect.intersects(a,face.bounds)){
            targetId=null
            targetBox=null
            region=null
            marker=null
            label=if(!enabled)null else if(choice.active)"Subject lost" else "Searching"
            return old!=null
        }
        targetId=face.id.takeIf{it>=0}
        targetBox=Rect(face.bounds)
        val native=listOfNotNull(face.leftEyePosition,face.rightEyePosition).filter{
            a.contains(it.x,it.y) && face.bounds.contains(it.x,it.y)
        }
        val points=if(native.isNotEmpty() || estimates.isEmpty())native else {
            val target=project(face)
            val pair=estimates.map{pair->pair.map{p->
                val (u,v)=when(turn){
                    90->p.y to 1f-p.x
                    180->1f-p.x to 1f-p.y
                    270->1f-p.y to p.x
                    else->p.x to p.y
                }
                AfPoint(a.left+u*a.width(),a.top+v*a.height())
            }}.singleOrNull{it.fits(target)}
            if(pair==null)emptyList() else listOf(pair.left,pair.right).map{android.graphics.Point(it.x.toInt(),it.y.toInt())}
        }
        val eye=points.minByOrNull{point->if(!changed && old!=null && marker?.eye==true)
            abs(old.rect.centerX()-point.x)+abs(old.rect.centerY()-point.y) else 0}
        val x=(eye?.x?:face.bounds.centerX()).coerceIn(a.left,a.right-1)
        val y=(eye?.y?:face.bounds.centerY()).coerceIn(a.top,a.bottom-1)
        val radius=(face.bounds.width()/if(eye==null)3 else 6).coerceIn(8,minOf(a.width(),a.height())/3)
        val rect=Rect(maxOf(a.left,x-radius),maxOf(a.top,y-radius),minOf(a.right,x+radius),minOf(a.bottom,y+radius))
        val name=(if(choice.active)"Selected · " else "")+when{
            eye==null->"Face region"
            native.isEmpty()->"Estimated eye"
            else->"Eye region"
        }
        if(!changed && old!=null && label==name && abs(old.rect.centerX()-rect.centerX())<radius/2 &&
            abs(old.rect.centerY()-rect.centerY())<radius/2 && abs(old.rect.width()-rect.width())<radius)return false
        label=name
        region=MeteringRectangle(rect,800)
        marker=AfTarget(null,eye!=null,(x-a.left).toFloat()/a.width(),(y-a.top).toFloat()/a.height(),eye!=null && native.isEmpty())
        return true
    }
}
