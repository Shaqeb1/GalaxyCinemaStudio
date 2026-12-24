package studio.galaxy.model

import kotlinx.serialization.Serializable
import kotlin.math.*

/** Position is a fraction of the available travel in the upright source. */
@Serializable data class Reframe(val zoom:Float=1f,val x:Float=0f,val y:Float=0f,
    val degrees:Float=0f,val mirror:Boolean=false){
    init {require(zoom in 1f..4f && x in -1f..1f && y in -1f..1f && degrees in -15f..15f)}
    fun rotated()=copy(x=-y,y=x)
    /** Invert the displayed mirror and rotation, then express pan in available source pixels. */
    fun dragged(area:Placement,dx:Float,dy:Float,scale:Float):Reframe{
        val a=Math.toRadians(degrees.toDouble())
        val c=cos(a).toFloat()
        val s=sin(a).toFloat()
        val u=dx*area.width*(if(mirror)-1f else 1f)
        val v=dy*area.height
        fun move(current:Float,distance:Float,room:Float)=
            if(room<1f)current else (current-distance/room).coerceIn(-1f,1f)
        return copy(zoom=(zoom*scale).coerceIn(1f,4f),x=move(x,u*c+v*s,area.travelX),
            y=move(y,v*c-u*s,area.travelY))
    }
    fun placement(width:Int,height:Int,frame:Frame):Placement {
        val rect=frame.crop(width,height)
        val a=Math.toRadians(degrees.toDouble())
        val c=abs(cos(a))
        val s=abs(sin(a))
        // Fit the inverse-rotated crop in the source, even at the limits of a drag.
        val f=min(width/(rect.width*c+rect.height*s),height/(rect.height*c+rect.width*s))/zoom
        val w=floor(rect.width*f+1e-6).toInt().coerceAtLeast(1)
        val h=floor(rect.height*f+1e-6).toInt().coerceAtLeast(1)
        val dx=max(0.0,(width-w*c-h*s)/2).toFloat()
        val dy=max(0.0,(height-h*c-w*s)/2).toFloat()
        return Placement(w,h,width/2f+x*dx,height/2f+y*dy,dx,dy)
    }
}
data class Placement(val width:Int,val height:Int,val centreX:Float,val centreY:Float,
                     val travelX:Float,val travelY:Float)
