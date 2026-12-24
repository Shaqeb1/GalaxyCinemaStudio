package studio.galaxy.camera

import android.content.Context
import android.graphics.*
import android.os.PowerManager
import android.os.StatFs
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.nio.channels.FileChannel

internal fun photoSource(file:File,preview:Boolean,reduction:Float):Pair<LinearRows,Bitmap?> {
    if(file.extension=="dng") {
        require(file.length() in 100L..64L*1024*1024)
        val sidecar=File(file.parentFile,file.name+".json")
        check(sidecar.isFile && sidecar.length() in 1..32768){"RAW sidecar unavailable"}
        val meta=Json.parseToJsonElement(sidecar.readText()).jsonObject
        require(meta["timestampMatch"]==JsonPrimitive(true) && meta["bytes"]==JsonPrimitive(file.length()))
        fun floats(key:String)= (meta[key] as? JsonArray)?.map{it.jsonPrimitive.float}?.toFloatArray()
            ?:error("Missing camera colour data · use the paired JPEG")
        val bytes=file.inputStream().channel.use{it.map(FileChannel.MapMode.READ_ONLY,0,it.size())}
        val noise=RawNoise.parse(meta["noise"])
        val auto=(meta["readback"] as? JsonObject)?.get("awb")==JsonPrimitive(1)
        val src=SensorRows(bytes,floats("gains"),floats("matrix"),noise,rawReduction(reduction,noise),auto)
        require(src.orientation in setOf(1,3,6,8) && meta["orientation"]==JsonPrimitive(src.orientation) &&
            meta["requestedOrientation"]==meta["orientation"]){"Check RAW orientation"}
        return src to null
    }
    val bmp=ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
        val w=info.size.width
        val h=info.size.height
        require(w in 1..16384 && h in 1..16384)
        val limit=if(preview)1280 else 4096
        val ratio=maxOf(1.0,maxOf(w,h).toDouble()/limit,kotlin.math.sqrt(w.toDouble()*h/16_000_000))
        if(ratio>1)decoder.setTargetSize((w/ratio).toInt().coerceAtLeast(1),(h/ratio).toInt().coerceAtLeast(1))
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired=true
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    // Preserve the original gain map on disk only. Applying it to the edited SDR base
    // would restore highlights in the wrong locations after a crop or tone change.
    if(android.os.Build.VERSION.SDK_INT>=34 && bmp.hasGainmap())bmp.setGainmap(null)
    return SdrRows(bmp.width,bmp.height){y,line->bmp.getPixels(line,0,bmp.width,0,y,bmp.width,1)} to bmp
}

