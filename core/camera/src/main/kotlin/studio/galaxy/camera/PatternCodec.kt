package studio.galaxy.camera

import android.media.*
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.frameDifference

/** No microphone, file, extractor, camera or surface. Timestamps simulate fast capture. */
internal suspend fun patternCodec(fps:Int):JsonObject {
    val w=320;val h=192;val count=48
    val repeats=setOf(9,21,33)
    val mime=MediaFormat.MIMETYPE_VIDEO_AVC
    val format=MediaFormat.createVideoFormat(mime,w,h).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE,8_000_000)
        setInteger(MediaFormat.KEY_FRAME_RATE,fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
    }
    val packets=mutableListOf<Pair<Long,ByteArray>>()
    val info=MediaCodec.BufferInfo()
    val encoder=MediaCodec.createEncoderByType(mime)
    val encoderName=encoder.name
    var encoded:MediaFormat?=null
    var input=0
    val limit=SystemClock.elapsedRealtime()+15000
    suspend fun guard() {
        currentCoroutineContext().ensureActive()
        check(SystemClock.elapsedRealtime()<limit){"Codec deadline"}
    }
    try {
        encoder.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        while(true) {
            guard()
            val i=if(input<=count) encoder.dequeueInputBuffer(2000) else -1
            if(i>=0) {
                val pts=input*1000000L/fps
                if(input==count) encoder.queueInputBuffer(i,0,0,pts,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                else {
                    val img=checkNotNull(encoder.getInputImage(i)){"Missing YUV input"}
                    val tick=if(input in repeats) input-1 else input
                    for((k,p) in img.planes.withIndex()) {
                        val buf=p.buffer
                        val scale=if(k==0)1 else 2
                        for(y in 0 until h/scale) for(x in 0 until w/scale) {
                            val v=if(k!=0)128 else if(((x+5*tick)/24+y/24)%2==0) 32 else 220
                            buf.put(y*p.rowStride+x*p.pixelStride,v.toByte())
                        }
                    }
                    encoder.queueInputBuffer(i,0,w*h*3/2,pts,0)
                }
                input++
            }
            val o=encoder.dequeueOutputBuffer(info,2000)
            if(o==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) encoded=encoder.outputFormat
            if(o>=0) {
                if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                    val blob=ByteArray(info.size)
                    checkNotNull(encoder.getOutputBuffer(o)).get(blob)
                    packets+=info.presentationTimeUs to blob
                }
                encoder.releaseOutputBuffer(o,false)
                if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0) break
            }
        }
    } finally {encoder.release()}
    val config=checkNotNull(encoded)
    config.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
    val decoder=MediaCodec.createDecoderByType(mime)
    val decoderName=decoder.name
    val detected=mutableListOf<Int>()
    val timestamps=mutableListOf<Long>()
    var previous:IntArray?=null
    input=0
    try {
        decoder.configure(config,null,null,0);decoder.start()
        while(true) {
            guard()
            val i=if(input<=packets.size) decoder.dequeueInputBuffer(2000) else -1
            if(i>=0) {
                if(input==packets.size) decoder.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                else {
                    val (pts,data)=packets[input]
                    checkNotNull(decoder.getInputBuffer(i)).put(data)
                    decoder.queueInputBuffer(i,0,data.size,pts,0)
                }
                input++
            }
            val o=decoder.dequeueOutputBuffer(info,2000)
            if(o>=0) {
                if(info.size>0) {
                    val image=checkNotNull(decoder.getOutputImage(o)){"Missing YUV output"}
                    val p=image.planes[0];val src=p.buffer;val crop=image.cropRect
                    val y=IntArray(w*h/16) { k->
                        val row=crop.top+4*(k/(w/4));val col=crop.left+4*(k%(w/4))
                        src.get(row*p.rowStride+col*p.pixelStride).toInt() and 255
                    }
                    previous?.let {if(frameDifference(it,y)<2.0) detected+=timestamps.size}
                    previous=y;timestamps+=info.presentationTimeUs
                }
                decoder.releaseOutputBuffer(o,false)
                if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0) break
            }
        }
    } finally {decoder.release()}
    val timeOk=timestamps.size==count && timestamps.indices.all { kotlin.math.abs(timestamps[it]-it*1000000L/fps)<=1L }
    return checkResult("AVC · $fps fps timeline",timeOk && detected==repeats.toList(),
        "${timestamps.size} decoded · repeats ${detected.joinToString()}") {
        put("encoder",encoderName);put("decoder",decoderName);put("frames",timestamps.size)
        put("timestampsMatch",timeOk);put("requestedFps",fps)
        put("expectedRepeats",JsonArray(repeats.map {JsonPrimitive(it)}))
        put("detectedRepeats",JsonArray(detected.map {JsonPrimitive(it)}))
    }
}
