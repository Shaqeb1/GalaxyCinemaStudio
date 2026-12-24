package studio.galaxy.model

import kotlin.math.*

/** A transient, low-resolution background estimate. No facial data leaves this computation. */
class PortraitField(val width:Int,val height:Int,val alpha:FloatArray,val background:IntArray,
                    val confidence:Float=1f,val applied:Float=1f)

/** Preview and export use the same face detector scale. Android's detector requires an even width. */
fun portraitSize(width:Int,height:Int):Pair<Int,Int>{
    require(width>=2 && height>=2)
    val scale=min(1.0,480.0/max(width,height))
    return ((width*scale).roundToInt().coerceAtLeast(2) and -2) to
        (height*scale).roundToInt().coerceAtLeast(2)
}

/** Scale simulated blur smoothly by boundary confidence so uncertain edges attenuate visibly. */
fun portraitBlurAmount(requested:Float,boundaryScore:Float,minConfidence:Float=.007f):Float {
    if(!requested.isFinite() || requested<=0f || !boundaryScore.isFinite() || boundaryScore<minConfidence)return 0f
    val factor=((boundaryScore-minConfidence)/(minConfidence*3f)).coerceIn(0f,1f)
    return (requested.coerceIn(0f,1f)*factor)
}

fun portraitField(pixels:IntArray,w:Int,h:Int,cx:Float,cy:Float,eye:Float,amount:Float,
                  poll:()->Unit={}):PortraitField? {
    if(w !in 32..512 || h !in 32..512 || pixels.size!=w*h || amount !in .01f..1f ||
        eye !in 6f..w*.34f || cx !in eye..w-eye || cy !in eye..h-eye)return null
    val n=w*h
    val prior=FloatArray(n)
    val horizontal=FloatArray(n);val vertical=FloatArray(n)
    fun similarity(a:Int,b:Int):Float{
        val r=((a shr 16) and 255)-((b shr 16) and 255)
        val g=((a shr 8) and 255)-((b shr 8) and 255)
        val blue=(a and 255)-(b and 255)
        val norm=(r*r+g*g*2+blue*blue)/2304f
        return 1f/(1f+norm*norm)
    }
    var boundary=0f;var samples=0
    // Leave more room for sleeves in looser compositions. Limit the expansion
    // on close-ups, where wide seeds would mark the image margins as subject.
    val widthGain=(w/eye-8f).coerceIn(0f,4f)*1.95f
    for(y in 0 until h)for(x in 0 until w){
        val i=y*w+x
        val u=(x-cx)/eye;val v=(y-cy)/eye
        val head=u*u/2.2f+(v-.15f)*(v-.15f)/4.2f
        val spread=((v-2f)/3.5f).coerceIn(0f,1f)
        val shoulders=u*u/(11f+widthGain*spread)+max(0f,3.5f-v).let{it*it}/4f
        val region=min(head,shoulders)
        val a=((region-.64f)/1.04f).coerceIn(0f,1f)
        prior[i]=a*a*(3f-2f*a)
        if(x>0)horizontal[i]=similarity(pixels[i],pixels[i-1])
        if(y>0)vertical[i]=similarity(pixels[i],pixels[i-w])
        if(region in .7f..1.65f && x>0 && y>0){
            samples++
            boundary+=1f-min(horizontal[i],vertical[i])
        }
    }
    // Avoid outlining a face when the scene does not support a foreground boundary.
    if(samples<20)return null
    val confidence=boundary/samples
    val applied=portraitBlurAmount(amount,confidence)
    if(applied==0f)return null
    // Seed a trimap from the face, shoulders and distant background. Compare
    // geodesic distances through the transition band. A strong boundary costs
    // about one eye separation to cross, letting connected hair and glasses
    // extend past the face prior without relying on a particular skin colour.
    fun distance(foreground:Boolean):FloatArray {
        val d=FloatArray(n){
            if(if(foreground)prior[it]<.001f else prior[it]>.999f)0f else Float.POSITIVE_INFINITY
        }
        repeat(2){
            poll()
            for(i in 0 until n){
                if(d[i]==0f)continue
                if(i%w>0)d[i]=min(d[i],d[i-1]+1f+eye*(1f-horizontal[i]))
                if(i>=w)d[i]=min(d[i],d[i-w]+1f+eye*(1f-vertical[i]))
            }
            for(i in n-1 downTo 0){
                if(d[i]==0f)continue
                if(i%w<w-1)d[i]=min(d[i],d[i+1]+1f+eye*(1f-horizontal[i+1]))
                if(i+w<n)d[i]=min(d[i],d[i+w]+1f+eye*(1f-vertical[i+w]))
            }
        }
        return d
    }
    var alpha=distance(true)
    var next=distance(false)
    for(i in 0 until n){
        if(!next[i].isFinite())return null
        val subject=alpha[i]
        val backdrop=next[i]
        val t=((subject-backdrop)/(.65f*eye)+.5f).coerceIn(0f,1f)
        prior[i]=when {
            subject==0f->0f
            backdrop==0f->1f
            else->t*t*(3f-2f*t)
        }
        alpha[i]=prior[i]
    }
    repeat(8){
        poll()
        for(i in 0 until n){
            val x=i%w
            val l=horizontal[i];val r=if(x==w-1)0f else horizontal[i+1]
            val t=vertical[i];val b=if(i+w>=n)0f else vertical[i+w]
            val pin=if(prior[i]<.001f || prior[i]>.999f)1f else .075f
            var sum=pin*prior[i]
            if(l>0)sum+=l*alpha[i-1]
            if(r>0)sum+=r*alpha[i+1]
            if(t>0)sum+=t*alpha[i-w]
            if(b>0)sum+=b*alpha[i+w]
            next[i]=sum/(pin+l+r+t+b)
        }
        val temp=alpha;alpha=next;next=temp
    }
    // Normalized convolution prevents bright foreground colours from bleeding into the backdrop.
    val radius=(max(w,h)*(.002f+.009f*applied)).roundToInt().coerceIn(2,7)
    val weights=FloatArray(n){alpha[it]*alpha[it]}
    val rgb=IntArray(n){-16777216}
    val scratch=FloatArray(n)
    fun blur(a:FloatArray){
        for(y in 0 until h){
            val start=y*w
            var sum=0f
            for(x in -radius until w){
                if(x+radius<w)sum+=a[start+x+radius]
                if(x>radius)sum-=a[start+x-radius-1]
                if(x>=0)scratch[start+x]=sum
            }
        }
        for(x in 0 until w){
            var sum=0f
            for(y in -radius until h){
                if(y+radius<h)sum+=scratch[(y+radius)*w+x]
                if(y>radius)sum-=scratch[(y-radius-1)*w+x]
                if(y>=0)a[y*w+x]=sum
            }
        }
    }
    // A repeated box filter gives softer highlights than a single square
    // kernel. Normalize every pass so sums remain stable in float precision.
    fun defocus(a:FloatArray){
        val scale=1f/((radius*2+1)*(radius*2+1))
        repeat(2){
            poll()
            blur(a)
            for(i in 0 until n)a[i]*=scale
        }
    }
    val denominator=weights.copyOf()
    defocus(denominator)
    for(shift in listOf(16,8,0)){
        poll()
        for(i in 0 until n)next[i]=weights[i]*portraitLinear[(pixels[i] shr shift) and 255]
        defocus(next)
        for(i in 0 until n){
            val component=if(denominator[i]>.01f)portraitCode(next[i]/denominator[i]) else ((pixels[i] shr shift) and 255)
            rgb[i]=rgb[i] or (component shl shift)
        }
    }
    for(i in 0 until n)alpha[i]=(alpha[i]*applied).coerceIn(0f,applied)
    return PortraitField(w,h,alpha,rgb,confidence,applied)
}