private suspend fun drawPhoto(ctx:Context,file:File,settings:PrintSettings,lut:String?,preview:Boolean,
    onSource:(Int,Int)->Unit={_,_->},
    onPortrait:(Float)->Unit={},
    progress:(Int)->Unit):Pair<Bitmap,Int> {
    val power=ctx.getSystemService(PowerManager::class.java)
    check(power.currentThermalStatus<3){"Thermal stop"}
    val look=if(settings.look==4)readLook(ctx,requireNotNull(lut)) else null
    if(!preview){
        val mem=android.app.ActivityManager.MemoryInfo()
        ctx.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(mem)
        check(!mem.lowMemory && mem.availMem>mem.threshold+if(settings.crop==0 && settings.reframe==Reframe())104857600L else 209715200L){"Free memory before full-size export"}
    }
    val (src,input)=photoSource(file,preview,settings.denoise)
    val step=if(preview)(maxOf(src.width,src.height)+1279)/1280 else 1
    val srcW=(src.width+step-1)/step
    val srcH=(src.height+step-1)/step
    if(src.orientation in setOf(6,8))onSource(srcH,srcW) else onSource(srcW,srcH)
    // A moved crop needs pixels outside the default centre window. Keep the original
    // fast path for historical recipes, including its crop-relative texture coordinates.
    val moved=settings.reframe!=Reframe()
    val processing=if(moved)settings.copy(crop=0) else settings
    val area=printWindow(src,processing,step)
    val framed=settings.emulsion!=null
    val w0=if(framed)area.width else (src.width+step-1)/step
    val h0=if(framed)area.height else (src.height+step-1)/step
    val result=input?.takeIf{it.width==w0 && it.height==h0}?:Bitmap.createBitmap(w0,h0,Bitmap.Config.ARGB_8888)
    val context=currentCoroutineContext()
    try {
        // Buffered neighbourhoods keep the previous source row intact during in-place JPEG transforms.
        printPhoto(src,processing,look,step){y,row->
            context.ensureActive()
            if(y%64==0){
                check(power.currentThermalStatus<3){"Thermal stop"}
                progress(y*100/result.height)
            }
            result.setPixels(row,0,result.width,0,y,result.width,1)
        }
        if(input!=null && settings.portraitBlur>0)onPortrait(portrait(result,settings.portraitBlur))
        val rotations=listOf(1,6,3,8)
        val orientation=rotations[(rotations.indexOf(src.orientation).coerceAtLeast(0)+settings.turns)%4]
        val w=result.width;val h=result.height
        if(moved){
            context.ensureActive()
            val turn=rotations.indexOf(orientation)
            val dw=if(turn%2==0)w else h
            val dh=if(turn%2==0)h else w
            val transform=settings.reframe
            val bounds=transform.placement(dw,dh,frames[settings.crop])
            val copy=Bitmap.createBitmap(bounds.width,bounds.height,Bitmap.Config.ARGB_8888)
            Canvas(copy).apply{
                translate(bounds.width/2f,bounds.height/2f)
                if(transform.mirror)scale(-1f,1f)
                rotate(transform.degrees)
                translate(dw/2f-bounds.centreX,dh/2f-bounds.centreY)
                rotate(turn*90f)
                drawBitmap(result,-w/2f,-h/2f,Paint(Paint.FILTER_BITMAP_FLAG))
            }
            result.recycle()
            decorate(copy,settings)
            return copy to 1
        }
        val crop=if(framed)Window(0,0,w,h) else area
        val out=if(crop.width==w && crop.height==h)result else
            Bitmap.createBitmap(result,crop.left,crop.top,crop.width,crop.height)
        if(result!==out)result.recycle()
        if(settings.border==0 && settings.stamp.isEmpty() && !settings.dust)return out to orientation
        val upright=if(orientation==1)out else Bitmap.createBitmap(out,0,0,out.width,out.height,
            Matrix().apply{setRotate(rotations.indexOf(orientation)*90f)},false).also{out.recycle()}
        val paper=if(upright.isMutable)upright else upright.copy(Bitmap.Config.ARGB_8888,true).also{upright.recycle()}
        decorate(paper,settings)
        return paper to 1
    }catch(e:Exception){result.recycle();throw e}
    finally{if(input!=null && input!==result)input.recycle()}
}

suspend fun previewPhoto(ctx:Context,name:String,settings:PrintSettings,lut:String?)=previewProof(ctx,name,settings,lut).image

data class PhotoProof(val image:Bitmap,val sourceWidth:Int,val sourceHeight:Int,val portraitApplied:Float=0f)
suspend fun previewProof(ctx:Context,name:String,settings:PrintSettings,lut:String?)=exclusive.withLock {
    withContext(Dispatchers.Default) {
        val file=checkNotNull(studioFile(ctx,name))
        require(file.extension in setOf("jpg","heic","dng"))
        var w=0;var h=0
        var applied=0f
        val (result,orientation)=drawPhoto(ctx,file,settings,lut,true,{x,y->w=x;h=y},{applied=it}){}
        val rotation=when(orientation){3->180f;6->90f;8->270f;else->0f}
        val upright=if(rotation==0f)result else Bitmap.createBitmap(result,0,0,result.width,result.height,
            Matrix().apply{setRotate(rotation)},false).also{result.recycle()}
        PhotoProof(upright,w,h,applied)
    }
}

suspend fun printCopy(ctx:Context,name:String,s:PrintSettings,lut:String?,progress:(Int)->Unit)=exclusive.withLock {
    renderStillCopy(ctx,name,s,lut,progress)
}

