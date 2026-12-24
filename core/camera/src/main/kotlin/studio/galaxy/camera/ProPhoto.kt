package studio.galaxy.camera

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.*
import android.util.Size
import android.view.Surface
import android.view.SurfaceHolder
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import kotlin.math.abs

class PhotoPlan internal constructor(val lens:LensSpec,val raw:Candidate,val preview:Size,
    val jpeg:Size?,val turn:Int,val liveLooks:Boolean)

internal fun previewSize(holders:Array<out Size>,textures:Array<out Size>,ratio:Float):Pair<Size,Boolean>{
    val sizes=holders.filter{it.width<=1920 && it.height<=1080}
    val shared=sizes.filter{it in textures}
    return shared.ifEmpty{sizes}.minBy{abs(it.width.toFloat()/it.height-ratio)*10000+abs(it.width-1280)} to shared.isNotEmpty()
}

suspend fun photoPlans(ctx:Context,report:Report?):List<PhotoPlan> = withContext(Dispatchers.IO){
    val manager=ctx.getSystemService(CameraManager::class.java)
    rearSpecs(ctx,report).mapNotNull { lens->
        val p=rawCandidate(report,lens.id)?:return@mapNotNull null
        runCatching {
            val cc=manager.getCameraCharacteristics(lens.id)
            val map=checkNotNull(cc[C.SCALER_STREAM_CONFIGURATION_MAP])
            require(Size(p.width,p.height) in map.getOutputSizes(ImageFormat.RAW_SENSOR).orEmpty())
            val ratio=p.width.toFloat()/p.height
            fun score(s:Size)=abs(s.width.toFloat()/s.height-ratio)*10000
            val (size,live)=previewSize(map.getOutputSizes(SurfaceHolder::class.java).orEmpty(),
                map.getOutputSizes(android.graphics.SurfaceTexture::class.java).orEmpty(),ratio)
            val jpg=map.getOutputSizes(ImageFormat.JPEG).orEmpty().filter {it.width.toLong()*it.height<=16_000_000}
                .minByOrNull{score(it)+abs(it.width-p.width)}
            PhotoPlan(lens,p,size,jpg,rearTurn(checkNotNull(cc[C.SENSOR_ORIENTATION]),ctx.display?.rotation?:0),live)
        }.getOrNull()
    }
}

internal data class PhotoRequest(val recipe:Recipe,val mode:StackMode?,val look:Emulsion,val print:Boolean)
class PhotoCommands {
    internal val requests=Channel<PhotoRequest>(1)
    internal val subjectTap=java.util.concurrent.atomic.AtomicReference<Touch?>(null)
    fun selectSubject(t:Touch){subjectTap.set(t)}
    fun shoot(r:Recipe,mode:StackMode?,look:Emulsion,print:Boolean)=requests.trySend(PhotoRequest(r,mode,look,print)).isSuccess
}

internal suspend fun printPairedLook(ctx:Context,photo:String?,request:PhotoRequest):String{
    if(!request.print || request.mode!=null || photo==null || request.look==Emulsion())return ""
    return try{
        // The Pro session owns the camera mutex. Reuse the still renderer after both files commit.
        renderStillCopy(ctx,photo,request.look.print(),null){}
        " · ${rendering(request.look.id).name} copy saved"
    }catch(e:CancellationException){throw e}
    catch(e:Exception){" · Look copy failed · retry in Gallery"}
}

private fun Q.Builder.photoDials(recipe:Recipe,plan:PhotoPlan,subjects:SubjectArea,afMode:Int){
    applyDials(recipe,plan.lens)
    if(recipe.dials.facePriority && recipe.dials.focus==null && plan.lens.faces>0){
        set(Q.CONTROL_AF_MODE,afMode)
        set(Q.STATISTICS_FACE_DETECT_MODE,plan.lens.faces)
        subjects.region?.let{set(Q.CONTROL_AF_REGIONS,arrayOf(it))}
    }
}

