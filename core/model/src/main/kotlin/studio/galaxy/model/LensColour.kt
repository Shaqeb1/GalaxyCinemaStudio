package studio.galaxy.model

import kotlin.math.*

/** The DNG neutral, gains and transform must describe the very same capture.
 * A significant disagreement is evidence to leave the matrix untouched.
 */
internal fun neutralMatrix(m:FloatArray,gains:FloatArray,white:DoubleArray?):FloatArray{
    if(white==null || white.size!=3 || white.any{!it.isFinite() || it !in .025..4.0})return m
    val input=doubleArrayOf(white[0]*gains[0],white[1]*(gains[1]+gains[2])*.5,white[2]*gains[3])
    if(input.max()/input.min()>1.12)return m
    val out=DoubleArray(3){k->input[0]*m[k*3]+input[1]*m[k*3+1]+input[2]*m[k*3+2]}
    if(out.any{!it.isFinite() || it<=0.0} || out.max()/out.min()>1.14)return m
    val target=out[0]*.2126+out[1]*.7152+out[2]*.0722
    return FloatArray(9){k->m[k]*(target/out[k/3]).coerceIn(.96,1.04).toFloat()}
}

/** Scale pre-demosaic smoothing from the recorded sensor model. The later RGB controls are separate. */
fun rawReduction(denoise:Float,raw:RawNoise?):Float {
    if(raw==null || denoise<=0f)return 0f
    val variance=(0..3).sumOf{raw.variance(it,.18f).toDouble()}/4.0
    val factor=(sqrt(variance)/.008).coerceIn(.5,1.65)
    return (denoise*1.7f*factor.toFloat()).coerceIn(0f,.85f)
}
