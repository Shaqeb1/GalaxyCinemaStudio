package studio.galaxy.model

import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

// A report entry is an allow list. Never enumerate storage or fall back to a guessed filename.
fun eligibleTrial(t:Trial,rear:Set<String>):Boolean {
    val p=t.requested
    val o=t.observations
    if(t.audio || p.cameraId !in rear || t.status!=Evidence.CONFIGURED || t.failure!=null) return false
    val name=o["clip"]?.jsonPrimitive?.contentOrNull ?: return false
    return when(p.mode) {
        "RAW" -> o["timestampMatch"]==JsonPrimitive(true) && Regex("sensor-[0-9]+[.]dng").matches(name)
        "FAST","HDR","VIDEO","RATE","SOAK" -> o["audioTrack"]==JsonPrimitive(false) &&
            o["baselinePass"]==JsonPrimitive(true) && Regex("(probe|highspeed)-[0-9]+[.]mp4").matches(name)
        else -> false
    }
}

fun rearExifOrientation(sensorDegrees:Int,displayDegrees:Int):Int {
    require(sensorDegrees in setOf(0,90,180,270) && displayDegrees in setOf(0,90,180,270))
    return intArrayOf(1,6,3,8)[((sensorDegrees-displayDegrees+360)%360)/90]
}

// Android DngCreator uses TIFF strips. Decode all sites without forming a full RGB copy.
internal class BayerFrame(val w:Int,val h:Int,val cfa:List<Int>,val black:DoubleArray,val white:Int,
    val orientation:Int?,val neutral:DoubleArray?,val area:DoubleArray?,val offsets:IntArray,
    private val rows:Int,private val bytes:ByteBuffer) {
    fun code(x:Int,y:Int):Int {
        val at=offsets[y/rows]+2*((y%rows)*w+x)
        return bytes.getShort(at).toInt() and 65535
    }
}

internal fun parseBayer(input:ByteBuffer):BayerFrame {
    val b=input.slice()
    val length=b.limit()
    require(length in 100..64*1024*1024)
    fun word()=b.short.toInt() and 65535
    b.order(when(word()){0x4949->ByteOrder.LITTLE_ENDIAN;0x4d4d->ByteOrder.BIG_ENDIAN;else->error("TIFF order")})
    require(word()==42)
    val first=b.int
    require(first in 8..length-6)
    fun directory(at:Int):Map<Int,DoubleArray> {
        require(at in 8..length-6)
        b.position(at)
        val n=word();require(n in 1..512 && at+6+n*12<=length)
        val tags=mutableMapOf<Int,DoubleArray>()
        val wanted=setOf(256,257,258,259,262,273,274,277,278,279,330,33421,33422,50706,50714,50717,50728,50829)
        repeat(n) {
            val key=word();val type=word();val count=b.int;val next=b.position()+4
            if(key in wanted) {
                require(count in 1..8192 && key !in tags)
                val size=when(type){1->1;3->2;4->4;5->8;else->error("Unsupported tag $key type $type")}
                if(size*count>4) {
                    val pos=b.int;require(pos in 8..length-size*count);b.position(pos)
                }
                tags[key]=DoubleArray(count) {
                    when(type) {
                        1->(b.get().toInt() and 255).toDouble()
                        3->word().toDouble()
                        4->(b.int.toLong() and 0xffffffffL).toDouble()
                        else->(b.int.toLong() and 0xffffffffL).toDouble()/(b.int.toLong() and 0xffffffffL)
                    }.also{require(it.isFinite())}
                }
            }
            b.position(next)
        }
        return tags
    }
    val root=directory(first)
    require(root[50706]?.first()==1.0){"Missing DNG version"}
    val tags=if(root[262]?.first()==32803.0)root else root[330]?.also{require(it.size<=16)}?.asSequence()?.map{directory(it.toInt())}
        ?.firstOrNull{it[262]?.first()==32803.0}?:error("No CFA IFD")
    fun tag(k:Int)=tags[k]?.singleOrNull()?.toInt()?:error("Missing tag $k")
    val w=tag(256);val h=tag(257);val rows=tag(278)
    require(w in 2..8192 && h in 2..8192 && w*h<=length/2 && rows>0)
    require(tag(258)==16 && tag(259)==1 && tag(277)==1){"Requires plain 16-bit samples"}
    val cfa=tags.getValue(33422).map{it.toInt()}
    require(tags[33421].contentEquals(doubleArrayOf(2.0,2.0)) && cfa.joinToString("") in setOf("0112","2110","1021","1201"))
    val black=tags.getValue(50714)
    val white=tag(50717)
    require(black.size in listOf(1,4) && white in 1..65535 && black.all{it>=0 && it<white})
    val offsets=tags.getValue(273);val sizes=tags.getValue(279)
    require(offsets.size==(h-1)/rows+1 && sizes.size==offsets.size)
    val starts=IntArray(offsets.size){i->
        val n=2*w*minOf(rows,h-i*rows)
        val start=offsets[i].toInt()
        require(sizes[i].toInt()==n && start in 8..length-n){"Strip boundary"}
        start
    }
    return BayerFrame(w,h,cfa,black,white,root[274]?.first()?.toInt(),tags[50728]?:root[50728],
        tags[50829],starts,rows,b)
}

fun dngProfile(data:ByteArray):JsonObject = with(parseBayer(ByteBuffer.wrap(data))) {
    val hist=Array(4){IntArray(65536)}
    for(y in 0 until h)for(x in 0 until w)hist[(y and 1)*2+(x and 1)][code(x,y)]++
    val channels=hist.mapIndexed {k,bins->
        val floor=black[k%black.size]
        val count=bins.sum()
        var clipped=0;var shadows=0;var sum=0.0
        for(v in bins.indices) {
            if(v<=floor)shadows+=bins[v]
            if(v>=white)clipped+=bins[v]
            sum+=bins[v]*((v-floor)/(white-floor)).coerceIn(0.0,1.0)
        }
        fun pct(p:Double):Int {var acc=0;return bins.indexOfFirst{acc+=it;acc>=count*p}}
        buildJsonObject {
            put("channel","RGB"[cfa[k]].toString());put("sites",count);put("black",floor)
            put("atBlack",shadows);put("atWhite",clipped);put("meanNormalized",sum/count)
            put("p01",pct(.01));put("median",pct(.5));put("p99",pct(.99))
        }
    }
    buildJsonObject {
        put("width",w);put("height",h);put("sites",w*h);put("white",white);put("strips",offsets.size)
        put("cfa",cfa.joinToString(""){"RGB"[it].toString()});put("channels",JsonArray(channels))
        put("orientation",orientation)
        put("orientationValid",orientation!=null && orientation in 1..8)
        neutral?.let{put("asShotNeutral",JsonArray(it.map{n->JsonPrimitive(n)}))}
        area?.let{put("activeArea",JsonArray(it.map{n->JsonPrimitive(n.toInt())}))}
    }
}
