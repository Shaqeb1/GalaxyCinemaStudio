package studio.galaxy.camera

import android.content.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.util.UUID

fun newTag()=UUID.randomUUID().toString().replace("-","")
fun studioDirectory(c:Context)=File(clipDirectory(c),"Studio").also{
    check(it.isDirectory || it.mkdirs()){"Studio storage unavailable"}
}
fun studioFile(c:Context,name:String):File? {
    if(!isStudioFile(name))return null
    return File(studioDirectory(c),name).takeIf{it.isFile}
}
private fun assetFile(c:Context,id:String):File {
    require(validAsset(id))
    return File(c.filesDir,"$id.cube")
}
fun hasLook(c:Context,id:String)=assetFile(c,id).isFile
fun readLook(c:Context,id:String):Cube {
    val bytes=assetFile(c,id).inputStream().use{it.bounded(2_000_000)}
    check(assetId(bytes)==id){"LUT changed"}
    return sdrLook(bytes)
}
suspend fun installLook(c:Context,uri:Uri)=withContext(Dispatchers.IO) {
    val data=checkNotNull(c.contentResolver.openInputStream(uri)).use{it.bounded(2_000_000)}
    sdrLook(data)
    val id=assetId(data)
    val file=AtomicFile(assetFile(c,id))
    val out=file.startWrite()
    try{out.write(data);file.finishWrite(out)}catch(e:Exception){file.failWrite(out);throw e}
    check(assetId(file.readFully())==id)
    id
}

fun writeInfo(file:File,info:JsonObject) {
    require(isStudioFile(file.name))
    val target=AtomicFile(File(file.parentFile,file.name+".json"))
    val stream=target.startWrite()
    try{stream.write(info.toString().encodeToByteArray());target.finishWrite(stream)}
    catch(e:Exception){target.failWrite(stream);throw e}
}

suspend fun studioRows(c:Context)=withContext(Dispatchers.IO) {
    studioDirectory(c).listFiles().orEmpty().filter{it.isFile && isStudioFile(it.name)}.sortedByDescending{it.lastModified()}.map {file->
        val metadata=runCatching{Json.parseToJsonElement(File(file.parentFile,file.name+".json").readText()).jsonObject}.getOrNull()
        buildJsonObject {
            metadata?.forEach{(k,v)->put(k,v)}
            put("name",file.name);put("size",file.length());put("modified",file.lastModified())
        }
    }
}

suspend fun publishCopy(ctx:Context,name:String,title:String?=null):String=withContext(Dispatchers.IO) {
    val source=checkNotNull(studioFile(ctx,name)?:reviewMovie(ctx,name)){"Missing original"}
    val dng=name.endsWith(".dng")
    val image=dng || isProcessedPhoto(name)
    val collection=if(image)MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val folder=if(image)"Pictures/Galaxy Cinema" else "Movies/Galaxy Cinema"
    check(StatFs(checkNotNull(ctx.getExternalFilesDir(null)).path).availableBytes>source.length()+512L*1024*1024){"Insufficient room for published copy"}
    val values=ContentValues().apply {
        put(MediaStore.MediaColumns.RELATIVE_PATH,folder)
        put(MediaStore.MediaColumns.DISPLAY_NAME,title?.takeIf{it.matches(Regex("[\\p{L}\\p{N} _-]{1,64}"))}?.let{"$it.${source.extension}"}?:name)
        put(MediaStore.MediaColumns.MIME_TYPE,if(dng)"image/x-adobe-dng" else if(name.endsWith(".heic"))"image/heic" else if(image)"image/jpeg" else "video/mp4")
        put(MediaStore.MediaColumns.IS_PENDING,1)
    }
    val resolver=ctx.contentResolver
    val uri=checkNotNull(resolver.insert(collection,values))
    try {
        val count=checkNotNull(resolver.openOutputStream(uri)).use{out->
            source.inputStream().use{it.copyTo(out,256*1024)}
        }
        check(count>0 && count==source.length()){"Incomplete copy"}
        ensureActive()
        values.clear();values.put(MediaStore.MediaColumns.IS_PENDING,0)
        check(resolver.update(uri,values,null,null)==1)
        "Copy saved in $folder"
    } catch(e:Exception) {
        runCatching{resolver.delete(uri,null,null)}
        throw e
    }
}

fun isProcessedPhoto(name:String)=name.endsWith(".jpg") || name.endsWith(".heic")

// Keep picker bytes (including EXIF and any auxiliary gain map) intact. Only the SDR
// rendition enters the editor. Never request ongoing permission to the source URI.
suspend fun importStill(c:Context,uri:Uri)=exclusive.withLock {
    withContext(Dispatchers.IO){
        val root=studioDirectory(c)
        check(StatFs(root.path).availableBytes>640L*1024*1024){"Storage reserve reached"}
        val tag="photo-${newTag()}"
        val work=File(root,"$tag.pending")
        check(work.createNewFile())
        try{
            checkNotNull(c.contentResolver.openInputStream(uri)){"Cannot open selection"}.use{input->
                work.outputStream().use{out->
                    val buffer=ByteArray(65536)
                    var size=0L
                    while(true){
                        ensureActive()
                        val n=input.read(buffer)
                        if(n<0)break
                        size+=n
                        require(size<=64L*1024*1024){"Choose a photo up to 64 MiB"}
                        out.write(buffer,0,n)
                    }
                }
            }
            val opts=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
            android.graphics.BitmapFactory.decodeFile(work.path,opts)
            val ext=when(opts.outMimeType){
                "image/jpeg"->"jpg"
                "image/heif","image/heic"->"heic"
                else->error("Choose a JPEG or HEIF still")
            }
            require(opts.outWidth in 1..16384 && opts.outHeight in 1..16384){"Unsupported dimensions"}
            val file=File(root,"$tag.$ext")
            val image=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(work)){d,info,_->
                require(!info.isAnimated){"Choose a single still"}
                d.setTargetSampleSize(maxOf(1,maxOf(info.size.width,info.size.height)/256))
            }
            image.recycle()
            ensureActive()
            check(!file.exists() && work.renameTo(file)){"Import failed"}
            writeInfo(file,buildJsonObject{
                put("kind",if(ext=="jpg")"Imported JPEG" else "Imported HEIF")
                put("version","1.1.0-rc10");put("width",opts.outWidth);put("height",opts.outHeight)
            })
            file.name
        }finally{work.delete()}
    }
}
