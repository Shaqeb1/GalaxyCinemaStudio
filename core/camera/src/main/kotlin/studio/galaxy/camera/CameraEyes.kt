package studio.galaxy.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.media.FaceDetector
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Surface
import androidx.camera.view.PreviewView
import kotlinx.coroutines.*
import studio.galaxy.model.*
import java.util.concurrent.atomic.AtomicBoolean

/** Offline fallback for hardware face boxes without eye landmarks. One in-flight
 * preview only. No extra sensor stream, storage or network. Coordinates are
 * normalized to the displayed image, excluding letterbox bars. */
internal class CameraEyes:AutoCloseable {
    private val worker=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    private val pending=AtomicBoolean()
    private val handler=Handler(Looper.getMainLooper())
    private var next=0L
    private var history=EyeHistory()
    private var geometry:Pair<Fit,Int>?=null
    private var detector:FaceDetector?=null
    private var detectorWidth=0
    private var detectorHeight=0
    fun reset(){if(geometry!=null){geometry=null;history=EyeHistory()}}
    fun current()=history.current(SystemClock.elapsedRealtime())
    private fun sample(fit:Fit,turn:Int,copy:(Int,Int,(Bitmap?)->Unit)->Unit){
        if(fit.width<64 || fit.height<64 || !worker.isActive)return
        val now=SystemClock.elapsedRealtime()
        if(geometry?.first!=fit || geometry?.second!=turn){
            history=EyeHistory()
            geometry=fit to turn
        }
        if(now<next || !pending.compareAndSet(false,true))return
        next=now+300
        val scale=320f/maxOf(fit.width,fit.height)
        val w=(fit.width*scale).toInt() and -2
        val h=(fit.height*scale).toInt()
        val slot=history
        runCatching{
            copy(w,h){bitmap->
                if(bitmap==null)pending.set(false)
                else worker.launch{
                    val pairs=runCatching{analyse(bitmap,w,h)}.getOrDefault(emptyList())
                    if(isActive)slot.offer(pairs,now)
                }.invokeOnCompletion{bitmap.recycle();pending.set(false)}
            }
        }.onFailure{pending.set(false)}
    }
    fun preview(view:PreviewView){
        // CameraX applies the actual crop, display rotation and front mirror.
        // Bound the source too. Refuse a large full-resolution readback.
        if(view.width.toLong()*view.height>2_500_000 || view.previewStreamState.value!=PreviewView.StreamState.STREAMING)return
        sample(Fit(0,0,view.width,view.height),0){_,_,done->done(view.bitmap)}
    }
    fun surface(source:Surface,fit:Fit,turn:Int){
        if(!source.isValid)return
        sample(fit,turn){w,h,done->
            val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            val area=Rect(fit.x,fit.y,fit.x+fit.width,fit.y+fit.height)
            PixelCopy.request(source,area,bitmap,{status->
                if(status==PixelCopy.SUCCESS)done(bitmap) else {bitmap.recycle();done(null)}
            },handler)
        }
    }
    internal fun analyse(source:Bitmap,w:Int,h:Int):List<EyePair>{
        if(w<32 || h<32 || source.config==Bitmap.Config.HARDWARE)return emptyList()
        if(detector==null || w!=detectorWidth || h!=detectorHeight){
            detector=FaceDetector(w,h,4)
            detectorWidth=w
            detectorHeight=h
        }
        val small=Bitmap.createBitmap(w,h,Bitmap.Config.RGB_565)
        try{
            Canvas(small).drawBitmap(source,null,Rect(0,0,w,h),Paint(Paint.FILTER_BITMAP_FLAG))
            val faces=arrayOfNulls<FaceDetector.Face>(4)
            val count=checkNotNull(detector).findFaces(small,faces)
            if(count==0)return emptyList()
            val pixels=IntArray(w*h)
            small.getPixels(pixels,0,w,0,0,w,h)
            val midpoint=PointF()
            return faces.take(count).mapNotNull{face->
                face?:return@mapNotNull null
                face.getMidPoint(midpoint)
                refineEyes(pixels,w,h,AfPoint(midpoint.x,midpoint.y),face.eyesDistance(),face.confidence())
                    ?.map{AfPoint(it.x/w,it.y/h)}
            }
        }finally{small.recycle()}
    }
    override fun close(){worker.cancel();reset()}
}
