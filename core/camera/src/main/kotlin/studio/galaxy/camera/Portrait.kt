package studio.galaxy.camera

import android.graphics.*
import studio.galaxy.model.portraitField
import studio.galaxy.model.portraitSize
import studio.galaxy.model.PortraitComposite
import studio.galaxy.model.consistentEyes
import kotlin.math.hypot
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Experimental portrait matte. Use only the current JPEG, never persist face coordinates.
 * Refine a soft subject prior using local edges. Skip ambiguous and multiple faces. */
internal suspend fun portrait(image:Bitmap,amount:Float):Float{
    if(amount<=0 || image.width<64 || image.height<64)return 0f
    val w=image.width;val h=image.height
    val (smallW,smallH)=portraitSize(w,h)
    if(smallW<32 || smallH<32)return 0f
    fun scaled(width:Int,height:Int,config:Bitmap.Config):Bitmap{
        val b=Bitmap.createBitmap(width,height,config)
        Canvas(b).drawBitmap(image,null,Rect(0,0,width,height),Paint(Paint.FILTER_BITMAP_FLAG))
        return b
    }
    // Estimate in two independent rasters and keep only one agreeing pair.
    // A second unrelated box at just one resolution must not suppress a good portrait.
    val pair=CameraEyes().use{detector->
        val scale=320f/maxOf(w,h)
        val coarse=detector.analyse(image,(w*scale).toInt() and -2,(h*scale).toInt())
        val fine=detector.analyse(image,smallW,smallH)
        consistentEyes(coarse,fine).singleOrNull()
    }?:return 0f
    val x=(pair.left.x+pair.right.x)*.5f*smallW
    val y=(pair.left.y+pair.right.y)*.5f*smallH
    val separation=hypot((pair.left.x-pair.right.x)*smallW,(pair.left.y-pair.right.y)*smallH)
    val context=currentCoroutineContext()
    val proxy=scaled(smallW,smallH,Bitmap.Config.ARGB_8888)
    val pixels=IntArray(smallW*smallH)
    try{proxy.getPixels(pixels,0,smallW,0,0,smallW,smallH)}finally{proxy.recycle()}
    val field=portraitField(pixels,smallW,smallH,x,y,separation,amount){context.ensureActive()}?:return 0f
    val composite=PortraitComposite(field,pixels,w,h)
    val row=IntArray(w)
    for(y in 0 until h){
        context.ensureActive()
        image.getPixels(row,0,w,0,y,w,1)
        composite.apply(y,row)
        image.setPixels(row,0,w,0,y,w,1)
    }
    return field.applied
}
