package studio.galaxy.camera

import android.content.Context
import android.graphics.*
import android.os.*
import androidx.exifinterface.media.ExifInterface
import kotlin.math.roundToInt
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*

suspend fun mergeStack(ctx:Context,group:String,progress:(Int)->Unit)=exclusive.withLock {
    withContext(Dispatchers.Default){
        require(group.matches(Regex("[a-f0-9]{32}")))
        fun JsonObject.text(k:String)=getValue(k).jsonPrimitive.content
        val rows=studioRows(ctx).filter{it["stack"]==JsonPrimitive(group) && it.text("name").endsWith(".jpg")}
            .sortedBy{it.text("index").toInt()}
        val mode=StackMode.valueOf(rows.first().text("stackMode"))
        require(rows.size==mode.count && rows.map{it.text("index").toInt()}==rows.indices.toList() &&
            rows.all{it.text("lens")==rows.first().text("lens") && it.text("stackMode")==mode.name &&
                it["timestampMatch"]==JsonPrimitive(true)}){"Incomplete group · originals available in Studio"}
        if(mode==StackMode.FOCUS){
            val distances=rows.map{r->
                val d=r.getValue("readback").jsonObject
                val v=d.text("diopters").toFloatOrNull()?:error("Missing lens focus readback")
                require(d["af"]==JsonPrimitive(0) && kotlin.math.abs(v-r.text("focusTarget").toFloat())<=.25f){"Lens did not settle for the focus sweep"}
                v
            }
            require(distances.zipWithNext().all{(a,b)->b>a}){"Focus did not change across the sweep"}
        }
        val folder=studioDirectory(ctx)
        val heat=ctx.getSystemService(PowerManager::class.java)
        val context=currentCoroutineContext()
        fun guard(){
            context.ensureActive()
            check(heat.currentThermalStatus<3){"Thermal stop"}
        }
        check(StatFs(folder.path).availableBytes>576L*1024*1024){"Storage reserve reached"}
        val files=rows.map{checkNotNull(studioFile(ctx,it.text("name")))}
        val first=jpegInfo(files.first())
        val width=first.text("width").toInt()
        val height=first.text("height").toInt()
        val turn=first.text("orientation").toInt()
        require(width in 128..8192 && height in 128..8192 && width*height<=16_000_000 && turn in setOf(1,3,6,8))
        require(files.all{f->jpegInfo(f).let{j->listOf("width","height","orientation").all{j[it]==first[it]}}}){"Inconsistent dimensions or rotation"}
        val memory=android.app.ActivityManager.MemoryInfo()
        ctx.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(memory)
        check(!memory.lowMemory && memory.availMem-memory.threshold>width*height*4L+96L*1024*1024){"Insufficient memory for full resolution"}
        val exposure=rows.map{r->
            val d=r.getValue("readback").jsonObject
            if(mode==StackMode.HDR)d.text("iso").toDouble()*d.text("exposureNs").toDouble() else 1.0
        }
        fun options()=BitmapFactory.Options().apply{
            inPreferredConfig=Bitmap.Config.ARGB_8888
            inPreferredColorSpace=ColorSpace.get(ColorSpace.Named.SRGB)
        }
        // Work in stored coordinates, then copy the source orientation exactly once.
        fun align():List<Alignment>{
            if(mode==StackMode.AVERAGE || mode==StackMode.TRAIL)return files.map{Alignment(0,0,1.0)}
            var sample=1
            while(maxOf(width,height)>sample*1536)sample*=2
            var w=0;var h=0
            var base=IntArray(0)
            return files.mapIndexed{i,file->
                guard()
                val image=checkNotNull(BitmapFactory.decodeFile(file.path,options().apply{inSampleSize=sample}))
                try{
                    if(i==0){w=image.width;h=image.height}
                    require(image.width==w && image.height==h)
                    val px=IntArray(w*h)
                    image.getPixels(px,0,w,0,0,w,h)
                    if(i==0){base=px;Alignment(0,0,1.0)}
                    else {
                        val a=alignStill(base,px,w,h,::guard)
                        Alignment((a.dx*width.toDouble()/w).roundToInt(),(a.dy*height.toDouble()/h).roundToInt(),a.score)
                    }
                }finally{image.recycle()}
            }
        }
        // RC2 captures pair a DNG and JPEG by a random shared name plus the same sensor timestamp.
        // Older groups retain the previous JPEG route. Never infer a pairing by file order.
        var route="JPEG"
        var rawNames=emptyList<String>()
        fun rawPlan():RawBurst?{
            if(mode !in listOf(StackMode.DENOISE,StackMode.HDR,StackMode.NIGHT))return null
            if(rows.any{it["sensorTimestampNs"]?.jsonPrimitive?.longOrNull==null})return null
            if(memory.availMem-memory.threshold<width*height*(4L+2L*rows.size)+128L*1024*1024){
                route="JPEG_MEMORY";return null
            }
            return try{
                require(rows.map{it["sensorTimestampNs"]}.distinct().size==rows.size)
                require(rows.map{it["activePhysicalId"]}.distinct().size==1)
                val pairs=files.mapIndexed{i,jpg->
                    guard()
                    val name="raw-"+jpg.name.removePrefix("photo-").removeSuffix(".jpg")+".dng"
                    val raw=checkNotNull(studioFile(ctx,name))
                    val side=File(raw.parentFile,raw.name+".json")
                    require(side.length() in 1..32768)
                    val meta=Json.parseToJsonElement(side.readText()).jsonObject
                    require(meta["paired"]==JsonPrimitive(true) && meta["kind"]==JsonPrimitive("Sensor DNG"))
                    for(key in listOf("sensorTimestampNs","lens","activePhysicalId","stack","stackMode","index","readback")){
                        require(meta[key]==rows[i][key])
                    }
                    val input=photoSource(raw,false,.14f).first
                    require(input.width==width && input.height==height && input.orientation==turn)
                    name to input
                }
                val levels=rows.map{r->
                    val d=r.getValue("readback").jsonObject
                    d.text("iso").toDouble()*d.text("exposureNs").toDouble()
                }
                val burst=RawBurst(pairs.map{it.second},mode,levels,::guard)
                rawNames=pairs.map{it.first}
                route="RAW_LINEAR"
                burst
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                guard()
                route="JPEG_FALLBACK_"+e.javaClass.simpleName
                null
            }
        }
        val burst=rawPlan()
        val plan=if(burst==null)StackKernel(mode,width,height,align(),exposure) else null
        val dest=File(folder,"edit-${newTag()}.jpg")
        val temp=File(folder,dest.name+".pending")
        val out=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        try{
            if(burst!=null){
                val development=PrintSettings(smooth=.14f,detail=.045f,denoise=.09f,
                    shoulder=if(mode==StackMode.HDR).65f else .38f)
                printPhoto(burst,development){y,pixels->
                    if(y%32==0){guard();progress(12+y*84/height)}
                    out.setPixels(pixels,0,width,0,y,width,1)
                }
                check(burst.accepted>0L){"No consistent frames · originals preserved"}
            }else{
                requireNotNull(plan)
                val readers=mutableListOf<BitmapRegionDecoder>()
                try {
                    files.forEach{readers+=checkNotNull(BitmapRegionDecoder.newInstance(it.path))}
                    val step=(1_100_000/width).coerceIn(96,512)
                    val pixels=files.map{IntArray(width*(step+2*plan.halo))}
                    for(y0 in 0 until height step step){
                        val y1=minOf(height,y0+step)
                        val area=Rect(0,maxOf(0,y0-plan.halo),width,minOf(height,y1+plan.halo))
                        readers.forEachIndexed{i,decoder->
                            guard()
                            val block=checkNotNull(decoder.decodeRegion(area,options()))
                            try{
                                require(block.width==width && block.height==area.height())
                                block.getPixels(pixels[i],0,width,0,0,width,area.height())
                            }finally{block.recycle()}
                        }
                        plan.band(pixels,area.top,y0,y1){y,row->
                            if(y%32==0){guard();progress(12+y*84/height)}
                            out.setPixels(row,0,width,0,y,width,1)
                        }
                    }
                }finally{readers.forEach{it.recycle()}}
            }
            guard()
            temp.outputStream().buffered().use{check(out.compress(Bitmap.CompressFormat.JPEG,96,it))}
            ExifInterface(temp.path).apply{
                setAttribute(ExifInterface.TAG_ORIENTATION,turn.toString())
                saveAttributes()
            }
            val info=jpegInfo(temp)
            check(listOf("width","height","orientation").all{info[it]==first[it]}){"Merged size or rotation changed"}
            guard()
            check(!dest.exists() && temp.renameTo(dest))
            writeInfo(dest,buildJsonObject{
                info.forEach{(k,v)->put(k,v)}
                put("kind",mode.title+" · SDR");put("version","1.1.0-rc10");put("pipeline","stack-3");put("inputPath",route)
                put("sourceGroup",group);put("lens",rows.first().text("lens"))
                put("rejected",burst?.rejected?:checkNotNull(plan).rejected)
                put("referenceIndex",burst?.reference?:0)
                if(burst!=null)put("acceptedSamples",burst.accepted)
                field("offsets"){(burst?.shifts?:checkNotNull(plan).shifts).map{listOf(it.dx,it.dy,it.score)}}
                field("sources"){if(rawNames.isNotEmpty())rawNames else rows.map{it.text("name")}}
            })
            dest.name
        }finally{out.recycle();temp.delete()}
    }
}
