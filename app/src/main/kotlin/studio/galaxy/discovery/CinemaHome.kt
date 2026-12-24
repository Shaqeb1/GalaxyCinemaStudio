package studio.galaxy.discovery

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.util.AtomicFile
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.camera.*
import studio.galaxy.model.Report
import java.io.File
import java.util.Locale
import kotlin.math.*

private fun JsonObject.str(name:String)=this[name]?.jsonPrimitive?.content.orEmpty()
private fun JsonObject.ok()=this["passed"]==JsonPrimitive(true)

@Composable internal fun CinemaHome(activity:MainActivity,report:Report?,ready:Boolean,hardware:()->Unit) {
    val scope=rememberCoroutineScope()
    val cache=remember {AtomicFile(File(activity.filesDir,"cinema.json"))}
    var entries by remember { mutableStateOf(listOf<JsonObject>()) }
    var loaded by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var mode by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var frame by remember {mutableStateOf<MonitorFrame?>(null)}
    var options by remember {mutableStateOf(MonitorSettings())}
    var confirm by remember {mutableStateOf<String?>(null)}
    val active=job!=null
    val monitoring=mode=="CHART" || mode=="REAR"
    val rear=report?.cameras.orEmpty().filter {it.str("facing")=="Rear" && it.str("publicId")=="true"}
    LaunchedEffect(Unit) {
        entries=withContext(Dispatchers.IO) {
            runCatching {Json.parseToJsonElement(cache.readFully().decodeToString()).jsonObject.getValue("runs").jsonArray.map {it.jsonObject}}.getOrDefault(emptyList())
        }
        loaded=true
    }
    DisposableEffect(activity) {
        val observer=LifecycleEventObserver { _,event->
            if(event==Lifecycle.Event.ON_STOP){job?.cancel();confirm=null}
        }
        activity.lifecycle.addObserver(observer)
        onDispose {activity.lifecycle.removeObserver(observer);job?.cancel()}
    }
    BackHandler(enabled=active){job?.cancel()}
    fun start(action:String,id:String?=null) {
        if(job!=null || !loaded || !ready) return
        if(action=="REAR" && (id==null || rear.none {it.str("id")==id} ||
                activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)) {
            status="Scan and grant camera access in Hardware first."
            return
        }
        mode=action;status="Preparing…"
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val task=scope.launch(start=CoroutineStart.LAZY) {
            try {
                if(action=="CHART" || action=="REAR") {
                    monitorFrames(activity,activity,if(action=="REAR")id else null,{options}) {frame=it}
                } else {
                    val result=cinemaChecks(activity,action=="GPU_LOOP"){msg->status=msg}
                    entries=(entries+result).takeLast(20)
                    val data=buildJsonObject {
                        put("schemaVersion",1);put("model",Build.MODEL);put("api",Build.VERSION.SDK_INT)
                        put("runs",JsonArray(entries))
                    }
                    withContext(Dispatchers.IO+NonCancellable) {
                        val stream=cache.startWrite()
                        try {stream.write(data.toString().encodeToByteArray());cache.finishWrite(stream)}
                        catch(e:Exception){cache.failWrite(stream);throw e}
                    }
                    val rows=result.getValue("checks").jsonArray
                    status="${rows.count{it.jsonObject.ok()}} / ${rows.size} passed · saved on device"
                }
            } catch(e:CancellationException){status="Stopped"}
            catch(e:Exception){status="${e.javaClass.simpleName} · ${e.message.orEmpty().take(100)}"}
            finally {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                mode="";frame=null;job=null
            }
        }
        job=task;task.start()
    }

    StudioTheme {
        StudioSurface {
            if(monitoring) {
                Column(Modifier.safeDrawingPadding().padding(horizontal=16.dp,vertical=8.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Label(if(mode=="CHART")"GENERATED  /  SDR" else "REAR  /  PREVIEW")
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick={job?.cancel()}){Text("Close monitor")}
                    }
                    frame?.let { f-> Monitor(f,options) {options=it} } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Label("DIAGNOSTICS")
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick=hardware,enabled=!active && ready){Text("Hardware")}
                }
                PageTitle("Image quality","Test patterns")
                Block {
                    Heading("Test patterns","SYNTHETIC")
                    val bars=remember {listOf(0xffebebeb,0xffdbce50,0xff42c5c8,0xff43bb6c,0xffc65ba3,0xffd9504c,0xff4560c6,0xff080b12)}
                    Canvas(Modifier.fillMaxWidth().height(47.dp)) {
                        val w=size.width/8f
                        bars.forEachIndexed {i,c->drawRect(Color(c),Offset(w*i,0f),Size(w+1,size.height*.72f))}
                        drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Black,Color.White)),Offset(0f,size.height*.78f),Size(size.width,size.height*.22f))
                    }
                    Caption("Generated inputs only. No camera, microphone or saved media access.")
                    if(active) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        OutlinedButton(onClick={job?.cancel()}){Text("Stop test")}
                    } else {
                        Button(onClick={start("PATTERNS")},enabled=loaded && ready,shape=rounded,modifier=Modifier.fillMaxWidth()){
                            Text("Run 10 pattern checks")
                        }
                        OutlinedButton(onClick={start("CHART")},enabled=loaded && ready,shape=rounded,modifier=Modifier.fillMaxWidth()){
                            Text("Open pattern monitor")
                        }
                        TextButton(onClick={start("GPU_LOOP")},enabled=loaded && ready){Text("Run 60 s GPU loop")}
                    }
                    if(status.isNotEmpty()) Caption(status,signalColor)
                }
                val runs=entries.asReversed().distinctBy {it.str("mode")}
                for(run in runs) {
                    val checks=run.getValue("checks").jsonArray.map {it.jsonObject}
                    Block {
                        Heading(if(run.str("mode")=="PATTERNS")"Pattern results" else "GPU loop","${checks.count{it.ok()}} / ${checks.size}")
                        Caption(run.str("startedUtc").take(19).replace('T',' ')+" UTC  ·  synthetic")
                        checks.forEach {check->
                            HorizontalDivider(color=edge)
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text(check.str("test"),Modifier.weight(1f),fontSize=15.sp,fontWeight=FontWeight.Medium)
                                if(check.ok()) Label("PASS") else Label("REVIEW",red)
                            }
                            Caption(check.str("summary"))
                        }
                    }
                }
                Block {
                    Heading("Rear monitor","OPTIONAL")
                    Caption("Separate live preview. Requires confirmation and camera access. No recording or audio.")
                    for(c in rear) OutlinedButton(onClick={confirm=c.str("id")},enabled=loaded && ready && !active) {
                        Text("Rear ${c.str("id")} · preview")
                    }
                    if(rear.isEmpty()) Caption("Scan in Hardware to list available cameras.")
                }
                Caption("Pattern tests check calculations and codec behaviour. Camera performance and HDR display quality require separate tests.")
            }
        }
        confirm?.let {id->
            StudioPrompt(onDismissRequest={confirm=null},title={Text("Use rear camera $id?")},
                text={Text("This opens a live SDR monitor. No media will be saved. Aim at a non-sensitive scene.")},
                confirmButton={TextButton(onClick={confirm=null;start("REAR",id)}){Text("Open camera")}},
                dismissButton={TextButton(onClick={confirm=null}){Text("Cancel")}})
        }
    }
}

