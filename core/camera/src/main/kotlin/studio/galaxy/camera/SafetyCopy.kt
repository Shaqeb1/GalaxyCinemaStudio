package studio.galaxy.camera

import android.media.*
import android.os.StatFs
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.*
import java.nio.ByteBuffer

internal class SafetyCopy(private val file:File,private val plan:GpuPlan,private val rotation:Int){
    private var stream:DataOutputStream?=null
    private var writer:SafetyWriter?=null
    private var owned=false
    var failure:String?=null;private set
    var count=0;private set
    fun start(format:MediaFormat){
        try{open(format)}catch(e:Exception){
            failure="Recovery data unavailable for this take"
            close()
            discard()
        }
    }
    private fun open(format:MediaFormat){
        check(file.createNewFile()){"Safety file already exists"}
        owned=true
        val out=DataOutputStream(file.outputStream().buffered(65536))
        stream=out
        val csd=List(if(plan.video.hevc)1 else 2){i->
            val b=checkNotNull(format.getByteBuffer("csd-$i")){"Missing decoder setup"}.duplicate()
            require(b.remaining() in 1..65536)
            ByteArray(b.remaining()).also{b.get(it)}
        }
        writer=SafetyWriter(out,SafetyHeader(plan.video.hevc,plan.height,plan.fps,rotation,csd))
    }
    fun sample(data:ByteBuffer,info:MediaCodec.BufferInfo){
        if(failure!=null)return
        try{
            if(count%plan.fps==0)check(StatFs(file.parent!!).availableBytes>plan.reserve+64L*1024*1024)
            checkNotNull(writer).append(data,info.presentationTimeUs,info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0)
            count++
        }catch(e:Exception){
            failure="Safety copy stopped after $count frames"
            close()
        }
    }
    fun close(){runCatching{stream?.close()};stream=null;writer=null}
    fun discard(){if(owned && !file.delete() && file.exists())failure="Safety file retained" else owned=false}
}

internal suspend fun rebuildSilent(source:File,folder:File):String{
    check(source.length() in 1..SAFETY_LIMIT)
    val context=currentCoroutineContext()
    val dest=File(folder,"silent-${newTag()}.mp4")
    val tmp=File(folder,dest.name+".rescue")
    check(!dest.exists() && tmp.createNewFile())
    try{
        val info=source.inputStream().buffered().let{DataInputStream(it)}.use{input->
            val h=safetyHeader(input)
            val mime=if(h.hevc)MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val format=MediaFormat.createVideoFormat(mime,h.width,h.height)
            format.setInteger(MediaFormat.KEY_FRAME_RATE,h.fps)
            h.csd.forEachIndexed{i,b->format.setByteBuffer("csd-$i",ByteBuffer.wrap(b))}
            val mux=MediaMuxer(tmp.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val frames:Int
            var first=-1L
            var last=-1L
            try{
                mux.setOrientationHint(h.rotation)
                val track=mux.addTrack(format)
                mux.start()
                val entry=MediaCodec.BufferInfo()
                var buffer=ByteBuffer.allocateDirect(65536)
                frames=replaySafety(input){data,n,t,sync->
                    context.ensureActive()
                    if(first<0)first=t
                    if(buffer.capacity()<n)buffer=ByteBuffer.allocateDirect(n)
                    buffer.clear();buffer.put(data,0,n);buffer.flip()
                    last=t-first
                    entry.set(0,n,last,if(sync)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(track,buffer,entry)
                }
                check(frames>=2){"Too few intact frames"}
                mux.stop()
            }finally{mux.release()}
            val ex=MediaExtractor()
            try{
                ex.setDataSource(tmp.path)
                check(ex.trackCount==1)
                val f=ex.getTrackFormat(0)
                check(f.getString(MediaFormat.KEY_MIME)==mime && f.getInteger(MediaFormat.KEY_WIDTH)==h.width &&
                    f.getInteger(MediaFormat.KEY_HEIGHT)==h.height && f.getInteger(MediaFormat.KEY_ROTATION,0)==h.rotation)
                ex.selectTrack(0)
                check(ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)
                var n=0;var prev=-1L
                while(ex.sampleTime>=0){
                    context.ensureActive()
                    check(ex.sampleTime>prev && ex.sampleSize>0)
                    prev=ex.sampleTime;n++
                    if(!ex.advance())break
                }
                check(n==frames && kotlin.math.abs(prev-last)<=1000)
            }finally{ex.release()}
            buildJsonObject{
                put("version","1.1.0-rc10");put("kind","Recovered silent prefix · review required")
                put("partial",true);put("recoveredFrom",source.name);put("audio",false)
                put("bytes",tmp.length());put("checked",true)
                put("track",buildJsonObject{
                    put("frames",frames);put("width",h.width);put("height",h.height)
                    put("audioTrack",false);put("rotation-degrees",h.rotation)
                    put("summary","$frames frames · ${last/1000} ms · recovered")
                })
            }
        }
        context.ensureActive()
        writeInfo(dest,info)
        check(tmp.renameTo(dest))
        return dest.name
    }finally{tmp.delete()}
}
