package studio.galaxy.discovery

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.util.AtomicFile
import android.view.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import java.io.File
import java.time.Instant
import kotlin.math.roundToInt

@Composable internal fun LiveDials(limits:ControlLimits,d:Dial,update:(Dial)->Unit) {
    if(!limits.supported){Caption("Auto exposure only");return}
    Row(verticalAlignment=Alignment.CenterVertically) {
        Switch(d.manual,{update(d.copy(manual=it))})
        Spacer(Modifier.width(8.dp));Text("Manual exposure")
    }
    if(!d.manual)return
    @Composable fun choices(name:String,values:List<Int>,value:Int,change:(Int)->Unit) {
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Label(name)
            for(v in values) Choice(v.toString(),v==value){change(v)}
        }
    }
    choices("ISO",listOf(50,100,200,400,800,1600),d.iso){update(d.copy(iso=it))}
    choices("1 /",listOf(30,50,60,100,120,200,250,500),d.shutter){update(d.copy(shutter=it))}
    if(limits.focusMax>0) {
        Caption("Focus · ${(d.focus*10).roundToInt()/10.0} diopters")
        ArcDial("Focus",d.focus,0f,limits.focusMax,limits.focusMax/250f,decimal(d.focus)+" D"){update(d.copy(focus=it))}
    } else Caption("Fixed focus")
    if(limits.gains) {
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Choice("Cool WB",!d.warm){update(d.copy(warm=false))}
            Choice("Warm WB",d.warm){update(d.copy(warm=true))}
        }
    } else Caption(if(limits.lock)"AWB locked" else "Auto white balance")
}

private fun JsonObject.txt(k:String)=this[k]?.jsonPrimitive?.content.orEmpty()
private fun JsonObject.pass()=this["passed"]==JsonPrimitive(true)

