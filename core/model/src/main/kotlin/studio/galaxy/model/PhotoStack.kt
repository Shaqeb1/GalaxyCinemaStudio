package studio.galaxy.model

import kotlin.math.*

enum class StackMode(val title:String,val count:Int) {
    HDR("HDR fusion",3),DENOISE("Denoise",4),AVERAGE("Long exposure",4),TRAIL("Light trails",4),
    NIGHT("Night blend",6),FOCUS("Focus sweep",5)
}

/** Safe maximum frame count bounded by measured available RAM and dimensions. */
fun stackMemoryBudget(mode:StackMode,width:Int,height:Int,availableBytes:Long,reserveBytes:Long=256L*1024*1024):Int {
    if(width<=0 || height<=0 || availableBytes<=reserveBytes)return 1
    // Approximate working set: 4 bytes RGBA + 8 bytes linear scratch per pixel per frame.
    val perFrameBytes=width.toLong()*height.toLong()*12L
    if(perFrameBytes<=0L)return 1
    val usable=availableBytes-reserveBytes
    return (usable/perFrameBytes).toInt().coerceIn(1,mode.count)
}

data class Alignment(val dx:Int,val dy:Int,val score:Double)
// Coarse-to-fine translation using normalized luma correlation. A flat or unrelated scene cannot establish a shift.
fun alignStill(a:IntArray,b:IntArray,w:Int,h:Int,poll:()->Unit={}):Alignment {
    require(w in 64..2048 && h in 64..2048 && a.size==w*h && b.size==a.size)
    val radius=minOf(24,w/8,h/8)
    var best=Alignment(0,0,-2.0)
    fun search(cx:Int,cy:Int,reach:Int,step:Int,stride:Int=maxOf(2,minOf(w,h)/72)) {
        for(dy in cy-reach..cy+reach step step) {
            poll()
            for(dx in cx-reach..cx+reach step step){
                if(abs(dx)>radius || abs(dy)>radius)continue
                var n=0.0;var sa=0.0;var sb=0.0;var aa=0.0;var bb=0.0;var ab=0.0
                for(y in radius until h-radius step stride)for(x in radius until w-radius step stride) {
                    val i=y*w+x
                    val p=luma(a[i]).toDouble()
                    val q=luma(b[i+dy*w+dx]).toDouble()
                    sa+=p;sb+=q;aa+=p*p;bb+=q*q;ab+=p*q;n++
                }
                val variance=(n*aa-sa*sa)*(n*bb-sb*sb)
                if(variance<=0.0)continue
                val score=(n*ab-sa*sb)/sqrt(variance)
                if(score>best.score+1e-7 || (abs(score-best.score)<1e-7 && abs(dx)+abs(dy)<abs(best.dx)+abs(best.dy)))
                    best=Alignment(dx,dy,score)
            }
        }
    }
    search(0,0,radius/4*4,4)
    search(best.dx,best.dy,3,1)
    // Fine texture can be uncorrelated even one pixel away. A four-pixel
    // search grid may then lead refinement into an unrelated neighbourhood.
    // Bound the second pass to a sparse proxy, then validate at normal density.
    if(best.score<.80 || abs(best.dx)==radius || abs(best.dy)==radius){
        val previous=best
        best=Alignment(0,0,-2.0)
        search(0,0,radius,1,maxOf(3,maxOf(w,h)/24))
        val candidate=best
        best=previous
        search(candidate.dx,candidate.dy,1,1)
    }
    require(best.score>.65 && abs(best.dx)<radius && abs(best.dy)<radius){"Alignment uncertain · use a steady scene with texture"}
    return best
}

private val decodeStack=DoubleArray(256){i->
    val s=i/255.0
    if(s<.04045)s/12.92 else ((s+.055)/1.055).pow(2.4)
}
private val encodeStack=IntArray(65536){i->
    val v=i/65535.0
    (255*(if(v<=.0031308)v*12.92 else 1.055*v.pow(1/2.4)-.055)).roundToInt()
}
private fun output(v:Double)=encodeStack[(v.coerceIn(0.0,1.0)*65535).roundToInt()]

// Reject hue-changing motion even when a moving subject and the background
// have identical luma. Fade small disagreements before the hard rejection
// limit to avoid noisy mask boundaries. Intentional trails bypass this gate.
private fun temporalWeight(base:Int,sample:Int,lumaDelta:Int):Double {
    if(lumaDelta>=20)return 0.0
    val dr=abs((base shr 16 and 255)-(sample shr 16 and 255))
    val dg=abs((base shr 8 and 255)-(sample shr 8 and 255))
    val db=abs((base and 255)-(sample and 255))
    val residual=maxOf(2*lumaDelta,maxOf(dr,dg,db))
    return ((40-residual)/24.0).coerceIn(0.0,1.0)
}

