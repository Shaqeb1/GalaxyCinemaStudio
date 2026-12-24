package studio.galaxy.model

import kotlin.math.*
import kotlinx.serialization.json.*

/** Encoder pixels are in stored axes. Rotation is applied exactly once via MP4 orientation.
 * The pan control operates in displayed axes, using the available travel on the cropped axis. */
data class ClipFrame(val sourceHeight:Int,val sourceRotation:Int,val crop:Int,val turns:Int,
                     val hd:Boolean,val pan:Float){
    init {
        require(sourceHeight==1080 || sourceHeight==2160)
        require(sourceRotation in 0..270 && sourceRotation%90==0)
        require(crop in movieFrames && turns in 0..3 && pan in -1f..1f)
    }
    val rotation=(sourceRotation+90*turns)%360
    val baseHeight=if(hd)1080 else sourceHeight
    val baseWidth=baseHeight*16/9
    private val area=frames[crop].crop(baseWidth,baseHeight,rotation)
    // Keep 4:2:0 dimensions even. Avoid stretching by deriving UV extents from the actual raster.
    val width=area.width and -2
    val height=area.height and -2
    val displayWidth=if(rotation%180==0)width else height
    val displayHeight=if(rotation%180==0)height else width
    val canPan=width!=baseWidth || height!=baseHeight
    val horizontal=if(rotation%180==0)width!=baseWidth else height!=baseHeight
    private val u=width.toFloat()/baseWidth
    private val v=height.toFloat()/baseHeight
    private val x=(1-u)*.5f*if(rotation==180 || rotation==270)1-pan else 1+pan
    // GL y increases upwards, whereas the pan control increases downwards.
    private val y=(1-v)*.5f*if(rotation==90 || rotation==180)1+pan else 1-pan

    /** Compose in texture coordinates, before the decoder's producer transform. */
    fun apply(matrix:FloatArray,warp:Warp?=null,direction:Int=0){
        require(matrix.size==16 && direction in -1..1)
        if(warp!=null && direction!=0){
            require(warp.angle in -3f..3f && warp.crop in 1f..10f)
            centerCrop(matrix,warp.crop)
            val angle=Math.toRadians(warp.angle.toDouble()*direction)
            val a=cos(angle).toFloat()
            val b=sin(angle).toFloat()
            val aspect=baseWidth.toFloat()/baseHeight
            for(i in 0..3){
                val left=matrix[i]
                val up=matrix[i+4]
                val right=a*left+b*aspect*up
                val top=a*up-b/aspect*left+direction*warp.shear*right
                matrix[i+12]+=left*(.5f+warp.dx*direction)+up*(.5f+warp.dy*direction)-.5f*(right+top)
                matrix[i]=right
                matrix[i+4]=top
            }
        }
        for(i in 0..3){
            matrix[12+i]+=x*matrix[i]+y*matrix[4+i]
            matrix[i]*=u
            matrix[i+4]*=v
        }
    }
}

fun Cut.framing(height:Int,sourceRotation:Int)=ClipFrame(height,sourceRotation,crop,turns,hd,pan)

fun ClipFrame.matches(file:JsonObject)=file["width"]==JsonPrimitive(width) &&
    file["height"]==JsonPrimitive(height) && (file["rotation-degrees"]?.takeUnless{it==JsonNull}?:JsonPrimitive(0))==JsonPrimitive(rotation)
