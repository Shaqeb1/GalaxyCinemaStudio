package studio.galaxy.camera

import android.content.Context
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.Camera2CameraControl
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import studio.galaxy.model.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.*

data class MonitorSettings(val zebra:Boolean=true,val peak:Boolean=false,val threshold:Int=243,
                           val edge:Int=96,val grade:Int=0,val strength:Float=1f,val dial:Dial=Dial(),val split:Boolean=false)
data class MonitorFrame(val image:Bitmap,val signal:Signal,val sequence:Int,val ms:Double,val reading:Reading?,val gradeDelta:Double)
private class Source(val w:Int,val h:Int,val argb:IntArray,val stamp:Long=0L)

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
private suspend fun rearFeed(context:Context,owner:LifecycleOwner,id:String,out:Channel<Source>,
                             readings:Readings,settings:()->MonitorSettings) {
    val limits=ControlLimits(context,id)
    val provider=withContext(Dispatchers.IO){ProcessCameraProvider.getInstance(context).get(10,TimeUnit.SECONDS)}
    val executor=Executors.newSingleThreadExecutor()
    val builder=ImageAnalysis.Builder()
    Camera2Interop.Extender(builder).setSessionCaptureCallback(readings)
    val useCase=builder
        .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
            ResolutionStrategy(Size(640,480),ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build()
    try {
        useCase.setAnalyzer(executor) { frame->
            try {
                val p=frame.planes.first();val b=p.buffer
                val turn=frame.imageInfo.rotationDegrees
                val step=max(1,(max(frame.width,frame.height)+639)/640)
                val w=frame.width/step;val h=frame.height/step
                val pixels=IntArray(w*h)
                for(y in 0 until h) for(x in 0 until w) {
                    val at=(y*p.rowStride+x*p.pixelStride)*step
                    val to=when(turn){90->x*h+h-y-1;180->w*h-1-y*w-x;270->(w-1-x)*h+y;else->y*w+x}
                    pixels[to]=rgb(b.get(at).toInt() and 255,b.get(at+1).toInt() and 255,b.get(at+2).toInt() and 255)
                }
                val stamp=frame.imageInfo.timestamp
                out.trySend(if(turn%180==0)Source(w,h,pixels,stamp) else Source(h,w,pixels,stamp))
            } catch(e:Exception){out.close(e)}
            finally {frame.close()}
        }
        val camera=provider.bindToLifecycle(owner,selector(id),useCase)
        val control=Camera2CameraControl.from(camera.cameraControl)
        var last=Dial()
        while(currentCoroutineContext().isActive) {
            val requested=settings().dial
            if(requested!=last) {
                val result=if(requested.manual) control.setCaptureRequestOptions(limits.options(requested))
                    else control.clearCaptureRequestOptions()
                withContext(Dispatchers.IO){result.get(5,TimeUnit.SECONDS)}
                last=requested
            }
            delay(80)
        }
    } finally {
        useCase.clearAnalyzer()
        provider.unbind(useCase)
        executor.shutdown()
    }
}

/** A null id generates charts locally. Only the separate confirmed rear path binds CameraX. */
suspend fun monitorFrames(context:Context,owner:LifecycleOwner,id:String?,settings:()->MonitorSettings,
                          finished:()->Boolean={false},display:(MonitorFrame)->Unit)=coroutineScope {
    val readings=Readings()
    val sources=Channel<Source>(Channel.CONFLATED)
    val camera=id?.let {launch(Dispatchers.Main.immediate){rearFeed(context,owner,it,sources,readings,settings)}}
    val worker=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    try {
        withContext(worker) {
            var gpu:CinemaGpu?=null
            var shape=0 to 0
            var grade=-1
            var index=0
            try {
                while(isActive && !finished()) {
                    val src=if(id==null) Source(480,270,chart(480,270,index*6)) else
                        withTimeoutOrNull(8000){sources.receive()}?:error("No preview frames")
                    val start=SystemClock.elapsedRealtimeNanos()
                    val s=settings()
                    if(shape!=(src.w to src.h)) {
                        gpu?.close()
                        gpu=CinemaGpu(src.w,src.h)
                        gpu.open();shape=src.w to src.h;grade=-1
                    }
                    val pipe=checkNotNull(gpu)
                    if(grade!=s.grade) {pipe.upload(Cube.fixture(s.grade));grade=s.grade}
                    val signal=Signal(src.w,src.h,src.argb,s.threshold,s.edge)
                    val graded=pipe.render(src.argb,s.strength)
                    var delta=0L
                    for(i in graded.indices) {
                        delta+=abs((graded[i] and 255)-(src.argb[i] and 255))
                        if(s.split && i%src.w<src.w/2) graded[i]=src.argb[i]
                    }
                    val image=signal.overlay(graded,s.zebra,s.peak)
                    val bmp=Bitmap.createBitmap(image,src.w,src.h,Bitmap.Config.ARGB_8888)
                    val ms=(SystemClock.elapsedRealtimeNanos()-start)/1e6
                    val frame=MonitorFrame(bmp,signal,++index,ms,readings.at(src.stamp),delta.toDouble()/graded.size)
                    withContext(Dispatchers.Main.immediate){display(frame)}
                    delay(max(1L,66-ms.toLong()))
                }
            } finally {gpu?.close()}
        }
    } finally {camera?.cancel();sources.cancel();worker.close()}
}
