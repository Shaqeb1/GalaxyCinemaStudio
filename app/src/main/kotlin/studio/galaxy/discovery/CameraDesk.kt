package studio.galaxy.discovery

import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.animation.core.*
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import java.util.Locale
import kotlin.math.*

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.core.content.edit
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.*
import kotlinx.serialization.encodeToString

private class Session(val view:ViewTarget,val feed:FinderFeed)
private fun Recipe.shortName()="ID $lens · ${if(height==2160)"4K" else "HD"} $fps · ${if(baked)"Baked" else "Clean"}"
private fun timer(seconds:Int)=String.format(Locale.US,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)

@Composable internal fun CameraDesk(activity:MainActivity,report:Report?,ready:Boolean,navigate:(Int)->Unit) {
    val personal=LocalPrefs.current
    val recentColour=remember{
        val last=activity.sessionLook?:decodePrint(printPrefs(activity).getString("last",null))
        allCinemaProfiles.entries.firstOrNull{it.value==last?.id}?.key?.let{
            it to (checkNotNull(last).strength*100).roundToInt()
        }?.takeIf{it.second>0}
    }
    val director=remember{Production(activity)}
    var directing by remember{mutableStateOf(false)}
    var lapse by remember{mutableIntStateOf(1)}
    var safety by remember{mutableStateOf(false)}
    var sound by remember{mutableStateOf(AudioSetup())}
    var mic by remember{mutableStateOf(false)}
    var mark by remember{mutableStateOf<Dials?>(null)}
    var pull by remember{mutableStateOf<Pull?>(null)}
    var duration by remember{mutableIntStateOf(4)}
    var wait by remember{mutableIntStateOf(0)}
    var cropMove by remember{mutableStateOf(true)}
    var ease by remember{mutableStateOf(true)}
    var specs by remember {mutableStateOf<List<LensSpec>>(emptyList())}
    var history by remember {mutableStateOf<List<JsonObject>>(emptyList())}
    var recipe by remember {mutableStateOf<Recipe?>(null)}
    var flags by remember {mutableStateOf(MonitorFlags(gridMode=personal.gridMode,guides=director.grid,zebra=false,scopes=director.scopes))}
    var guide by remember{mutableStateOf(false)}
    var monitor by remember{mutableStateOf(director.scopes)}
    var minimal by remember{mutableStateOf(false)}
    var markPoint by remember{mutableStateOf<Offset?>(null)}
    LaunchedEffect(markPoint){if(markPoint!=null){delay(1300);markPoint=null}}
    var colour by remember{mutableStateOf(false)}
    var horizon by remember{mutableStateOf(false)}
    var follow by remember{mutableStateOf(false)}
    var tracker by remember{mutableStateOf<DetailTrack?>(null)}
    var tracked by remember{mutableStateOf<Offset?>(null)}
    var scene by remember{mutableStateOf<android.graphics.Bitmap?>(null)}
    var demoLook by remember{mutableIntStateOf(0)}
    var demoStrength by remember{mutableIntStateOf(100)}
    var scopes by remember {mutableStateOf<LumaScope?>(null)}
    var capacity by remember {mutableStateOf<Capacity?>(null)}
    var current by remember {mutableStateOf<Session?>(null)}
    var progress by remember {mutableStateOf(GpuProgress("Standby"))}
    var tab by remember {mutableStateOf("")}
    var fromStudio by remember {mutableStateOf(false)}
    var message by remember {mutableStateOf("")}
    val micPermission=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()){ok->
        mic=false
        message=if(ok)"Permission granted · arm Mic for one take" else "Microphone denied · silent available"
    }
    var loaded by remember {mutableStateOf(false)}
    var library by remember {mutableStateOf(false)}
    var starting by remember {mutableStateOf(false)}
    var saving by remember {mutableStateOf(false)}
    val prefs=remember {activity.getSharedPreferences("cinema-recipes",0)}
    var presets by remember {mutableStateOf((0..2).map{i->
        runCatching{Json.decodeFromString<Recipe>(prefs.getString("slot$i",null).orEmpty())}.getOrNull()
    })}
    LaunchedEffect(message) {
        if(message.isNotEmpty()){delay(4200);message=""}
    }
    val r=recipe
    val lens=specs.firstOrNull{it.id==r?.lens}
    val active=current
    val watching=monitor && flags.scopes && !flags.punch && follow && progress.health?.reduced!=true
    LaunchedEffect(watching,active){tracker=null;tracked=null}
    LaunchedEffect(scopes,tracker){
        val s=scopes?:return@LaunchedEffect
        val f=s.fit?:return@LaunchedEffect
        val t=tracker?:return@LaunchedEffect
        if(watching && t.update(s.luma))tracked=Offset(f.x+(t.u+.5f)*f.width/128,f.y+(71.5f-t.v)*f.height/72)
        else {tracker=null;tracked=null}
    }
    val rolling=progress.phase=="Recording"
    val locked=starting || saving || rolling
    val imagePanel=tab=="Look" || tab in creativeSections
    val sceneActive=active!=null && tab=="Look" && !locked
    SideEffect { active?.feed?.flags=if(sceneActive)flags.copy(swatches=true) else flags }
    LaunchedEffect(active,sceneActive){scene=null}
    val gate=remember(r,history,report){
        r?.let{gpuGate(it.plan(),report,history)}
    }
    val preflight=capacity?.let{c->r?.let{gpuSafety(c.thermal,c.bytes,it.plan(),true)}}
    val preview=active!=null && progress.phase=="Preview" && !locked

    LaunchedEffect(report,ready) {
        if(!ready)return@LaunchedEffect
        try {
            history=loadGpuHistory(activity)
            specs=rearSpecs(activity,report)
            val saved=if(personal.restore)runCatching{importRecipe(prefs.getString("recent",null).orEmpty())}.getOrNull() else null
            recipe=restoreSetup(saved,specs){v->(v.look!=4 || hasLook(activity,checkNotNull(v.lut))) && gpuGate(v.plan(),report,history)==null}
            if(saved!=null && saved!=recipe)message="Saved setup unavailable · restored safe HD defaults"
            loaded=true
        }catch(e:Exception){loaded=true;message=e.message?:"Cannot load camera options"}
    }
    LaunchedEffect(r,personal.restore){
        if(!personal.restore)prefs.edit{remove("recent")}
        else if(r!=null){delay(450);prefs.edit{putString("recent",exportRecipe(r))}}
    }
    LaunchedEffect(active,library) {
        while(!library) {
            capacity=studio.galaxy.camera.capacity(activity)
            delay(4000)
        }
    }
    fun close(reason:String) {
        current?.view?.halt(reason)
        minimal=false;markPoint=null;flags=flags.copy(punch=false)
        current=null;mic=false;lapse=1;safety=false;mark=null;pull=null
        progress=GpuProgress("Standby")
        starting=false;saving=false;scopes=null;tab=""
        recipe=recipe?.storable()
    }
    DisposableEffect(activity) {
        val observer=LifecycleEventObserver{_,e->
            if(e==Lifecycle.Event.ON_PAUSE || e==Lifecycle.Event.ON_STOP)close("BACKGROUND")
        }
        activity.lifecycle.addObserver(observer)
        onDispose{activity.lifecycle.removeObserver(observer);current?.view?.halt("EXIT")}
    }
    // Picker callbacks can outlive the initial composition while the scan loads.
    val loadedReport by rememberUpdatedState(report)
    val lensStops=remember(report){report?.cameras.orEmpty().mapNotNull{c->c["id"]?.jsonPrimitive?.contentOrNull}.associateWith{measuredStops(report,it)}}
    fun open(selection:Recipe) {
        if(!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return
        if(activity.checkSelfPermission(android.Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            message="Allow camera access in Settings → Hardware.";return
        }
        val issue=gpuGate(selection.plan(false),loadedReport,history)
        if(issue!=null){message=issue;return}
        current?.view?.halt("RECONFIGURE")
        progress=GpuProgress("Opening");starting=false;saving=false
        recipe=selection;scopes=null
        flags=flags.copy(matte=selection.matte)
        val view=ViewTarget()
        val feed=FinderFeed(selection,flags){data->
            val pixels=data.scene
            val fit=data.fit
            activity.runOnUiThread{
                if(current?.view===view){
                    if(flags.scopes)scopes=data.copy(scene=null)
                    if(tab=="Look" && pixels!=null && fit!=null)scene=cinemaScene(pixels,fit)
                }
            }
        }
        current=Session(view,feed)
    }
    fun change(next:Recipe):Boolean {
        if(starting || saving)return false
        val previous=recipe ?: return false
        val session=current
        val target=specs.firstOrNull{it.id==next.lens}?:run{message="Lens unavailable on this camera";return false}
        if(next.look==4 && !hasLook(activity,checkNotNull(next.lut))) {message="Load the matching SDR LUT first";return false}
        val problem=target.issue(next)?:gpuGate(next.plan(false),loadedReport,history)
        if(problem!=null){message=problem;return false}
        val reopen=next.lens!=previous.lens || next.height!=previous.height || next.fps!=previous.fps
        if(progress.phase=="Recording" && (next.video!=previous.video || next.film!=previous.film ||
            reopen || next.look!=previous.look || next.strength!=previous.strength || next.baked!=previous.baked))return false
        message=""
        if(reopen){mic=false;mark=null;pull=null}
        if((mark!=null || pull!=null) && (previous.dials.focus==null)!=(next.dials.focus==null)){
            mark=null
            pull=null
            message="Move cleared · focus mode changed"
        }
        if(reopen && session!=null){open(next.storable());return true}
        recipe=next
        flags=flags.copy(matte=next.matte)
        session?.feed?.recipe=next
        session?.feed?.flags=flags
        return true
    }
    val actions=assetActions(activity,r,{value->change(value)}){message=it}
    fun monitorFlags(f:MonitorFlags){if(f.gridMode!=personal.gridMode){personal.gridMode=f.gridMode;personal.save()};flags=f;current?.feed?.flags=f;if(!f.scopes)scopes=null}
    fun panel(name:String){
        fromStudio=tab=="Menu" || (fromStudio && tab.isNotEmpty() && name!="Menu")
        tab=if(tab==name)"" else name
        message=""
    }
    fun backPanel(){
        tab=if(fromStudio && tab!="Menu")"Menu" else ""
        fromStudio=false
    }
    LaunchedEffect(active) {
        val session=active?:return@LaunchedEffect
        val view=session.view
        var surface:Surface?=null
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try {
            val texture=withTimeoutOrNull(6000){view.ready.await()}?:error("Viewfinder unavailable")
            if(view.stop.get())return@LaunchedEffect
            val display=Surface(texture);surface=display
            val result=runFinder(activity,session.feed,report,display,{view.stop.get()},view::reason){p->
                activity.runOnUiThread{
                    if(current===session) {
                        progress=p
                        if(p.phase=="Recording")starting=false
                        if(p.phase=="Finalizing" || p.phase=="Inspecting MP4")saving=true
                    }
                }
            }
            if(current===session) {
                close("FINISHED")
                if(result!=null) {
                    history=(history+result).takeLast(80)
                    message=if(result.field("safetyError").isNotBlank())result.field("safetyError")+" · check Gallery"
                    else if(result.field("soundRequested")=="true" && result.field("status")=="CONFIGURED")
                        if(result.field("soundClip").isNotEmpty())"Saved · silent master and Studio AAC copy" else "Video saved · audio failed · "+result.field("soundError")
                    else if(result.field("status")=="CONFIGURED")
                        "Saved  ·  "+(result["file"] as? JsonObject)?.field("summary").orEmpty()
                        else result.field("failure").ifBlank{"Review take in Gallery"}
                    if(result.field("status")=="CONFIGURED" && result.field("stopReason")=="SAVE")
                        recipe?.let{open(it)}
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){if(current===session){close("ERROR");message=(e.message?:"Session failed").take(130)}}
        finally {
            surface?.release();view.finish()
            if(current==null)activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    LaunchedEffect(active==null,library){
        if(active==null && !library && loaded)runCatching{loadGpuHistory(activity)}.onSuccess{history=it}
    }
    BackHandler(enabled=!directing && !library && !guide){
        if(tab.isNotEmpty())backPanel() else if(active!=null)close("BACK") else navigate(5)
    }
    StudioTheme {
        if(guide)FieldGuide{guide=false}
        Box(Modifier.fillMaxSize().background(bg).testTag("cinema-finder")) {
            if(!directing && !library && active==null){
                val highContrast=LocalPrefs.current.highContrast
                CinemaSample(r,r?.look?:demoLook, demoStrength)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(if(highContrast).66f else .46f),
                    .18f to Color.Transparent,.60f to Color.Transparent,1f to Color.Black.copy(if(imagePanel).22f else if(highContrast).78f else .56f))))
            }
            if(directing)Director(activity,director,history,r,{value->directing=false;change(value)}){
                directing=false
                flags=flags.copy(guides=director.grid,scopes=director.scopes);monitor=director.scopes
            }
            else if(library)Takes(activity){library=false}
            else BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val wide=maxWidth>maxHeight
                val usableHeight=maxHeight
                val compact=wide && maxHeight<470.dp
                val canRecord=preview && gate==null && capacity!=null && preflight==null
                val observed=progress.observed
                val info=when {
                    saving->"Saving clip…"
                    starting->"Starting recorder…"
                    progress.soundNotice!=null->progress.soundNotice
                    progress.health?.notice!=null->progress.health?.notice
                    message.isNotBlank()->message
                    lapse>1 && (rolling || gate==null && preflight==null)->"Time-lapse $lapse× · silent · allow at least ${lapse+1} s per second of output"
                    rolling->null
                    preflight!=null->preflight
                    loaded && r==null->null
                    gate!=null->gate
                    else->r?.let{observed?.mismatch(it.dials)}
                }
                fun recordKey() {
                    if(starting || saving || active!==current)return
                    if(rolling && active!=null && !saving) {
                        active.feed.save=true;saving=true;tab=""
                    } else if(canRecord && r!=null) {
                        val start=pull?.let{r.copy(dials=r.dials.copy(zoom=it.baseZoom,focus=it.start.focus))}?:r
                        active.feed.extras=TakeExtras(mic,director.motion,director.project.active,pull,safety,sound,lapse)
                        active.feed.start=start;starting=true;tab="";message=""
                    }
                }
                val dial=tab in listOf("ISO","Shutter","Focus","WB","EV")
                val rail=if(wide)86.dp else 0.dp
                val left=if(personal.left)rail else 0.dp
                val right=rail-left
                VolumeShutter(activity,active!=null && tab.isEmpty() && (canRecord || rolling && !saving)){recordKey()}
                val bottom=if(wide)0.dp else if(minimal || locked && pull!=null)82.dp else 130.dp
                val floor=if(minimal || r==null || (locked && pull!=null))0.dp else 54.dp
                val top=if(minimal)0.dp else 54.dp
                // Use the same bounds for display, tap coordinates, scopes and continuity.
                // Leave the frame stationary when record starts and the mode picker hides.
                val frameBottom=if(minimal)bottom else if(wide)54.dp else 184.dp
                val drawer=tab.isNotEmpty()
                fun destination(dest:String){
                    when(dest){
                        "Guide"->{tab="";guide=true}
                        "Director"->{close("DIRECTOR");directing=true}
                        "Gallery"->{close("GALLERY");library=true}
                        "Hardware","Lab","Photo","Video","Quick","Pro","Pro photo"->{
                            close("SWITCH")
                            navigate(when(dest){"Hardware"->2;"Lab"->3;"Photo"->5;"Pro","Pro photo"->6;else->7})
                        }
                        "Cinema"->tab=""
                        else->panel(dest)
                    }
                }
                Box(Modifier.fillMaxSize()){
                    if(active!=null)key(active){
                        Box(Modifier.fillMaxSize().padding(top=top,start=left,end=right,bottom=frameBottom)){
                        AndroidView(factory={ctx->TextureView(ctx).apply{surfaceTextureListener=active.view}},
                            modifier=Modifier.fillMaxSize())
                        val viewport by active.feed.viewport.collectAsState()
                        Box(Modifier.fillMaxSize().pointerInput(active,locked,pull,watching,flags.punch,viewport){
                            detectTapGestures(onDoubleTap={minimal=!minimal;tab=""}){p->
                                if(locked && pull!=null)return@detectTapGestures
                                if(flags.punch)return@detectTapGestures
                                val image=viewport?:return@detectTapGestures
                                if(p.x<image.x || p.y<image.y || p.x>=image.x+image.width || p.y>=image.y+image.height)
                                    return@detectTapGestures
                                if(watching)scopes?.let{s->s.fit?.let{f->
                                    val u=((p.x-f.x)*128/f.width).toInt()
                                    val v=71-((p.y-f.y)*72/f.height).toInt()
                                    tracker=if(u in 4..123 && v in 4..67)DetailTrack(s.luma,u,v) else null
                                    tracked=null
                                }}
                                active.feed.tap.set(Touch(p.x,p.y,size.width,size.height,image))
                                markPoint=p
                            }
                        }.pointerInput(active,locked,pull){
                            detectTransformGestures{_,_,factor,_->
                                val v=recipe
                                if(v!=null && pull==null && factor!=1f && !saving && !starting){
                                    val z=specs.firstOrNull{it.id==v.lens}?.zoomMax?:1f
                                    change(v.copy(dials=v.dials.copy(zoom=(v.dials.zoom*factor).coerceIn(1f,z))))
                                }
                            }
                        })
                        if(horizon && monitor && !minimal)SpiritLevel(activity)
                        if(flags.safeArea && !minimal && !flags.punch)Canvas(Modifier.fillMaxSize()){
                            val image=viewport?:return@Canvas
                            val action=image.safeArea(.9f)
                            val title=image.safeArea(.8f)
                            drawRect(Color.White.copy(.42f),Offset(action.left.toFloat(),action.top.toFloat()),
                                Size(action.width.toFloat(),action.height.toFloat()),style=Stroke(1.dp.toPx()))
                            drawRect(gold.copy(.45f),Offset(title.left.toFloat(),title.top.toFloat()),
                                Size(title.width.toFloat(),title.height.toFloat()),style=Stroke(1.dp.toPx()))
                        }
                        if(watching && !minimal)tracked?.let{p->Canvas(Modifier.fillMaxSize()){
                            drawCircle(signalColor,20.dp.toPx(),p,style=Stroke(2.dp.toPx()))
                        }}
                        if(!minimal && !drawer && !flags.punch && markPoint==null &&
                            r?.dials?.facePriority==true && r.dials.focus==null){
                            val marker by active.feed.marker.collectAsState()
                            marker?.let{SubjectMarker(Offset(it.x,it.y),it.eye,false)}
                        }
                        if(!minimal && !drawer && r?.dials?.facePriority==true)progress.subject?.let{
                            Box(Modifier.align(Alignment.TopEnd).background(bg.copy(.76f),rounded).padding(8.dp)){MeterText(it,signalColor)}
                        }
                        if(!drawer)DirectorOverlay(director,rolling,progress.seconds)
                        markPoint?.let{key(it){AnimatedFocus(it)}}
                        }
                    }else if(!drawer){
                        Column(Modifier.align(Alignment.TopCenter).padding(start=left+16.dp,end=right+16.dp,top=65.dp),
                            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)){
                            val usable=ready && loaded && r!=null
                            Box(Modifier.heightIn(min=48.dp).clip(CircleShape).clickable(enabled=usable,role=Role.Button){
                                if(r!=null && current==null)open(r)
                            },contentAlignment=Alignment.Center){
                                Box(Modifier.frost(Color.Black.copy(.43f)).padding(horizontal=13.dp,vertical=6.dp)){
                                    MeterText(when{
                                        !ready || !loaded->"Sample  ·  Checking camera"
                                        r==null->"Sample  ·  Cinema setup required"
                                        else->"Sample  ·  Open camera"
                                    },paper,13)
                                }
                            }
                            if(ready && loaded && r==null){
                                Row(Modifier.frost(Color.Black.copy(.57f)).clickable(role=Role.Button){destination("Quick")}
                                    .padding(horizontal=14.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
                                    horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    Glyph("Video",gold,19)
                                    Text("Quick video",color=gold,style=MaterialTheme.typography.labelLarge)
                                    Glyph("Next",gold,14)
                                }
                            }
                        }
                    }
                    if(!minimal){
                        Row(Modifier.fillMaxWidth().padding(start=left+5.dp,end=right+5.dp,top=3.dp).height(54.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                            GlassButton("Settings","Settings",tab=="Menu",!locked){panel("Menu")}
                            if(rolling){
                                Row(Modifier.frost(Color.Black.copy(.7f)).padding(horizontal=12.dp,vertical=7.dp),
                                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                                    Box(Modifier.size(8.dp).background(tally,CircleShape))
                                    MeterText(timer(progress.seconds),Color.White,15)
                                }
                            }else{
                                val output=when{
                                    r==null->null
                                    r.baked->"Baked"
                                    r.look!=0 || r.film.enabled->"Clean file"
                                    else->"Clean"
                                }
                                CaptureFormat(if(r==null)"Setup" else (if(r.height==2160)"4K" else "HD")+"  "+r.fps,!locked,output){panel("Format")}
                            }
                            if(!rolling)GlassButton("Camera tools","Open tools",tab=="Tools",!locked){
                                if(r==null)panel("Setup") else panel("Tools")
                            }
                            if(safety || director.motion)MeterText(if(safety && director.motion)"SAFE + IMU" else if(safety)"SAFE" else "IMU",gold,11)
                            if(wide && r!=null && !locked)MeterText("${r.video.label} · ${r.video.rate(r.height)/1000000} Mb/s",muted,12)
                            GlassButton("Sound",if(mic)"Microphone" else "Mute",mic,!locked && r!=null){panel("Sound")}
                            if(active!=null && !locked)GlassButton("Close camera","Close"){close("USER")}
                            else if(!locked)GlassButton("Cinema guide","Guide"){guide=true}
                        }
                    }else Row(Modifier.align(Alignment.TopStart).background(bg.copy(.65f),CircleShape),verticalAlignment=Alignment.CenterVertically){
                        KeyIcon("Expand"){minimal=false}
                        if(rolling)MeterText("● "+timer(progress.seconds)+"  ",tally,14)
                        if(mic)MeterText(" MIC ",tally)
                    }
                    if(active!=null){
                        if(mic && rolling){
                            val a=progress.amplitude?:0
                            Box(Modifier.align(Alignment.TopEnd).padding(end=right+10.dp,top=59.dp).background(carbon,rounded).padding(6.dp)){
                                MeterText(if(a>=32600)"CLIP" else if(a==0)"−∞ dB" else "${(20*log10(a/32767.0)).roundToInt()} dB",if(a>=32600)tally else signalColor)
                            }
                            LinearProgressIndicator(progress={a/32767f},modifier=Modifier.align(Alignment.TopCenter).padding(top=51.dp).fillMaxWidth(.5f),color=signalColor)
                        }
                        if(monitor && !minimal && !drawer)Column(Modifier.padding(top=59.dp,start=left+10.dp,end=right)
                            .background(bg.copy(.86f),RoundedCornerShape(15.dp)).padding(8.dp)){
                            val sqNote=if(flags.desqueeze!=Desqueeze.OFF)"  ·  ${flags.desqueeze.label} MON" else ""
                            MeterText("ID ${r?.lens}    ${decimal(progress.hz)} fps    ${heatLabel(progress.thermal)}    ${decimal(progress.zoom?:1f)}×$sqNote",signalColor,11)
                            scopes?.let{if(flags.scopes && progress.health?.reduced!=true){
                                if(colour)ColourSignal(it) else Signal(it)
                                MeterText("SRC · "+(if(watching && tracked==null)"Tap a detail to track" else it.hint),signalColor,11)
                            }}
                        }
                        if(flags.punch)Box(Modifier.align(Alignment.CenterEnd).padding(end=right+8.dp).background(accent,rounded).padding(8.dp)){
                            MeterText("2× preview",bg,11)
                        }
                    }
                    if(!minimal && !drawer && !locked && active!=null && r!=null && lens!=null)
                        Box(Modifier.align(Alignment.BottomCenter).padding(start=left,end=right,bottom=bottom+floor+if(wide)54.dp else 10.dp)){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                if(lens.faces>0)GlassButton("Subject focus","Eye",r.dials.facePriority){
                                    change(r.copy(dials=r.dials.copy(focus=null,facePriority=!r.dials.facePriority)))
                                }
                                Box(Modifier.weight(1f,fill=false)){LensStrip(r,lens,specs){change(it)}}
                            }
                        }
                    if(!minimal && !imagePanel && r!=null && lens!=null && (!locked || pull==null)){
                        Box(Modifier.align(Alignment.BottomCenter).padding(start=left,end=right,bottom=bottom).fillMaxWidth()
                            .padding(vertical=1.dp)){
                            DialsRow(r,lens,observed,tab,compact,::panel)
                        }
                    }
                    val key:@Composable ()->Unit={
                        FinderShutter((rolling && !saving) || canRecord || (active==null && ready && loaded && !locked),
                            active!=null,false,rolling,false,setup=r==null){
                            if(active==null){
                                if(current==null){
                                    if(r!=null){tab="";open(r)} else panel("Setup")
                                }
                            }else recordKey()
                        }
                    }
                    val gallery:@Composable ()->Unit={GlassButton("Gallery",enabled=!locked){destination("Gallery")}}
                    val tools:@Composable ()->Unit={
                        GlassButton("Adjust","Adjust",tab==personal.shortcut){
                            panel(if(r==null)"Setup" else if(locked)"Tools" else personal.shortcut)
                        }
                    }
                    val look:@Composable ()->Unit={GlassButton("Looks","Looks",r?.baked==true || tab=="Look",!locked){panel("Look")}}
                    val view:@Composable ()->Unit={GlassButton("Monitor","Monitor",monitor,r!=null){
                        monitor=!monitor;tab="";monitorFlags(flags.copy(scopes=monitor,punch=false,clips=false))
                    }}
                    if(wide){
                        if(!minimal && !locked && !drawer)Box(Modifier.align(Alignment.BottomCenter)
                            .padding(start=left,end=right,bottom=if(r!=null)54.dp else 8.dp)){FinderModes("Cinema",::destination)}
                        Column(Modifier.align(if(personal.left)Alignment.CenterStart else Alignment.CenterEnd)
                            .fillMaxHeight().width(rail).verticalScroll(rememberScrollState()),
                            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.SpaceEvenly){
                            if(!minimal){view();tools()};key();if(!minimal){look();gallery()}
                        }
                    }else Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()){
                        if(!minimal && !locked && !drawer)FinderModes("Cinema",::destination)
                        if(locked && !minimal && pull==null)Box(Modifier.fillMaxWidth().height(48.dp),contentAlignment=Alignment.Center){
                            if(rolling)MeterText("${if(r?.baked==true)"BAKED" else "CLEAN"}   ·   ${decimal(progress.hz)} fps   ·   ${progress.bytes/1048576} MB   ·   ${if(!mic || progress.soundNotice!=null)"SILENT MASTER" else "AAC COPY"}",if(progress.health?.notice==null)muted else red,12)
                        }
                        Row(Modifier.fillMaxWidth().height(82.dp).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=if(minimal)Arrangement.Center else Arrangement.SpaceEvenly){
                            if(!minimal){if(personal.left){tools();look()}else{gallery();view()}}
                            key()
                            if(!minimal){if(personal.left){view();gallery()}else{look();tools()}}
                        }
                    }
                    if(!minimal && !drawer && !locked && active==null && info==null){
                        Box(Modifier.align(Alignment.BottomCenter).padding(start=left,end=right,bottom=bottom+floor+if(wide)58.dp else 4.dp)
                            .height(48.dp).clip(CircleShape).clickable(role=Role.Button){panel("Look")},contentAlignment=Alignment.Center){
                            val name=lookNames[r?.look?:demoLook]
                            MeterText(name+"  ·  "+when{r==null->"Sample";r.baked->"Bake";else->"Monitor"},gold,14)
                        }
                    }
                    if(info!=null && !drawer){
                        Box(Modifier.align(Alignment.BottomCenter).padding(start=left+10.dp,end=right+10.dp,
                            bottom=bottom+floor+when{minimal || locked->7.dp;wide && active!=null->108.dp;else->66.dp})
                            .background(panel.copy(.95f),RoundedCornerShape(16.dp)).padding(horizontal=12.dp,vertical=8.dp)){
                            Text(info,style=MaterialTheme.typography.bodySmall,color=if(info.startsWith("Saved"))signalColor else paper,maxLines=3)
                        }
                    }
                    if(drawer){
                        Box(Modifier.fillMaxSize().padding(start=left,end=right,bottom=if(wide)0.dp else 82.dp)
                            .background(Color.Black.copy(when(tab){"Menu"->.48f;"Look","Colour","Effects"->0f;else->.14f}))
                            .clickable(interactionSource=remember{androidx.compose.foundation.interaction.MutableInteractionSource()},indication=null){tab=""})
                        Box(Modifier.align(if(wide)Alignment.CenterStart else Alignment.BottomCenter)
                            .padding(start=left+6.dp,end=if(wide)right else 6.dp,bottom=if(wide)0.dp else 82.dp)
                            .widthIn(max=if(wide)376.dp else 540.dp).fillMaxWidth().imePadding()){
                            val read=when(tab) {
                                "Focus"->observed?.focus?.let{"${decimal(it)} D"}
                                "EV"->observed?.ev?.let{decimal(it*(lens?.evStep?:1f))+" EV"}
                                "WB"->observed?.kelvin?.let{"$it K"}?:observed?.awb?.let{wbName(it)}
                                "Shutter"->observed?.timeNs?.let{"${decimal(it/1e6)} ms"}
                                "ISO"->observed?.iso?.toString()
                                "Format"->progress.physical?.let{"Sensor $it"}
                                else->null
                            }
                            ControlSheet(tab,wide,usableHeight-(if(wide)0.dp else 82.dp),read,if(fromStudio && tab!="Menu")::backPanel else null,{tab=""}){
                                if(r!=null && imagePanel){
                                    CreativeSections(if(tab=="Look")"Looks" else tab,!locked){
                                        tab=if(it=="Looks")"Look" else it
                                    }
                                }
                                if(tab=="Look" && !locked)recentColour?.let{(id,strength)->
                                    Choice("Use photo colour · ${lookNames[id]} · $strength%"){
                                        if(r==null){demoLook=id;demoStrength=strength}
                                        else change(r.copy(look=id,strength=strength))
                                    }
                                }
                                if(tab=="Menu")StudioSettings(director,r!=null,::destination)
                                else if(r==null && tab=="Look"){
                                    LookDeck(demoLook,false,strength=demoStrength){demoLook=it;demoStrength=100}
                                    if(demoLook!=0)ArcDial("Sample strength",demoStrength.toFloat(),1f,100f,1f,"${demoStrength}%",100f){demoStrength=it.roundToInt()}
                                    Caption("Colour preview on a sample photograph. Complete Cinema setup to monitor or record.")
                                }
                                else if(r==null || lens==null){
                                    Caption("Cinema needs a public rear camera and a successful recording check. Scan in Hardware, then record at least 12 seconds in Video with HD 30, Original, Native and microphone off.")
                                    SettingLink("Video","Quick video","Open the Video finder"){destination("Quick")}
                                    SettingLink("Lab","Hardware","Review this phone’s camera checks"){destination("Hardware")}
                                }
                                else {
                                    if(dial && (!locked || rolling && tab!="WB"))PrecisionRuler(tab,r,lens,observed){change(it)}
                                    if(tab=="Format"){
                                        capacity?.let{c->
                                            val seconds=availableSeconds(c.bytes,r.plan().bitrate,(if(safety)536870912L else 0L))
                                            Caption("Estimated space · ${seconds/60} min ${seconds%60} s at target bitrate" + if(mic)" · excludes sound copy" else "")
                                        }
                                        Section("Time-lapse","Silent")
                                        Strip{for(i in listOf(1,2,5,10,30,60))Choice(if(i==1)"Normal" else "$i×",i==lapse,!locked){
                                            lapse=i
                                            if(i>1){mic=false;director.motion=false}
                                        }}
                                        if(lapse>1)Caption("Capture for at least ${lapse+1} seconds. The encoder saves sampled frames only. Microphone and motion logging are off.")
                                        if(gate!=null || preflight!=null)Choice("Use clean HD 30",enabled=!locked){
                                            change(Recipe(lens.id))
                                        }
                                    }
                                    if(tab=="Sound"){
                                        SwitchLine("Microphone","Add a separate AAC copy to the next take",mic,!locked && lapse==1){on->
                                            if(!on)mic=false
                                            else if(activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED)mic=true
                                            else micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                                        }
                                        if(mic)AudioControls(activity,sound){sound=it}
                                        HorizontalDivider()
                                        SwitchLine("Safety copy","Next take only · reserve up to 512 MiB",safety,!locked){safety=it}
                                        SwitchLine("Motion log","Save gyroscope and frame timing locally",director.motion,!locked && lapse==1){director.motion=it}
                                    }
                                    if(tab=="Tools"){
                                        SwitchLine("Scopes","Monitor the full frame",flags.scopes){monitor=it;monitorFlags(flags.copy(scopes=it,punch=false,clips=false))}
                                        if(flags.scopes)Strip{
                                            Choice("Luma",!colour){colour=false}
                                            Choice("RGB + vector",colour){colour=true}
                                            Choice("Track detail",follow,!flags.punch){follow=!follow}
                                        }
                                        Section("Viewfinder")
                                        Strip{
                                            Choice("Level",horizon){horizon=!horizon;monitor=true}
                                            Choice("2× check",flags.punch){monitor=true;monitorFlags(flags.copy(punch=!flags.punch))}
                                            Choice("Clipping",flags.clips){monitor=true;monitorFlags(flags.copy(clips=!flags.clips))}
                                            Choice("Safe area",flags.safeArea){monitorFlags(flags.copy(safeArea=!flags.safeArea))}
                                        }
                                        Section("Anamorphic desqueeze","Monitor only")
                                        Strip{
                                            for(mode in Desqueeze.entries)
                                                Choice(mode.label,flags.desqueeze==mode){monitorFlags(flags.copy(desqueeze=mode))}
                                        }
                                        if(flags.desqueeze!=Desqueeze.OFF)Caption("Preview stretched along the sensor width · master stays native.")
                                        if(flags.zebra)Strip{
                                            MeterText("Threshold",muted)
                                            for(n in listOf(70,95,100))Choice("$n%",flags.threshold==n){monitorFlags(flags.copy(threshold=n))}
                                        }
                                    }
                                    if(tab=="Move" && !locked){
                                        Strip{
                                                Choice("Mark A",mark!=null){mark=r.dials;pull=null}
                                                Choice("Arm B",pull!=null,mark!=null && (mark?.focus==null)==(r.dials.focus==null)){
                                                    val a=checkNotNull(mark)
                                                    pull=Pull(a,r.dials,duration,wait,ease,cropMove)
                                                    if(!cropMove && android.os.Build.MODEL.startsWith("SM-S731B") && r.lens=="0" &&
                                                        min(a.zoom,r.dials.zoom)<2f && max(a.zoom,r.dials.zoom)>=2f)
                                                        message="Frame gaps observed near 2× on this phone. Try a smaller move."
                                                }
                                                Choice("Clear move"){mark=null;pull=null}
                                            }
                                            Strip{
                                                Choice("${duration}s move"){duration=when(duration){2->4;4->8;else->2};pull=null}
                                                Choice("${wait}s delay"){wait=(wait+1)%4;pull=null}
                                                Choice(if(cropMove)"GPU crop" else "Camera zoom",cropMove){cropMove=!cropMove;pull=null}
                                                Choice(if(ease)"Smooth" else "Linear",ease){ease=!ease;pull=null}
                                            }
                                            if(cropMove)Caption("GPU zoom crops both preview and recording. Higher zoom reduces detail.")
                                            Caption(if(pull==null)"Set zoom and optional manual focus at A, adjust, then arm B. Keep the same focus mode."
                                                else "A → B on next take · zoom and focus automated")
                                    }
                                    CompositionLocalProvider(LocalCinemaScene provides scene,LocalCinemaLut provides r.lut){
                                    FinderPanel(tab,r,lens,specs,observed,flags,locked,{value->change(value)},
                                            {f->monitorFlags(f);if(f.scopes)monitor=true},
                                            {i->
                                                val v=r.storable()
                                                prefs.edit {putString("slot$i",Json.encodeToString(v))}
                                                presets=presets.mapIndexed{idx,old->if(idx==i)v else old}
                                                message="Preset ${i+1} saved"
                                            },{i->presets[i]?.let{value->
                                                if(specs.any{it.id==value.lens}){change(value);tab=""}
                                                else message="Preset lens unavailable"
                                            }},presets.map{it?.shortName()},zoomStops=lensStops[r.lens].orEmpty())
                                    }
                                    if(tab=="Look" || tab=="Presets"){
                                        Section(if(tab=="Look")"Colour files" else "Recipe files")
                                        AssetButtons(actions,tab,!locked)
                                    }
                                    if(tab=="Tools" && !locked)SettingLink("Move","Camera move","Set focus and zoom marks"){panel("Move")}
                                    if(info!=null)Caption(info,accent)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
