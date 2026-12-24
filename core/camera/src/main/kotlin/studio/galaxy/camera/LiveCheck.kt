package studio.galaxy.camera

import android.content.Context
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.Locale

suspend fun checkLive(context:Context,owner:LifecycleOwner,id:String,show:(MonitorFrame,String)->Unit):JsonObject {
    val limits=ControlLimits(context,id)
    require(limits.supported){"Manual sensor unavailable"}
    val targets=listOf(Dial(),Dial(true),Dial(true,400,200,minOf(4f,limits.focusMax*.7f),true),Dial())
    val names=listOf("Auto","ISO 100 · 1/100","ISO 400 · 1/200","Auto restore")
    var step=0
    var count=0
    val samples=mutableListOf<JsonObject>()
    val times=mutableListOf<Double>()
    val matches=mutableListOf<Boolean>()
    var matched=0
    var total=0
    var received=0
    var first=0L;var last=0L
    var settings=MonitorSettings(peak=true)
    val completed=withTimeoutOrNull(35000) {
        monitorFrames(context,owner,id,{settings},{step>=targets.size}) {f->
            val d=targets[step]
            show(f,"${step+1} / 4    ${names[step]}")
            total++
            val r=f.reading
            if(r!=null) {
                if(received==0) first=r.stamp
                last=r.stamp;received++
            }
            count++
            val ok=r!=null && limits.matches(d,r)
            matched=if(ok)matched+1 else 0
            times+=f.ms
            if((count>=26 && matched>=6) || count>=65) {
                val s=f.signal
                val success=matched>=6
                matches+=success
                val median=s.histogram.let { hist->var n=0;hist.indexOfFirst { n+=it;n>=s.y.size/2 }}
                samples+=buildJsonObject {
                    put("stage",names[step]);put("requested",limits.requested(d));put("matched",success)
                    put("matchedRun",matched);put("frames",count)
                    put("width",s.w);put("height",s.h);put("medianY",median)
                    put("zebraPercent",100.0*s.hot/s.y.size);put("peakingPercent",100.0*s.edges/s.y.size)
                    put("blueMeanAbsDelta",f.gradeDelta);put("grade",if(settings.grade==2)"Warm split" else "Identity")
                    if(r!=null){
                        put("iso",r.iso);put("shutterNs",r.ns);put("diopters",r.focus);put("red",r.red);put("blue",r.blue)
                        put("awbLock",r.lock);put("ae",r.ae);put("af",r.af);put("awb",r.awb)
                        put("rollingShutterNs",r.skew);put("ois",r.ois);put("eis",r.eis)
                    }
                }
                step++;count=0;matched=0
                if(step<targets.size)settings=settings.copy(dial=targets[step],grade=if(step in 1..2)2 else 0,split=step in 1..2)
            }
        }
        true
    }==true
    val p95=times.sorted().getOrNull((times.size*.95).toInt())?:0.0
    val hz=if(last>first)(received-1)*1e9/(last-first) else 0.0
    return checkResult("Rear $id · live",completed && matches.size==4 && matches.all{it},
        "${matches.count{it}} / 4 matched · ${String.format(Locale.US,"%.1f",hz)} paired fps") {
        put("cameraId",id);put("frames",total);put("paired",received);put("monitorHz",hz)
        put("p95ProcessMs",p95);put("stages",JsonArray(samples));put("completed",completed)
        put("focusAdjustable",limits.focusMax>0);put("manualGains",limits.gains)
    }
}
