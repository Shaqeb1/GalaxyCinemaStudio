package studio.galaxy.camera

import android.media.*
import android.os.SystemClock
import kotlinx.coroutines.*
import studio.galaxy.model.AudioRetiming
import studio.galaxy.model.ClipStretch
import java.io.File
import java.nio.ByteOrder
import kotlin.math.*

private const val AAC="audio/mp4a-latm"
private const val clockOriginUs=1_000_000L

/** Synchronous, back-pressured codec loop on the dedicated film render worker. */
private class ClipAacWriter(
    private val encoder:MediaCodec,private val mux:MediaMuxer,private val rate:Int,
    private val channels:Int,private val checkWork:()->Unit
){
    private val info=MediaCodec.BufferInfo()
    private var track=-1
    private var submitted=0L
    private var lastPts=-1L

    private fun drain(waitUs:Long):Boolean {
        val i=encoder.dequeueOutputBuffer(info,waitUs)
        if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
            check(track<0)
            val format=encoder.outputFormat
            check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE)==rate &&
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)==channels){"AAC encoder changed format"}
            track=mux.addTrack(format)
            mux.start()
        }
        if(i<0)return false
        try{
            val pts=info.presentationTimeUs-clockOriginUs
            // The AAC encoder may timestamp its priming packet before the first PCM.
            if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0 &&
                pts>=-2L && pts<submitted*1_000_000L/rate){
                check(track>=0 && pts.coerceAtLeast(0)>lastPts){"Invalid encoded audio clock"}
                lastPts=pts.coerceAtLeast(0)
                info.presentationTimeUs=lastPts
                mux.writeSampleData(track,checkNotNull(encoder.getOutputBuffer(i)),info)
            }
            return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
        }finally{encoder.releaseOutputBuffer(i,false)}
    }

    private fun acquire():Int {
        val limit=SystemClock.elapsedRealtime()+8000
        while(true){
            checkWork()
            check(SystemClock.elapsedRealtime()<limit){"AAC encoder stalled"}
            check(!drain(0)){"AAC ended early"}
            val index=encoder.dequeueInputBuffer(2000)
            if(index>=0)return index
        }
    }

    private fun time()=clockOriginUs+submitted*1_000_000L/rate

    fun write(block:ShortArray,frames:Int){
        var position=0
        while(position<frames){
            val i=acquire()
            val input=checkNotNull(encoder.getInputBuffer(i))
            input.clear()
            val count=min(input.remaining()/(2*channels),frames-position)
            check(count>0)
            input.order(ByteOrder.nativeOrder()).asShortBuffer().put(block,position*channels,count*channels)
            encoder.queueInputBuffer(i,0,count*channels*2,time(),0)
            position+=count
            submitted+=count
        }
    }

    fun finish(){
        encoder.queueInputBuffer(acquire(),0,0,time(),MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val limit=SystemClock.elapsedRealtime()+8000
        while(!drain(10000)){
            checkWork()
            check(SystemClock.elapsedRealtime()<limit){"AAC finalization stalled"}
        }
        check(lastPts>0 && abs(lastPts-(time()-clockOriginUs))<100000){"AAC duration mismatch"}
        mux.stop()
    }
}

internal suspend fun retimeClipAudio(
    source:File,target:File,anchors:LongArray,fps:Int,health:()->Unit
){
    val job=currentCoroutineContext()
    var nextHealth=0L
    fun checkWork(){
        job.ensureActive()
        val now=SystemClock.elapsedRealtime()
        if(now>=nextHealth){health();nextHealth=now+1000}
    }
    val extractor=MediaExtractor()
    var decoder:MediaCodec?=null
    var encoder:MediaCodec?=null
    var mux:MediaMuxer?=null
    try{
        extractor.setDataSource(source.path)
        val index=(0 until extractor.trackCount).single{extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)==AAC}
        val format=extractor.getTrackFormat(index)
        val rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        require(channels in 1..2){"Choose a mono or stereo clip"}
        val time=AudioRetiming(anchors,fps,rate)
        extractor.selectTrack(index)
        extractor.seekTo((time.startUs-200_000L).coerceAtLeast(0),MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val dec=MediaCodec.createDecoderByType(AAC)
        decoder=dec
        format.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
        dec.configure(format,null,null,0)
        dec.start()
        val enc=MediaCodec.createEncoderByType(AAC)
        encoder=enc
        val outputFormat=MediaFormat.createAudioFormat(AAC,rate,channels).apply{
            setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE,min(96000,rate*3)*channels)
        }
        enc.configure(outputFormat,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val audioMux=MediaMuxer(target.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        mux=audioMux
        val writer=ClipAacWriter(enc,audioMux,rate,channels,::checkWork)
        val stretch=ClipStretch(time,channels,writer::write)
        val samples=ShortArray(16384*channels)
        val info=MediaCodec.BufferInfo()
        var eos=false
        var verified=false
        var deadline=SystemClock.elapsedRealtime()+10000L
        while(true){
            checkWork()
            check(SystemClock.elapsedRealtime()<deadline){"AAC decoder stalled"}
            if(!eos){
                val i=dec.dequeueInputBuffer(3000)
                if(i>=0){
                    val pts=extractor.sampleTime
                    if(pts<0 || pts>=time.endUs+100000){
                        dec.queueInputBuffer(i,0,0,time.endUs+100000,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eos=true
                    }else{
                        val input=checkNotNull(dec.getInputBuffer(i))
                        check(extractor.sampleSize in 1L..input.capacity().toLong()){"Unsupported AAC packet"}
                        val bytes=extractor.readSampleData(input,0)
                        check(bytes>0)
                        dec.queueInputBuffer(i,0,bytes,pts,0)
                        extractor.advance()
                    }
                }
            }
            val i=dec.dequeueOutputBuffer(info,4000)
            if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                val pcm=dec.outputFormat
                check(pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE)==rate &&
                    pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT)==channels &&
                    pcm.getInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)==AudioFormat.ENCODING_PCM_16BIT){
                    "Unsupported decoded sound · choose muted export"
                }
                verified=true
            }
            if(i<0)continue
            try{
                if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                    check(verified && info.size<=samples.size*2 && info.size%(channels*2)==0){"Invalid decoded sound"}
                    val src=checkNotNull(dec.getOutputBuffer(i))
                    src.position(info.offset)
                    src.limit(info.offset+info.size)
                    src.order(ByteOrder.nativeOrder()).asShortBuffer().get(samples,0,info.size/2)
                    stretch.push(info.presentationTimeUs,samples,info.size/(channels*2))
                    deadline=SystemClock.elapsedRealtime()+10000L
                }
            }finally{dec.releaseOutputBuffer(i,false)}
            if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)break
        }
        stretch.finish()
        writer.finish()
    }finally{
        runCatching{mux?.release()}
        runCatching{encoder?.stop()}
        runCatching{encoder?.release()}
        runCatching{decoder?.stop()}
        runCatching{decoder?.release()}
        extractor.release()
    }
}
