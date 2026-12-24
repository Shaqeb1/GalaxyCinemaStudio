package studio.galaxy.discovery

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import java.util.Locale
import kotlin.math.roundToInt
import java.util.concurrent.atomic.AtomicBoolean

private fun JsonObject.value(key:String)=this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
private fun GpuPlan.output()=when(master) {
    Master.PREVIEW->"Preview only"
    Master.CLEAN->"Clean master"
    Master.GRADED->"Baked look"
}
private fun GpuPlan.info()=when(master){
    Master.PREVIEW->"Viewfinder only. No file is created."
    Master.CLEAN->"Preview the look while saving a clean clip. Recipe settings stay in the report."
    Master.GRADED->"The look is permanently applied to this clip. No second copy is created."
}

internal class ViewTarget:TextureView.SurfaceTextureListener {
    val ready=CompletableDeferred<SurfaceTexture>()
    val stop=AtomicBoolean()
    private val cause=java.util.concurrent.atomic.AtomicReference<String?>()
    fun halt(why:String) {cause.compareAndSet(null,why);stop.set(true)}
    fun reason()=cause.get()?:"LENS_SWITCH"
    private var released=false
    private var detached:SurfaceTexture?=null
    override fun onSurfaceTextureAvailable(s:SurfaceTexture,w:Int,h:Int){ready.complete(s)}
    override fun onSurfaceTextureSizeChanged(s:SurfaceTexture,w:Int,h:Int){}
    override fun onSurfaceTextureUpdated(s:SurfaceTexture){}
    override fun onSurfaceTextureDestroyed(s:SurfaceTexture):Boolean {
        halt("SURFACE_LOST")
        if(released)return true
        detached=s
        return false
    }
    fun finish(){released=true;detached?.release();detached=null}
}

@Composable private fun Chips(labels:List<String>,selected:Int,select:(Int)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed {i,name->
            Choice(name,i==selected){select(i)}
        }
    }
}
@Composable private fun LiveScreen(p:GpuPlan,target:ViewTarget,progress:GpuProgress,flags:MonitorFlags,
                                  setFlags:(MonitorFlags)->Unit,lenses:List<String>,switch:(String)->Unit,finish:()->Unit) {
    val active=progress.phase=="Recording"
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=12.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)){
                Label("${p.source.uppercase()}   /   ${p.height}P   /   SDR")
                Text("${p.output()}  ·  ${p.lookLabel} ${p.strength}%",fontSize=14.sp)
            }
            Label(if(active)"● REC" else "SILENT",if(active)red else muted)
        }
        AndroidView(factory={ctx->TextureView(ctx).apply {surfaceTextureListener=target}},
            modifier=Modifier.fillMaxWidth().weight(1f))
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for(lens in lenses) Choice("Rear $lens",p.cameraId==lens,progress.phase=="Preview"){switch(lens)}
            Choice("Grid",flags.guides){setFlags(flags.copy(guides=!flags.guides))}
            Choice("False colour",flags.falseColor){setFlags(flags.copy(falseColor=!flags.falseColor))}
            Choice("Zebras",flags.zebra){setFlags(flags.copy(zebra=!flags.zebra))}
            Choice("Peaking",flags.peaking){setFlags(flags.copy(peaking=!flags.peaking))}
            Choice("Split",flags.split){setFlags(flags.copy(split=!flags.split))}
        }
        TakeMeter(p,progress)
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)) {
                Text(progress.phase+"  "+progress.seconds+" s"+if(p.recording)" / ${p.seconds} s" else "",fontSize=15.sp)
                Caption(String.format(Locale.US,"%.1f fps · %d frames",progress.hz,progress.frames)+
                    (progress.iso?.let{" · ISO $it"}?:""))
            }
            OutlinedButton(onClick=finish,enabled=!target.stop.get()){
                Text(if(p.recording)"Stop early" else "Close preview",color=red)
            }
        }
    }
}

