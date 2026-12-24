package studio.galaxy.discovery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.graphics.createBitmap
import studio.galaxy.model.*
import kotlin.math.*

/** Map stored output coordinates back into the frame supplied by the retriever.
 * Some decoders deliver an already-upright thumbnail. Detect that by its axes.
 * The 180-degree case follows the retriever's display-orientation convention. */
internal fun frameThumbnail(bitmap:Bitmap,frame:ClipFrame,warp:Warp?,direction:Int):Bitmap{
    val relative=FloatArray(16){if(it%5==0)1f else 0f}
    frame.apply(relative,warp,direction)
    val turned=bitmap.height>bitmap.width
    val rotation=if(frame.sourceRotation%180==90 && !turned)0 else frame.sourceRotation
    val size=min(384,max(bitmap.width,bitmap.height))
    val factor=size.toFloat()/max(frame.width,frame.height)
    val w=(factor*frame.width).roundToInt()
    val h=(factor*frame.height).roundToInt()
    val from=FloatArray(6)
    val dest=floatArrayOf(0f,0f,w.toFloat(),0f,0f,h.toFloat())
    for(i in 0..4 step 2){
        val u=dest[i]/w
        val v=1f-dest[i+1]/h
        val x=relative[0]*u+relative[4]*v+relative[12]
        val y=1f-(relative[1]*u+relative[5]*v+relative[13])
        val (sx,sy)=when(rotation){90->1-y to x;180->1-x to 1-y;270->y to 1-x;else->x to y}
        from[i]=sx*bitmap.width
        from[i+1]=sy*bitmap.height
    }
    val transform=Matrix()
    check(transform.setPolyToPoly(from,0,dest,0,3))
    val output=createBitmap(w,h)
    Canvas(output).drawBitmap(bitmap,transform,Paint(Paint.FILTER_BITMAP_FLAG))
    return output
}

internal fun Bitmap.displayClip(rotation:Int):Bitmap=if(rotation==0)this else
    Bitmap.createBitmap(this,0,0,width,height,Matrix().apply{setRotate(rotation.toFloat())},false)

@Composable internal fun ClipFraming(cut:Cut,frame:ClipFrame,change:(Cut)->Unit){
    Section("Output frame","${frame.displayWidth} × ${frame.displayHeight}")
    Strip{
        Choice("Rotate 90°"){change(cut.copy(turns=(cut.turns+1)%4,pan=0f))}
        Choice("Reset frame",enabled=cut.crop!=0 || cut.turns!=0 || cut.pan!=0f){
            change(cut.copy(turns=0,crop=0,pan=0f))
        }
    }
    for(row in movieFrames.chunked(4))Strip{
        for(index in row)Choice(frames[index].label,cut.crop==index){
            change(cut.copy(crop=index,pan=0f))
        }
    }
    if(frame.canPan){
        val axis=if(frame.horizontal)"Horizontal" else "Vertical"
        ArcDial("Clip position",cut.pan,-1f,1f,.01f,"$axis   ${(cut.pan*100).roundToInt()}%",0f){
            change(cut.copy(pan=it))
        }
    }
    Caption("Crops the copy. Native retains the full frame. Rotation is saved as MP4 orientation.")
}
