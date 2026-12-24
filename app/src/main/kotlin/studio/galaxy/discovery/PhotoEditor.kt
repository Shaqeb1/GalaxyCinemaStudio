package studio.galaxy.discovery

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import kotlinx.coroutines.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import androidx.core.content.edit
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds

@Composable internal fun PhotoEditor(activity:MainActivity,name:String,lut:String?,close:(Boolean)->Unit){
    val restored by produceState<Pair<String,PrintSettings?>?>(null,name){
        value=try{reopenPhoto(activity,name)}catch(e:Exception){name to null}
    }
    val source=restored
    if(source==null)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){CircularProgressIndicator()}
    else key(name){EditSource(activity,source.first,lut,source.second,close)}
}

@Composable private fun EditSource(activity:MainActivity,name:String,lut:String?,initial:PrintSettings?,close:(Boolean)->Unit){
    val raw=name.endsWith(".dng")
    val flat=PrintSettings(smooth=0f,detail=0f,shoulder=0f)
    val defaults=if(raw)PrintSettings(denoise=.22f) else flat
    val prefs=remember{activity.getSharedPreferences("photo-settings",0)}
    val history=remember(name){History(initial?:defaults)}
    var settings by remember(name){mutableStateOf(initial?:defaults)}
    var paste by remember{mutableStateOf(prefs.getString("clipboard",null))}
    var before by remember{mutableStateOf(false)}
    var chosen by remember{mutableStateOf("")}
    var selected by remember{mutableStateOf("Looks")}
    fun edit(value:PrintSettings,field:String=""){
        history.set(value,field,android.os.SystemClock.uptimeMillis())
        settings=history.value
    }
    var preview by remember{mutableStateOf<ImageBitmap?>(null)}
    var sourceSize by remember{mutableStateOf(1 to 1)}
    val (sw,sh)=sourceSize
    val placement=if(settings.turns%2==0)settings.reframe.placement(sw,sh,frames[settings.crop])
        else settings.reframe.placement(sh,sw,frames[settings.crop])
    var ready by remember{mutableStateOf<PrintSettings?>(null)}
    var status by remember{mutableStateOf("")}
    var active by remember{mutableStateOf(true)}
    var job by remember{mutableStateOf<Job?>(null)}
    val scope=rememberCoroutineScope()
    val busy=job!=null
    DisposableEffect(activity,busy){
        val listener=LifecycleEventObserver{_,e->
            if(e==Lifecycle.Event.ON_PAUSE){active=false;job?.cancel()}
            if(e==Lifecycle.Event.ON_RESUME)active=true
        }
        activity.lifecycle.addObserver(listener)
        if(busy)activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose{activity.lifecycle.removeObserver(listener);activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
    }
    BackHandler{if(busy)job?.cancel() else close(false)}
    LaunchedEffect(settings.emulsion){
        if(settings.emulsion!=null && selected !in setOf("Looks","Tune","Frame","Output","Styles"))selected="Looks"
    }
    // Compression quality only changes the encoder. Reuse the same uncompressed proof.
    val target=if(before)flat.copy(turns=settings.turns,crop=settings.crop,reframe=settings.reframe) else settings.copy(quality=96)
    LaunchedEffect(target,active,before){
        if(!active)return@LaunchedEffect
        ready=null
        status="Updating preview…"
        delay(160)
        try {
            val proof=previewProof(activity,name,target,lut)
            sourceSize=proof.sourceWidth to proof.sourceHeight
            preview=proof.image.asImageBitmap()
            ready=target
            status=when{
                before && raw->"Base RAW conversion"
                before->"Source · same framing"
                raw->"RAW preview · colour calibration pending"
                target.portraitBlur>0f && proof.portraitApplied==0f->"Blur skipped · one clear face and outline needed"
                target.portraitBlur>0f->"Background blur · ${(proof.portraitApplied*100).roundToInt()}% applied"
                else->"sRGB   /   ${settings.emulsion?.let{rendering(it.id).name}?:"Source"}   /   ${frames[settings.crop].label}   /   ≤ ${settings.maxEdge} px"
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){preview=null;status=if(raw)"Unsupported RAW data or missing colour metadata. Try the paired JPEG." else "Preview unavailable."}
    }
    fun save(share:Boolean=false){
        if(busy || before || ready!=target)return
        job=scope.launch {
            try {
                status="Preparing copy…"
                val copy=printCopy(activity,name,settings,lut){n->activity.runOnUiThread{if(job!=null)status="Rendering · $n%"}}
                if(share)shareMedia(activity,copy)
                close(true)
            }catch(e:CancellationException){status="Cancelled · source preserved";throw e}
            catch(e:Exception){status=(e.message?:"Cannot render photo").take(90)}
            finally{job=null}
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()){
        val wide=maxWidth>maxHeight
        val limit=maxHeight*.47f
        val pinned=(if(wide)maxHeight else limit)>=270.dp &&
            androidx.compose.ui.platform.LocalDensity.current.fontScale<=1.35f
        val image:@Composable (Modifier)->Unit={mod->
            Box(mod.background(Color.Black),contentAlignment=Alignment.Center){
                preview?.let{bitmap->
                    if(selected=="Frame" && !before && !busy)ReframePreview(bitmap,settings.reframe,placement){
                        edit(settings.copy(reframe=it),"reframe")
                    } else ZoomImage(bitmap,"Photo preview")
                }
                if(ready!=target && status.startsWith("Updating"))CircularProgressIndicator(color=accent)
            }
        }
        val tools:@Composable ()->Unit={
            Column(Modifier.then(if(wide)Modifier.fillMaxHeight() else Modifier.fillMaxWidth())
                .glassPanel(LocalPrefs.current.highContrast)
                .then(if(pinned)Modifier else Modifier.verticalScroll(rememberScrollState()))
                .padding(horizontal=12.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                var extras by remember{mutableStateOf(false)}
                val writable=!busy && !before && ready==target
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    GlassButton(if(busy)"Cancel" else "Back",if(busy)"Close" else "Back",flat=true){
                        if(busy)job?.cancel() else close(false)
                    }
                    GlassButton("Original","Compare",before,!busy,flat=true){before=!before}
                    GlassButton("Edit options","More",extras,!busy && !before,flat=true){extras=!extras}
                    GlassButton("Share copy","Share",enabled=writable,flat=true){save(true)}
                    TextButton(enabled=writable,onClick={save()}){Text("Save copy",color=if(writable)gold else muted)}
                }
                if(extras && !busy && !before)Strip{
                    Choice("Reset"){before=false;chosen="";edit(defaults)}
                    Choice("Undo",enabled=history.canUndo){settings=history.undo()}
                    Choice("Redo",enabled=history.canRedo){settings=history.redo()}
                    Choice("Copy edits"){
                        paste=printJson.encodeToString(PrintSettings.serializer(),settings)
                        prefs.edit{putString("clipboard",paste);putString("lut",if(settings.look==4)lut else null)}
                        status="Edits copied locally"
                    }
                    Choice("Paste",enabled=paste!=null){
                        val next=runCatching{Json.decodeFromString(PrintSettings.serializer(),checkNotNull(paste))}.getOrNull()
                        if(next==null || next.look==4 && (lut==null || lut!=prefs.getString("lut",null)))status="Matching LUT or settings unavailable"
                        else edit(next)
                    }
                }
                Caption(status)
                if(!busy && !before){
                    Tabs(listOf("Looks","Tune","Frame","Output","Styles")+if(settings.emulsion!=null)emptyList() else listOf("Exposure","Clarity","Fringing","Warmth","Tint","Denoise","Highlights","Chroma","Detail","Texture","Shadows","Bright tint","Corners","Look","Grade"),selected){selected=it}
                    val scroll=key(selected){rememberScrollState()}
                    Column(if(pinned)Modifier.verticalScroll(scroll) else Modifier,
                        verticalArrangement=Arrangement.spacedBy(5.dp)){
                        val s=settings
                        if(selected=="Look"){
                            LookDeck(s.look,lut!=null){edit(s.copy(look=it))}
                        }
                        fun setLook(e:Emulsion){
                            edit(e.print(s.crop).copy(turns=s.turns,quality=s.quality,maxEdge=s.maxEdge,border=s.border,stamp=s.stamp,dust=s.dust,reframe=s.reframe,portraitBlur=s.portraitBlur),
                                if(selected=="Tune")"Tune" else "")
                        }
                        var extended by remember(selected){mutableStateOf(false)}
                        if(selected=="Looks"){
                            val recipe=s.emulsion?:Emulsion()
                            val scene=editorScene(activity,name,s)
                            if(extended)Looks(recipe,chosen,{chosen=it},::setLook,scene)
                            else LookRail(recipe,scene,false){chosen="";setLook(it)}
                            TextButton(onClick={extended=!extended}){Text(if(extended)"Show strip" else "Recipes and favourites")}
                        }
                        else if(selected=="Tune"){
                            if(s.emulsion==null && s!=defaults)Caption("Tuning a profile replaces classic colour edits.")
                            if(extended)Tune(s.emulsion?:Emulsion(),::setLook)
                            else FinderTune(s.emulsion?:Emulsion(),::setLook)
                            TextButton(onClick={extended=!extended}){Text(if(extended)"Show dial" else "Grouped adjustments")}
                        }else if(selected=="Styles"){
                            if(!raw){
                                Section("Background blur","${(s.portraitBlur*100).roundToInt()}%")
                                ArcDial("Background blur",s.portraitBlur,0f,1f,.01f,"${(s.portraitBlur*100).roundToInt()}%"){edit(s.copy(portraitBlur=it),"portrait")}
                                Caption("Simulated for one face. Weak outlines reduce blur. Original stays sharp.")
                            }
                            Section("Classic processing","Replaces profile")
                            Strip{for(t in listOf("Natural","Portrait","Night","Silver","Detail"))Choice(t){edit(photoStyle(t).copy(quality=s.quality,maxEdge=s.maxEdge,turns=s.turns,crop=s.crop,border=s.border,stamp=s.stamp,dust=s.dust,reframe=s.reframe))}}
                            if(s.emulsion==null){
                                SwitchLine("Adaptive exposure","Estimate midtones, shadows and highlight headroom",s.autoTone){edit(s.copy(autoTone=it))}
                                SwitchLine("Neutral balance","Use low-chroma midtones",s.autoWhite){edit(s.copy(autoWhite=it))}
                            }
                        }else if(selected=="Output"){
                            Section("Longest edge","No enlargement")
                            Strip{for(n in listOf(1080,2048,3072,4096))Choice("$n px",s.maxEdge==n){edit(s.copy(maxEdge=n))}}
                            Section("JPEG quality","${s.quality}%")
                            ArcDial("JPEG quality",s.quality.toFloat(),75f,100f,1f,"${s.quality}%",96f){edit(s.copy(quality=it.roundToInt()),"quality")}
                            Section("Presentation","Inside the crop")
                            Strip{for((i,t) in listOf("No border","Ivory","Black").withIndex())Choice(t,s.border==i){edit(s.copy(border=i))}}
                            SwitchLine("Print dust","Small, fixed flecks on the copy",s.dust){edit(s.copy(dust=it))}
                            SwitchLine("Print date","Today's date on this copy",s.stamp.isNotEmpty()){
                                edit(s.copy(stamp=if(it)java.time.LocalDate.now().toString().replace("-","·") else ""))
                            }
                        }else if(selected=="Frame"){
                            val f=s.reframe
                            Strip{
                                Choice("Rotate 90°"){edit(s.copy(turns=(s.turns+1)%4,reframe=f.rotated()))}
                                Choice("Mirror",f.mirror){edit(s.copy(reframe=f.copy(mirror=!f.mirror)))}
                                Choice("Reset frame"){edit(s.copy(crop=0,turns=0,reframe=Reframe()))}
                            }
                            FramePicker(s.crop){edit(s.copy(crop=it))}
                            Caption("Drag to reframe. Pinch to crop closer. Only the copy is trimmed.")
                            var tool by remember{mutableStateOf("Straighten")}
                            Tabs(listOf("Straighten","Crop zoom","Horizontal","Vertical"),tool){tool=it}
                            val v=when(tool){"Straighten"->f.degrees;"Crop zoom"->f.zoom;"Horizontal"->f.x;else->f.y}
                            val range=when(tool){"Straighten"->-15f..15f;"Crop zoom"->1f..4f;else->-1f..1f}
                            val unit=when(tool){"Straighten"->"${decimal(v)}°";"Crop zoom"->"${decimal(v)}×";else->"${(100*v).roundToInt()}%"}
                            if(tool=="Horizontal" && placement.travelX<1f || tool=="Vertical" && placement.travelY<1f)
                                Caption("Zoom in or choose a different aspect ratio to move the frame on this axis.")
                            else ArcDial(tool,v,range.start,range.endInclusive,if(tool=="Straighten").1f else .01f,
                                "$tool  $unit",if(tool=="Crop zoom")1f else 0f){n->
                                val next=when(tool){"Straighten"->f.copy(degrees=n);"Crop zoom"->f.copy(zoom=n)
                                    "Horizontal"->f.copy(x=n);else->f.copy(y=n)}
                                edit(s.copy(reframe=next),tool)
                            }
                        }
                        else if(selected=="Grade")GradePanel(s.grade){edit(s.copy(grade=it),"Grade")}
                        else if(selected!="Look" || s.look!=0){
                            val value=when(selected){
                                "Clarity"->s.clarity;"Fringing"->s.fringe
                                "Exposure"->s.ev
                                "Warmth"->s.warmth
                                "Tint"->s.tint
                                "Denoise"->s.denoise
                                "Highlights"->s.shoulder
                                "Chroma"->s.smooth
                                "Detail"->s.detail
                                "Texture"->s.texture;"Shadows"->s.shadows;"Bright tint"->s.highlights;"Corners"->s.falloff
                                else->s.strength/100f
                            }
                            val range=when(selected){"Exposure"->-3f..3f;"Warmth","Tint","Fringing"->-1f..1f;else->0f..1f}
                            val label=when(selected){"Highlights"->"Highlight roll-off";"Tint"->"Green / magenta";"Denoise"->"Shadow denoise";"Chroma"->"Chroma smoothing";else->selected}
                            val home=when(selected){
                                "Highlights"->defaults.shoulder;"Chroma"->defaults.smooth;"Detail"->defaults.detail
                                "Denoise"->defaults.denoise;"Look"->defaults.strength/100f;else->0f
                            }
                            ArcDial(label,value,range.start,range.endInclusive,if(selected=="Exposure").05f else .01f,
                                "$label   "+if(selected=="Exposure")"${decimal(value)} EV" else "${(value*100).roundToInt()}%",home){v->edit(when(selected){
                                "Clarity"->s.copy(clarity=v);"Fringing"->s.copy(fringe=v)
                                "Exposure"->s.copy(ev=v)
                                "Warmth"->s.copy(warmth=v)
                                "Tint"->s.copy(tint=v)
                                "Denoise"->s.copy(denoise=v)
                                "Highlights"->s.copy(shoulder=v)
                                "Chroma"->s.copy(smooth=v)
                                "Detail"->s.copy(detail=v)
                                "Texture"->s.copy(texture=v);"Shadows"->s.copy(shadows=v);"Bright tint"->s.copy(highlights=v);"Corners"->s.copy(falloff=v)
                                else->s.copy(strength=(v*100).roundToInt())
                            },selected)}
                        }
                    }
                }
            }
        }
        if(wide)Row(Modifier.fillMaxSize()){
            image(Modifier.fillMaxHeight().weight(1f))
            Box(Modifier.width(335.dp).padding(8.dp)){tools()}
        }else Column(Modifier.fillMaxSize()){
            image(Modifier.weight(1f).fillMaxWidth())
            Box(Modifier.heightIn(max=limit).padding(horizontal=6.dp,vertical=4.dp)){tools()}
        }
    }
}
@Composable private fun ReframePreview(bitmap:ImageBitmap,frame:Reframe,placement:Placement,change:(Reframe)->Unit){
    val latest by rememberUpdatedState(frame)
    val area by rememberUpdatedState(placement)
    val send by rememberUpdatedState(change)
    val aspect=bitmap.width.toFloat()/bitmap.height
    Box(Modifier.aspectRatio(aspect).clipToBounds().pointerInput(Unit){
        detectTransformGestures{_,pan,scale,_->
            send(latest.dragged(area,pan.x/size.width,pan.y/size.height,scale))
        }
    }){
        Image(bitmap,"Photo preview",Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()){
            for(i in 1..2){
                val x=size.width*i/3
                val y=size.height*i/3
                drawLine(Color.White.copy(.5f),androidx.compose.ui.geometry.Offset(x,0f),androidx.compose.ui.geometry.Offset(x,size.height))
                drawLine(Color.White.copy(.5f),androidx.compose.ui.geometry.Offset(0f,y),androidx.compose.ui.geometry.Offset(size.width,y))
            }
        }
    }
}

@Composable internal fun ZoomImage(bitmap:ImageBitmap,description:String,move:(Int)->Unit={}){
    var z by remember{mutableFloatStateOf(1f)}
    var offset by remember{mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)}
    val swipe by rememberUpdatedState(move)
    Box(Modifier.fillMaxSize().clipToBounds().pointerInput(Unit){
        detectTapGestures(onDoubleTap={z=if(z>1f)1f else 2f;offset=androidx.compose.ui.geometry.Offset.Zero})
    }.pointerInput(Unit){
        var distance=0f
        detectTransformGestures{_,pan,zoom,_->
            z=(z*zoom).coerceIn(1f,6f)
            val mx=(z-1f)*size.width/2;val my=(z-1f)*size.height/2
            offset=androidx.compose.ui.geometry.Offset((offset.x+pan.x).coerceIn(-mx,mx),(offset.y+pan.y).coerceIn(-my,my))
            if(z==1f && zoom==1f && kotlin.math.abs(pan.x)>kotlin.math.abs(pan.y)){
                distance+=pan.x
                if(kotlin.math.abs(distance)>size.width*.26f){swipe(if(distance>0)-1 else 1);distance=0f}
            }else distance=0f
        }
    }){
        Image(bitmap,description,Modifier.fillMaxSize().graphicsLayer{scaleX=z;scaleY=z;translationX=offset.x;translationY=offset.y})
    }
}
