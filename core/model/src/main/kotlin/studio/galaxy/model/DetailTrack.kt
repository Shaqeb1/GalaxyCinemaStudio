package studio.galaxy.model

import kotlin.math.*

// Small fixed reference patch. Never move the lens or expose a new subject on a weak match.
class DetailTrack(private val ref:IntArray,x:Int,y:Int) {
    var u=x;private set
    var v=y;private set
    private val origin=x+y*128
    init {require(ref.size==9216 && u in 4..123 && v in 4..67)}
    fun update(frame:IntArray):Boolean {
        require(frame.size==9216)
        var best=.78;var pos=-1
        for(y in max(4,v-6)..min(67,v+6))for(x in max(4,u-8)..min(123,u+8)){
            var ab=0;var aa=0;var bb=0;var a=0;var b=0
            for(j in -4..4)for(i in -4..4){
                val s=ref[origin+j*128+i];val t=frame[(y+j)*128+x+i]
                a+=s;b+=t;ab+=s*t;aa+=s*s;bb+=t*t
            }
            val va=81*aa-a*a;val vb=81*bb-b*b
            if(va<81*81*4 || vb<81*81*4)continue
            val score=(81*ab-a*b)/sqrt(va.toDouble()*vb)-.004*(abs(u-x)+abs(v-y))
            if(score>best){best=score;pos=y*128+x}
        }
        if(pos<0)return false
        u=pos%128;v=pos/128
        return true
    }
}
