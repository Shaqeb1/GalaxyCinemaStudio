package studio.galaxy.camera

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.nio.ByteOrder
import java.time.Instant
import java.util.concurrent.Executors
import kotlin.math.*

internal fun checkResult(name:String,ok:Boolean,detail:String,body:JsonObjectBuilder.()->Unit={}):JsonObject=buildJsonObject {
    put("test",name);put("passed",ok);put("summary",detail);body()
}

private fun rawCheck():JsonObject {
    val data=RawPlane.fixture()
    val a=RawPlane.decode(data)
    val other=RawPlane.decode(RawPlane.fixture(ByteOrder.BIG_ENDIAN))
    val rejected=runCatching {RawPlane.decode(data.copyOf(data.size-1))}.isFailure
    val image=a.preview()
    val expected=intArrayOf(gray(0),rgb(255,0,0),gray(128),gray(255))
    val ok=image.indices.all { image[it]==expected[it%64/16] } && a.samples.contentEquals(other.samples) && rejected
    return checkResult("RAW · RGGB",ok,"${a.samples.size} sites · black ${a.black} · white ${a.white}") {
        put("samples",a.samples.size);put("black",a.black);put("white",a.white);put("truncatedRejected",rejected)
    }
}

private fun scopes():JsonObject {
    val ramp=IntArray(256*32){gray(it%256)}
    val s=Signal(256,32,ramp)
    val before=ramp.clone()
    val monitor=s.overlay(ramp,true,true)
    val bins=s.histogram.all{it==32} && s.wave.indices.all {s.wave[it]==if(it%128/2==it/128)64 else 0}
    val ok=bins && s.hot==416 && s.edges==0 && ramp.contentEquals(before) && !monitor.contentEquals(ramp)
    return checkResult("Luma · waveform · zebra",ok,"256 codes · ${s.hot} sites at 95% or higher") {
        put("waveAndBinsMatch",bins);put("overThreshold",s.hot);put("sourceUnchanged",before.contentEquals(ramp))
    }
}
private fun peaking():JsonObject {
    val step=Signal(128,64,IntArray(128*64){gray(if(it%128<64) 0 else 255)})
    val blur=Signal(128,64,IntArray(128*64){gray(((it%128-56)*16).coerceIn(0,255))})
    return checkResult("Focus peaking",step.edges==124 && blur.edges==0,"${step.edges} sharp · ${blur.edges} soft edge pixels") {
        put("sharpEdges",step.edges);put("softEdges",blur.edges)
    }
}
private fun motion():JsonObject {
    val random=java.util.Random(37)
    val source=IntArray(96*64){random.nextInt(256)}
    val steps=listOf(3 to -2,-5 to 4,0 to 0,2 to 5,-3 to -4)
    val shifts=steps.map { (dx,dy)->
        val moved=IntArray(source.size){i->source[((i/96-dy+64)%64)*96+(i%96-dx+96)%96]}
        estimateShift(source,moved,96,64)
    }
    val ambiguous=estimateShift(IntArray(1024),IntArray(1024),32,32).margin==0.0
    val hits=shifts.indices.count {i-> val s=shifts[i]; (s.x to s.y)==steps[i] && s.error==0.0 && s.margin>0.0 }
    return checkResult("Stabilization · motion estimate",hits==5 && ambiguous,"$hits / 5 shifts · flat field confidence ${if(ambiguous) "zero" else "unexpected"}") {
        put("correctTranslations",hits);put("flatFieldAmbiguous",ambiguous)
        put("maxAlignedMeanError",shifts.maxOf{it.error})
    }
}

private fun gpuChecks():List<JsonObject> = CinemaGpu(1024,8).use { gpu->
    gpu.open()
    val random=java.util.Random(112)
    val pixels=IntArray(8192){if(it<1024) gray(it/4) else rgb(random.nextInt(256),random.nextInt(256),random.nextInt(256))}
    val checks=mutableListOf<JsonObject>()
    for(kind in 0..2) {
        val cube=Cube.fixture(kind)
        gpu.upload(cube)
        val actual=gpu.render(pixels)
        var error=0
        for(i in pixels.indices) {
            val v=pixels[i]
            val ref=cube.sample(((v shr 16) and 255)/255f,((v shr 8) and 255)/255f,(v and 255)/255f)
            for(k in 0..2) error=max(error,abs((ref[k]*255).roundToInt()-((actual[i] shr (16-8*k)) and 255)))
        }
        val bypass=gpu.render(pixels,0f).contentEquals(pixels)
        val name=listOf("Identity","R ↔ B","Warm")[kind]
        checks+=checkResult("GPU LUT · $name",error<=1 && bypass,"$error / 255 max error · 17³ lattice") {
            put("maxCodeError",error);put("samples",pixels.size);put("bypassExact",bypass);put("renderer",gpu.renderer)
        }
    }
    val ramp=gpu.render(pixels,ramp=true)
    val codes=IntArray(1024){ramp[it] and 255}
    val err=codes.indices.maxOf{abs(codes[it]-(hlgPreview(it/1023.0)*255).roundToInt())}
    val ordered=(1..1023).all{codes[it]>=codes[it-1]}
    checks+=checkResult("HLG → SDR · neutral ramp",err<=1 && ordered && codes.first()==0 && codes.last()==255,
        "1,024 input codes · $err / 255 max error"){
        put("maxCodeError",err);put("monotonic",ordered);put("uniqueOutputCodes",codes.distinct().size)
        put("transfer","HLG inverse OETF / shoulder / sRGB")
    }
    checks
}

