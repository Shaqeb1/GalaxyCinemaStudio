package studio.galaxy.model

import java.io.*
import java.nio.ByteBuffer
import java.util.zip.CRC32

// A local, bounded video-only log for rebuilding a new container after process
// death. No media paths, serialized JVM objects, or arbitrary codec names.
const val SAFETY_LIMIT=512L*1024*1024
private const val MAGIC=0x47435331
private const val SAMPLE_MAX=8*1024*1024
data class SafetyHeader(val hevc:Boolean,val height:Int,val fps:Int,val rotation:Int,val csd:List<ByteArray>){
    init{
        require(height==1080 || height==2160)
        require(fps==30 || fps==24 && height==1080)
        require(rotation in listOf(0,90,180,270))
        require(csd.size==(if(hevc)1 else 2) && csd.all{it.size in 1..65536})
    }
    val width get()=if(height==1080)1920 else 3840
}
private fun CRC32.number(n:Long){
    for(i in 7 downTo 0)update((n ushr (i*8)).toInt())
}
private fun SafetyHeader.checksum():Int {
    val crc=CRC32()
    crc.update(if(hevc)1 else 0);crc.number(height.toLong());crc.update(fps);crc.number(rotation.toLong())
    csd.forEach{crc.number(it.size.toLong());crc.update(it)}
    return crc.value.toInt()
}
class SafetyWriter(private val out:DataOutputStream,h:SafetyHeader){
    private var last=-1L
    private val buffer=ByteArray(65536)
    private val crc=CRC32()
    init{
        out.writeInt(MAGIC);out.writeBoolean(h.hevc);out.writeInt(h.height)
        out.writeInt(h.fps);out.writeInt(h.rotation)
        h.csd.forEach{out.writeInt(it.size);out.write(it)}
        out.writeInt(h.checksum())
    }
    fun append(sample:ByteBuffer,pts:Long,sync:Boolean){
        require(pts in 0..86_400_000_000L && pts>last && (last>=0 || sync))
        val data=sample.duplicate()
        val n=data.remaining()
        require(n in 1..SAMPLE_MAX && out.size().toLong()+n+17<=SAFETY_LIMIT)
        out.writeInt(n);out.writeLong(pts);out.writeBoolean(sync)
        crc.reset();crc.number(pts);crc.update(if(sync)1 else 0)
        while(data.hasRemaining()){
            val size=minOf(data.remaining(),buffer.size)
            data.get(buffer,0,size);crc.update(buffer,0,size);out.write(buffer,0,size)
        }
        out.writeInt(crc.value.toInt())
        out.flush()
        last=pts
    }
}
fun safetyHeader(input:DataInputStream):SafetyHeader{
    require(input.readInt()==MAGIC)
    val hevc=input.readBoolean()
    val h=SafetyHeader(hevc,input.readInt(),input.readInt(),input.readInt(),List(if(hevc)1 else 2){
        val n=input.readInt()
        require(n in 1..65536)
        ByteArray(n).also{input.readFully(it)}
    })
    require(h.checksum()==input.readInt())
    return h
}

// A torn tail, a corrupt sample or a timestamp discontinuity ends recovery.
// Consumers must copy data before returning. Their errors propagate.
fun replaySafety(input:DataInputStream,consume:(ByteArray,Int,Long,Boolean)->Unit):Int{
    var data=ByteArray(65536)
    var last=-1L
    var count=0
    var bytes=0L
    val crc=CRC32()
    while(bytes<SAFETY_LIMIT){
        val size:Int;val pts:Long;val sync:Boolean
        try{
            size=input.readInt()
            bytes+=size.toLong()+17
            if(size !in 1..SAMPLE_MAX || bytes>SAFETY_LIMIT)break
            pts=input.readLong();sync=input.readBoolean()
            if(pts !in 0..86_400_000_000L || pts<=last || (last<0 && !sync))break
            if(data.size<size)data=ByteArray(size)
            input.readFully(data,0,size)
            crc.reset();crc.number(pts);crc.update(if(sync)1 else 0);crc.update(data,0,size)
            if(crc.value.toInt()!=input.readInt())break
        }catch(_:EOFException){break}
        consume(data,size,pts,sync)
        last=pts;count++
    }
    return count
}