internal suspend fun renderStillCopy(ctx:Context,name:String,s:PrintSettings,lut:String?,progress:(Int)->Unit):String =
    withContext(Dispatchers.Default) {
        val source=checkNotNull(studioFile(ctx,name))
        require(source.extension in setOf("jpg","heic","dng"))
        val dir=studioDirectory(ctx)
        check(StatFs(dir.path).availableBytes>640L*1024*1024){"Storage reserve reached"}
        val file=File(dir,"edit-${newTag()}.jpg")
        val temp=File(dir,file.name+".pending")
        check(!file.exists() && temp.createNewFile())
        try {
            var applied=0f
            val (full,orientation)=drawPhoto(ctx,source,s,lut,false,onPortrait={applied=it},progress=progress)
            val factor=minOf(1.0,s.maxEdge.toDouble()/maxOf(full.width,full.height))
            val image=if(factor>=1)full else Bitmap.createScaledBitmap(full,maxOf(1,(full.width*factor).toInt()),maxOf(1,(full.height*factor).toInt()),true)
            if(image!==full)full.recycle()
            try {
                ensureActive()
                temp.outputStream().buffered().use{check(image.compress(Bitmap.CompressFormat.JPEG,s.quality,it))}
                ExifInterface(temp.path).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION,orientation.toString())
                    setAttribute(ExifInterface.TAG_COLOR_SPACE,"1")
                    saveAttributes()
                }
                val info=jpegInfo(temp)
                check(info["orientation"]==JsonPrimitive(orientation) && info["width"]==JsonPrimitive(image.width)
                    && info["height"]==JsonPrimitive(image.height)){"Output dimensions or rotation changed"}
                ensureActive()
                writeInfo(file,buildJsonObject{
                    info.forEach{(k,v)->put(k,v)}
                    put("kind",if(source.extension=="dng")"RAW development" else "JPEG edit")
                    if(s.portraitBlur>0f)put("portraitApplied",applied)
                    put("version","1.1.0-rc10");put("pipeline",if(s.emulsion==null)"natural-6" else "finder-1");put("settings",printJson.encodeToJsonElement(PrintSettings.serializer(),s));put("crop",s.crop);put("turns",s.turns);put("source",name)
                    put("ev",s.emulsion?.ev?:s.ev);put("warmth",s.emulsion?.warmth?:s.warmth);put("smooth",s.smooth);put("detail",s.emulsion?.detail?:s.detail)
                    put("shoulder",s.shoulder);put("tint",s.emulsion?.tint?:s.tint);put("denoise",s.denoise)
                    put("texture",s.texture);put("shadows",s.shadows);put("highlights",s.highlights);put("cornerLift",s.falloff)
                    put("grade",Json.encodeToJsonElement(Grade.serializer(),s.grade))
                    s.emulsion?.let{put("look",rendering(it.id).name);put("strength",Math.round(it.strength*100))}
                    if(s.look!=0){
                        put("look",lookNames[s.look])
                        put("strength",s.strength)
                        if(s.look==4)put("asset",lut)
                    }
                })
                check(temp.renameTo(file)){"Cannot save JPEG"}
                file.name
            }finally{image.recycle()}
        }finally {
            temp.delete()
            if(!file.exists())File(dir,file.name+".json").delete()
        }
    }

private fun decorate(image:Bitmap,s:PrintSettings){
    val canvas=Canvas(image)
    val w=image.width.toFloat()
    val h=image.height.toFloat()
    val unit=minOf(w,h)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    if(s.dust){
        // Stable print coordinates keep the individual flecks in place between edits.
        val random=java.util.Random(2196L)
        repeat(64){
            val x=random.nextFloat()*w
            val y=random.nextFloat()*h
            val radius=(.00038f+random.nextFloat()*.0013f)*unit
            paint.color=if(random.nextBoolean())Color.argb(102,255,249,232) else Color.argb(87,38,32,26)
            canvas.drawOval(x-radius,y-radius*.55f,x+radius,y+radius*.55f,paint)
        }
    }
    if(s.border!=0){
        paint.style=Paint.Style.STROKE
        paint.color=if(s.border==1)Color.rgb(248,245,236) else Color.BLACK
        paint.strokeWidth=.085f*unit
        canvas.drawRect(0f,0f,w,h,paint)
    }
    if(s.stamp.isNotEmpty()){
        paint.style=Paint.Style.FILL
        paint.typeface=Typeface.MONOSPACE
        paint.textSize=.037f*unit
        paint.textAlign=Paint.Align.RIGHT
        paint.color=Color.rgb(255,176,81)
        paint.setShadowLayer(.004f*unit,0f,.001f*unit,Color.BLACK)
        canvas.drawText(s.stamp,w-.07f*unit,h-.07f*unit,paint)
    }
}

// Resolve the source, never decode a previous print when the original is still in the library.
suspend fun reopenPhoto(ctx:Context,name:String)=withContext(Dispatchers.IO){
    val file=checkNotNull(studioFile(ctx,name))
    val data=runCatching{
        val side=File(file.parentFile,file.name+".json")
        require(side.length() in 1..65536)
        Json.parseToJsonElement(side.readText()).jsonObject
    }.getOrNull()
    val settings=runCatching{Json.decodeFromJsonElement(PrintSettings.serializer(),data!!.getValue("settings"))}.getOrNull()
    val source=(data?.get("source") as? JsonPrimitive)?.contentOrNull
    if(settings==null || settings.look==4)name to null
    else if(source==null)name to settings
    else if(!source.endsWith(".mp4") && studioFile(ctx,source)!=null)source to settings
    else name to null
}
