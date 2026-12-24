package studio.galaxy.model

import kotlin.math.*

/**
 * sourceUs holds the source PTS of each retained picture and the exclusive trim end.
 * The encoder spaces pictures uniformly. Interpolate between the actual source anchors
 * so 29.97 camera frames and small variations in cadence don't accrue sync drift.
 */
class AudioRetiming(private val sourceUs:LongArray,private val fps:Int,val sampleRate:Int){
    init {
        require(fps==24 || fps==30)
        require(sampleRate in 8000..96000 && sourceUs.size in 2..150001 && sourceUs.first()>=0)
        for(i in 1..sourceUs.lastIndex)require(sourceUs[i]>sourceUs[i-1])
        require(sourceUs.last()-sourceUs.first()<=3_601_000_000L)
    }
    val startUs=sourceUs.first()
    val endUs=sourceUs.last()
    val inputFrames=frameAt(endUs)
    val outputFrames=((sourceUs.lastIndex.toLong()*sampleRate+fps/2)/fps).toInt()
    fun frameAt(ptsUs:Long)=((ptsUs-startUs)*sampleRate/1e6).roundToInt()
    fun sourceFrame(output:Int):Int{
        val position=output.toLong()*fps
        val i=(position/sampleRate).toInt()
        if(i>=sourceUs.lastIndex)return inputFrames
        val offset=(sourceUs[i+1]-sourceUs[i])*(position%sampleRate)/sampleRate
        return frameAt(sourceUs[i]+offset)
    }
}

/**
 * Streaming waveform-similarity overlap-add. Each 20 ms hop copies PCM at its
 * original rate. The two channels share one alignment decision. Reuse buffers,
 * including the output block, which the caller must consume synchronously.
 */
class ClipStretch(private val time:AudioRetiming,private val channels:Int,
                  private val write:(ShortArray,Int)->Unit){
    init { require(channels in 1..2) }
    private val hop=time.sampleRate/50
    private val radius=hop/2
    private val capacity=4*hop
    private val pcm=ShortArray(capacity*channels)
    private val tail=ShortArray(hop*channels)
    private val block=ShortArray(hop*channels)
    private var origin=0
    private var filled=0
    private var output=0
    private var input=0
    private var done=false

    private fun align(target:Int):Int {
        if(output==0)return target
        val lo=max(0,target-radius)
        val hi=min(filled-2*hop,target+radius)
        var best=target
        var score=-Double.MAX_VALUE
        // Coarse search using decimated correlation, then refine to individual frames.
        val step=max(1,time.sampleRate/6000)
        fun probe(candidate:Int){
            var dot=0.0
            var norm=1.0
            var i=0
            while(i<hop){
                for(c in 0 until channels){
                    val value=pcm[(i+candidate)*channels+c].toDouble()
                    dot+=value*tail[i*channels+c]
                    norm+=value*value
                }
                i+=step
            }
            val s=dot/sqrt(norm)
            if(s>score || s==score && abs(candidate-target)<abs(best-target)){
                score=s
                best=candidate
            }
        }
        probe(target)
        for(k in lo..hi step step)probe(k)
        val centre=best
        for(k in max(lo,centre-step)..min(hi,centre+step))probe(k)
        return best
    }

    private fun drain(final:Boolean){
        while(output<time.outputFrames){
            val required=time.sourceFrame(output)
            // Discard only the part before the next search window.
            val discard=(required-radius-origin).coerceIn(0,filled)
            if(discard>0){
                pcm.copyInto(pcm,0,discard*channels,filled*channels)
                origin+=discard
                filled-=discard
            }
            val target=required-origin
            if(!final && filled<target+radius+2*hop)return
            if(final && filled<target+2*hop){
                // Tail padding participates in overlap only, never extends output duration.
                val n=target+2*hop
                check(n<=capacity)
                pcm.fill(0,filled*channels,n*channels)
                filled=n
            }
            val start=align(target)*channels
            val frames=min(hop,time.outputFrames-output)
            for(i in 0 until frames){
                val weight=if(output==0)1f else (i+1f)/hop
                for(c in 0 until channels){
                    val j=i*channels+c
                    block[j]=(tail[j]+(pcm[start+j]-tail[j])*weight).roundToInt().toShort()
                }
            }
            pcm.copyInto(tail,0,start+tail.size,start+2*tail.size)
            write(block,frames)
            output+=frames
        }
    }

    private fun append(data:ShortArray?,offset:Int,length:Int){
        var consumed=0
        while(consumed<length && output<time.outputFrames){
            val n=min(capacity-filled,length-consumed)
            check(n>0)
            if(data==null)pcm.fill(0,filled*channels,(filled+n)*channels)
            else data.copyInto(pcm,filled*channels,(offset+consumed)*channels,(offset+consumed+n)*channels)
            filled+=n
            consumed+=n
            drain(false)
        }
        input+=length
    }

    fun push(ptsUs:Long,data:ShortArray,frames:Int){
        require(!done && frames in 0..data.size/channels)
        val start=time.frameAt(ptsUs)
        if(start>=time.inputFrames || start.toLong()+frames<=input)return
        val gap=start-input
        check(gap<=time.sampleRate*3/10){"Audio discontinuity · export muted or adjust trim"}
        if(gap>0)append(null,0,gap)
        val skip=input-start
        append(data,skip,min(frames-skip,time.inputFrames-input))
    }

    fun finish(){
        check(!done && input>0 && time.inputFrames-input<=time.sampleRate/10){"Audio ends before video"}
        done=true
        append(null,0,time.inputFrames-input)
        drain(true)
        check(output==time.outputFrames)
    }
}
