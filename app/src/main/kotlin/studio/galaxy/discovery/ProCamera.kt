package studio.galaxy.discovery

import android.Manifest
import android.content.pm.PackageManager
import android.view.SurfaceHolder
import kotlin.math.roundToInt
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.*
import kotlinx.coroutines.*
import studio.galaxy.camera.*
import studio.galaxy.model.*

private const val setup = "RAW setup"
private const val controls = "Manual controls"
private const val guide = "Pro photo guide"

@Composable internal fun ProCamera(
    activity:MainActivity, report:Report?, cinema:()->Unit, video:()->Unit,
    hardware:(()->Unit)?=null, look:Emulsion, choose:(Emulsion)->Unit, back:()->Unit
) {
    val prefs=remember{printPrefs(activity)}
    var grid by remember{mutableStateOf(prefs.getBoolean("proGrid",false))}
    var plans by remember{mutableStateOf<List<PhotoPlan>>(emptyList())}
    var checking by remember{mutableStateOf(true)}
    var selected by remember{mutableIntStateOf(0)}
    var open by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var paired by remember{mutableStateOf(false)}
    var printLook by remember{mutableStateOf(prefs.getBoolean("proPrint",true))}
    var stack by remember{mutableStateOf<StackMode?>(null)}
    var gallery by remember{mutableStateOf(false)}
    var note by remember{mutableStateOf("")}
    var sheet by remember{mutableStateOf("")}
    val p=plans.getOrNull(selected)
    var manualDirect by remember(p){mutableStateOf(false)}
    val direct=manualDirect || p?.liveLooks==false
    val monitor=remember(open){ProMonitor(look)}
    val shown by monitor.displayed.collectAsState()
    val scene by monitor.scene.collectAsState()
    SideEffect{monitor.wanted.value=look;monitor.browsing=sheet=="Looks"}
    val matched=direct || shown==look
    var recipe by remember(p){mutableStateOf(Recipe(p?.lens?.id?:"pending"))}
    var observed by remember{mutableStateOf<Observed?>(null)}
    var subject by remember{mutableStateOf<String?>(null)}
    var marker by remember{mutableStateOf<AfTarget?>(null)}
    var surface by remember{mutableStateOf<android.view.Surface?>(null)}
    val commands=remember(open,surface){PhotoCommands()}

    fun close() {
        open=false
        busy=false
        observed=null
        subject=null
        marker=null
        surface=null
        if(sheet!=setup)sheet=""
        recipe=recipe.storable()
    }
    fun leave(to:()->Unit){
        if(busy)return
        close()
        sheet=""
        note=""
        to()
    }
    fun mode(name:String){
        when(name){
            "Video" -> leave(video)
            "Photo" -> leave(back)
            "Cinema" -> leave(cinema)
        }
    }

    val permission=rememberLauncherForActivityResult(RequestPermission()){ok->
        if(ok)activity.ensureDiscovery()
        note=if(ok)"Permission granted · open camera" else "Camera permission required"
    }
    LaunchedEffect(report) {
        if(open)close()
        checking=true
        plans=try {photoPlans(activity,report)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){emptyList()}
        selected=0
        stack=null
        paired=plans.firstOrNull()?.jpeg!=null
        checking=false
    }
    BackHandler(enabled=!gallery){
        when{
            sheet.isNotEmpty()->sheet=""
            open->{val interrupted=busy;close();note=if(interrupted)"Interrupted · check Gallery" else ""}
            else->back()
        }
    }
    DisposableEffect(activity,open){
        val keepAwake=open
        val listener=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE && open){
                val interrupted=busy
                close()
                sheet=""
                note=if(interrupted)"Interrupted · check Gallery" else ""
            }
        }
        activity.lifecycle.addObserver(listener)
        if(keepAwake)activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose{
            activity.lifecycle.removeObserver(listener)
            if(keepAwake)activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    LaunchedEffect(open,surface,p){
        val target=surface?:return@LaunchedEffect
        if(!open || p==null)return@LaunchedEffect
        try {
            val capture:suspend (android.view.Surface)->Unit={input->
                proSession(activity,p,input,paired,commands,{recipe},{value,targetName,point->
                    observed=value;subject=targetName;marker=point
                },{busy=false;note=it},if(direct)null else target)
            }
            if(direct)capture(target) else monitor.run(activity,p,target,capture)
        } catch(e:CancellationException){throw e}
        catch(e:Exception){
            note=(e.message?:"Camera unavailable").take(70)+if(!direct)" · Try Direct preview in RAW setup" else if(paired)" · Try DNG only" else ""
            close()
        }
    }
    fun shoot(){
        if(p==null || busy || checking)return
        sheet=""
        if(!open){
            if(activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
                permission.launch(Manifest.permission.CAMERA)
            else {note="";open=true}
        }else if(observed!=null && matched && commands.shoot(recipe,stack,if(direct)Emulsion() else look,printLook)){
            busy=true
            note=""
        }
    }
    fun change(r:Recipe){recipe=r;note=""}
    val ready=p!=null && !checking && !busy && (!open || observed!=null && matched)
    val format=if(paired)"JPEG + DNG" else "DNG"
    val mismatch=observed?.mismatch(recipe.dials)
    VolumeShutter(activity,open && ready && sheet.isEmpty()){shoot()}
    StudioTheme{
        if(gallery){
            Surface(Modifier.fillMaxSize(),color=carbon,contentColor=paper){Takes(activity){gallery=false}}
            return@StudioTheme
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).testTag("pro-finder")){
            val wide=maxWidth>maxHeight
            val compact=maxHeight<680.dp
            val left=LocalPrefs.current.left
            val side=if(wide)minOf(304.dp,maxWidth*.46f) else 0.dp
            val gutter=if(compact)6.dp else 14.dp
            val above=if(wide)0.dp else 52.dp
            val below=if(wide)0.dp else 188.dp+gutter
            val imageInset=Modifier.padding(start=if(left)side else 0.dp,end=if(left)0.dp else side)
            // The full sensor preview stays fitted. Only the illustrated standby scene uses a cover crop.
            if(!open){
                PrintSample(if(direct)Emulsion() else look,Modifier.fillMaxSize(),cover=true)
                if(grid)ProGrid()
            }else if(p!=null){
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().then(imageInset)
                    .padding(top=above,bottom=below),contentAlignment=Alignment.Center){
                    val aspect=if(p.turn%180==0)p.preview.width.toFloat()/p.preview.height
                        else p.preview.height.toFloat()/p.preview.width
                    val w=minOf(maxWidth,maxHeight*aspect)
                    Box(Modifier.size(w,w/aspect)){
                        val swap=!direct && p.turn%180!=0
                        val bufferWidth=if(swap)p.preview.height else p.preview.width
                        val bufferHeight=if(swap)p.preview.width else p.preview.height
                        AndroidView(factory={ctx->SurfaceView(ctx).apply{
                            holder.setFixedSize(bufferWidth,bufferHeight)
                            holder.addCallback(object:SurfaceHolder.Callback{
                                override fun surfaceCreated(h:SurfaceHolder)=Unit
                                override fun surfaceChanged(h:SurfaceHolder,format:Int,w:Int,height:Int){
                                    if(open && w==bufferWidth && height==bufferHeight)surface=h.surface
                                }
                                override fun surfaceDestroyed(h:SurfaceHolder){
                                    if(surface===h.surface)close()
                                }
                            })
                        }},modifier=Modifier.fillMaxSize())
                        if(grid)ProGrid()
                        if(!busy && recipe.dials.facePriority && recipe.dials.focus==null){
                            if(sheet.isEmpty())Box(Modifier.fillMaxSize().pointerInput(commands,p.turn){
                                detectTapGestures{pt->
                                    // This Box already fits the rotated stream. Exclude all surrounding gutters.
                                    commands.selectSubject(Touch(pt.x,pt.y,size.width,size.height,Fit(0,0,size.width,size.height)))
                                }
                            })
                            marker?.let{SubjectMarker(Offset(it.x,it.y),it.eye,false)}
                        }
                    }
                }
            }
            val highContrast=LocalPrefs.current.highContrast
            val shade=if(wide)Brush.horizontalGradient(
                if(left)listOf(Color.Black.copy(if(highContrast).84f else .66f),Color.Black.copy(.10f),Color.Transparent)
                else listOf(Color.Transparent,Color.Black.copy(.10f),Color.Black.copy(if(highContrast).84f else .66f))
            ) else Brush.verticalGradient(0f to Color.Black.copy(if(highContrast).62f else .44f),.16f to Color.Transparent,
                .62f to Color.Transparent,.79f to Color.Black.copy(if(highContrast).38f else .20f),1f to Color.Black.copy(if(highContrast).78f else .56f))
            val grading=sheet in creativeSections
            Box(Modifier.fillMaxSize().background(if(grading)Brush.verticalGradient(
                0f to Color.Black.copy(.46f),.18f to Color.Transparent,.64f to Color.Transparent,1f to Color.Black.copy(.22f)
            ) else shade))
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()){
                val height=maxHeight
                val tick=touchTick()
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().then(imageInset).padding(horizontal=7.dp,vertical=6.dp),
                    horizontalAlignment=Alignment.CenterHorizontally){
                    if(!busy)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.SpaceBetween){
                        GlassButton("Composition grid","Grid",grid){
                            grid=!grid
                            prefs.edit{putBoolean("proGrid",grid)}
                        }
                        GlassButton("Looks","Looks",look!=Emulsion() && !direct,!direct){sheet="Looks"}
                        Box(Modifier.weight(1f).height(48.dp).semantics{contentDescription=setup}
                            .clip(CircleShape).clickable(role=Role.Button){tick();sheet=setup},contentAlignment=Alignment.Center){
                            Row(Modifier.frost().padding(horizontal=12.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,
                                horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                Text(stack?.let{"$format  ·  ${it.count} pairs"}?:format,color=gold,
                                    fontWeight=FontWeight.SemiBold,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                Glyph("Dismiss",gold,15)
                            }
                        }
                        if(open && observed!=null && p!=null && p.lens.faces>0){
                            GlassButton("Subject focus","Eye",recipe.dials.facePriority){
                                change(recipe.copy(dials=recipe.dials.copy(focus=null,facePriority=!recipe.dials.facePriority)))
                            }
                        }
                        if(open)GlassButton("Close camera","Close"){close();note=""}
                        else GlassButton(guide,"Guide"){sheet=guide}
                    }
                    val badge=when{
                        busy->stack?.let{"Saving ${it.count} pairs"}?:"Saving $format"
                        checking->"Sample  ·  Checking RAW"
                        !open && p==null->"Sample  ·  RAW unavailable"
                        !open->"Sample  ·  Open camera"
                        observed==null->"Opening rear camera…"
                        !matched->"Applying look…"
                        else->observed?.let{v->listOfNotNull(v.iso?.let{"ISO $it"},v.timeNs?.let(::speed),
                            v.focus?.let{decimal(it)+" D"},subject).joinToString("   ·   ")}.orEmpty()
                    }
                    if(badge.isNotEmpty())Box(Modifier.heightIn(min=if(open)30.dp else 48.dp)
                        .then(if(open)Modifier else Modifier.clip(CircleShape).clickable(role=Role.Button){
                            if(p==null)sheet=setup else shoot()
                        }),contentAlignment=Alignment.Center){
                        Text(badge,Modifier.frost(Color.Black.copy(.47f)).padding(horizontal=12.dp,vertical=5.dp),
                            color=paper,style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    if(!busy && direct)Box(Modifier.frost().padding(horizontal=11.dp,vertical=5.dp)){
                        MeterText("Direct preview  ·  Originals only",paper,13)
                    }
                    if(!busy && !direct && look!=Emulsion())Box(Modifier.frost().padding(horizontal=11.dp,vertical=5.dp)){
                        MeterText(rendering(look.id).name+if(paired && stack==null && printLook)"  ·  Extra JPEG" else "  ·  Gallery recipe",gold,13)
                    }
                    val status=mismatch?:note
                    if(status.isNotBlank())Text(status,Modifier.background(Color.Black.copy(.65f),rounded).padding(horizontal=12.dp,vertical=6.dp),
                        color=if(mismatch==status)gold else paper,style=MaterialTheme.typography.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis)
                }
                if(!grading)Column(Modifier.align(if(!wide)Alignment.BottomCenter else if(left)Alignment.CenterStart else Alignment.CenterEnd)
                    .then(if(wide)Modifier.width(side).verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth())
                    .padding(bottom=gutter),horizontalAlignment=Alignment.CenterHorizontally){
                    if(!busy){
                        if(p!=null && open && observed!=null){
                            Box(Modifier.padding(horizontal=7.dp).frost(Color.Black.copy(.48f))){
                                DialsRow(recipe,p.lens,observed,"",compact){sheet=it}
                            }
                        }else if(!open){
                            Row(Modifier.heightIn(min=48.dp).clip(CircleShape).clickable(role=Role.Button){tick();sheet=setup}
                                .padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,
                                horizontalArrangement=Arrangement.spacedBy(9.dp)){
                                Glyph("Format",paper,20)
                                val line=when{
                                    checking->"Checking lenses"
                                    p==null->"Set up RAW capture"
                                    else->"${decimal(p.lens.focal)} mm  ·  "+(stack?.let{"${it.title}  ·  ${it.count} pairs"}?:"Single")
                                }
                                MeterText(line,Color.White,15)
                                Glyph("Next",paper,16)
                            }
                        }
                        FinderModes("Pro photo",::mode)
                    }
                    Box(Modifier.fillMaxWidth().height(86.dp).padding(horizontal=if(wide)20.dp else 29.dp),contentAlignment=Alignment.Center){
                        if(busy){
                            CircularProgressIndicator(Modifier.size(45.dp),color=gold,strokeWidth=3.dp)
                        }else{
                            Box(Modifier.align(Alignment.CenterStart)){GlassButton("Gallery"){leave{gallery=true}}}
                            FinderShutter(ready,open,true,false,false,click=::shoot)
                            Box(Modifier.align(Alignment.CenterEnd)){
                                GlassButton(controls,"Adjust",recipe.dials!=Dials()){sheet=controls}
                            }
                        }
                    }
                }
                if(sheet.isNotEmpty() && !busy){
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(if(grading)0f else .22f)).clickable{sheet=""})
                    val panel=if(!wide)Alignment.BottomCenter else if(left)Alignment.CenterStart else Alignment.CenterEnd
                    Box(Modifier.align(panel).widthIn(max=if(wide)345.dp else maxWidth).testTag(if(sheet==setup)"pro-setup" else "pro-options")){
                        ControlSheet(sheet,wide,height,null,null,{sheet=""}){
                            if(grading)CreativeSections(sheet){sheet=it}
                            when(sheet){
                                "Looks"->{
                                    val outputTag=if(paired && stack==null && printLook)"Extra JPEG" else "Gallery recipe"
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                                        horizontalArrangement=Arrangement.SpaceBetween){
                                        Section(rendering(look.id).name,if(open)"Live preview" else "Sample")
                                    }
                                    LookRail(look,scene,!open,pick=choose)
                                    if(look.id!="original")ArcDial("Pro strength",look.strength,0f,1f,.01f,
                                        "Strength   ${(look.strength*100).roundToInt()}%",1f){choose(look.copy(strength=it))}
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                                        horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                        Text(rendering(look.id).description,Modifier.weight(1f),
                                            style=MaterialTheme.typography.bodySmall,color=paper.copy(.90f),maxLines=1,overflow=TextOverflow.Ellipsis)
                                        Text(outputTag,Modifier.background(Color.White.copy(.10f),CircleShape)
                                            .border(.5.dp,Color.White.copy(.18f),CircleShape)
                                            .padding(horizontal=7.dp,vertical=2.dp),
                                            color=if(look.id=="original")muted else gold,
                                            fontSize=10.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
                                    }
                                    if(paired && stack==null)SwitchLine("Save look copy","Keep both originals and save an extra JPEG with the selected look.",printLook){
                                        printLook=it
                                        prefs.edit{putBoolean("proPrint",it)}
                                    }else Caption("Originals keep the recipe. Use Gallery to develop a copy, or select JPEG + DNG and Single for automatic prints.")
                                }
                                "Colour","Effects"->{
                                    val effects=sheet=="Effects"
                                    Section(rendering(look.id).name,if(paired && stack==null && printLook)"Extra JPEG" else "Gallery recipe")
                                    FinderTune(look,choose,effects)
                                    Choice(if(effects)"Reset effects" else "Reset colour"){choose(look.resetSection(effects))}
                                    Caption("Changes apply to the developed copy. RAW stays untouched.")
                                }
                                setup->{
                                    if(checking)Caption("Checking the rear cameras…")
                                    else if(p==null){
                                        Section("No eligible rear lens")
                                        Caption("Pro photo requires a rear lens with successful 1080p and DNG checks. Run the short rear checks in Hardware, then return here.")
                                        if(hardware!=null)SettingLink("Lab","Open Hardware","Review checks and scan this phone"){leave(hardware)}
                                        else Caption("Open Cinema, then Settings → Hardware.")
                                        SettingLink("Photo","Use Photo instead","Capture JPEGs with looks and framing"){leave(back)}
                                    }else{
                                        Section("Rear lens","${p.raw.width} × ${p.raw.height}")
                                        LensDetails(p.lens,30,observed)
                                        if(!p.liveLooks)Caption("Direct preview only · No shared GPU size for this lens. Originals are saved without a recipe.")
                                        else if(!open)SwitchLine("Direct preview","Bypass live looks and save originals without a recipe",direct){manualDirect=it}
                                        if(open){
                                            Caption("${decimal(p.lens.focal)} mm   ·   $format")
                                            Choice("Close preview to change lens or format"){close();note=""}
                                        }else{
                                            Strip{
                                                plans.forEachIndexed{i,lens->
                                                    Choice("${decimal(lens.lens.focal)} mm",i==selected){
                                                        if(selected!=i){
                                                            selected=i
                                                            paired=lens.jpeg!=null
                                                            stack=null
                                                            note=""
                                                        }
                                                    }
                                                }
                                            }
                                            Section("File format")
                                            Strip{
                                                Choice("DNG only",!paired){paired=false;stack=null;note=""}
                                                Choice("JPEG + DNG",paired,p.jpeg!=null){paired=true;note=""}
                                            }
                                            if(p.jpeg==null)Caption("No compatible JPEG size for this lens.")
                                        }
                                        if(paired){
                                            Section("Sequence")
                                            Strip{
                                                Choice("Single",stack==null){stack=null}
                                                for(s in StackMode.entries){
                                                    val supported=when(s){
                                                        StackMode.HDR->p.lens.isoRange!=null && p.lens.shutterRange(30)!=null
                                                        StackMode.FOCUS->p.lens.maxFocus>0f
                                                        else->true
                                                    }
                                                    Choice(s.title,s==stack,supported){stack=s}
                                                }
                                            }
                                            stack?.let{Caption("${it.count} JPEG + DNG pairs. Hold steady, then use Merge stack in Gallery.",gold)}
                                        }else Caption("Select JPEG + DNG to capture a sequence.")
                                        Caption("Experimental capture. Originals stay in the private Gallery until you publish or share a copy.")
                                        if(!open)Choice("Open camera",true,ready,::shoot)
                                    }
                                }
                                guide->{
                                    Section("Sensor originals")
                                    Caption("DNG keeps the sensor data. The viewfinder shows the camera preview. In Gallery, choose Develop to render a new copy with a look.")
                                    Section("Paired sequences")
                                    Caption("Choose JPEG + DNG for exposure brackets, focus sweeps and motion or low-light stacks. The sequence selector shows options for this lens.")
                                    Section("Manual control")
                                    Caption("With subject priority on, tap a detected face in the image to follow it. The marker shows the requested focus area.")
                                    Caption("Tap a sensor reading to open its dial. The strip above the image reports the camera response. AE and white balance locks clear when preview closes.")
                                    SettingLink("Format",setup,"Lens, file format and sequence"){sheet=setup}
                                }
                                controls->{
                                    if(p!=null && open && observed!=null){
                                        Caption("Choose a control to adjust it. The status above the image shows measured values.")
                                        DialsRow(recipe,p.lens,observed,"",true){sheet=it}
                                        if(p.lens.zoomMax>1f){
                                            Section("Zoom","Hold to reset")
                                            ZoomWheel(recipe.dials.zoom,1f,p.lens.zoomMax,
                                                remember(report,p){measuredStops(report,p.lens.id)}){
                                                change(recipe.copy(dials=recipe.dials.copy(zoom=it)))
                                            }
                                            Caption("Camera zoom changes framing. A DNG may retain the full sensor area.")
                                        }
                                        Choice("Reset all",enabled=recipe.dials!=Dials()){change(Recipe(p.lens.id))}
                                    }else{
                                        Section("Exposure, focus and colour")
                                        Caption("The camera provides ISO, shutter, exposure compensation, focus and white balance controls according to lens support. Open preview for live readings.")
                                        if(p!=null)Choice(if(open)"Opening camera…" else "Open camera",true,!open,::shoot)
                                        else SettingLink("Format",setup,"Check rear lens support"){sheet=setup}
                                    }
                                    SettingLink("Guide",guide){sheet=guide}
                                }
                                else->if(p!=null && open){
                                    DialsRow(recipe,p.lens,observed,sheet,true){sheet=it}
                                    // Native WB modes and Kelvin only. Cinema's software warmth would not affect the DNG.
                                    if(sheet!="WB")PrecisionRuler(sheet,recipe,p.lens,observed,::change)
                                    FinderPanel(sheet,recipe,p.lens,listOf(p.lens),observed,MonitorFlags(),false,
                                        ::change,{},{},{},emptyList(),photo=true)
                                    Choice("Reset all",enabled=recipe.dials!=Dials()){change(Recipe(p.lens.id))}
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ProGrid(){
    Canvas(Modifier.fillMaxSize()){
        for(i in 1..2){
            val x=size.width*i/3
            val y=size.height*i/3
            drawLine(Color.White.copy(.46f),Offset(x,0f),Offset(x,size.height))
            drawLine(Color.White.copy(.46f),Offset(0f,y),Offset(size.width,y))
        }
    }
}
