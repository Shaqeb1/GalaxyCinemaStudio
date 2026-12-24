package studio.galaxy.model

import kotlinx.serialization.json.*
import kotlin.math.*

/** Camera2 supplies S and O in CFA mosaic order, before white balance or colour conversion. */
class RawNoise private constructor(private val slope:FloatArray,private val offset:FloatArray) {
    fun variance(site:Int,signal:Float):Float =
        (slope[site]*signal.coerceIn(0f,1f)+offset[site]).coerceIn(1e-7f,.0036f)
    companion object {
        fun parse(value:JsonElement?):RawNoise?{
            val pairs=value as? JsonArray?:return null
            if(pairs.size!=4)return null
            val s=FloatArray(4)
            val o=FloatArray(4)
            for(i in pairs.indices){
                val pair=pairs[i] as? JsonArray?:return null
                if(pair.size!=2)return null
                s[i]=(pair[0] as? JsonPrimitive)?.floatOrNull?:return null
                o[i]=(pair[1] as? JsonPrimitive)?.floatOrNull?:return null
                if(s[i] !in 0f.. .1f || o[i] !in 0f.. .01f || s[i]+o[i]<=0)return null
            }
            return RawNoise(s,o)
        }
    }
}

// Compare only like-coloured photosites. Drop neighbours across strong edges and saturated areas.
internal fun filteredSite(center:Float,left:Float,right:Float,above:Float,below:Float,variance:Float,strength:Float):Float{
    if(strength<=0f || center>=.97f)return center
    val inv=1f/(variance*7f)
    fun weight(d:Float):Float{
        val t=max(0f,1f-d*d*inv)
        return t*t
    }
    val a=left-center;val b=right-center;val c=above-center;val d=below-center
    val wa=weight(a);val wb=weight(b);val wc=weight(c);val wd=weight(d)
    val delta=(wa*a+wb*b+wc*c+wd*d)/(1+wa+wb+wc+wd)
    return center+strength.coerceIn(0f,1f)*delta
}

/** Guarded highlight reconstruction: only recover clipped channel(s) when at least one
 * neighbouring channel remains below clipThreshold, preserving neutral balance without inventing detail. */
fun reconstructHighlight(r:Float,g:Float,b:Float,clipThreshold:Float=.98f):FloatArray {
    if(!r.isFinite() || !g.isFinite() || !b.isFinite())return floatArrayOf(r,g,b)
    val rc=r>=clipThreshold;val gc=g>=clipThreshold;val bc=b>=clipThreshold
    val clippedCount=(if(rc)1 else 0)+(if(gc)1 else 0)+(if(bc)1 else 0)
    if(clippedCount==0 || clippedCount==3)return floatArrayOf(r,g,b)
    val unclippedMax=maxOf(if(rc)0f else r,if(gc)0f else g,if(bc)0f else b)
    if(unclippedMax<=0f)return floatArrayOf(r,g,b)
    val scale=min(1.25f,max(1f,clipThreshold/unclippedMax))
    // Saturated colours can have two very dark neighbours. They cannot support
    // a neutral estimate. Preserve the sample rather than crushing its peak.
    if(unclippedMax*scale<clipThreshold-1e-6f)return floatArrayOf(r,g,b)
    return floatArrayOf(
        if(rc)min(unclippedMax*scale,max(r,unclippedMax)) else r,
        if(gc)min(unclippedMax*scale,max(g,unclippedMax)) else g,
        if(bc)min(unclippedMax*scale,max(b,unclippedMax)) else b
    )
}
