package studio.galaxy.model

import kotlin.math.*

/** One physical movement represents a constant ratio, including below 1×. */
class ZoomScale(val low:Float,val high:Float,measured:List<Float> = emptyList()) {
    init { require(low.isFinite() && high.isFinite() && low>0 && high>low) }
    private val span=ln(high/low)
    val stops=(listOf(low,high,1f,2f,3f,5f,10f)+measured)
        .filter{it in low..high}.distinct().sorted()
    val sweep=(span*1.13f).coerceIn(2.2f,4.4f)
    fun position(value:Float)=ln(value.coerceIn(low,high)/low)/span
    fun ratio(position:Float):Float {
        val p=position.coerceIn(0f,1f)
        return when(p){
            0f->low
            1f->high
            else->low*exp(span*p)
        }
    }
    fun snapped(value:Float):Float {
        val z=value.coerceIn(low,high)
        return stops.minByOrNull{abs(ln(it/z))}?.takeIf{abs(it-z)<=it*.016f}
            ?: (round(z*100)/100).coerceIn(low,high)
    }
    fun drag(position:Float,previous:Float,current:Float):Float {
        val delta=previous-current
        return (position+atan2(sin(delta),cos(delta))/sweep).coerceIn(0f,1f)
    }
}