suspend fun proSession(ctx:Context,plan:PhotoPlan,surface:Surface,paired:Boolean,commands:PhotoCommands,
                       settings:()->Recipe,reading:(Observed,String?,AfTarget?)->Unit,saved:(String)->Unit,
                       finderOutput:Surface?=null):Unit=exclusive.withLock {
    withContext(Dispatchers.IO) {
        val run=CameraRun(ctx,plan.raw)
        val eyes=CameraEyes()
        val fit=if(plan.turn%180==0)Fit(0,0,plan.preview.width,plan.preview.height)
            else Fit(0,0,plan.preview.height,plan.preview.width)
        var jpeg:ImageReader?=null
        try {
            if(paired) {
                val size=checkNotNull(plan.jpeg)
                jpeg=ImageReader.newInstance(size.width,size.height,ImageFormat.JPEG,2)
            }
            withTimeoutOrNull(10000){run.start(photoPreview=surface,jpeg=jpeg?.surface)}
                ?:error("Preview timeout · try DNG only")
            val subjects=SubjectArea(run.cc[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE],plan.preview.width,plan.preview.height)
            val afMode=if(Q.CONTROL_AF_MODE_CONTINUOUS_PICTURE in (run.cc[C.CONTROL_AF_AVAILABLE_MODES]?:intArrayOf()))
                Q.CONTROL_AF_MODE_CONTINUOUS_PICTURE else Q.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            var active:Recipe?=null
            var last=0L
            var lastFrame:Long?=null
            var received=0L
            while(isActive) {
                check(surface.isValid && !run.disconnected){"Camera disconnected"}
                val requested=commands.requests.tryReceive().getOrNull()
                val r=requested?.recipe?:withContext(Dispatchers.Main){settings()}
                val priority=r.dials.facePriority && r.dials.focus==null && plan.lens.faces>0
                val frame=run.lastPreview
                val now=SystemClock.elapsedRealtime()
                if(frame?.frameNumber!=lastFrame){lastFrame=frame?.frameNumber;received=now}
                val faces=if(priority && now-received<=450)frame?.get(R.STATISTICS_FACES) else null
                commands.subjectTap.getAndSet(null)?.let{tap->
                    if(priority)subjects.select(tap,plan.turn,faces,now)
                }
                val face=if(priority)subjects.bestFace(faces,now) else null
                if(finderOutput!=null && requested==null && faces?.size==1 && face!=null &&
                    face.leftEyePosition==null && face.rightEyePosition==null){
                    eyes.surface(finderOutput,fit,plan.turn)
                }else if(requested==null || faces?.size!=1)eyes.reset()
                val moved=subjects.update(priority,face,now,eyes.current(),plan.turn)
                if(active!=r || moved){
                    val result=withTimeoutOrNull(6000){
                        val first=run.read(if(active==null)12 else 4,preview=surface){photoDials(r,plan,subjects,afMode)}
                        // A shutter can arrive with the request that first enables detection.
                        if(priority && subjects.region==null && subjects.update(true,subjects.bestFace(first[R.STATISTICS_FACES])))
                            run.read(4,preview=surface){photoDials(r,plan,subjects,afMode)}
                        else first
                    }?:error("Preview did not respond")
                    withContext(Dispatchers.Main){reading(result.observed(),subjects.label,subjects.marker?.inView(plan.turn))}
                    active=r
                    last=SystemClock.elapsedRealtime()
                }else if(SystemClock.elapsedRealtime()-last>=350){
                    run.lastPreview?.observed()?.let{v->withContext(Dispatchers.Main){reading(v,subjects.label,subjects.marker?.inView(plan.turn))}}
                    last=SystemClock.elapsedRealtime()
                }
                if(requested!=null){
                    val mode=requested.mode
                    val series=if(mode==null)listOf(r) else {
                        require(jpeg!=null)
                        val bytes=plan.raw.width.toLong()*plan.raw.height*4+32L*1024*1024
                        check(StatFs(studioDirectory(ctx).path).availableBytes>640L*1024*1024+bytes*mode.count){"Not enough space for the full stack"}
                        if(mode==StackMode.FOCUS){
                            require(plan.lens.maxFocus>0f){"Fixed focus"}
                            List(mode.count){i->r.copy(dials=r.dials.copy(focus=plan.lens.maxFocus*i/(mode.count-1)))}
                        }else if(mode==StackMode.HDR)bracket(r,plan.lens,run.lastPreview?.observed())
                        else if(mode==StackMode.DENOISE || mode==StackMode.NIGHT){
                            val d=r.dials
                            val distance=run.lastPreview?.observed()?.focus
                            val stable=d.copy(aeLock=!d.manual && plan.lens.aeLock,
                                wbLock=d.wbMode==1 && d.kelvin==null && plan.lens.wbLock,
                                focus=d.focus?:distance?.takeIf{plan.lens.maxFocus>0f && it in 0f..plan.lens.maxFocus})
                            List(mode.count){r.copy(dials=stable)}
                        }else List(mode.count){r}
                    }
                    val group=if(mode==null)null else newTag()
                    var text=""
                    for((i,shot) in series.withIndex()){
                        ensureActive()
                        if(mode!=null)run.read(if(mode==StackMode.FOCUS)10 else 4,preview=surface){photoDials(shot,plan,subjects,afMode)}
                        val (status,pairedFile)=withTimeoutOrNull(20000){run.savePhoto(plan,jpeg,shot,group,i,mode,subjects,afMode,requested.look)}
                            ?:error("Capture timed out · reopen preview")
                        text=status+printPairedLook(ctx,pairedFile,requested)
                        if(mode!=null)check(text.startsWith("JPEG + DNG saved")){"Incomplete stack · check Studio"}
                    }
                    active=null
                    withContext(Dispatchers.Main){saved(if(mode==null)text else "${mode.title} · ${series.size} pairs saved · merge in Gallery")}
                }else delay(60)
            }
        } finally {
            eyes.close()
            run.close()
            jpeg?.close()
        }
    }
}

