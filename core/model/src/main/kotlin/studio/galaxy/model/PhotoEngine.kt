package studio.galaxy.model

import java.nio.ByteBuffer
import kotlin.math.*
import kotlinx.serialization.json.*

fun rawCandidate(report:Report?,lens:String):Candidate? {
    val t=report?.trials?.lastOrNull{it.requested.cameraId==lens && it.requested.mode=="RAW"}?:return null
    val p=t.requested
    return p.takeIf{!t.audio && t.failure==null && t.status in setOf(Evidence.CONFIGURED,Evidence.VALIDATED) &&
        t.observations["timestampMatch"]==JsonPrimitive(true) && t.observations["dngVersionTag"]==JsonPrimitive(true) &&
        t.observations["passed"]==JsonPrimitive(true) && p.width in 2..8192 && p.height in 2..8192 &&
        p.width*p.height<=16_000_000}
}

fun matchedStill(sensor:Long?,raw:Long,jpeg:Long)=sensor!=null && sensor>0 && sensor==raw && sensor==jpeg

@kotlinx.serialization.Serializable
data class PrintSettings(val ev:Float=0f,val warmth:Float=0f,val smooth:Float=.35f,
                         val detail:Float=.12f,val shoulder:Float=.5f,val look:Int=0,val strength:Int=65,val tint:Float=0f,val denoise:Float=0f,val texture:Float=0f,val shadows:Float=0f,val highlights:Float=0f,val falloff:Float=0f,val grade:Grade=Grade(),val crop:Int=0,val turns:Int=0,
                         val clarity:Float=0f,val fringe:Float=0f,val autoTone:Boolean=false,val autoWhite:Boolean=false,
                         val quality:Int=96,val maxEdge:Int=4096,val portraitBlur:Float=0f,
                         val emulsion:Emulsion?=null,val border:Int=0,val stamp:String="",val dust:Boolean=false,
                         val reframe:Reframe=Reframe()) {
    init{require(portraitBlur in 0f..1f && clarity in 0f..1f && fringe in -1f..1f && quality in 75..100 && maxEdge in 640..4096)}
    init {
        require(border in 0..2 && (stamp.isEmpty() || stamp.matches(Regex("[0-9]{4}·[0-9]{2}·[0-9]{2}"))))
        require(crop in frames.indices && turns in 0..3)
        require(listOf(texture,shadows,highlights,falloff).all{it in 0f..1f})
        require(tint in -1f..1f && denoise in 0f..1f && ev in -3f..3f && warmth in -1f..1f && smooth in 0f..1f && detail in 0f..1f &&
            shoulder in 0f..1f && (look==0 || look in 2..lookNames.lastIndex) && strength in 0..100)
    }
}

interface LinearRows {
    val width:Int
    val height:Int
    val orientation:Int
    // RGB interleaved, linear light. Row indices are relative to the active crop.
    fun read(y:Int,row:FloatArray)
}

private val linear=FloatArray(256){i->
    val v=i/255f
    if(v<=.04045f)v/12.92f else ((v+.055f)/1.055f).pow(2.4f)
}
private val gamma=IntArray(65536){i->
    val v=i/65535f
    ((if(v<=.0031308f)12.92f*v else 1.055f*v.pow(1/2.4f)-.055f)*255).roundToInt()
}

class SdrRows(override val width:Int,override val height:Int,private val fetch:(Int,IntArray)->Unit):LinearRows {
    override val orientation=1
    init{require(width in 1..8192 && height in 1..8192 && width*height<=16_000_000)}
    private val pixels=IntArray(width)
    override fun read(y:Int,row:FloatArray){
        fetch(y,pixels)
        var n=0
        for(p in pixels){
            row[n++]=linear[p shr 16 and 255]
            row[n++]=linear[p shr 8 and 255]
            row[n++]=linear[p and 255]
        }
    }
}

