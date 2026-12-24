package studio.galaxy.camera

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.PowerManager
import android.os.StatFs
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.time.Instant

internal fun gpuFolder(ctx:Context)=File(clipDirectory(ctx),"Gpu")
data class Capacity(val thermal:Int,val bytes:Long)
suspend fun capacity(ctx:Context)=withContext(Dispatchers.IO) {
    val folder=gpuFolder(ctx)
    val free=runCatching {
        check(folder.isDirectory || folder.mkdirs())
        StatFs(folder.path).availableBytes
    }.getOrDefault(0L)
    Capacity(ctx.getSystemService(PowerManager::class.java).currentThermalStatus,free)
}

fun reviewMovie(ctx:Context,name:String):File? {
    if(!isGpuMovie(name))return null
    return File(gpuFolder(ctx),name).takeIf{it.isFile}
}

// Only inspect the local video container. Never attempt to reconstruct missing MP4 headers.
internal fun probePartial(file:File):String {
    if(file.length()==0L)return "Empty"
    return runCatching {
        val ex=MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            check(ex.trackCount==1 && ex.getTrackFormat(0).getString(MediaFormat.KEY_MIME) in setOf("video/avc","video/hevc"))
            ex.selectTrack(0)
            check(ex.sampleTime>=0 && ex.sampleSize>0)
            "Video sample found"
        } finally {ex.release()}
    }.getOrDefault("Unreadable or unfinished")
}

// Called only while holding the recording mutex. A crash after history commit is idempotent.
internal class TakeJournal(private val ctx:Context) {
    private val journal=AtomicFile(File(ctx.filesDir,"gpu-pending.json"))
    fun begin(stem:String,p:GpuPlan,scan:String,started:String) {
        require(isGpuStem(stem))
        val data=buildJsonObject {
            put("session",stem);put("startedUtc",started);put("appVersion","1.1.0-rc10")
            put("source",p.source);put("cameraId",p.cameraId);put("key",p.key);put("scanUtc",scan)
            put("mode",p.master.name);put("height",p.height);put("width",p.width)
            put("fpsTarget",p.fps);put("seconds",p.seconds);put("audio",false);put("look",p.lookLabel)
            put("monitorStrength",p.strength);put("bakedStrength",if(p.grade)p.strength else 0)
        }
        val out=journal.startWrite()
        try {out.write(data.toString().encodeToByteArray());journal.finishWrite(out)}
        catch(e:Exception){journal.failWrite(out);throw e}
        check(journal.readFully().decodeToString()==data.toString()){"Could not persist take journal"}
    }
    fun clear()=journal.delete()
    fun recover(history:List<JsonObject>):JsonObject? {
        if(!journal.baseFile.exists())return null
        val entry=Json.parseToJsonElement(journal.readFully().decodeToString()).jsonObject
        val result=interruptedTake(entry,history,Instant.now().toString()){name->
            val media=File(gpuFolder(ctx),name)
            if(media.isFile)media.length() to probePartial(media) else null
        }
        if(result==null)clear()
        return result
    }
}