// Compare exposure-normalized channels in linear light. Only the uncensored
// side of a clipped measurement constrains the result. For example a short
// exposure may show bright detail behind a white patch, but never a black object.
private fun bracketMismatch(base:Int,sample:Int,gain:Double):Boolean {
    fun differs(channel:Int):Boolean {
        val ref=base shr channel and 255
        val other=sample shr channel and 255
        val a=decodeStack[ref]
        val b=decodeStack[other]*gain
        val delta=when {
            ref>=245 && other>=245->0.0
            ref>=245->a-b
            other>=245->b-a
            else->abs(a-b)
        }
        return delta>.10+.12*min(a,b)
    }
    return differs(16) || differs(8) || differs(0)
}

class StackPlan(val mode:StackMode,val w:Int,val h:Int,val images:List<IntArray>,val exposure:List<Double>,
                poll:()->Unit={}) {
    init {
        require(images.size==mode.count && exposure.size==images.size && exposure.all{it.isFinite() && it>0})
        require(w in 64..2048 && h in 64..2048 && images.all{it.size==w*h})
        if(mode==StackMode.HDR)require(exposure.min()<exposure[0]*.8 && exposure.max()>exposure[0]*1.25){"Bracket readback did not span exposure levels"}
    }
    val shifts=images.mapIndexed{i,p->
        if(i==0 || mode==StackMode.TRAIL || mode==StackMode.AVERAGE)Alignment(0,0,1.0)
        else alignStill(images.first(),p,w,h,poll)
    }
    private val kernel=StackKernel(mode,w,h,shifts,exposure)
    val rejected get()=kernel.rejected
    fun render(emit:(Int,IntArray)->Unit)=kernel.band(images,0,0,h,emit)
}

// All inputs share a strip origin. Include a halo for the alignment offsets.
class StackKernel(val mode:StackMode,val w:Int,val h:Int,val shifts:List<Alignment>,exposure:List<Double>){
    init {
        require(w in 64..8192 && h in 64..8192 && w*h<=16_000_000)
        require(shifts.size==mode.count && shifts.first().dx==0 && shifts.first().dy==0)
        require(shifts.all{it.dx in -128..128 && it.dy in -128..128})
        require(exposure.size==mode.count && exposure.all{it.isFinite() && it>0})
        if(mode==StackMode.HDR)require(exposure.min()<exposure[0]*.8 && exposure.max()>exposure[0]*1.25){"Insufficient exposure span"}
    }
    val halo=shifts.maxOf{abs(it.dy)}+if(mode==StackMode.FOCUS)1 else 0
    private val ratio=DoubleArray(mode.count){exposure[0]/exposure[it]}
    var rejected=0L;private set
    fun band(images:List<IntArray>,origin:Int,first:Int,end:Int,emit:(Int,IntArray)->Unit){
        require(first in 0 until end && end<=h && origin in 0..max(0,first-halo))
        require(images.size==mode.count && images.all{it.size>=(min(h,end+halo)-origin)*w})
        val row=IntArray(w)
        for(y in first until end){
            for(x in 0 until w){
                val center=images[0][(y-origin)*w+x]
                val base=luma(center)
                var total=0.0;var red=0.0;var green=0.0;var blue=0.0
                for(i in images.indices){
                    val shift=shifts[i]
                    val u=x+shift.dx;val v=y+shift.dy
                    if(u !in 0 until w || v !in 0 until h)continue
                    val p=images[i][(v-origin)*w+u]
                    val value=luma(p)
                    val gain=if(mode==StackMode.HDR)ratio[i] else 1.0
                    val agreement=if(i==0)1.0 else when(mode){
                        StackMode.NIGHT,StackMode.DENOISE->temporalWeight(center,p,abs(value-base))
                        StackMode.HDR->if(bracketMismatch(center,p,gain))0.0 else 1.0
                        else->1.0
                    }
                    if(agreement==0.0){rejected++;continue}
                    val weight=agreement*when(mode){
                        StackMode.HDR->.02+min(value,255-value)/128.0
                        StackMode.NIGHT->1.0/(1.0+(value-base)*(value-base)/144.0)
                        StackMode.FOCUS->{
                            val ix=(v-origin)*w+u
                            val data=images[i]
                            val gx=if(u in 1 until w-1)abs(luma(data[ix+1])-luma(data[ix-1])) else 0
                            val gy=if(v in 1 until h-1)abs(luma(data[ix+w])-luma(data[ix-w])) else 0
                            val sharp=(gx+gy+4).toDouble()
                            sharp*sharp*sharp
                        }
                        else->1.0
                    }
                    val r=decodeStack[p shr 16 and 255]*gain
                    val g=decodeStack[p shr 8 and 255]*gain
                    val b=decodeStack[p and 255]*gain
                    if(mode==StackMode.TRAIL){
                        red=max(red,r);green=max(green,g);blue=max(blue,b);total=1.0
                    }else{
                        red+=r*weight;green+=g*weight;blue+=b*weight;total+=weight
                    }
                }
                val peak=maxOf(red,green,blue)/total
                val scale=if(mode==StackMode.NIGHT)1+.45*(1-peak).coerceIn(0.0,1.0) else if(mode==StackMode.HDR && peak>.65)(.65+.35*(peak-.65)/(peak-.30))/peak else 1.0
                row[x]=rgb(output(red/total*scale),output(green/total*scale),output(blue/total*scale))
            }
            emit(y,row)
        }
    }
}