// Only the application's own uncompressed Bayer DNGs with matching Camera2 sidecars.
// Favour the smoother axis at a colour edge. A noise floor keeps flat
// areas close to bilinear interpolation.
internal fun edgeMean(a:Float,b:Float,c:Float,d:Float):Float {
    val x=abs(a-b)+.012f
    val y=abs(c-d)+.012f
    return ((a+b)*y+(c+d)*x)*.5f/(x+y)
}

class SensorRows(input:ByteBuffer,gains:FloatArray,transform:FloatArray,
                 private val profile:RawNoise?,private val reduction:Float,autoNeutral:Boolean=false):LinearRows {
    constructor(input:ByteBuffer,gains:FloatArray,transform:FloatArray):this(input,gains,transform,null,0f)
    private val f=parseBayer(input)
    private val m=if(autoNeutral && gains.size==4 && transform.size==9)neutralMatrix(transform,gains,f.neutral).copyOf() else transform.copyOf()
    private val area=f.area?.map{it.toInt()}?:listOf(0,0,f.h,f.w)
    init {
        require(f.w*f.h<=16_000_000 && area.size==4 && area[0]>=0 && area[1]>=0 &&
            area[2]<=f.h && area[3]<=f.w && area[2]-area[0]>=2 && area[3]-area[1]>=2)
        require(gains.size==4 && gains.all{it in .01f..16f} && m.size==9 && m.all{it in -16f..16f})
        require(m.indices.step(3).all{m[it]+m[it+1]+m[it+2] in .25f..4f})
    }
    override val width=area[3]-area[1]
    override val height=area[2]-area[0]
    override val orientation=f.orientation?:1
    private val floor=FloatArray(4){f.black[it%f.black.size].toFloat()}
    private val scale=FloatArray(4){
        val index=when(f.cfa[it]){0->0;2->3;else->1+it/2}
        gains[index]/(f.white-floor[it])
    }
    private val invWhite=FloatArray(4){1f/(f.white-floor[it])}
    private val samples=Array(5){FloatArray(width)}
    private val cacheY=IntArray(5){-1}
    private fun raw(y:Int):FloatArray{
        val slot=y%5
        val row=samples[slot]
        if(cacheY[slot]!=y){
            val sy=y+area[0]
            val phase=(sy and 1)*2
            for(i in row.indices){
                val x=i+area[1]
                val k=phase+(x and 1)
                row[i]=((f.code(x,sy)-floor[k])*invWhite[k]).coerceIn(0f,1f)
            }
            cacheY[slot]=y
        }
        return row
    }
    private val gainSite=FloatArray(4){scale[it]/invWhite[it]}
    private val lines=Array(3){FloatArray(width+2)}
    private val keys=IntArray(3){-1}
    private fun line(y:Int):FloatArray {
        val slot=y%3
        val row=lines[slot]
        if(keys[slot]!=y){
            val sy=y+area[0]
            val phase=(sy and 1)*2
            val active=profile!=null && reduction>0f
            val mid=if(active)raw(y) else null
            val prev=if(active && y>=2)raw(y-2) else mid
            val next=if(active && y+2<height)raw(y+2) else mid
            for(i in 0 until width){
                val x=i+area[1]
                val k=phase+(x and 1)
                row[i+1]=if(mid!=null && profile!=null){
                    val c=mid[i]
                    filteredSite(c,if(i>=2)mid[i-2] else c,if(i+2<width)mid[i+2] else c,
                        prev!![i],next!![i],profile.variance(k,c),reduction)*gainSite[k]
                }else (f.code(x,sy).coerceAtMost(f.white)-floor[k]).coerceAtLeast(0f)*scale[k]
            }
            row[0]=row[2];row[width+1]=row[width-1]
            keys[slot]=y
        }
        return row
    }
    override fun read(y:Int,row:FloatArray) {
        val a=line(if(y==0)1 else y-1)
        val b=line(y)
        val c=line(if(y==height-1)y-1 else y+1)
        val phase=((y+area[0]) and 1)*2
        var j=0
        for(x in 1..width){
            val site=phase+((x-1+area[1]) and 1)
            val h=(b[x-1]+b[x+1])*.5f
            val v=(a[x]+c[x])*.5f
            val r:Float;val g:Float;val blue:Float
            if(f.cfa[site]==1){
                val horizontalRed=f.cfa[site xor 1]==0
                r=if(horizontalRed)h else v
                blue=if(horizontalRed)v else h
                g=b[x]
            }else{
                val cross=edgeMean(a[x-1],c[x+1],a[x+1],c[x-1])
                g=edgeMean(b[x-1],b[x+1],a[x],c[x])
                r=if(f.cfa[site]==0)b[x] else cross
                blue=if(f.cfa[site]==2)b[x] else cross
            }
            for(k in 0..6 step 3)row[j++]=m[k]*r+m[k+1]*g+m[k+2]*blue
        }
    }
}

