package studio.galaxy.camera

import android.content.Context
import android.media.*
import android.os.StatFs
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.nio.ByteBuffer

/** Fixed, explicit silent burst. Retain the high-speed original even if retiming fails. */
suspend fun slowBurst(ctx:Context,p:Candidate,turn:Int,progress:(String)->Unit):String=exclusive.withLock{
    require(p.mode=="FAST" && p.requestedFps in listOf(120,240) && p.seconds in 1..8)
    withContext(Dispatchers.IO){
        val dir=studioDirectory(ctx)
        check(StatFs(dir.path).availableBytes>1024L*1024*1024){"Need 1 GiB free for both copies"}
        val original=File(dir,"silent-${newTag()}.mp4")
        val temp=File(dir,original.name+".pending")
        val run=CameraRun(ctx,p)
        val track=try{
            withTimeout(25000){
                val scope=this
                run.highSpeed({text->ctx.mainExecutor.execute{if(scope.isActive)progress(text)}},temp,turn)
            }
        }finally{run.close()}
        check(track["baselinePass"]==JsonPrimitive(true) && temp.renameTo(original)){"High-speed recording incomplete. Review recovery in Director."}
        val passed=track["passed"]==JsonPrimitive(true)
        writeInfo(original,buildJsonObject{
            put("kind","Original · ${p.requestedFps} fps");put("audio",false);put("version","1.1.0-rc10")
            put("lens",p.cameraId);put("checked",passed);put("track",JsonObject(track+("clip" to JsonPrimitive(original.name))))
        })
        check(passed){"Original saved · sensor rate unconfirmed"}
        val out=File(dir,"silent-${newTag()}.mp4")
        val scratch=File(dir,out.name+".pending")
        val ex=MediaExtractor()
        try{
            ex.setDataSource(original.path)
            require(ex.trackCount==1)
            val fmt=ex.getTrackFormat(0)
            val angle=if(fmt.containsKey(MediaFormat.KEY_ROTATION))fmt.getInteger(MediaFormat.KEY_ROTATION) else 0
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE,30)
            ex.selectTrack(0)
            val mux=MediaMuxer(scratch.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var count=0
            try{
                mux.setOrientationHint(angle)
                val id=mux.addTrack(fmt)
                val buf=ByteBuffer.allocateDirect(4*1024*1024)
                val info=MediaCodec.BufferInfo()
                mux.start()
                var previous=-1L
                while(ex.sampleTime>=0){
                    ensureActive()
                    require(ex.sampleTime>previous && ex.sampleSize in 1..buf.capacity().toLong()){"Cannot retime reordered samples"}
                    previous=ex.sampleTime
                    buf.clear()
                    val size=ex.readSampleData(buf,0)
                    require(size>0)
                    info.set(0,size,count*1_000_000L/30,if(ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(id,buf,info)
                    count++;ex.advance()
                }
                mux.stop()
            }finally{mux.release()}
            val file=inspect(scratch,Candidate(p.cameraId,p.width,p.height,seconds=maxOf(1,count/30)),false)
            check(file["baselinePass"]==JsonPrimitive(true) && file["frames"]==JsonPrimitive(count)){"Retiming failed · original kept"}
            check(scratch.renameTo(out))
            writeInfo(out,buildJsonObject{
                put("version","1.1.0-rc10");put("kind","Slow motion · ${p.requestedFps/30}×");put("audio",false)
                put("source",original.name);put("track",JsonObject(file+("clip" to JsonPrimitive(out.name))))
            })
            "Saved high-speed original and 30 fps slow copy"
        }finally{ex.release();scratch.delete()}
    }
}
