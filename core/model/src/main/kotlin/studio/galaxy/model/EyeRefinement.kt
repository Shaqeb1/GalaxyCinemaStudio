package studio.galaxy.model

import kotlin.math.*

/** Two image-derived landmarks, in the same coordinate system as their matched face. */
data class EyePair(val left:AfPoint,val right:AfPoint){
    fun map(f:(AfPoint)->AfPoint)=EyePair(f(left),f(right))
    fun stable(previous:EyePair):Boolean {
        val d=hypot(left.x-right.x,left.y-right.y)
        fun close(a:AfPoint,b:AfPoint)=hypot(a.x-b.x,a.y-b.y)<=d*.30f
        return d>0f && close(left,previous.left) && close(right,previous.right)
    }
    fun fits(face:AfFace):Boolean{
        fun inside(p:AfPoint)=abs(p.x-face.centre.x)<face.halfWidth &&
            abs(p.y-face.centre.y)<face.halfHeight
        return face.score>=50 && inside(left) && inside(right) &&
            hypot(left.x-right.x,left.y-right.y) in face.halfWidth*.35f..face.halfWidth*1.65f
    }
}

/** Native image detector supplies eye midpoint and separation. Require two local
 * dark centres with surrounding contrast. Flat or ambiguous patches yield no hint. */
fun refineEyes(pixels:IntArray,width:Int,height:Int,mid:AfPoint,separation:Float,confidence:Float):EyePair?{
    if(width<=0 || height<=0 || width.toLong()*height>pixels.size || confidence !in .50f..1f ||
        separation !in 15f..width*.78f || mid.x !in 0f..width.toFloat() || mid.y !in 0f..height.toFloat())return null
    val radius=max(1,(separation*.045f).roundToInt())
    val search=max(2,(separation*.13f).roundToInt())
    fun luma(x:Int,y:Int):Int {
        val c=pixels[y*width+x]
        return ((c shr 16 and 255)*3+(c shr 8 and 255)*6+(c and 255))/10
    }
    fun centre(x:Float):AfPoint?{
        val cx=x.roundToInt()
        val cy=mid.y.roundToInt()
        val edge=search+radius*3
        if(cx<edge || cy<edge || cx>=width-edge || cy>=height-edge)return null
        var best=14f
        var result:AfPoint?=null
        for(y in cy-search..cy+search)for(u in cx-search..cx+search){
            val inner=(luma(u,y)*4+luma(u-radius,y)+luma(u+radius,y)+luma(u,y-radius)+luma(u,y+radius))/8
            val r=radius*3
            val surround=(luma(u-r,y)+luma(u+r,y)+luma(u,y-r)+luma(u,y+r))/4
            if(min(luma(u-r,y),luma(u+r,y))<inner+7)continue
            val score=surround-inner-10f*(abs(u-cx)+abs(y-cy))/search
            if(score>best){best=score;result=AfPoint(u.toFloat(),y.toFloat())}
        }
        return result
    }
    val a=centre(mid.x-separation*.5f)?:return null
    val b=centre(mid.x+separation*.5f)?:return null
    if(abs(a.y-b.y)>separation*.21f || abs((b.x-a.x)-separation)>separation*.2f)return null
    return EyePair(a,b)
}

// Confidence on some Samsung devices clusters just above 0.5. Require mutual
// agreement rather than treating the largest score as a unique subject.
fun consistentEyes(first:List<EyePair>,second:List<EyePair>)=second.filter { candidate->
    val match=first.singleOrNull { candidate.stable(it) } ?: return@filter false
    second.count { match.stable(it) }==1
}

/** Acceptance requires two independent frames. Never keep a hint after a gap or geometry change. */
class EyeHistory {
    private var previous=emptyList<EyePair>()
    private var accepted=emptyList<EyePair>()
    private var stamp=0L
    @Synchronized fun offer(pairs:List<EyePair>,now:Long){
        accepted=if(now-stamp in 1..650) consistentEyes(previous,pairs) else emptyList()
        previous=pairs
        stamp=now
    }
    @Synchronized fun current(now:Long):List<EyePair> = if(now-stamp in 0..450)accepted else emptyList()
}

fun supplementEyes(faces:List<AfFace>,pairs:List<EyePair>):List<AfFace>{
    if(pairs.isEmpty())return faces
    return faces.map{face->
        if(face.eyes.isNotEmpty())return@map face
        val pair=pairs.singleOrNull{it.fits(face)}?:return@map face
        if(faces.count{pair.fits(it)}!=1)face
        else face.copy(eyes=listOf(pair.left,pair.right),estimated=true)
    }
}