private fun Cube.mix(r:Int,g:Int,b:Int,strength:Float):Int {
    val x=r*((size-1)/255f);val y=g*((size-1)/255f);val z=b*((size-1)/255f)
    val i=min(x.toInt(),size-2);val j=min(y.toInt(),size-2);val k=min(z.toInt(),size-2)
    val dx=x-i;val dy=y-j;val dz=z-k
    val base=3*(i+size*(j+size*k))
    fun channel(c:Int,v:Int):Int {
        val p=base+c
        val s=3*size
        fun plane(q:Int)=(data[q]*(1-dx)+data[q+3]*dx)*(1-dy)+(data[q+s]*(1-dx)+data[q+s+3]*dx)*dy
        val mapped=plane(p)*(1-dz)+plane(p+s*size)*dz
        return (v+(mapped*255-v)*strength).roundToInt().coerceIn(0,255)
    }
    return rgb(channel(0,r),channel(1,g),channel(2,b))
}

private fun lum(a:FloatArray,x:Int)=.2126f*a[x]+.7152f*a[x+1]+.0722f*a[x+2]
private fun encode(v:Float)=gamma[(v.coerceIn(0f,1f)*65535).roundToInt()]

// Three source rows, one output row. The receiver consumes each row before returning.
// Profile kernels operate in print coordinates. Classic processing still crops after its scene pass.
fun printWindow(source:LinearRows,s:PrintSettings,step:Int=1):Window {
    require(step in 1..32)
    val w=(source.width+step-1)/step
    val h=(source.height+step-1)/step
    val turn=(if(source.orientation in setOf(6,8))90 else 0)+90*s.turns
    return frames[s.crop].crop(w,h,turn)
}