private suspend fun CameraRun.savePhoto(plan:PhotoPlan,jpeg:ImageReader?,recipe:Recipe,group:String?,index:Int,mode:StackMode?,subjects:SubjectArea,afMode:Int,look:Emulsion):Pair<String,String?> {
    val dir=studioDirectory(ctx)
    val heat=ctx.getSystemService(PowerManager::class.java)
    check(heat.currentThermalStatus<3){"Thermal stop"}
    check(StatFs(dir.path).availableBytes>640L*1024*1024){"Storage reserve reached"}
    val sensor=checkNotNull(raw)
    val id=newTag()
    val original=File(dir,"raw-$id.dng")
    val photo=File(dir,"photo-$id.jpg")
    val rawPart=File(dir,original.name+".pending")
    val jpgPart=File(dir,photo.name+".pending")
    val ready=CompletableDeferred<Unit>()
    val compressed=CompletableDeferred<Unit>()
    sensor.setOnImageAvailableListener({ready.complete(Unit)},handler)
    jpeg?.setOnImageAvailableListener({compressed.complete(Unit)},handler)
    try {
        val r=read(1,sensor.surface){
            photoDials(recipe,plan,subjects,afMode)
            if(jpeg!=null){
                addTarget(jpeg.surface)
                set(Q.JPEG_ORIENTATION,plan.turn)
                set(Q.JPEG_QUALITY,96.toByte())
            }
        }
        ready.await()
        if(jpeg!=null)compressed.await()
        val stamp=r[R.SENSOR_TIMESTAMP]
        val orientation=rearExifOrientation(plan.turn,0)
        checkNotNull(sensor.acquireNextImage()).use {image->
            check(image.format==ImageFormat.RAW_SENSOR && image.width==p.width && image.height==p.height)
            check(matchedStill(stamp,image.timestamp,image.timestamp)){"RAW timestamp mismatch"}
            if(jpeg!=null)checkNotNull(jpeg.acquireNextImage()).use {encoded->
                check(encoded.format==ImageFormat.JPEG && matchedStill(stamp,image.timestamp,encoded.timestamp)){"JPEG timestamp mismatch"}
                val buf=encoded.planes.single().buffer
                jpgPart.outputStream().channel.use{out->while(buf.hasRemaining())check(out.write(buf)>0)}
            }
            DngCreator(cc,r).use {writer->
                writer.setOrientation(orientation)
                rawPart.outputStream().buffered().use{writer.writeImage(it,image)}
            }
        }
        check(rawPart.length()>=2L*p.width*p.height && hasDngVersion(rawPart)){"Incomplete DNG"}
        val actualOrientation=ExifInterface(rawPart.path).getAttributeInt(ExifInterface.TAG_ORIENTATION,0)
        val jpg=if(jpeg!=null)jpegInfo(jpgPart) else null
        val observed=r.observed()
        val mismatch=observed.mismatch(recipe.dials)
        val meta=buildJsonObject {
            if(look!=Emulsion()){
                put("look",rendering(look.id).name)
                put("settings",printJson.encodeToJsonElement(PrintSettings.serializer(),look.print()))
            }
            put("version","1.1.0-rc10");put("lens",p.cameraId);put("timestampMatch",true)
            if(group!=null){put("stack",group);put("index",index);put("stackMode",mode?.name)}
            put("sensorTimestampNs",stamp)
            put("activePhysicalId",r[R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID])
            put("focalLengthMm",r[R.LENS_FOCAL_LENGTH])
            put("zoomRatio",r[R.CONTROL_ZOOM_RATIO])
            put("paired",jpeg!=null);put("readback",observed.json());put("manual",recipe.dials.manual)
            put("focusTarget",recipe.dials.focus);put("requestedIso",recipe.dials.iso);put("requestedNs",recipe.dials.exposureNs)
            put("mismatch",mismatch.orEmpty())
            field("gains"){r[R.COLOR_CORRECTION_GAINS]}
            field("matrix"){r[R.COLOR_CORRECTION_TRANSFORM]}
            field("noise"){r[R.SENSOR_NOISE_PROFILE]}
        }
        currentCoroutineContext().ensureActive()
        check(!original.exists() && !photo.exists())
        writeInfo(original,buildJsonObject {
            meta.forEach{(k,v)->put(k,v)}
            put("kind","Sensor DNG");put("width",p.width);put("height",p.height)
            put("orientation",actualOrientation);put("requestedOrientation",orientation);put("bytes",rawPart.length())
        })
        check(rawPart.renameTo(original)){"Could not save DNG"}
        if(jpg!=null){
            try{
                writeInfo(photo,buildJsonObject {
                    meta.forEach{(k,v)->put(k,v)}
                    jpg.forEach{(k,v)->put(k,v)}
                    put("kind","Paired JPEG")
                })
                check(jpgPart.renameTo(photo))
            }catch(e:Exception){return "DNG saved · JPEG commit failed" to null}
        }
        val message=(if(jpg==null)"DNG saved" else "JPEG + DNG saved")+" · "+(if(actualOrientation!=orientation)"Check DNG rotation" else mismatch?:"Matched timestamp")
        return message to photo.name.takeIf{jpg!=null}
    } finally {
        sensor.setOnImageAvailableListener(null,null)
        jpeg?.setOnImageAvailableListener(null,null)
        rawPart.delete();jpgPart.delete()
        for(f in listOf(original,photo))if(!f.exists())File(dir,f.name+".json").delete()
    }
}

internal fun jpegInfo(file:File):JsonObject {
    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeFile(file.path,opts)
    check(opts.outWidth>0 && opts.outHeight>0 && opts.outMimeType=="image/jpeg"){"Invalid JPEG"}
    val orientation=ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION,0)
    return buildJsonObject {
        put("width",opts.outWidth);put("height",opts.outHeight)
        put("orientation",orientation);put("bytes",file.length())
    }
}
