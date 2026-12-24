package studio.galaxy.camera

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.StatFs
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*

data class StorageReport(val count:Int,val bytes:Long,val free:Long,val pending:List<String>)

private fun staged(n:String)=n.endsWith(".pending") && isStudioFile(n.removeSuffix(".pending")) ||
    n.endsWith(".safety") && isGpuStem(n.removeSuffix(".safety")) ||
    n.endsWith(".part") && isGpuStem(n.removeSuffix(".part"))

suspend fun auditStorage(c:Context)=exclusive.withLock {
    withContext(Dispatchers.IO) {
        val studio=studioDirectory(c)
        val files=(studio.listFiles().orEmpty().toList()+gpuFolder(c).listFiles().orEmpty()).filter{it.isFile}
        StorageReport(files.size,files.sumOf{it.length()},StatFs(studio.path).availableBytes,files.filter{staged(it.name)}.map{it.name})
    }
}

// Explicit recovery makes a copy only if the file has usable headers. Never guess how to rebuild a broken container.
suspend fun rescue(c:Context,name:String)=exclusive.withLock {
    withContext(Dispatchers.IO) {
        require(staged(name))
        val folder=studioDirectory(c)
        val gpu=name.endsWith(".part") || name.endsWith(".safety")
        val source=File(if(gpu)gpuFolder(c) else folder,name)
        val size=source.length()
        check(source.isFile && size>0 && StatFs(folder.path).availableBytes>size+512L*1024*1024){"Missing data or insufficient space"}
        if(name.endsWith(".safety"))return@withContext rebuildSilent(source,folder)
        val ext=if(gpu)"mp4" else name.removeSuffix(".pending").substringAfterLast('.')
        val details=when(ext) {
            "jpg"->jpegInfo(source)
            "dng"->{
                check(hasDngVersion(source))
                val ex=androidx.exifinterface.media.ExifInterface(source.path)
                val w=ex.getAttributeInt("ImageWidth",0);val h=ex.getAttributeInt("ImageLength",0)
                check(w>0 && h>0 && size>=w.toLong()*h*2)
                buildJsonObject{put("width",w);put("height",h);put("orientation",ex.getAttributeInt("Orientation",0))}
            }
            else->{
                val extractor=MediaExtractor()
                try {
                    extractor.setDataSource(source.path)
                    val tracks=(0 until extractor.trackCount).map{extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()}
                    val video=tracks.indexOfFirst{it.startsWith("video/")}
                    val audio=tracks.any{it.startsWith("audio/")}
                    check(video>=0 && audio==name.startsWith("sound-"))
                    extractor.selectTrack(video)
                    check(extractor.sampleTime>=0 && extractor.sampleSize>0)
                    buildJsonObject{put("audio",audio)}
                }finally{extractor.release()}
            }
        }
        val prefix=when(ext){"jpg"->"photo";"dng"->"raw";else->if(name.startsWith("sound-"))"sound" else "silent"}
        val out=File(folder,"$prefix-${newTag()}.$ext")
        val tmp=File(folder,out.name+".rescue")
        try{
            source.inputStream().use{input->tmp.outputStream().use{output->
                val buf=ByteArray(262144)
                while(true){
                    ensureActive()
                    val n=input.read(buf)
                    if(n<0)break
                    output.write(buf,0,n)
                }
            }}
            check(tmp.length()==size && source.length()==size && !out.exists())
            writeInfo(out,buildJsonObject{
                details.forEach{(k,v)->put(k,v)}
                put("kind","Recovered · review required");put("version","1.1.0-rc10")
                put("bytes",size);put("recoveredFrom",name);put("partial",true)
            })
            check(tmp.renameTo(out))
            out.name
        }finally{tmp.delete()}
    }
}