fun printPhoto(source:LinearRows,s:PrintSettings,imported:Cube?=null,step:Int=1,
               consume:(Int,IntArray)->Unit) {
    val w=source.width;val h=source.height
    require(step in 1..32 && w in 1..8192 && h in 1..8192 && w*h<=16_000_000)
    s.emulsion?.let { return renderEmulsion(source,it,step,printWindow(source,s,step),consume) }
    val lut=when(s.look){0->if(s.grade.enabled)Cube.fixture(0) else null;4->requireNotNull(imported);else->Cube.fixture(s.look)}?.graded(s.grade)
    val scene=if(s.autoTone || s.autoWhite)estimateScene(source) else null
    val gain=2f.pow(s.ev)*(if(s.autoTone)checkNotNull(scene).gain else 1f)
    val lift=if(s.autoTone)max(s.shadows,checkNotNull(scene).shadows) else s.shadows
    val wr=if(s.autoWhite)checkNotNull(scene).red else 1f
    val wb=if(s.autoWhite)checkNotNull(scene).blue else 1f
    val warmth=2f.pow(.35f*s.warmth)
    val magenta=2f.pow(.12f*s.tint)
    val greenGain=gain/(magenta*magenta)
    val knee=1f-.45f*s.shoulder
    val input=Array(3){FloatArray(w*3)}
    val keys=IntArray(3){-1}
    fun line(index:Int):FloatArray {
        val y=index.coerceIn(0,h-1)
        val slot=y%3
        if(keys[slot]!=y){source.read(y,input[slot]);keys[slot]=y}
        return input[slot]
    }
    fun offset(a:FloatArray,p:Int,dx:Float):Float{
        val next=(p+if(dx<0)-3 else 3).coerceIn(p%3,3*w-3+p%3)
        return a[p]+(a[next]-a[p])*abs(dx)
    }
    fun channel(a:FloatArray,up:FloatArray,down:FloatArray,p:Int,dx:Float,dy:Float):Float{
        if(s.fringe==0f)return a[p]
        val v=offset(a,p,dx)
        return v+(offset(if(dy<0)up else down,p,dx)-v)*abs(dy)
    }
    val row=IntArray((w+step-1)/step)
    for(y in 0 until h step step) {
        val top=line(y-1);val mid=line(y);val bottom=line(y+1)
        for(i in row.indices) {
            val p=i*step*3
            val yc=lum(mid,p)
            val left=max(0,p-3);val right=min(w*3-3,p+3)
            var sum=0f;var dr=0f;var dg=0f;var db=0f;var dy=0f
            val noise=s.denoise*(1f-.75f*yc.coerceIn(0f,1f))
            for(k in 0..3){
                val a=when(k){0->top;1->bottom;else->mid}
                val q=when(k){2->left;3->right;else->p}
                val delta=lum(a,q)-yc
                val weight=1f/(1f+delta*delta*900f)
                val chroma=abs(a[q]-mid[p]-delta)+abs(a[q+2]-mid[p+2]-delta)
                val wt=weight/(1f+chroma*chroma*12f)
                dy+=delta*wt;sum+=wt
                dr+=(a[q]-mid[p])*wt
                dg+=(a[q+1]-mid[p+1])*wt
                db+=(a[q+2]-mid[p+2])*wt
            }
            val soft=s.smooth/(sum+1)
            val residual=(-dy/(sum+1)).coerceIn(-.035f,.035f)
            val fine=(noise-soft*(sum+1))*dy/(sum+1)+
                (s.detail*(1f-noise)+s.texture*1.25f)*residual*min(1f,abs(residual)*240)
            val radial=if(s.falloff==0f && s.fringe==0f)0f else ((2f*i*step/w-1).pow(2)+(2f*y/h-1).pow(2))*.5f
            val dx=(2f*i*step/w-1)*s.fringe*radial
            val dyShift=(2f*y/h-1)*s.fringe*radial
            val contrast=if(s.clarity==0f)0f else {
                val spread=yc-(lum(mid,max(0,p-24))+lum(mid,min(w*3-3,p+24)))*.5f
                s.clarity*spread.coerceIn(-.05f,.05f)*min(1f,yc.coerceAtLeast(0f)*10f)
            }
            val local=(1+lift*1.35f*(1-yc.coerceIn(0f,1f)).pow(3)+radial*s.falloff*.55f)
            val recover=(s.highlights*((yc-.70f)*3).coerceIn(0f,1f))*.65f
            val r=(channel(mid,top,bottom,p,dx,dyShift)+dr*soft+fine+contrast)*wr*gain*warmth*magenta
            val g=(mid[p+1]+dg*soft+fine+contrast)*greenGain
            val b=(channel(mid,top,bottom,p+2,-dx,-dyShift)+db*soft+fine+contrast)*wb*gain*magenta/warmth
            val peak=maxOf(r,g,b)*local
            val scale=if(peak<=knee || knee==1f)1f else
                (knee+(1f-knee)*(peak-knee)/(peak+1f-2f*knee))/peak
            val factor=scale*local
            val grey=(r+g+b)/3f*recover
            val red=encode((r*(1-recover)+grey)*factor);val green=encode((g*(1-recover)+grey)*factor);val blue=encode((b*(1-recover)+grey)*factor)
            row[i]=lut?.mix(red,green,blue,if(s.look==0)1f else s.strength*.01f)?:rgb(red,green,blue)
        }
        consume(y/step,row)
    }
}