@Composable internal fun CalibrationHome(activity:MainActivity,r:Report?,ready:Boolean,hardwareStatus:String,
                                         navigate:(Int)->Unit) {
    val scope=rememberCoroutineScope()
    val cache=remember {AtomicFile(File(activity.filesDir,"calibration.json"))}
    val rear=remember(r){r?.cameras.orEmpty().filter{it.txt("publicId")=="true" && it.txt("facing")=="Rear"}.map{it.txt("id")}}
    val media=remember(r){r?.let{mediaTrials(it)}.orEmpty()}
    var selected by remember {mutableStateOf("")}
    val id=rear.firstOrNull{it==selected}?:rear.firstOrNull().orEmpty()
    val hdr=media.filter{it.requested.cameraId==id && it.requested.mode=="HDR"}.maxByOrNull{it.requested.width}
    var pending by remember {mutableStateOf("")}
    var mode by remember {mutableStateOf("")}
    var status by remember {mutableStateOf("")}
    var options by remember {mutableStateOf(MonitorSettings(grade=2,split=true))}
    var frame by remember {mutableStateOf<MonitorFrame?>(null)}
    var job by remember {mutableStateOf<Job?>(null)}
    var runs by remember {mutableStateOf(listOf<JsonObject>())}
    var loaded by remember {mutableStateOf(false)}
    var output by remember {mutableStateOf<CompletableDeferred<Surface>?>(null)}
    val idle=job==null && ready && loaded
    LaunchedEffect(Unit) {
        runs=withContext(Dispatchers.IO) {
            if(!cache.baseFile.exists())emptyList() else runCatching {
                Json.parseToJsonElement(cache.readFully().decodeToString()).jsonObject.getValue("runs").jsonArray.map{it.jsonObject}
            }.getOrDefault(emptyList())
        }
        loaded=true
    }
    DisposableEffect(activity) {
        val observer=LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_STOP){pending="";job?.cancel()}}
        activity.lifecycle.addObserver(observer)
        onDispose{activity.lifecycle.removeObserver(observer);job?.cancel()}
    }
    BackHandler(enabled=job!=null){job?.cancel()}
    fun start(action:String) {
        if(!idle || r==null)return
        if(action in listOf("LIVE","MONITOR") &&
            activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED) {
            status="Grant camera access in Hardware first";return
        }
        val started=Instant.now().toString()
        val lens=id
        val target=hdr
        mode=action;status="Preparing…";options=MonitorSettings(grade=2,split=true)
        if(action=="HDR")output=CompletableDeferred()
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val task=scope.launch(start=CoroutineStart.LAZY) {
            try {
                val checks=when(action) {
                    "MEDIA"->mediaCalibration(activity,r){status=it}
                    "HDR"->listOf(previewHlg(activity,r,checkNotNull(target),withTimeout(4000){checkNotNull(output).await()}))
                    "LIVE"->listOf(checkLive(activity,activity,lens){f,s->frame=f;status=s})
                    else->{
                        monitorFrames(activity,activity,lens,{options}){frame=it}
                        return@launch
                    }
                }
                val entry=buildJsonObject {
                    put("startedUtc",started);put("finishedUtc",Instant.now().toString());put("mode",action)
                    put("cameraId",if(action=="MEDIA")"rear" else lens);put("appVersion","1.1.0-rc10")
                    put("checks",JsonArray(checks));put("passed",checks.isNotEmpty() && checks.all{it.pass()})
                }
                val next=(runs+entry).takeLast(24)
                withContext(Dispatchers.IO+NonCancellable) {
                    val data=buildJsonObject {
                        put("schemaVersion",1);put("model",Build.MODEL);put("api",Build.VERSION.SDK_INT)
                        put("scanUtc",r.scannedUtc);put("runs",JsonArray(next))
                    }
                    val out=cache.startWrite()
                    try {out.write(data.toString().encodeToByteArray());cache.finishWrite(out)}
                    catch(e:Exception){cache.failWrite(out);throw e}
                }
                runs=next
                status="${checks.count{it.pass()}} / ${checks.size} checks passed · saved"
            } catch(e:CancellationException){status="Stopped"}
            catch(e:Exception){status="${e.javaClass.simpleName} · ${e.message.orEmpty().take(100)}"}
            finally {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                output=null;frame=null;mode="";job=null
            }
        }
        job=task;task.start()
    }

    StudioTheme {
        StudioSurface {
            if(mode.isNotEmpty()) Column(Modifier.safeDrawingPadding().padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Label(if(mode=="MEDIA")"LOCAL ANALYSIS" else "REAR $id  /  $mode")
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick={job?.cancel()}){Text("Stop")}
                }
                if(mode=="HDR") {
                    Caption("HLG · silent surface preview")
                    val deferred=output
                    AndroidView(factory={ctx->SurfaceView(ctx).apply {
                        holder.addCallback(object:SurfaceHolder.Callback {
                            override fun surfaceCreated(h:SurfaceHolder){deferred?.complete(h.surface)}
                            override fun surfaceChanged(h:SurfaceHolder,format:Int,width:Int,height:Int){}
                            override fun surfaceDestroyed(h:SurfaceHolder){if(mode=="HDR" && output===deferred) job?.cancel()}
                        })
                    }},modifier=Modifier.fillMaxWidth().aspectRatio(9f/16f))
                } else if(mode=="MEDIA") {
                    LinearProgressIndicator(Modifier.fillMaxWidth());Text(status)
                    Caption("Inspecting eligible rear files in app storage. Only measurements are saved.")
                } else {
                    val f=frame
                    if(mode=="LIVE" || f==null)Text(status)
                    if(f==null)LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                        f.reading?.let {m-> Caption("ISO ${m.iso}   ·   ${m.ns/1e6} ms   ·   ${m.focus?.let{(it*100).roundToInt()/100.0}} D") }
                        if(mode=="MONITOR") {
                            val limits=remember(id){ControlLimits(activity,id)}
                            Monitor(f,options,limits){options=it}
                        } else {
                            Image(f.image.asImageBitmap(),"Calibration preview",Modifier.fillMaxWidth().weight(1f))
                            Caption("Sensor readback · auto → manual A / B → auto. No capture saved.")
                        }
                    }
                }
            } else Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={navigate(3)},enabled=idle){Text("GPU studio")}
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick={navigate(1)},enabled=idle){Text("Patterns")}
                    TextButton(onClick={navigate(2)},enabled=idle){Text("Hardware")}
                }
                PageTitle("Calibration","Lens tests")
                Caption(status.ifEmpty{hardwareStatus},signalColor)
                if(rear.isEmpty()) {
                    Caption("Open Hardware to scan the phone before running camera or media tests.")
                } else {
                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        for(cid in rear)Choice("Rear $cid",cid==id,idle){selected=cid}
                    }
                    Block {
                        Heading("Live pipeline","SILENT")
                        Caption("Check exposure, focus and white balance against matched preview frames.")
                        Button(onClick={pending="LIVE"},enabled=idle,shape=rounded,modifier=Modifier.fillMaxWidth()){Text("Check rear $id controls")}
                        OutlinedButton(onClick={pending="MONITOR"},enabled=idle,shape=rounded,modifier=Modifier.fillMaxWidth()){Text("Open manual monitor")}
                    }
                    Block {
                        Heading("Device files","${media.size} FILES")
                        Caption("Inspect saved rear DNGs and silent videos from successful checks. Files stay on the phone.")
                        Button(onClick={pending="MEDIA"},enabled=idle && media.isNotEmpty(),shape=rounded,modifier=Modifier.fillMaxWidth()){
                            Text("Analyze rear files")
                        }
                        if(hdr!=null)TextButton(onClick={pending="HDR"},enabled=idle){Text("Preview HLG · ${hdr.requested.height}p")}
                    }
                    for(run in runs.asReversed().distinctBy{it.txt("mode")+it.txt("cameraId")}) {
                        Block {
                            Heading(run.txt("mode")+" · "+run.txt("cameraId"),if(run.pass())"PASS" else "REVIEW")
                            Caption(run.txt("startedUtc").take(19).replace('T',' ')+" UTC")
                            for(item in run.getValue("checks").jsonArray) {
                                val row=item.jsonObject
                                Text(row.txt("test"),color=if(row.pass())signalColor else red,fontSize=15.sp)
                                Caption(row.txt("summary"))
                            }
                        }
                    }
                }
            }
        }
        if(pending.isNotEmpty()) {
            val action=pending
            val message=when(action) {
                "LIVE"->"Rear $id · silent preview only. Cycle auto and two manual settings. Save numeric measurements only."
                "MONITOR"->"Rear $id · silent live controls. No file saved."
                "MEDIA"->"Analyze ${media.size} successful rear files on this phone. No audio or media export."
                "HDR"->"Rear $id · show 90 frames of the saved silent HLG video on this screen."
                else->"Check selected camera"
            }
            StudioPrompt(onDismissRequest={pending=""},title={Text("Confirm test")},text={Text(message)},
                confirmButton={TextButton(onClick={pending="";start(action)}){Text("Start $action")}},
                dismissButton={TextButton(onClick={pending=""}){Text("Cancel")}})
        }
    }
}