@Composable internal fun Monitor(f:MonitorFrame,s:MonitorSettings,limits:ControlLimits?=null,update:(MonitorSettings)->Unit) {
    val signal=f.signal
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Image(f.image.asImageBitmap(),"Monitor image",Modifier.fillMaxWidth().heightIn(max=310.dp).aspectRatio(signal.w.toFloat()/signal.h))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Label("Y′   /   FULL RANGE")
            Caption(String.format(Locale.US,"%.1f%% hot  ·  %.1f ms",100.0*signal.hot/signal.y.size,f.ms))
        }
        Canvas(Modifier.fillMaxWidth().height(82.dp).background(panel,rounded)) {
            val w=size.width*.48f;val h=size.height
            for(i in 1..3) drawLine(muted.copy(alpha=.16f),Offset(0f,h*i/4),Offset(size.width,h*i/4))
            val high=max(1,signal.histogram.max())
            val dx=w/256
            signal.histogram.forEachIndexed {i,v->
                val end=h*(1-sqrt(v.toFloat()/high))
                drawLine(if(i>=s.threshold)red else signalColor,Offset(i*dx,h),Offset(i*dx,end),dx)
            }
            signal.wave.forEachIndexed {i,v->if(v>0)drawRect(signalColor.copy(alpha=min(1f,.3f+v/30f)),
                Offset(size.width-w+(i%128)*w/128,(63-i/128)*h/64),Size(w/128+0.4f,h/64+0.4f))}
        }
        Caption("Histogram  ·  Waveform      /      Source before LUT")
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Choice("Zebras",s.zebra){update(s.copy(zebra=!s.zebra))}
            Choice("Peaking",s.peak){update(s.copy(peak=!s.peak))}
            Choice(if(s.threshold==255)"100%" else "95%",s.threshold==255){update(s.copy(threshold=if(s.threshold==255)243 else 255))}
            Choice("Fine edges",s.edge==48){update(s.copy(edge=if(s.edge==48)96 else 48))}
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("Identity","R ↔ B","Warm").forEachIndexed {i,label->
                Choice(label,s.grade==i){update(s.copy(grade=i))}
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Switch(s.split,{update(s.copy(split=it))})
            Spacer(Modifier.width(10.dp))
            Caption("Split · source left / LUT right")
        }
        if(limits!=null) LiveDials(limits,s.dial) {update(s.copy(dial=it))}
        Caption("LUT strength · ${(s.strength*100).roundToInt()}%   /   Preview only")
        ArcDial("LUT strength",s.strength,0f,1f,.01f,"${(100*s.strength).roundToInt()}%",1f){update(s.copy(strength=it))}
        Caption("Edges indicate local contrast. Exposure uses full-range SDR luma. The waveform shows signal level by image column.")
    }
}