@Composable internal fun GpuHome(activity:MainActivity,report:Report?,ready:Boolean,navigate:(Int)->Unit) {
    val scope=rememberCoroutineScope()
    val rear=remember(report){report?.cameras.orEmpty().filter{it.value("facing")=="Rear" && it.value("publicId")=="true"}
        .map{it.value("id")}}
    var plan by remember {mutableStateOf(GpuPlan(null,1080,Master.CLEAN))}
    var history by remember {mutableStateOf(emptyList<JsonObject>())}
    var loaded by remember {mutableStateOf(false)}
    var message by remember {mutableStateOf("")}
    val exportGpu=androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ){uri->
        if(uri!=null){
            scope.launch {
                message=try {
                    val rows=loadGpuHistory(activity).takeLast(80)
                    check(rows.isNotEmpty())
                    withContext(Dispatchers.IO){
                        val reportJson=buildJsonObject {
                            put("schemaVersion",1)
                            put("model",android.os.Build.MODEL)
                            put("api",android.os.Build.VERSION.SDK_INT)
                            put("runs",JsonArray(rows))
                        }
                        val output=activity.contentResolver.openOutputStream(uri,"wt")?:error("No destination")
                        output.bufferedWriter(Charsets.UTF_8).use{it.write(reportJson.toString())}
                    }
                    "Saved diagnostics for ${rows.size} runs"
                }catch(e:CancellationException){throw e}
                catch(e:Exception){"Could not save report. Choose a writable local folder."}
            }
        }
    }
    var pending by remember {mutableStateOf(false)}
    var nextLens by remember {mutableStateOf<String?>(null)}
    var target by remember {mutableStateOf<ViewTarget?>(null)}
    var flags by remember {mutableStateOf(MonitorFlags())}
    var progress by remember {mutableStateOf(GpuProgress("Preparing"))}
    var capacity by remember {mutableStateOf<Capacity?>(null)}
    var review by remember {mutableStateOf<String?>(null)}
    var expanded by remember {mutableStateOf(false)}
    LaunchedEffect(target,review) {
        while(target==null && review==null) {
            capacity=studio.galaxy.camera.capacity(activity)
            delay(3000)
        }
    }
    val safe=capacity?.let{gpuSafety(it.thermal,it.bytes,plan,true)==null}==true
    val gate=remember(plan,report,history){gpuGate(plan,report,history)}
    val scroll=rememberScrollState()
    val durations=listOf(12,30)
    LaunchedEffect(Unit){
        try {
            history=loadGpuHistory(activity)
            loaded=true
        }catch(e:Exception){message="Could not load GPU evidence · ${e.javaClass.simpleName}"}
    }
    DisposableEffect(activity){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_STOP){
                target?.halt("BACKGROUND");pending=false
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {activity.lifecycle.removeObserver(observer);target?.halt("BACKGROUND")}
    }
    fun stop() {
        target?.halt("USER")
        progress=progress.copy(phase="Stopping")
    }
    BackHandler(enabled=target!=null){stop()}
    fun begin() {
        if(target!=null || !safe || !ready || !loaded || gate!=null)return
        var request=plan
        nextLens=null
        if(!request.synthetic && activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            message="Run the Hardware scan to grant camera access.";return
        }
        val view=ViewTarget()
        progress=GpuProgress("Preparing")
        target=view
        message=""
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        scope.launch {
            var display:Surface?=null
            try {
                val texture=withTimeoutOrNull(6000){view.ready.await()}?:error("Viewfinder unavailable")
                if(view.stop.get())return@launch
                val s=Surface(texture);display=s
                while(!view.stop.get()) {
                    val run=runGpu(activity,request,report,s,{view.stop.get() || nextLens!=null},view::reason,{flags}){p->
                        activity.runOnUiThread {if(target===view)progress=p}
                    }
                    history=(history+run).takeLast(80)
                    val lens=nextLens
                    nextLens=null
                    if(lens!=null && !request.recording && !view.stop.get() && run.value("status")=="PREVIEW"){
                        progress=GpuProgress("Switching lens")
                        request=request.copy(cameraId=lens)
                        plan=request
                        delay(300)
                        continue
                    }
                    val file=run["file"] as? JsonObject
                    message=when(run.value("status")){
                    "CONFIGURED"->"File checks passed · "+file?.value("summary").orEmpty()
                    "PREVIEW"->"Preview closed · ${run.value("frames")} frames"
                    else->run.value("failure").ifBlank{"Check the latest result"}
                    }
                    break
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){message=(e.message?:e.javaClass.simpleName).take(160)}
            finally {
                display?.release();view.finish()
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                target=null
            }
        }
    }

    StudioTheme {
        StudioSurface {
            val active=target
            val playback=review
            if(playback!=null)ClipReview(activity,playback){review=null}
            else if(active!=null)LiveScreen(plan,active,progress,flags,{flags=it},
                if(plan.recording || plan.synthetic)emptyList() else rear.filter { gpuGate(plan.copy(cameraId=it),report,history)==null },
                { if(it!=plan.cameraId && nextLens==null){nextLens=it;progress=GpuProgress("Switching lens")} },::stop)
            else Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(scroll).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={navigate(4)},enabled=ready){Text("Camera view")}
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick={navigate(0)},enabled=ready){Text("Calibration")}
                }
                PageTitle("Recording lab","Diagnostics")
                Caption("30 fps  ·  SDR  ·  ${plan.video.label}  ·  No microphone",signalColor)
                CapacityStrip(plan,capacity)
                if(message.isNotEmpty())Caption(message,if(history.lastOrNull()?.value("status")=="FAILED")red else signalColor)
                if(history.isNotEmpty()){
                    TextButton(onClick={exportGpu.launch("cinema-gpu.json")},enabled=loaded && ready){
                        Text("Export recording report")
                    }
                    Caption("Includes device details, clip names and recent test results. No media. Choose a local folder to keep this private.")
                }
                Chips(listOf("Pattern")+rear.map{"Rear $it"},if(plan.synthetic)0 else rear.indexOf(plan.cameraId.orEmpty())+1) {i->
                    plan=plan.copy(cameraId=rear.getOrNull(i-1),height=1080,seconds=12)
                    message=""
                }
                if(rear.isEmpty()) TextButton(onClick={navigate(2)},enabled=ready){Text("Scan cameras in Hardware")}
                Block {
                    Heading("Output",if(plan.synthetic)"TEST BARS" else "REAR ${plan.cameraId}")
                    Chips(listOf("View","Clean","Graded"),plan.master.ordinal){plan=plan.copy(master=Master.entries[it],seconds=12)}
                    Caption(plan.info())
                    if(plan.recording){
                        Chips(listOf("AVC","HEVC"),if(plan.video.hevc)1 else 0){
                            plan=plan.copy(video=plan.video.copy(hevc=it==1),seconds=12)
                        }
                        Chips((0..2).map{"${plan.video.copy(tier=it).rate(plan.height)/1000000} Mb/s"},plan.video.tier){
                            plan=plan.copy(video=plan.video.copy(tier=it),seconds=12)
                        }
                    }
                    if(!plan.synthetic)Chips(listOf("1080p","4K UHD"),if(plan.height==1080)0 else 1){
                        plan=plan.copy(height=if(it==0)1080 else 2160,seconds=12)
                    }
                    if(plan.recording && !plan.synthetic)Chips(durations.map{"$it s"},durations.indexOf(plan.seconds)){
                        plan=plan.copy(seconds=durations[it])
                    }
                    if(plan.synthetic) {
                        Caption("Generated bars only. A magenta marker tests overlay isolation. Includes a temporary silent recovery file. No camera access.")
                    }
                    if(gate!=null) Caption(gate,red)
                    Button(onClick={pending=true},enabled=loaded && ready && safe && gate==null,shape=rounded,modifier=Modifier.fillMaxWidth()){
                        Text(if(plan.recording)"Record ${plan.seconds} s · ${plan.output()}" else "Start preview")
                    }
                }
                Block {
                    Heading("Monitor look","${plan.strength}%")
                    Chips(listOf("Warm","Soft contrast","Swap R/B"),listOf(2,3,1).indexOf(plan.look)){plan=plan.copy(look=listOf(2,3,1)[it],seconds=12)}
                    ArcDial("Look strength",plan.strength.toFloat(),1f,100f,1f,"${plan.strength}%",100f){plan=plan.copy(strength=it.roundToInt(),seconds=12)}
                    Caption("Grid, zebras, peaking, split and false colour affect only the display.")
                    Caption("False colour · purple below 5%, blue to 15%, green near 45%, yellow from 90%, red from 97% SDR luma.")
                }
                if(history.isNotEmpty()){
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Label("RECENT RUNS")
                        Spacer(Modifier.weight(1f))
                        if(history.size>5)TextButton(onClick={expanded=!expanded}){
                            Text(if(expanded)"Show fewer" else "Show all (${history.size})")
                        }
                    }
                    history.takeLast(if(expanded)history.size else 5).asReversed().forEach{item->
                        Block {
                            val status=item.value("status")
                            Label(item.value("source").uppercase()+"  /  "+item.value("mode")+"  /  "+status,
                                if(status=="FAILED")red else signalColor)
                            Caption(item.value("startedUtc").take(19).replace('T',' ')+" UTC")
                            val file=item["file"] as? JsonObject
                            Caption(file?.value("summary")?:("${item.value("frames")} frames · ${item.value("height")}p"))
                            item.value("failure").takeIf{it.isNotBlank()}?.let{Caption(it,red)}
                            if(file!=null) Caption("${file.value("longGaps")} gaps · ${file.value("duplicatePts")} duplicate timestamps")
                            (item["pattern"] as? JsonObject)?.let{
                                Caption("Marker hits ${it.value("previewMarkers")} · max RGB error ${it.value("maxChannelError")}")
                            }
                            item.value("stopReason").takeIf{it.isNotBlank() && it!="TARGET"}?.let{Caption("Stop · $it")}
                            item.value("recovery").takeIf{it.isNotBlank()}?.let{Caption(it,red)}
                            item.value("thermalPeak").toIntOrNull()?.let{
                                Caption("Peak heat · ${heatLabel(it)}   /   Peak queue · ${item.value("peakLag")} frames")
                            }
                            item.value("clip").takeIf{it.isNotBlank()}?.let{name->
                                Caption(name)
                                if(isGpuMovie(name) && item.value("audio")=="false")
                                    OutlinedButton(onClick={review=name}){Text("Review on phone")}
                            }
                        }
                    }
                }
                Caption("Diagnostics only. An early stop can leave a partial clip in app storage. Reopen a test manually after an interruption.")
                Row {
                    TextButton(onClick={navigate(1)},enabled=ready){Text("Image patterns")}
                    TextButton(onClick={navigate(2)},enabled=ready){Text("Hardware")}
                }
            }
        }
        if(pending)StudioPrompt(onDismissRequest={pending=false},
            title={Text("${plan.source} · ${plan.output()}")},
            text={Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                Label("${plan.height}P  /  30 FPS  /  SILENT")
                Text(plan.info())
                if(!safe)Caption("Check heat and free storage before starting.",red)
                Text("${plan.lookLabel} · ${plan.strength}%")
                if(plan.recording)Caption("One ${plan.seconds} s MP4 on this phone. Requires ${plan.requiredBytes/1048576+1} MiB free including reserve.")
                if(!plan.synthetic)Caption("Aim at a non-sensitive scene. Leaving the app stops this session.")
            }},
            confirmButton={TextButton(enabled=safe,onClick={pending=false;begin()}){Text(if(plan.recording)"Start silent" else "Open viewfinder")}},
            dismissButton={TextButton(onClick={pending=false}){Text("Cancel")}})
    }
}