private val portraitLinear=FloatArray(256){
    val s=it/255f
    if(s<=.04045f)s/12.92f else ((s+.055f)/1.055f).pow(2.4f)
}
private val portraitGamma=IntArray(65536){(srgb(it/65535f)*255).roundToInt()}
private fun portraitCode(v:Float)=portraitGamma[(v.coerceIn(0f,1f)*65535).roundToInt()]

// Joint bilateral upsampling follows the full-size scene near matte edges.
// Work a row at a time to avoid a second full-size bitmap during export.
class PortraitComposite(private val field:PortraitField,private val guide:IntArray,
                        private val width:Int,private val height:Int) {
    init {require(width>0 && height>0 && guide.size==field.width*field.height)}
    private val dx=field.width.toFloat()/width
    private val dy=field.height.toFloat()/height
    private val xs=FloatArray(width){((it+.5f)*dx-.5f).coerceIn(0f,field.width-1f)}
    private fun similarity(a:Int,b:Int):Float {
        val r=(a shr 16 and 255)-(b shr 16 and 255)
        val g=(a shr 8 and 255)-(b shr 8 and 255)
        val blue=(a and 255)-(b and 255)
        val weight=4096f/(4096f+r*r+2*g*g+blue*blue)
        return weight*weight
    }
    fun apply(y:Int,row:IntArray) {
        require(y in 0 until height && row.size==width)
        val py=((y+.5f)*dy-.5f).coerceIn(0f,field.height-1f)
        val top=py.toInt()
        val bottom=min(top+1,field.height-1)
        val fy=py-top
        for(x in row.indices){
            val px=xs[x]
            val left=px.toInt()
            val right=min(left+1,field.width-1)
            val fx=px-left
            val a=top*field.width+left
            val b=top*field.width+right
            val c=bottom*field.width+left
            val d=bottom*field.width+right
            val alpha=field.alpha
            if(alpha[a]+alpha[b]+alpha[c]+alpha[d]<.001f)continue
            val original=row[x]
            var wa=(1-fx)*(1-fy)
            var wb=fx*(1-fy)
            var wc=(1-fx)*fy
            var wd=fx*fy
            if(abs(alpha[a]-alpha[d])>.01f || abs(alpha[b]-alpha[c])>.01f ||
                abs(alpha[a]-alpha[b])>.01f){
                wa*=similarity(original,guide[a])
                wb*=similarity(original,guide[b])
                wc*=similarity(original,guide[c])
                wd*=similarity(original,guide[d])
            }
            val sum=wa+wb+wc+wd
            wa*=alpha[a];wb*=alpha[b];wc*=alpha[c];wd*=alpha[d]
            val base=sum-(wa+wb+wc+wd)
            val bg=field.background
            fun channel(k:Int)=portraitCode((base*portraitLinear[original shr k and 255]+
                wa*portraitLinear[bg[a] shr k and 255]+wb*portraitLinear[bg[b] shr k and 255]+
                wc*portraitLinear[bg[c] shr k and 255]+wd*portraitLinear[bg[d] shr k and 255])/sum)
            row[x]=rgb(channel(16),channel(8),channel(0))
        }
    }
}
