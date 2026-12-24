package studio.galaxy.model

import kotlin.math.roundToInt

/** Ordered centre, under, over. Never silently clamp two captures to the same EV. */
fun bracketIndices(base:Int,step:Float,minimum:Int,maximum:Int,spacing:Float):List<Int>? {
    if(step !in .001f..2f || spacing !in .1f..3f || base !in minimum..maximum)return null
    val delta=(spacing/step).roundToInt().coerceAtLeast(1)
    if(base.toLong()-delta<minimum || base.toLong()+delta>maximum)return null
    return listOf(base,base-delta,base+delta)
}

/** bracketIndices is ordered centre, under, over. The requested spacing may round to camera steps. */
fun bracketSpacing(indices:List<Int>,step:Float)=(indices[2]-indices[0])*step

/** The initial hold commits one shot. Later frames still require contact at submission time. */
fun eligibleStill(sessionActive:Boolean,burst:Boolean,index:Int,holding:Boolean)=
    sessionActive && (!burst || index==0 || holding)

fun sequenceReserveBytes(count:Int,copy:Boolean):Long {
    require(count in 1..10)
    return (640L+(count-1)*(if(copy)48L else 24L))*1024*1024
}

fun allowZsl(photo:Boolean,original:Boolean,native:Boolean,flashOff:Boolean,single:Boolean)=
    photo && original && native && flashOff && single
