package studio.galaxy.model

import kotlin.math.*

/** Interactive SDR proof of record/source.glsl. Supply the already graded cube and
 * LUT mix in [0,1]. Input and output dimensions must have the same orientation.
 * Timestamp is the retimed presentation time in the edited movie. */
fun clipProof(pixels:IntArray,width:Int,height:Int,film:Film,cube:Cube,strength:Float,
              outputWidth:Int,outputHeight:Int,timestampUs:Long,poll:()->Unit={}):IntArray {
    require(width>0 && height>0 && width.toLong()*height==pixels.size.toLong())
    require(outputWidth>0 && outputHeight>0 && timestampUs>=0 && strength in 0f..1f)
    val proof=IntArray(pixels.size)
    val colour=ClipColour(cube,strength,film)
    val dx=width.toFloat()/outputWidth
    val dy=height.toFloat()/outputHeight
    val bloom=film.bloom*.0038f
    val halation=film.halation*.01f
    val vignette=film.vignette*.0068f
    val grain=film.grain*.0016f
    val seed=(timestampUs/1000L%65536L).toFloat()
    val cellW=outputWidth.toFloat()/(film.grainSize*width)
    val cellH=outputHeight.toFloat()/(film.grainSize*height)
    val glow=FloatArray(3)

    // Sample the ungraded scene at the four diagonal and four axial offsets.
    // Fractional proof offsets approximate bilinear sampling of the OES texture.
    fun bright(x:Float,y:Float) {
        val u=x.coerceIn(0f,(width-1).toFloat())
        val v=y.coerceIn(0f,(height-1).toFloat())
        val left=u.toInt()
        val top=v.toInt()
        val right=min(left+1,width-1)
        val bottom=min(top+1,height-1)
        val tx=u-left
        val ty=v-top
        val a=pixels[top*width+left]
        val b=pixels[top*width+right]
        val c=pixels[bottom*width+left]
        val d=pixels[bottom*width+right]
        fun sample(shift:Int):Float {
            val first=(a shr shift and 255)*(1f-tx)+(b shr shift and 255)*tx
            val second=(c shr shift and 255)*(1f-tx)+(d shr shift and 255)*tx
            return (first*(1f-ty)+second*ty)/255f
        }
        val red=sample(16)
        val green=sample(8)
        val blue=sample(0)
        val weight=.125f*clipSmooth((.2126f*red+.7152f*green+.0722f*blue-.55f)/.43f)
        glow[0]+=red*weight
        glow[1]+=green*weight
        glow[2]+=blue*weight
    }
    for(y in 0 until height){
        if(y%8==0)poll()
        val v=(y+.5f)/height-.5f
        for(x in 0 until width){
            val index=y*width+x
            val primary=colour.sample(pixels[index])
            var red=(primary shr 16 and 255)/255f
            var green=(primary shr 8 and 255)/255f
            var blue=(primary and 255)/255f
            if(bloom+halation>0f){
                glow.fill(0f)
                bright(x+3*dx,y+3*dy)
                bright(x-3*dx,y-3*dy)
                bright(x-3*dx,y+3*dy)
                bright(x+3*dx,y-3*dy)
                bright(x+7*dx,y.toFloat())
                bright(x-7*dx,y.toFloat())
                bright(x.toFloat(),y+7*dy)
                bright(x.toFloat(),y-7*dy)
                val spill=halation*(.25f*glow[0]+.65f*glow[1]+.10f*glow[2])
                red+=(1-red)*(bloom*glow[0]+.65f*spill)
                green+=(1-green)*(bloom*glow[1]+.15f*spill)
                blue+=(1-blue)*(bloom*glow[2]+.03f*spill)
            }
            if(vignette>0f){
                val u=(x+.5f)/width-.5f
                val shade=1f-vignette*clipSmooth((sqrt(u*u+v*v)-.12f)/.60f)
                red*=shade
                green*=shade
                blue*=shade
            }
            if(grain>0f){
                val light=.2126f*red+.7152f*green+.0722f*blue
                val value=clipGrain(x,y,cellW,cellH,seed)*grain*(.2f+3.2f*light*(1f-light))
                red+=value
                green+=value
                blue+=value
            }
            proof[index]=rgb(clipCode(red),clipCode(green),clipCode(blue))
        }
    }
    return proof
}

private fun clipCode(value:Float)=(value*255).roundToInt().coerceIn(0,255)
private fun clipSmooth(value:Float):Float {
    val t=value.coerceIn(0f,1f)
    return t*t*(3f-2f*t)
}
private fun fraction(value:Float)=value-floor(value)

// Integrate the grain over each proof pixel rather than making a 1 px grain
// cell as large as a 384 px proof texel. Bound cost for very small proofs by
// stratifying at most 4x4 samples and matching the expected noise variance.
private fun clipGrain(x:Int,y:Int,w:Float,h:Float,seed:Float):Float {
    val cols=ceil(w).toInt().coerceIn(1,4)
    val rows=ceil(h).toInt().coerceIn(1,4)
    val z=fraction(seed*.0973f)
    var noise=0f
    for(j in 0 until rows){
        val b=fraction(floor((y+(j+.5f)/rows)*h)*.1030f)
        for(i in 0 until cols){
            val a=fraction(floor((x+(i+.5f)/cols)*w)*.1031f)
            val dot=a*(b+33.33f)+b*(z+33.33f)+z*(a+33.33f)
            noise+=fraction(((a+dot)+(b+dot))*(z+dot))-.5f
        }
    }
    return noise/sqrt(cols*rows*max(w,cols.toFloat())*max(h,rows.toFloat()))
}
