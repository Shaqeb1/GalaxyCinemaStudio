package studio.galaxy.model

import kotlin.math.*

data class Warp(val angle:Float,val dx:Float,val dy:Float,val shear:Float,val crop:Float)

// Rotation about the lens plus first-order pitch/yaw translation. One fixed crop for a whole
// take avoids zoom pumping. An optional scanline term uses measured sensor skew only.
fun motionPath(time:LongArray,angles:Array<DoubleArray>,skew:LongArray,orientation:Int,focal:Float,mode:Int):Array<Warp>{
    require(mode in 1..3 && orientation in listOf(0,90,180,270) && focal in .1f..3f)
    require(angles.size==3 && skew.size==time.size)
    val z=rollPath(time,angles[2])
    if(mode==1)return Array(z.size){Warp(z[it],0f,0f,0f,1.12f)}
    val x=rollPath(time,angles[0]);val y=rollPath(time,angles[1])
    val rad=PI/180
    val c=cos(orientation*rad);val s=sin(orientation*rad)
    val aspect=16.0/9
    val dx=FloatArray(z.size);val dy=FloatArray(z.size);val shear=FloatArray(z.size)
    var crop=1.0
    for(i in z.indices){
        dx[i]=((c*y[i]+s*x[i])*rad*focal).coerceIn(-.05,.05).toFloat()
        dy[i]=((s*y[i]-c*x[i])*rad*focal*aspect).coerceIn(-.055,.055).toFloat()
        if(mode==3 && skew[i] in 1..50_000_000L){
            val l=max(0,i-1);val r=min(z.lastIndex,i+1)
            val delta=c*(angles[1][r]-angles[1][l])+s*(angles[0][r]-angles[0][l])
            shear[i]=(delta*focal*skew[i]/(time[r]-time[l])).coerceIn(-.035,.035).toFloat()
        }
        val a=abs(z[i]*rad)
        val horizontal=cos(a)+sin(a)/aspect+2*abs(dx[i])+abs(shear[i])
        val vertical=cos(a)+sin(a)*aspect+2*abs(dy[i])+abs(shear[i])*sin(a)*aspect
        crop=max(crop,max(horizontal,vertical))
    }
    return Array(z.size){i->Warp(z[i],dx[i],dy[i],shear[i],(crop+.004).toFloat())}
}
