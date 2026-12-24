package studio.galaxy.model

import kotlin.math.*

/**
 * Align linear DNG rows before the output tone curve. The proxy is for registration only.
 * RAM is bounded by one 64-row band per image and its registration margin.
 */
class RawBurst(
    private val frames:List<LinearRows>,val mode:StackMode,exposure:List<Double>,
    private val guard:()->Unit={}
):LinearRows {
    override val width=frames.first().width
    override val height=frames.first().height
    override val orientation=frames.first().orientation
    private val tile=64
    private val stride=(max(width,height)+1023)/1024
    private val margin=max(2,(stride+1)/2+1)
    private val cols=(width+tile-1)/tile
    private val pitch=width*3
    private val n=frames.size
    val reference:Int
    val shifts:List<Alignment>
    private val ratios:FloatArray
    private val bands:Array<FloatArray>
    private val offsets:Array<IntArray>
    private val vertical:Array<IntArray>
    private val confidence:Array<FloatArray>
    private var bandTop=-1
    var rejected=0L;private set
    var accepted=0L;private set

    init{
        require(mode==StackMode.HDR || mode==StackMode.DENOISE || mode==StackMode.NIGHT)
        require(n==mode.count && exposure.size==n && exposure.all{it.isFinite() && it>0})
        require(width in 64..8192 && height in 64..8192 && width*height<=16_000_000)
        require(frames.all{it.width==width && it.height==height && it.orientation==orientation})
        require(exposure.max()/exposure.min()<=8.0)
        if(mode==StackMode.HDR)require(exposure.min()<exposure.first()*.8 && exposure.max()>exposure.first()*1.25)
        else require(exposure.max()/exposure.min()<=1.35)
        val w=width/stride;val h=height/stride
        require(min(w,h)>=64)
        val sharpness=DoubleArray(n)
        val previews=frames.mapIndexed{i,f->
            val row=FloatArray(pitch)
            val proxy=IntArray(w*h)
            val gain=(exposure.first()/exposure[i]).toFloat()
            for(y in 0 until h){
                if(y%32==0)guard()
                f.read(y*stride,row)
                for(x in 0 until w){
                    val p=3*x*stride
                    val l=sqrt((luma(row,p)*gain).coerceIn(0f,1f))
                    val v=(l*255).roundToInt()
                    val index=y*w+x
                    proxy[index]=v*65793
                    if(x>0 && y>0 && v in 24..232){
                        val edge=abs(v-(proxy[index-1] and 255))+abs(v-(proxy[index-w] and 255))
                        sharpness[i]+=(edge-12).coerceIn(0,84).toDouble()
                    }
                }
            }
            proxy
        }
        reference=if(mode==StackMode.HDR)0 else sharpness.indices.maxBy{sharpness[it]}
        ratios=FloatArray(n){(exposure[reference]/exposure[it]).toFloat()}
        shifts=previews.mapIndexed{i,p->
            if(i==reference)Alignment(0,0,1.0) else {
                val a=alignStill(previews[reference],p,w,h,guard)
                Alignment(a.dx*stride,a.dy*stride,a.score)
            }
        }
        bands=Array(n){FloatArray(pitch*(tile+2*margin))}
        offsets=Array(n){IntArray(cols)}
        vertical=Array(n){IntArray(cols)}
        confidence=Array(n){FloatArray(cols){1f}}
    }

    private fun luma(line:FloatArray,p:Int)=line[p]*.2126f+line[p+1]*.7152f+line[p+2]*.0722f

    // A clipped reference only supplies a lower bound. A bright, unclipped
    // channel still needs to agree with the exposure-normalized short frame.
    private fun highlightError(reference:Float,short:Float):Float =
        if(reference>=.98f && short>=reference)0f else abs(reference-short)

    private fun prepare(top:Int){
        guard()
        val count=min(tile,height-top)
        val row=FloatArray(pitch)
        for(i in 0 until n){
            guard()
            for(k in 0 until count+2*margin){
                frames[i].read((top+k-margin+shifts[i].dy).coerceIn(0,height-1),row)
                row.copyInto(bands[i],k*pitch)
            }
        }
        val a=bands[reference]
        for(i in 0 until n)if(i!=reference){
            guard()
            val b=bands[i]
            val shift=shifts[i]
            for(t in 0 until cols){
                val x0=t*tile
                val x1=min(width,x0+tile)
                var best=Float.POSITIVE_INFINITY
                var offset=shift.dx;var verticalOffset=0
                for(dy in -margin..margin)for(dx in -margin..margin){
                    var sum=0f;var used=0
                    val sx=shift.dx+dx
                    for(v in 2 until count step 6){
                        if(top+v+shift.dy+dy !in 0 until height)continue
                        for(x in x0+2 until x1 step 6){
                            if(x+sx !in 0 until width)continue
                            val p=(margin+v)*pitch+3*x
                            val base=luma(a,p)
                            if(base !in .01f.. .92f)continue
                            val other=luma(b,p+dy*pitch+3*sx)
                            if(other>=.98f)continue
                            sum+=abs(base-other*ratios[i]).coerceAtMost(.12f)
                            used++
                        }
                    }
                    if(used<9)continue
                    val cost=sum/used+.00065f*(abs(dx)+abs(dy))
                    if(cost<best){best=cost;offset=sx;verticalOffset=dy}
                }
                offsets[i][t]=offset;vertical[i][t]=verticalOffset
                confidence[i][t]=if(!best.isFinite()) .35f else ((.065f-best)/.04f).coerceIn(0f,1f)
            }
        }
        bandTop=top
    }

    override fun read(y:Int,row:FloatArray){
        require(y in 0 until height && row.size>=pitch)
        val top=y/tile*tile
        if(bandTop!=top)prepare(top)
        val start=(y-top+margin)*pitch
        val base=bands[reference]
        base.copyInto(row,0,start,start+pitch)
        for(t in 0 until cols){
            val x0=t*tile
            val x1=min(x0+tile,width)
            for(x in x0 until x1){
                val j=3*x
                val r=row[j];val g=row[j+1];val b=row[j+2]
                val peak=maxOf(r,g,b)
                val hdr=mode==StackMode.HDR
                val clipped=hdr && peak>.9f
                val initial=if(clipped)((1.02f-peak)*8f).coerceIn(.035f,1f) else 1f
                var rs=r*initial;var gs=g*initial;var bs=b*initial;var total=initial
                val threshold=.019f+.073f*sqrt(max(g,0f))
                for(i in 0 until n){
                    if(i==reference)continue
                    val dy=vertical[i][t]
                    val u=x+offsets[i][t]
                    if(u !in 0 until width || y+shifts[i].dy+dy !in 0 until height || confidence[i][t]==0f){
                        rejected++;continue
                    }
                    val p=start+dy*pitch+u*3
                    val band=bands[i]
                    val scale=ratios[i]
                    val other=maxOf(band[p],band[p+1],band[p+2])
                    if(other>=.985f || (clipped && scale<=1f)){rejected++;continue}
                    val rr=band[p]*scale;val gg=band[p+1]*scale;val bb=band[p+2]*scale
                    // A short exposure may legitimately contain detail above the base frame's clipping point.
                    val delta=if(clipped)maxOf(highlightError(r,rr),highlightError(g,gg),highlightError(b,bb))
                        else maxOf(abs(r-rr),abs(g-gg),abs(b-bb))
                    val w=(1f-delta/threshold).coerceAtLeast(0f)
                    if(w<=0){rejected++;continue}
                    val weight=w*confidence[i][t]*(if(hdr && !clipped)(1f/scale).coerceIn(.35f,2f) else 1f)
                    rs+=weight*rr;gs+=weight*gg;bs+=weight*bb;total+=weight
                    accepted++
                }
                row[j]=rs/total;row[j+1]=gs/total;row[j+2]=bs/total
            }
        }
    }
}
