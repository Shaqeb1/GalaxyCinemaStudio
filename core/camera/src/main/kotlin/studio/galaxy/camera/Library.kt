package studio.galaxy.camera

import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.time.Instant

/** The bounded diagnostic cache must never be the media index. */
private fun index(ctx:Context,name:String):AtomicFile{
    require(isGpuMovie(name))
    val dir=File(ctx.filesDir,"take-index")
    check(dir.isDirectory || dir.mkdirs())
    return AtomicFile(File(dir,"$name.json"))
}
internal fun archiveTake(ctx:Context,row:JsonObject){
    val name=row["clip"]?.jsonPrimitive?.contentOrNull?:return
    if(!isGpuMovie(name) || row["audio"]!=JsonPrimitive(false))return
    val file=index(ctx,name)
    if(file.baseFile.exists())return
    val bytes=row.toString().encodeToByteArray()
    require(bytes.size<=4*1024*1024)
    val out=file.startWrite()
    try{out.write(bytes);file.finishWrite(out)}catch(e:Exception){file.failWrite(out);throw e}
}
suspend fun libraryMovies(ctx:Context):List<JsonObject>{
    val recent=loadGpuHistory(ctx).associateBy{it["clip"]?.jsonPrimitive?.contentOrNull}
    return withContext(Dispatchers.IO){
        val files=gpuFolder(ctx).listFiles().orEmpty().filter{it.isFile && isGpuMovie(it.name)}
        files.sortedByDescending{it.lastModified()}.map{f->
            ensureActive()
            val name=f.name
            val current=recent[name]
            val row=current?:runCatching{
                val file=index(ctx,name)
                if(!file.baseFile.exists())null else Json.parseToJsonElement(file.readFully().decodeToString()).jsonObject
                    .takeIf{it["clip"]==JsonPrimitive(name) && it["audio"]==JsonPrimitive(false)}
            }.getOrNull()
            // Never infer a clean/grade capability or sensor metadata for a file with no record.
            buildJsonObject{
                if(row!=null)row.forEach{(k,v)->put(k,v)}
                else{
                    put("clip",name);put("source","Local video");put("mode","Unindexed")
                    put("startedUtc",Instant.ofEpochMilli(f.lastModified()).toString())
                    put("status",if(name.endsWith("-partial.mp4"))"FAILED" else "UNINDEXED")
                    put("failure","Original file found · recording report unavailable")
                }
                put("modified",f.lastModified());put("size",f.length())
            }
        }
    }
}
fun shareMedia(c:Context,name:String){
    val file=checkNotNull(studioFile(c,name)?:reviewMovie(c,name))
    val uri=FileProvider.getUriForFile(c,c.packageName+".media",file)
    val send=Intent(Intent.ACTION_SEND).apply{
        type=when(file.extension){"dng"->"image/x-adobe-dng";"jpg"->"image/jpeg";"heic"->"image/heic";else->"video/mp4"}
        putExtra(Intent.EXTRA_STREAM,uri)
        clipData=android.content.ClipData.newRawUri("Capture",uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    c.startActivity(Intent.createChooser(send,"Share a copy"))
}