private suspend fun loadCheck(context:Context,progress:(String)->Unit):JsonObject {
    val thermal=context.getSystemService(PowerManager::class.java)
    val samples=mutableListOf<JsonObject>()
    val w=640;val h=360
    val target=30
    val frames=List(8){chart(w,h,it*80)}
    val times=mutableListOf<Long>()
    var last=-5
    var heat=false
    var diff=0
    val elapsed=CinemaGpu(w,h).use { gpu->
        gpu.open();gpu.upload(Cube.fixture(0))
        val start=SystemClock.elapsedRealtimeNanos()
        while(true) {
            currentCoroutineContext().ensureActive()
            val now=SystemClock.elapsedRealtimeNanos()
            val sec=((now-start)/1_000_000_000L).toInt()
            if(sec-last>=5) {
                last=sec
                val status=thermal.currentThermalStatus
                samples+=buildJsonObject {
                    put("elapsedSec",sec);put("frames",times.size);put("thermal",status)
                    put("heapBytes",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())
                    put("nativeBytes",android.os.Debug.getNativeHeapAllocatedSize())
                }
                progress("GPU loop · $sec / 60 s · ${times.size} frames")
                heat=status>=PowerManager.THERMAL_STATUS_SEVERE
            }
            if(sec>=60 || heat) break
            val input=frames[times.size%frames.size]
            if(!gpu.render(input).contentEquals(input)) diff++
            times+=(SystemClock.elapsedRealtimeNanos()-now)/1000
            val remaining=(start+times.size*1_000_000_000L/target-SystemClock.elapsedRealtimeNanos())/1_000_000
            if(remaining>0) delay(remaining)
        }
        (SystemClock.elapsedRealtimeNanos()-start)/1e9
    }
    val p95=times.sorted().let {it.getOrNull((it.size*.95).toInt())?:0L}
    return checkResult("GPU endurance · 640 × 360",!heat && diff==0 && times.size>=1764 && p95<=33333,
        "${times.size} frames · p95 ${p95/1000.0} ms · $diff mismatches") {
        put("frames",times.size);put("elapsedSeconds",elapsed);put("p95RenderUs",p95);put("thermalStop",heat)
        put("mismatchedFrames",diff);put("timeline",JsonArray(samples))
    }
}

suspend fun cinemaChecks(context:Context,soak:Boolean,progress:(String)->Unit):JsonObject {
    val started=Instant.now().toString()
    val checks=mutableListOf<JsonObject>()
    val worker=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    try {
        withContext(worker) {
            suspend fun stage(name:String,block:suspend ()->List<JsonObject>) {
                ensureActive();progress(name)
                try { checks+=block() }
                catch(e:CancellationException){throw e}
                catch(e:Exception){checks+=checkResult(name,false,"${e.javaClass.simpleName} · ${e.message.orEmpty().take(120)}")}
            }
            if(soak) stage("Preparing graphics loop"){listOf(loadCheck(context,progress))}
            else {
                stage("Decoding synthetic RAW"){listOf(rawCheck())}
                stage("Checking monitor overlays"){listOf(scopes(),peaking(),motion())}
                stage("Comparing CPU and GPU"){gpuChecks()}
                for(fps in listOf(120,240)) stage("AVC · $fps fps timeline"){listOf(patternCodec(fps))}
            }
        }
    } finally { worker.close() }
    return buildJsonObject {
        put("appVersion","1.1.0-rc10");put("startedUtc",started);put("finishedUtc",Instant.now().toString())
        put("source","SYNTHETIC");put("mode",if(soak)"GPU_LOOP" else "PATTERNS")
        put("checks",JsonArray(checks));put("passed",checks.size==(if(soak)1 else 10) && checks.all {it["passed"]==JsonPrimitive(true)})
    }
}
