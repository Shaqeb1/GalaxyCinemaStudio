package studio.galaxy.camera

import android.content.Context
import android.media.*
import android.os.*
import android.view.Surface
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

private val playbackSlot=Mutex()

/** Video-only monitoring. Decode at most one pending SurfaceTexture frame, and discard
 * overdue pictures rather than building a queue. The editor pauses when the recipe changes. */
suspend fun playClip(ctx:Context,source:JsonObject,surface:Surface,cut:Cut,look:Int,strength:Int,
                     lut:String?,film:Film,position:Float,warps:Array<Warp>?,progress:(Float)->Unit):Int =
    playbackSlot.withLock {
        require(editableClip(source)!=null)
        val meta=source.getValue("file").jsonObject
        val total=meta.getValue("frames").jsonPrimitive.int
        val fps=source["fpsTarget"]?.jsonPrimitive?.intOrNull?:30
        require(total in 1..150000 && (cut.roll==0 || warps?.size==total))
        val frame=cut.framing(meta.getValue("height").jsonPrimitive.int,source.getValue("rotation").jsonPrimitive.int)
        val plan=GpuPlan("playback",frame.baseHeight,if(look==0 && !film.enabled)Master.CLEAN else Master.GRADED,
            look=look,strength=if(look==0)0 else strength,fps=fps,film=film,lut=if(look==4)lut else null)
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { thread->
            withContext(thread){
                val name=source.getValue("clip").jsonPrimitive.content
                val original=checkNotNull(reviewMovie(ctx,name)?:studioFile(ctx,name)){"Original unavailable"}
                val extractor=MediaExtractor()
                var decoder:MediaCodec?=null
                var target:Surface?=null
                val gl=RecordingGl(ctx,plan,frame.rotation,clip=frame)
                try{
                    extractor.setDataSource(original.absolutePath)
                    val index=(0 until extractor.trackCount).single{
                        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) in listOf("video/avc","video/hevc")
                    }
                    val format=extractor.getTrackFormat(index)
                    check(format.getInteger(MediaFormat.KEY_HEIGHT)==frame.sourceHeight &&
                        format.getInteger(MediaFormat.KEY_WIDTH)==frame.sourceHeight*16/9 &&
                        format.getInteger(MediaFormat.KEY_ROTATION,0)==frame.sourceRotation)
                    format.setInteger(MediaFormat.KEY_ROTATION,0)
                    extractor.selectTrack(index)
                    // Sample timestamps only. A preceding sync sample may include unkept B-frames.
                    val stamps=LongArray(total)
                    for(i in stamps.indices){
                        ensureActive()
                        stamps[i]=extractor.sampleTime
                        check(extractor.advance()==(i<total-1)){"Source frame count changed"}
                    }
                    val timeline=ClipTimeline(stamps,cut,fps,position)
                    extractor.seekTo(timeline.seekUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    val texture=checkNotNull(gl.open(surface,null))
                    val signal=Semaphore(0)
                    texture.setOnFrameAvailableListener({signal.release()},Handler(Looper.getMainLooper()))
                    val input=Surface(texture)
                    target=input
                    val codec=MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
                    decoder=codec
                    codec.configure(format,input,null,0)
                    codec.start()
                    val info=MediaCodec.BufferInfo()
                    var exhausted=false
                    var origin=0L
                    var drawn=0
                    var last=-1
                    var deadline=SystemClock.elapsedRealtime()+10000
                    while(true){
                        ensureActive()
                        check(surface.isValid && SystemClock.elapsedRealtime()<deadline){"Playback stalled"}
                        if(!exhausted){
                            val slot=codec.dequeueInputBuffer(2000)
                            if(slot>=0){
                                val buffer=checkNotNull(codec.getInputBuffer(slot))
                                val size=extractor.readSampleData(buffer,0)
                                if(size<0){
                                    codec.queueInputBuffer(slot,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    exhausted=true
                                }else{
                                    codec.queueInputBuffer(slot,0,size,extractor.sampleTime,0)
                                    extractor.advance()
                                }
                            }
                        }
                        val slot=codec.dequeueOutputBuffer(info,5000)
                        if(slot<0)continue
                        val image=info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0
                        val i=if(image)timeline.index(info.presentationTimeUs) else -1
                        if(image){
                            check(i>last){"Unexpected video timestamp"}
                            last=i
                            deadline=SystemClock.elapsedRealtime()+10000
                        }
                        val kept=timeline.keep(i)
                        val due=if(kept)origin+timeline.elapsedNs(i) else 0L
                        val draw=kept && (drawn==0 || i+cut.speed>=timeline.end || System.nanoTime()-due<1_000_000_000L/fps)
                        codec.releaseOutputBuffer(slot,draw)
                        if(draw){
                            while(!signal.tryAcquire(60,TimeUnit.MILLISECONDS)){
                                ensureActive()
                                check(surface.isValid && SystemClock.elapsedRealtime()<deadline){"Frame unavailable"}
                            }
                            gl.latch()
                            gl.frameClip(warps?.get(i),cut.roll)
                            if(drawn==0)origin=System.nanoTime() else{
                                val wait=(due-System.nanoTime())/1_000_000
                                if(wait>0)delay(wait)
                            }
                            ensureActive()
                            gl.showClip(timeline.outputNs(i))
                            drawn++
                            progress(timeline.fraction(i))
                        }
                        if(i>=timeline.end-1 || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0)break
                    }
                    check(drawn>0 && last>=timeline.end-cut.speed){"Incomplete playback"}
                    drawn
                }finally{
                    runCatching{decoder?.stop()}
                    runCatching{decoder?.release()}
                    target?.release()
                    extractor.release()
                    gl.close()
                }
            }
        }
    }
