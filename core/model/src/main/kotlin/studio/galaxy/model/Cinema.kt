package studio.galaxy.model

import kotlin.math.*

fun rgb(r:Int,g:Int,b:Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b
fun gray(v:Int)=rgb(v,v,v)
fun luma(c:Int)=(54*((c shr 16) and 255)+183*((c shr 8) and 255)+19*(c and 255)+128) shr 8

// Scopes always sample the source. Display marks belong to a separate pixel array.
class Signal(val w:Int,val h:Int,source:IntArray,val threshold:Int=243,val edge:Int=96) {
    val histogram=IntArray(256)
    val wave=IntArray(128*64)
    val y=IntArray(w*h)
    val peaks=BooleanArray(w*h)
    var hot=0
    var edges=0
    init {
        require(source.size==w*h && w>0 && h>0)
        for(i in y.indices) {
            val v=luma(source[i])
            y[i]=v; histogram[v]++
            wave[(v shr 2)*128+(i%w)*128/w]++
            if(v>=threshold) hot++
        }
        for(row in 1 until h-1) for(x in 1 until w-1) {
            val i=row*w+x
            val dx=y[i-w+1]+2*y[i+1]+y[i+w+1]-y[i-w-1]-2*y[i-1]-y[i+w-1]
            val dy=y[i+w-1]+2*y[i+w]+y[i+w+1]-y[i-w-1]-2*y[i-w]-y[i-w+1]
            if(abs(dx)+abs(dy)>=edge*4) { peaks[i]=true;edges++ }
        }
    }
    fun overlay(graded:IntArray,zebra:Boolean,peak:Boolean):IntArray {
        require(graded.size==y.size)
        return IntArray(y.size) { i->
            when {
                zebra && y[i]>=threshold && ((i%w+i/w) and 7)<4 -> rgb(255,174,24)
                peak && peaks[i] -> rgb(16,255,157)
                else -> graded[i]
            }
        }
    }
}

fun chart(width:Int,height:Int,tick:Int=0):IntArray {
    val bars=intArrayOf(0xffffff,0xffff00,0x00ffff,0x00ff00,0xff00ff,0xff0000,0x0000ff,0)
    return IntArray(width*height) { i->
        val x=i%width;val y=i/width
        when {
            y<height/3 -> bars[x*8/width] or (255 shl 24)
            y<height/2 -> gray(x*255/(width-1))
            y<height*3/4 -> gray(if((x/(1+x*5/width)+y/5)%2==0) 38 else 228)
            abs(x-tick%width)<width/16 -> gray(255)
            else -> gray((x*53/width)+10)
        }
    }
}

// Red varies fastest. Store normalized RGB, clamp only at the display boundary.
class Cube(val size:Int,val domainMin:FloatArray,val domainMax:FloatArray,val data:FloatArray) {
    init {
        require(size in 2..33 && data.size==size*size*size*3 && data.all {it.isFinite()})
        require(domainMin.size==3 && domainMax.size==3 && (0..2).all {
            domainMin[it].isFinite() && domainMax[it].isFinite() && domainMax[it]>domainMin[it] &&
                (domainMax[it]-domainMin[it]).isFinite()
        })
    }
    // Allocation-free fast path for normalized display cubes. Channels are red-fastest.
    fun sampleUnit(r:Float,g:Float,b:Float,out:FloatArray) {
        val x=r.coerceIn(0f,1f)*(size-1)
        val y=g.coerceIn(0f,1f)*(size-1)
        val z=b.coerceIn(0f,1f)*(size-1)
        val i=min(size-2,x.toInt())
        val j=min(size-2,y.toInt())
        val k=min(size-2,z.toInt())
        val a=x-i;val h=y-j;val v=z-k
        val row=size*3
        val plane=size*row
        val start=i*3+j*row+k*plane
        for(c in 0..2){
            val p=start+c
            val l0=data[p]+a*(data[p+3]-data[p])
            val l1=data[p+row]+a*(data[p+row+3]-data[p+row])
            val q=p+plane
            val u0=data[q]+a*(data[q+3]-data[q])
            val u1=data[q+row]+a*(data[q+row+3]-data[q+row])
            out[c]=(l0+h*(l1-l0))*(1f-v)+(u0+h*(u1-u0))*v
        }
    }
    fun sample(r:Float,g:Float,b:Float):FloatArray {
        val p=floatArrayOf(r,g,b)
        val lo=IntArray(3)
        for(k in 0..2) {
            p[k]=((p[k]-domainMin[k])/(domainMax[k]-domainMin[k])).coerceIn(0f,1f)*(size-1)
            lo[k]=min(size-2,p[k].toInt());p[k]-=lo[k].toFloat()
        }
        val out=FloatArray(3)
        for(z in 0..1) for(y in 0..1) for(x in 0..1) {
            val at=3*(lo[0]+x+size*(lo[1]+y+size*(lo[2]+z)))
            val weight=(if(x==1)p[0] else 1-p[0])*(if(y==1)p[1] else 1-p[1])*(if(z==1)p[2] else 1-p[2])
            for(c in 0..2) out[c]+=data[at+c]*weight
        }
        return out
    }
    companion object {
        fun parse(text:String):Cube {
            require(text.length<=2_000_000)
            var n=0;var count=0;var data=FloatArray(0)
            var low:FloatArray?=null;var high:FloatArray?=null
            val spaces=Regex("\\s+")
            for(line in text.lineSequence()) {
                require(line.length<=512)
                val s=line.substringBefore('#').trim()
                if(s.isEmpty()) continue
                val v=s.split(spaces)
                when(v[0]) {
                    "TITLE" -> require(count==0)
                    "LUT_3D_SIZE" -> {
                        require(n==0 && v.size==2)
                        n=v[1].toInt();require(n in 2..33);data=FloatArray(n*n*n*3)
                    }
                    "DOMAIN_MIN","DOMAIN_MAX" -> {
                        require(count==0 && v.size==4)
                        val a=FloatArray(3){v[it+1].toFloat()}
                        if(v[0]=="DOMAIN_MIN"){require(low==null);low=a} else {require(high==null);high=a}
                    }
                    else -> {
                        require(v.size==3 && count+3<=data.size)
                        v.forEach {data[count++]=it.toFloat()}
                    }
                }
            }
            require(count==data.size)
            return Cube(n,low?:FloatArray(3),high?:FloatArray(3){1f},data)
        }
        fun fixture(kind:Int,n:Int=if(kind in allCinemaProfiles)33 else 17):Cube {
            require(n in 2..33)
            allCinemaProfiles[kind]?.let { id->
                val data=emulsionLut(Emulsion(id),n)
                for(i in data.indices)data[i]=data[i].coerceIn(0f,1f)
                return Cube(n,FloatArray(3),FloatArray(3){1f},data)
            }
            val values=FloatArray(n*n*n*3)
            var at=0
            for(b in 0 until n) for(g in 0 until n) for(r in 0 until n) {
                val red=r.toFloat()/(n-1);val green=g.toFloat()/(n-1);val blue=b.toFloat()/(n-1)
                if(kind in 9..33){
                    for(channel in stockColor(kind,red,green,blue))values[at++]=channel
                    continue
                }
                if(kind in 5..8) {
                    val y=.2126f*red+.7152f*green+.0722f*blue
                    fun curve(x:Float)=(x*x*(3-2*x)*.42f+x*.58f)
                    fun channel(x:Float,shadows:Float,lights:Float,sat:Float):Float {
                        val c=curve(y+(x-y)*sat)
                        return shadows+(lights-shadows)*c
                    }
                    val v=when(kind){
                        5->FloatArray(3){curve(y)}
                        6->floatArrayOf(channel(red,.055f,1f,.88f),channel(green,.024f,.95f,.88f),channel(blue,.04f,.82f,.88f))
                        7->floatArrayOf(channel(red,.10f,.95f,.48f),channel(green,.11f,.94f,.48f),channel(blue,.13f,.91f,.48f))
                        else->floatArrayOf(channel(red,.012f,.92f,.84f),channel(green,.045f,.97f,.84f),channel(blue,.12f,1f,.84f))
                    }
                    for(c in v)values[at++]=c
                    continue
                }
                if(kind==3) {
                    // Creative SDR curve with a lifted toe and gentle highlight compression.
                    val y=.2126f*red+.7152f*green+.0722f*blue
                    fun map(v:Float):Float {
                        val x=.92f*v+.08f*y
                        return .025f+.94f*(.70f*x+.30f*x*x*(3f-2f*x))
                    }
                    values[at++]=map(red);values[at++]=map(green);values[at++]=map(blue)
                    continue
                }
                values[at++]=when(kind){1->blue;2->red*0.94f+green*0.06f;else->red}
                values[at++]=if(kind==2) green*0.96f+red*0.04f else green
                values[at++]=when(kind){1->red;2->blue*0.82f+green*0.06f;else->blue}
            }
            return Cube(n,FloatArray(3),FloatArray(3){1f},values)
        }
    }
}

// Inverse ARIB STD-B67 OETF followed by an experimental scene-referred shoulder and sRGB.
fun hlgPreview(code:Double):Double {
    val x=code.coerceIn(0.0,1.0)
    val scene=if(x<=0.5) x*x/3.0 else (exp((x-0.55991073)/0.17883277)+0.28466892)/12.0
    val s=(5*scene/(1+4*scene)).coerceIn(0.0,1.0)
    return if(s<=0.0031308) 12.92*s else 1.055*s.pow(1/2.4)-0.055
}

data class Shift(val x:Int,val y:Int,val error:Double,val margin:Double)
fun estimateShift(a:IntArray,b:IntArray,w:Int,h:Int,r:Int=6):Shift {
    require(w>2*r && h>2*r && w*h==a.size && a.size==b.size && r in 1..32)
    var best=Long.MAX_VALUE;var second=best;var bx=0;var by=0
    for(dy in -r..r) for(dx in -r..r) {
        var sum=0L
        for(y in r until h-r) for(x in r until w-r) {
            val i=y*w+x
            sum+=abs(a[i]-b[i+dy*w+dx])
        }
        if(sum<best) {second=best;best=sum;bx=dx;by=dy} else if(sum<second) second=sum
    }
    val pixels=(w-2*r).toDouble()*(h-2*r)
    return Shift(bx,by,best/pixels,(second-best)/pixels)
}

fun frameDifference(a:IntArray,b:IntArray):Double {
    require(a.isNotEmpty() && a.size==b.size)
    var sum=0L
    for(i in a.indices) sum+=abs(a[i]-b[i])
    return sum.toDouble()/a.size
}
