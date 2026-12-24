package studio.galaxy.discovery

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.lazy.*
import androidx.compose.ui.draw.rotate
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

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.core.ImageCapture
import androidx.camera.view.PreviewView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.edit
import android.Manifest
import android.content.pm.PackageManager
import android.view.WindowManager

// One pending shutter per finder. Never transfer it to a replacement camera session.
internal suspend fun awaitLookFrame(current:()->Boolean,presented:()->Boolean):Boolean =
    withTimeoutOrNull(650L){
        while(current()){
            if(presented())return@withTimeoutOrNull true
            delay(16)
        }
        false
    }?:false

@Composable internal fun QuickCapture(activity:MainActivity,report:Report?,mode:Int,hardware:()->Unit,back:()->Unit) {
    val prefs=remember{printPrefs(activity)}
    var review by remember{mutableStateOf<String?>(null)}
    var gallery by remember{mutableStateOf(false)}
    var pro by remember{mutableStateOf(mode==6)}
    var photo by remember{mutableStateOf(mode!=7)}
    var recipe by remember{mutableStateOf(activity.sessionLook?:decodePrint(prefs.getString("default",null))?:decodePrint(prefs.getString("last",null))?:Emulsion())}
    SideEffect{activity.sessionLook=recipe}
    var chosen by remember{mutableStateOf("")}
    var photoCrop by remember{mutableIntStateOf(prefs.getInt("stillCrop",0).takeIf{it in stillFrames}?:0)}
    var movieCrop by remember{mutableIntStateOf(prefs.getInt("movieCrop",0).takeIf{it in movieFrames}?:0)}
    var grid by remember{mutableStateOf(prefs.getBoolean("grid",true))}
    var autoReview by remember{mutableStateOf(prefs.getBoolean("review",true))}
    var notice by remember{mutableStateOf("")}
    var classic by remember{mutableStateOf("Original")}
    val item=review
    if(item!=null){
        StudioTheme{Surface(Modifier.fillMaxSize(),color=bg){
            if(item.endsWith(".mp4"))ClipReview(activity,item){review=null}
            else PhotoEditor(activity,item,activity.getSharedPreferences("film-import",0).getString("last",null)){
                if(it){notice="Copy saved in Gallery";gallery=true}
                review=null
            }
        }}
        return
    }
    if(gallery){StudioTheme{Surface(Modifier.fillMaxSize(),color=bg){Takes(activity){gallery=false}}};return}
    if(pro){ProCamera(activity,report,back,{photo=false;pro=false},hardware,recipe,{
        chosen="";classic="Original";recipe=it
        prefs.edit{putString("last",encodePrint(it))}
    }){photo=true;pro=false};return}
    val job=rememberCoroutineScope()
    var lenses by remember {mutableStateOf<List<LensSpec>>(emptyList())}
    var id by remember {mutableStateOf("")}

    val options=remember(report,id){quickOptions(report,id)}
    var selected by remember(id,photo){mutableStateOf<Candidate?>(null)}
    val profile=selected?.takeIf{it in options}
    val fast=profile?.takeIf{it.mode=="FAST"}
    val title=if(fast!=null)"Slow ${fast.requestedFps/30}×" else profile?.label?:"HD 30"
    val supportsLooks=fast==null && profile?.mode!="HDR"
    val legacy=photo && classic!="Original"
    val look=if(supportsLooks && !legacy)recipe else Emulsion()
    val styled=look!=Emulsion()
    val crop=if(photo)photoCrop else if(supportsLooks)movieCrop else 0
    val videoFrame=if(photo)0 else crop
    var shots by remember(id,photo){mutableIntStateOf(1)}
    var bracket by remember(id,photo){mutableFloatStateOf(0f)}
    var buffered by remember(id,photo){mutableStateOf(false)}
    var holding by remember{mutableStateOf(false)}
    var interval by remember{mutableIntStateOf(3)}
    var front by remember{mutableStateOf<String?>(null)}
    var timer by remember {mutableIntStateOf(0)}

    var flash by remember(id,photo) {mutableIntStateOf(ImageCapture.FLASH_MODE_OFF)}
    var open by remember {mutableStateOf(false)}
    var mic by remember {mutableStateOf(false)}
    var message by remember {mutableStateOf(notice.ifBlank{"Press the shutter to open the camera"})}
    var busy by remember {mutableStateOf(false)}
    var countdown by remember{mutableIntStateOf(0)}
    var videoPhase by remember {mutableStateOf(QuickVideoPhase.IDLE)}
    val rolling=videoPhase==QuickVideoPhase.RECORDING
    var reading by remember {mutableStateOf<SoundReading?>(null)}
    var requestedEv by remember(id,photo){mutableIntStateOf(0)}
    var zoom by remember(id,photo) {mutableFloatStateOf(1f)}
    var actual by remember {mutableStateOf<Float?>(null)}
    val stops=remember(report,id){measuredStops(report,id)}
    var zoomMin by remember {mutableFloatStateOf(1f)}
    var zoomMax by remember {mutableFloatStateOf(1f)}
    var task by remember {mutableStateOf<Job?>(null)}
    val view=remember {PreviewView(activity).apply{
        implementationMode=PreviewView.ImplementationMode.COMPATIBLE
        scaleType=PreviewView.ScaleType.FIT_CENTER
    }}
    val permission=rememberLauncherForActivityResult(RequestPermission()){ok->
        mic=ok && (profile==null || profile.mode=="VIDEO")
        message=if(mic)"Microphone armed for next take" else "Microphone denied · silent available"
    }
    val cameraGrant=rememberLauncherForActivityResult(RequestPermission()){ok->
        if(ok){
            activity.ensureDiscovery()
            if(id.isBlank())job.launch{
                lenses=runCatching{standardLenses(activity)}.getOrDefault(emptyList())
                id=lenses.firstOrNull()?.id.orEmpty()
                if(id.isBlank())message="No rear lens available"
                else open=true
            }else open=true
        }
        message=if(ok)"Opening camera preview" else "Camera permission required"
    }
    LaunchedEffect(Unit) {
        front=withContext(Dispatchers.IO){runCatching{
            val m=activity.getSystemService(android.hardware.camera2.CameraManager::class.java)
            m.cameraIdList.firstOrNull{m.getCameraCharacteristics(it)[android.hardware.camera2.CameraCharacteristics.LENS_FACING]==android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT}
        }.getOrNull()}
        lenses=runCatching{standardLenses(activity)}.getOrDefault(emptyList())
        id=lenses.firstOrNull()?.id.orEmpty()
        if(id.isEmpty() && activity.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)message="No public rear camera found. Check camera access."
    }
    var sheet by remember {mutableStateOf("")}
    var compare by remember(sheet,open){mutableStateOf(false)}
    var eyeEnabled by remember{mutableStateOf(prefs.getBoolean("eyePriority",false))}
    var eyeSide by remember{mutableStateOf(EyeSide.AUTO)}
    val showing=if(compare)Emulsion() else look
    // Keep the processor warm when sliding across Original. Clean takes retain their direct route.
    var captureRoute by remember{mutableStateOf(false)}
    var warm by remember(open,photo,id,profile){mutableStateOf(false)}
    val browsing=sheet in creativeSections || sheet in listOf("Recipes","Advanced tune")
    LaunchedEffect(styled,browsing,open,photo,id,profile){
        if(styled && open)warm=true
        if(!photo && !styled && !browsing)warm=false
    }
    val effectRoute=supportsLooks && (styled || if(busy)captureRoute else warm && (photo || browsing))
    val zsl=buffered && allowZsl(photo,!styled && !legacy,crop==0,flash==ImageCapture.FLASH_MODE_OFF,shots==1 && timer==0)
    var session by remember(id,photo,profile,videoFrame,effectRoute,open,zsl){mutableStateOf<QuickSession?>(null)}
    var appliedZoom by remember(session){mutableFloatStateOf(1f)}
    val exposure=session?.camera?.cameraInfo?.exposureState
    fun bracketFor(spacing:Float):List<Int>?{
        val state=exposure?:return null
        if(!state.isExposureCompensationSupported || flash!=ImageCapture.FLASH_MODE_OFF ||
            session?.locks?.value?.ae!=LockReading.OFF)return null
        val limits=state.exposureCompensationRange
        return bracketIndices(requestedEv,state.exposureCompensationStep.toFloat(),limits.lower,limits.upper,spacing)
    }
    fun actualSpacing(spacing:Float):Float{
        val step=exposure?.exposureCompensationStep?.toFloat()?:return spacing
        return bracketFor(spacing)?.let{bracketSpacing(it,step)}?:spacing
    }
    fun leave() {
        if(open)message="Camera closed · press shutter to reopen"
        session?.stop()
        holding=false
        task?.cancel()
        open=false;mic=false;session=null;videoPhase=QuickVideoPhase.IDLE;reading=null
    }
    val canOpen=id.isNotBlank() || activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED
    fun openCamera(){
        if(activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
            cameraGrant.launch(Manifest.permission.CAMERA)
        else open=true
    }
    BackHandler {if(sheet.isNotEmpty())sheet="" else if(open)leave() else back()}
    val leaveCurrent by rememberUpdatedState(::leave)
    DisposableEffect(activity) {
        val observer=LifecycleEventObserver{_,e->if(e==Lifecycle.Event.ON_PAUSE)leaveCurrent()}
        activity.lifecycle.addObserver(observer)
        onDispose{activity.lifecycle.removeObserver(observer);leaveCurrent()}
    }
    DisposableEffect(open) {
        if(open)activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose{activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
    }
    val printFrame=if(photo)crop else 0
    LaunchedEffect(session,showing,printFrame){session?.show(showing,printFrame)}
    LaunchedEffect(open,photo,id,profile,effectRoute,videoFrame,zsl) {
        if(!open || id.isBlank())return@LaunchedEffect
        session=null;zoomMin=1f;zoomMax=1f;actual=null
        try {
            quickSession(activity,activity,id,photo,view,profile?.takeUnless{it.mode=="FAST"},showing,videoFrame,effectRoute,zsl){s->
                session=s
                zoomMax=s.camera.cameraInfo.zoomState.value?.maxZoomRatio?.coerceIn(1f,10f)?:1f
                val state=s.camera.cameraInfo
                zoomMin=state.zoomState.value?.minZoomRatio?.coerceIn(.1f,1f)?:1f
                zoom=zoom.coerceIn(zoomMin,zoomMax)
                if(requestedEv!=0){
                    val exposure=state.exposureState
                    if(exposure.isExposureCompensationSupported && exposure.exposureCompensationRange.contains(requestedEv)){
                        val target=requestedEv
                        val result=s.camera.cameraControl.setExposureCompensationIndex(target)
                        result.addListener({
                            if(session===s && requestedEv==target)runCatching{result.get()}.onFailure{
                                requestedEv=state.exposureState.exposureCompensationIndex
                                message="Exposure reset for this camera"
                            }
                        },activity.mainExecutor)
                    }else requestedEv=0
                }
                if(!state.hasFlashUnit())flash=ImageCapture.FLASH_MODE_OFF
                if(zsl && !s.zslRequested){
                    message="Buffered shutter unavailable · using standard capture"
                    return@quickSession
                }
                message=if(photo)"JPEG · tap to meter" else if(fast!=null)"Frame now · ${fast.seconds}s silent burst without live preview" else if(profile!=null)"$title · experimental" else if(styled)"Baked into SDR video · settings lock on record" else if(crop!=0)"SDR · cropped output" else if(30 !in eligibleRates(report,id) && id!=front)"Record 12 s silent in Original · Native to check Cinema support." else "1080p30 · automatic controls"
            }
        } catch(e:CancellationException){throw e}
        catch(e:Exception){
            open=false;mic=false
            message=if(effectRoute || crop!=0)e.message?:"Choose Original and Native to retry" else if(profile!=null)"Profile unavailable · HD 30 selected. Reopen to retry." else e.message?:"Preview failed"
            if(!styled && crop==0)selected=null
        }
        finally{session=null}
    }
    DisposableEffect(session){
        val state=session?.camera?.cameraInfo?.zoomState
        val observe=Observer<androidx.camera.core.ZoomState>{v->
            actual=v.zoomRatio
            zoomMin=v.minZoomRatio.coerceIn(.1f,1f)
            zoomMax=v.maxZoomRatio.coerceIn(1f,10f)
        }
        state?.observe(activity,observe)
        onDispose{state?.removeObserver(observe)}
    }
    fun capture(burst:Boolean=false){
        if(compare)return
        val s=session?:return
        if(videoPhase==QuickVideoPhase.RECORDING || videoPhase==QuickVideoPhase.STARTING){
            videoPhase=QuickVideoPhase.FINALIZING
            message="Saving…"
            s.stop()
            return
        }
        if(busy)return
        if(fast!=null){
            val turn=view.display?.rotation?:0
            val option=fast
            leave()
            busy=true
            message="Opening high-speed sensor…"
            task=job.launch{
                try{message=slowBurst(activity,option,turn){message=it}}
                catch(e:CancellationException){message="Burst interrupted";throw e}
                catch(e:Exception){message=e.message?:"High-speed capture failed"}
                finally{busy=false}
            }
            return
        }
        val shutterMs=android.os.SystemClock.elapsedRealtime()
        val baseEv=requestedEv
        val series=if(photo && bracket>0f)bracketFor(bracket)?:run{
            message="Bracket unavailable · check EV, AE lock and flash"
            return
        } else null
        captureRoute=effectRoute
        busy=true
        task=job.launch {
            try {
                val frameZoom=zoom
                if(!s.ready(look,printFrame) || appliedZoom!=frameZoom){
                    message="Applying zoom and look…"
                    if(!awaitLookFrame({session===s},{s.ready(look,printFrame) && appliedZoom==frameZoom})){
                        message="Preview changed · press shutter again"
                        return@launch
                    }
                }
                ensureActive()
                if(session!==s)return@launch
                if(photo) {
                    for(i in timer downTo 1){countdown=i;message="Shutter in $i";delay(1000)}
                    countdown=0
                    val total=if(burst)10 else series?.size?:shots
                    val print=when{
                        legacy->photoStyle(classic).copy(crop=crop)
                        styled || crop!=0->look.print(crop)
                        else->null
                    }
                    if(total>1)s.preflight(total,print!=null)
                    try{
                        for(i in 0 until total){
                            ensureActive()
                            fun submit()=eligibleStill(session===s,burst,i,holding)
                            if(!submit())break
                            message="Saving JPEG ${i+1} / $total"
                            if(series!=null)s.setBracketEv(series[i])
                            val saved=s.still(flash,print,shutterMs,series?.get(i),::submit){n->
                                activity.runOnUiThread{if(busy && session===s)message="Rendering · $n%"}
                            }
                            if(saved==null){
                                message=if(session===s)"$i JPEGs saved" else "Capture interrupted"
                                break
                            }
                            message=saved
                            ensureActive()
                            if(message.contains("failed"))break
                            if(i+1<total && series==null && !burst)for(t in interval downTo 1){
                                message="Next JPEG in $t s · ${i+1} / $total"
                                delay(1000)
                            }
                        }
                    }finally{
                        if(series!=null && session===s)withContext(NonCancellable){
                            try{s.setBracketEv(baseEv)}catch(e:Exception){
                                requestedEv=s.camera.cameraInfo.exposureState.exposureCompensationIndex
                                error("Check exposure · could not restore EV")
                            }
                        }
                    }
                    shots=1;bracket=0f
                    if(session===s && autoReview && !message.contains("failed"))review=s.lastPhoto
                } else {
                    videoPhase=QuickVideoPhase.STARTING
                    message="Starting recorder…"
                    message=s.video(mic,activity::qualify,recording={active->
                        if(session===s && videoPhase!=QuickVideoPhase.IDLE){
                            videoPhase=if(active)videoPhase.onRecorderStart() else QuickVideoPhase.FINALIZING
                            message=if(videoPhase==QuickVideoPhase.RECORDING)"Recording" else "Saving…"
                        }
                    }){if(session===s)reading=it}
                    ensureActive()
                    if(autoReview)review=s.lastMovie
                }
            } catch(e:CancellationException){message="Capture interrupted";throw e}
            catch(e:Exception){message=e.message?:"Capture failed"}
            finally {countdown=0;busy=false;videoPhase=QuickVideoPhase.IDLE;mic=false;reading=null}
        }
    }
    VolumeShutter(activity,open && session!=null && (!busy || rolling) && sheet.isEmpty()){capture()}
    fun choose(next:Emulsion){
        classic="Original"
        recipe=next
    }
    // Coalesce wheel and pinch writes. A superseded camera request cannot roll back a newer one.
    LaunchedEffect(session){
        val s=session?:return@LaunchedEffect
        var submitted=1f
        var generation=0L
        snapshotFlow{zoom}.collect{
            withFrameNanos{}
            val requested=zoom.coerceIn(zoomMin,zoomMax)
            if(session!==s || requested==submitted)return@collect
            submitted=requested
            val token=++generation
            appliedZoom=Float.NaN
            val applied=s.camera.cameraControl.setZoomRatio(requested)
            applied.addListener({
                if(session===s && token==generation){
                    runCatching{applied.get()}.onSuccess{appliedZoom=requested}.onFailure{
                        submitted=(s.camera.cameraInfo.zoomState.value?.zoomRatio?:1f).coerceIn(zoomMin,zoomMax)
                        appliedZoom=submitted
                        if(zoom!=requested)return@onFailure
                        zoom=submitted
                        message="Zoom unavailable"
                    }
                }
            },activity.mainExecutor)
        }
    }
    fun setZoom(value:Float){
        if(session!=null && value.isFinite())zoom=value.coerceIn(zoomMin,zoomMax)
    }
    fun toggleGrid(){grid=!grid;prefs.edit{putBoolean("grid",grid)}}
    LaunchedEffect(recipe){delay(200);prefs.edit{putString("last",encodePrint(recipe))}}
    val lastRecipe by rememberUpdatedState(recipe)
    DisposableEffect(prefs){onDispose{prefs.edit{putString("last",encodePrint(lastRecipe))}}}
    val personal=remember(chosen,recipe,sheet){
        chosen.takeIf{it.isNotBlank() && decodePrint(prefs.getString("saved/$it",null))?.id==recipe.id}
    }
    val display=if(legacy)"$classic · after capture" else if(personal!=null && supportsLooks){
        personal+if(decodePrint(prefs.getString("saved/$personal",null))==recipe)"" else " · edited"
    }else rendering(look.id).name+if(look.modified)" · edited" else ""
    val format=when{
        !photo->title
        bracket>0f->"3 · ±${decimal(actualSpacing(bracket))} EV"
        shots!=1->"$shots shots"
        session?.zslRequested==true->"ZSL requested"
        else->"JPEG"
    }
    val status=if(busy || !open)message else listOfNotNull(
        if(photo && flash!=ImageCapture.FLASH_MODE_OFF)if(flash==ImageCapture.FLASH_MODE_ON)"Flash on" else "Auto flash" else null,
        if(photo && timer>0)"$timer s" else null,
        if(!photo && mic)"Microphone armed" else null,
        message
    ).joinToString("   /   ")
    val eye=session?.eyeFocus?.collectAsState()?.value?:EyeFocusState()
    LaunchedEffect(session,eyeEnabled,eyeSide,crop){
        session?.setEyeSide(eyeSide)
        session?.setEyePriority(eyeEnabled && fast==null,if(photo)crop else 0)
    }
    val locks=session?.locks?.collectAsState()?.value?:CameraLocks()
    val exposureHeld=locks.ae!=LockReading.OFF
    val focusPinned=eye.pinned
    val held=focusPinned || exposureHeld
    val allowAe=(!photo || flash==ImageCapture.FLASH_MODE_OFF && bracket==0f) && fast==null
    fun unpin(){
        session?.unpinMetering()
        message=if(session?.lockExposure(false)==false)"Exposure release unavailable" else "Locks released"
    }
    val priority=eyeEnabled && eye.supported && fast==null
    val scene=if(open && !busy && sheet in listOf("Looks","Recipes"))liveScene(session,view,effectRoute) else null
    fun setFrame(i:Int){
        if(photo){photoCrop=i;prefs.edit{putInt("stillCrop",i)}}
        else{movieCrop=i;prefs.edit{putInt("movieCrop",i)}}
    }
    fun switchMode(t:String){
        sheet=""
        when(t){
            "Cinema"->{leave();back()}
            "Pro photo"->{leave();pro=true}
            else->{photo=t=="Photo";mic=false}
        }
    }
    fun toggleMic(){
        if(mic)mic=false
        else if(activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)mic=true
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun toggleEye(){
        eyeEnabled=!eyeEnabled
        prefs.edit{putBoolean("eyePriority",eyeEnabled)}
        message=if(eyeEnabled)"Subject focus enabled" else "Normal autofocus"
    }
    fun flip(){
        val other=if(id==front)lenses.firstOrNull()?.id else front
        if(other!=null){mic=false;shots=1;id=other;sheet=""}
        else sheet="Quick controls"
    }
    val canFlip=front!=null && lenses.isNotEmpty()
    val initialHint="Press the shutter to open the camera"
    var hint by remember{mutableStateOf("")}
    LaunchedEffect(status,open,busy){
        hint=when {
            busy->status
            status==initialHint || message=="JPEG · tap to meter" || message=="Camera closed"->""
            else->status
        }
        if(!busy && open && session!=null){delay(3200);hint=""}
    }
    StudioTheme {
        // Leave margins outside the negotiated preview neutral. Never pull a GPU
        // frame back through TextureView just to tint the controls.
        BoxWithConstraints(Modifier.fillMaxSize().background(bg)){
            val wide=maxWidth>maxHeight
            val compact=maxHeight<680.dp
            val left=LocalPrefs.current.left
            val side=if(wide)minOf(298.dp,maxWidth*.46f) else 0.dp
            val tools=sheet in listOf("Quick controls","Settings","Recipes","Advanced tune","Focus","Recording")
            val inline=if(tools || busy)"" else sheet
            val bottom=if(wide)0.dp else if(compact)120.dp else 161.dp
            val top=if(wide)0.dp else 46.dp
            val inset=WindowInsets.safeDrawing.asPaddingValues()
            // PreviewView owns the pixel mapping. Leave the full negotiated frame visible at all times.
            Box(Modifier.fillMaxSize().then(if(open)Modifier.padding(inset)
                .padding(start=if(left)side else 0.dp,end=if(left)0.dp else side,top=top,bottom=bottom)
                else Modifier),contentAlignment=Alignment.Center){
                if(!open && !busy)PrintSample(if(compare)Emulsion() else look.forMonitor(!photo),Modifier.fillMaxSize(),cover=true)
                BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                    val aspect=session?.previewAspect?:if(wide)4f/3 else if(photo).75f else 9f/16
                    val guide=if(photo || !open)frames[crop] else frames[0]
                    val fw=if(open)minOf(maxWidth,maxHeight*aspect) else maxWidth
                    val fh=if(open)fw/aspect else maxHeight
                    if(open)AndroidView(factory={view},modifier=Modifier.size(fw,fh))
                    val ready=open && session!=null
                    if(ready || !open && !busy && (crop!=0 || grid))Box(Modifier.size(fw,fh),contentAlignment=Alignment.Center){
                        var point by remember(session,guide,fw,fh){mutableStateOf<Offset?>(null)}
                        LaunchedEffect(point){delay(2800);point=null}
                        val latestZoom by rememberUpdatedState(zoom)
                        val changeZoom by rememberUpdatedState<(Float)->Unit>{setZoom(it)}
                        Canvas(Modifier.fillMaxSize().pointerInput(session,guide,busy,rolling,allowAe){
                            detectTapGestures(onLongPress={p->
                                val s=session?:return@detectTapGestures
                                if(busy || fast!=null)return@detectTapGestures
                                val area=guide.crop(size.width,size.height)
                                if(p.x<area.left || p.x>=area.left+area.width || p.y<area.top || p.y>=area.top+area.height)return@detectTapGestures
                                point=p
                                if(allowAe && s.canLockExposure && !s.lockExposure(true))message="Exposure lock unavailable"
                                runCatching{s.focus(p.x,p.y,pin=true){if(session===s && !busy)message=it}}
                                    .onFailure{message="Metering unavailable"}
                            }){p->
                                val s=session?:return@detectTapGestures
                                if((busy && !rolling) || fast!=null)return@detectTapGestures
                                val area=guide.crop(size.width,size.height)
                                if(p.x<area.left || p.x>=area.left+area.width || p.y<area.top || p.y>=area.top+area.height)return@detectTapGestures
                                if(s.selectSubject(p.x,p.y)){
                                    point=null
                                    if(!rolling)message="Following tapped subject"
                                    return@detectTapGestures
                                }
                                if(rolling)return@detectTapGestures
                                point=p
                                runCatching{s.focus(p.x,p.y){if(session===s && !busy)message=it}}
                                    .onFailure{message="Focus unavailable"}
                            }
                        }.pointerInput(session,busy){
                            if(ready && !busy && fast==null)detectTransformGestures{_,_,factor,_->
                                if(factor!=1f)changeZoom(latestZoom*factor)
                            }
                        }){
                            val box=guide.crop(size.width.roundToInt(),size.height.roundToInt())
                            val x=box.left.toFloat();val y=box.top.toFloat()
                            val w=box.width.toFloat();val h=box.height.toFloat()
                            val mask=Color.Black.copy(if(ready).76f else .4f)
                            drawRect(mask,size=Size(x,size.height))
                            drawRect(mask,Offset(x+w,0f),Size(max(0f,size.width-w-x),size.height))
                            drawRect(mask,size=Size(size.width,y))
                            drawRect(mask,Offset(0f,y+h),Size(size.width,max(0f,size.height-h-y)))
                            if(crop!=0)drawRect(Color.White.copy(.58f),Offset(x,y),Size(w,h),style=Stroke(1.dp.toPx()))
                            if(grid && (ready || crop!=0 || inline=="Tools"))for(i in 1..2){
                                val u=x+w*i/3;val v=y+h*i/3
                                drawLine(Color.White.copy(.45f),Offset(u,y),Offset(u,y+h))
                                drawLine(Color.White.copy(.45f),Offset(x,v),Offset(x+w,v))
                            }
                        }
                        if(priority && point==null && eye.x!=null && eye.y!=null){
                            SubjectMarker(Offset(checkNotNull(eye.x),checkNotNull(eye.y)),eye.eye,eye.confirmed)
                        }
                        point?.let{p->key(p){
                            AnimatedFocus(p)
                            if(!busy && sheet.isEmpty() && session?.camera?.cameraInfo?.exposureState?.isExposureCompensationSupported==true){
                                Box(Modifier.align(Alignment.TopStart).absoluteOffset{
                                    val button=48.dp.roundToPx()
                                    val gap=34.dp.roundToPx()
                                    val leftEdge=if(p.x+gap+button<=fw.roundToPx())p.x+gap else p.x-gap-button
                                    IntOffset(leftEdge.roundToInt().coerceIn(0,(fw.roundToPx()-button).coerceAtLeast(0)),
                                        (p.y-button/2).roundToInt().coerceIn(0,(fh.roundToPx()-button).coerceAtLeast(0)))
                                }){
                                    GlassButton("Adjust metered exposure","Exposure",true){point=null;sheet="Camera EV"}
                                }
                            }
                        }}
                    }
                }
            }
            if(countdown>0)Box(Modifier.align(Alignment.Center).size(106.dp).frost(Color.Black.copy(.42f)),contentAlignment=Alignment.Center){
                AnimatedContent(countdown,transitionSpec={
                    (scaleIn(initialScale=.72f)+fadeIn()) togetherWith fadeOut(tween(100))
                },label="Shutter timer"){second->
                    Text(second.toString(),fontSize=56.sp,fontWeight=FontWeight.Medium,color=paper)
                }
            }
            val grading=inline in creativeSections
            val highContrast=LocalPrefs.current.highContrast
            val reduced=LocalPrefs.current.reducedMotion
            val lower=if(grading).84f else if(inline.isEmpty()).74f else .60f
            val fade=if(wide)Brush.horizontalGradient(if(left)listOf(Color.Black.copy(if(highContrast).82f else .64f),Color.Transparent,Color.Transparent)
                else listOf(Color.Transparent,Color.Transparent,Color.Black.copy(if(highContrast).82f else .64f))) else
                Brush.verticalGradient(0f to Color.Black.copy(if(highContrast).62f else .42f),.14f to Color.Transparent,
                    (lower-.12f) to Color.Transparent,lower to Color.Black.copy(if(highContrast).36f else .18f),1f to Color.Black.copy(if(highContrast).78f else .56f))
            Box(Modifier.fillMaxSize().background(fade))
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()){
                val height=maxHeight
                val headerWidth=maxWidth-side
                val header=Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(start=if(left)side+6.dp else 6.dp,end=if(left)6.dp else side+6.dp,top=6.dp)
                if(!busy)Row(header,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    if(photo){
                        val has=session?.camera?.cameraInfo?.hasFlashUnit()==true
                        GlassButton("Flash",if(flash==2)"Flash off" else "Flash",flash!=2,note=if(flash==0)"A" else ""){
                            if(exposureHeld)message="Release AE before changing flash"
                            else if(bracket>0f)message="Choose single capture before enabling flash"
                            else if(has)flash=(flash+1)%3 else message=if(!open)"Open the camera to check flash" else "No flash on this lens"
                        }
                    }else GlassButton("Microphone",if(mic)"Microphone" else "Mute",mic,profile==null || profile?.mode=="VIDEO",action=::toggleMic)
                    if(!photo && headerWidth>=370.dp)CaptureFormat(title,output=if(styled)"Baked" else "Clean"){sheet="Recording"}
                    Box(Modifier.height(48.dp).widthIn(min=48.dp).clip(CircleShape).clickable(enabled=supportsLooks,role=Role.Button){sheet="Frame"},contentAlignment=Alignment.Center){
                        Text(frames[crop].label,Modifier.frost().padding(horizontal=11.dp,vertical=7.dp),
                            color=if(crop!=0)gold else Color.White,fontSize=13.sp,fontWeight=FontWeight.SemiBold)
                    }
                    GlassButton("Adjust",if(sheet=="Tools")"Dismiss" else "Open tools",sheet=="Tools"){sheet=if(sheet=="Tools")"" else "Tools"}
                    if(!wide || headerWidth>295.dp)GlassButton("Subject focus","Eye",priority,fast==null){
                        if(eye.supported)toggleEye() else sheet="Focus"
                    }
                    GlassButton("Settings","Settings"){sheet="Settings"}
                }
                Column(Modifier.align(Alignment.TopCenter).padding(start=if(left)side+14.dp else 14.dp,end=if(left)14.dp else side+14.dp,
                    top=if(busy)8.dp else 62.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)){
                    if(rolling){
                        val seconds=reading?.seconds?:0
                        Row(Modifier.frost(Color.Black.copy(.74f)).padding(horizontal=14.dp,vertical=7.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                            Box(Modifier.size(9.dp).background(tally,CircleShape))
                            MeterText("REC   %02d:%02d   ".format(seconds/60,seconds%60)+if(mic)reading?.state?:"Mic" else "Silent",paper,16)
                        }
                        if(held || priority)Box(Modifier.frost().padding(horizontal=10.dp,vertical=4.dp)){
                            MeterText(listOfNotNull(locks.text.takeIf{held},eye.message.takeIf{priority && !focusPinned}).joinToString(" · "),gold,13)
                        }
                        if(mic)LinearProgressIndicator(progress={reading?.amplitude?.toFloat()?:0f},modifier=Modifier.width(110.dp),color=gold)
                    }else if(!open && !busy)Box(Modifier.frost(Color.Black.copy(.4f)).clickable(enabled=canOpen,role=Role.Button){openCamera()}
                        .padding(horizontal=12.dp,vertical=5.dp)){
                        Text("Sample  ·  Open camera",color=Color.White,style=MaterialTheme.typography.labelMedium)
                    }else if(held || priority || timer>0 && photo || !photo || shots>1 || zsl){
                        val info=listOfNotNull(
                            if(held)locks.text+" · Release" else if(priority)eye.message else null,
                            if(photo && timer>0)"${timer}s" else null,
                            if(!photo || shots>1 || zsl)format else null
                        ).joinToString("  ·  ")
                        Box(Modifier.frost().then(if(held)Modifier.clickable(enabled=!busy,role=Role.Button,onClick=::unpin)
                            else Modifier).padding(horizontal=10.dp,vertical=4.dp)){MeterText(info,if(held || priority)gold else paper)}
                    }
                    if(!rolling && hint.isNotEmpty())Text(hint,Modifier.background(Color.Black.copy(.64f),rounded).padding(horizontal=12.dp,vertical=6.dp),
                        color=paper,style=MaterialTheme.typography.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis)
                }
                Column(Modifier.align(if(!wide)Alignment.BottomCenter else if(left)Alignment.CenterStart else Alignment.CenterEnd)
                    .then(if(wide)Modifier.width(side).verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth())
                    .padding(bottom=if(compact)4.dp else 17.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    if(!busy){
                        if(inline=="" && session!=null && zoomMax>zoomMin && fast==null){
                            val positions=(listOf(zoomMin,1f,2f,3f)+stops).filter{it in zoomMin..zoomMax}
                                .distinctBy{(it*10).roundToInt()}.sorted().take(5)
                            Row(Modifier.frost(Color.Black.copy(.41f)),verticalAlignment=Alignment.CenterVertically){
                                val nearest=positions.minByOrNull{abs((actual?:zoom)-it)}
                                for(z in positions){
                                    val on=nearest==z
                                    Box(Modifier.size(48.dp).semantics{
                                        this.selected=on
                                        if(on)contentDescription="Expand zoom wheel"
                                    }.clickable(role=Role.Button){
                                        if(on)sheet="Zoom" else setZoom(z)
                                    },contentAlignment=Alignment.Center){
                                        Box(Modifier.size(39.dp).background(if(on)Color.White.copy(.18f) else Color.Transparent,CircleShape),contentAlignment=Alignment.Center){
                                            MeterText(decimal(if(on)actual?:zoom else z).removeSuffix(".0")+if(on)"×" else "",if(on)gold else paper,14)
                                        }
                                    }
                                }
                            }
                        }
                        if(grading){
                            Box(Modifier.padding(horizontal=14.dp)){
                                CreativeSections(inline){sheet=it}
                            }
                            Spacer(Modifier.height(5.dp))
                        }
                        AnimatedContent(inline,transitionSpec={
                            if(reduced)(EnterTransition.None togetherWith ExitTransition.None).using(null)
                            else ((fadeIn(tween(155))+slideInVertically(tween(180)){it/9}) togetherWith fadeOut(tween(90)))
                                .using(SizeTransform(clip=true){_,_->tween(180,easing=FastOutSlowInEasing)})
                        },label="Live controls"){tab->
                            Column(Modifier.fillMaxWidth().padding(horizontal=9.dp)
                                .then(if(tab in creativeSections)Modifier.lookGlass(highContrast).padding(horizontal=6.dp) else Modifier),
                                horizontalAlignment=Alignment.CenterHorizontally){
                                when(tab){
                                    "Tools"->{
                                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                            GlassButton("Close","Dismiss",flat=true){sheet=""}
                                            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                                                MeterText(if(photo)"Photo controls" else "Video controls",Color.White,15)
                                            }
                                            GlassButton("All controls","More",flat=true){sheet="Quick controls"}
                                        }
                                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.SpaceEvenly){
                                            @Composable fun shortcut(name:String,icon:String,on:Boolean=false,enabled:Boolean=true,action:()->Unit){
                                                Column(Modifier.width(68.dp).height(76.dp).semantics{this.selected=on}
                                                    .clickable(enabled=enabled,role=Role.Button,onClick=action),
                                                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)){
                                                    val tint=if(on)gold else if(enabled)Color.White else muted.copy(.6f)
                                                    Box(Modifier.size(44.dp).frost(),contentAlignment=Alignment.Center){Glyph(icon,tint,21)}
                                                    MeterText(name,tint,12)
                                                }
                                            }
                                            if(photo)shortcut(if(timer==0)"Timer" else "${timer}s","Timer",timer>0){
                                                timer=when(timer){0->3;3->10;else->0}
                                            }else shortcut(title,"Video"){sheet="Recording"}
                                            shortcut("Grid","Grid",grid,action=::toggleGrid)
                                            shortcut("Focus","Eye",priority,fast==null){sheet="Focus"}
                                            shortcut("Camera EV","Exposure",requestedEv!=0,session?.camera?.cameraInfo?.exposureState?.isExposureCompensationSupported==true){sheet="Camera EV"}
                                            shortcut("Recipes","Presets",false,supportsLooks){sheet="Recipes"}
                                            shortcut("Settings","Settings"){sheet="Settings"}
                                        }
                                    }
                                    "Looks"->{
                                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                            GlassButton("Close","Dismiss",flat=true){sheet=""}
                                            GlassButton("Compare original","Compare",compare,flat=true){compare=!compare}
                                            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                                                MeterText(if(compare)"Original" else display,gold,15)
                                            }
                                            GlassButton("Recipes","Presets",flat=true){sheet="Recipes"}
                                            GlassButton("Reset look","Reset",flat=true){choose(Emulsion(look.id))}
                                        }
                                        LookRail(look,scene,!open,video=!photo){chosen="";compare=false;choose(it)}
                                        if(look.id!="original" && !compare && !compact){
                                            ArcDial("Live look strength",look.strength,0f,1f,.01f,
                                                "Strength   ${(look.strength*100).roundToInt()}%",1f){choose(look.copy(strength=it))}
                                        }
                                        if(!wide){
                                            val modeNote=when{
                                                compare->"Comparing unstyled original"
                                                photo && (legacy || styled || crop!=0)->"Original + print"
                                                photo->"Clean JPEG original"
                                                !styled->"Clean SDR video"
                                                else->"Baked into SDR video"
                                            }
                                            Row(Modifier.padding(top=2.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically,
                                                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                                Text(rendering(look.id).description,Modifier.weight(1f,fill=false),
                                                    style=MaterialTheme.typography.bodySmall,color=paper.copy(.92f),maxLines=1,overflow=TextOverflow.Ellipsis)
                                                Text(modeNote,Modifier.background(Color.White.copy(.10f),CircleShape)
                                                    .border(.5.dp,Color.White.copy(.18f),CircleShape)
                                                    .padding(horizontal=7.dp,vertical=2.dp),
                                                    color=if(!styled || compare)muted else gold,
                                                    fontSize=10.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
                                            }
                                        }
                                    }
                                    "Colour","Effects"->{
                                        val effects=tab=="Effects"
                                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                            GlassButton("Close","Dismiss",flat=true){sheet=""}
                                            GlassButton(if(effects)"Reset effects" else "Reset colour","Reset",flat=true){
                                                choose(look.resetSection(effects))
                                            }
                                            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){MeterText(display,paper,14)}
                                            GlassButton("Recipes","Presets",flat=true){sheet="Recipes"}
                                            GlassButton("All adjustments","More",flat=true){sheet="Advanced tune"}
                                        }
                                        FinderTune(look,::choose,effects)
                                    }
                                    "Zoom","Camera EV"->{
                                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                            GlassButton("Close","Dismiss",flat=true){sheet=""}
                                            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){MeterText(tab,paper,15)}
                                            Spacer(Modifier.width(48.dp))
                                        }
                                        if(tab=="Zoom")ZoomWheel(zoom,zoomMin,zoomMax,stops,actual,::setZoom)
                                        else if(exposureHeld)Choice("Release AE to adjust EV",true){session?.lockExposure(false)}
                                        else session?.let{s->CameraEv(s,requestedEv,{n->if(session===s)requestedEv=n}){if(session===s)message=it}}
                                    }
                                    "Frame"->{
                                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                            GlassButton("Close","Dismiss",flat=true){sheet=""}
                                            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                                                MeterText(session?.frameSize(if(photo)crop else 0)?:if(photo)"Photo frame" else "Video frame",paper,14)
                                            }
                                            GlassButton("Grid","Grid",grid,flat=true){toggleGrid()}
                                        }
                                        LazyRow(Modifier.fillMaxWidth().horizontalFadeEdge(.06f),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                                            items(if(photo)stillFrames else movieFrames){i->
                                                val frame=frames[i]
                                                val on=crop==i
                                                val tint=if(on)gold else Color.White
                                                Column(Modifier.width(61.dp).semantics{this.selected=on}.clickable(role=Role.Button){setFrame(i)}
                                                    .padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)){
                                                    val r=frame.ratio?.toFloat()?:if(wide)1.33f else .75f
                                                    Box(Modifier.size(34.dp),contentAlignment=Alignment.Center){
                                                        Box(Modifier.size(32.dp*min(1f,r),32.dp*min(1f,1f/r)).border(1.7.dp,tint,RoundedCornerShape(3.dp)))
                                                    }
                                                    MeterText(frame.label,tint,13)
                                                }
                                            }
                                        }
                                    }
                                    else->{
                                        if(tools)Spacer(Modifier.height(48.dp)) else if(supportsLooks){
                                            if(styled || legacy)MeterText(display+if(!photo)"  ·  Baked into video" else "",gold,13)
                                            CreativeSections(""){sheet=it}
                                        }else MeterText("$title  ·  Clean only",paper,14)
                                        FinderModes(photo,::switchMode)
                                    }
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(86.dp).padding(horizontal=if(wide)20.dp else 29.dp),contentAlignment=Alignment.Center){
                        if(!busy)Box(Modifier.align(Alignment.CenterStart)){GlassButton("Gallery"){leave();gallery=true}}
                        val cancel=((photo || fast!=null) && busy) || videoPhase==QuickVideoPhase.STARTING
                        val ready=cancel || (!compare && if(!open)canOpen && !busy else session!=null && (!busy || rolling))
                        val canBurst=ready && open && photo && !busy && !zsl && shots==1 && timer==0 && flash==ImageCapture.FLASH_MODE_OFF
                        FinderShutter(ready,open,photo,rolling,cancel,burst=if(canBurst || holding){{down->
                            holding=down
                            if(down && canBurst){sheet="";capture(burst=true)}
                        }}else null){
                            if(videoPhase==QuickVideoPhase.STARTING)capture()
                            else if(cancel)task?.cancel()
                            else if(!open)openCamera()
                            else {sheet="";capture()}
                        }
                        if(!busy)Box(Modifier.align(Alignment.CenterEnd)){
                            val turn by animateFloatAsState(if(id==front)180f else 0f,tween(if(reduced)0 else 320),label="Camera flip")
                            Box(Modifier.rotate(turn)){
                                GlassButton(if(canFlip)"Switch camera" else "Camera options","Flip",action=::flip)
                            }
                        }
                    }
                }
                if(tools){
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(.13f)).clickable{sheet=""})
                    Box(Modifier.align(if(wide)Alignment.CenterEnd else Alignment.BottomCenter).imePadding().widthIn(max=if(wide)345.dp else maxWidth)){
                        ControlSheet(sheet,wide,height,null,null,{sheet=""}){
                            when(sheet){
                                "Recipes"->Looks(look,chosen,{chosen=it},::choose,scene,video=!photo)
                                "Advanced tune"->Tune(look,::choose)
                                "Focus"->{
                                    Caption(eye.message)
                                    Caption("Hold the live image to lock current exposure and focus on the pressed point where supported. Tap to refocus.")
                                    session?.let{s->
                                        if(held)Caption(locks.text)
                                        Strip{
                                            Choice(if(exposureHeld)"Release AE" else "Lock AE",exposureHeld,
                                                exposureHeld || (allowAe && s.canLockExposure)){
                                                if(!s.lockExposure(!exposureHeld))message="Exposure lock unavailable"
                                            }
                                            Choice(if(focusPinned)"Release AF" else "Lock AF",focusPinned,focusPinned || s.canLockFocus){
                                                if(focusPinned)s.unpinMetering() else runCatching{
                                                    s.lockFocus{if(session===s && !busy)message=it}
                                                }.onFailure{message="Focus lock unavailable"}
                                            }
                                        }
                                        if(!allowAe)Caption(if(bracket>0f)"End bracketing for exposure lock." else "Turn flash off for exposure lock.")
                                        else if(!s.canLockExposure)Caption("Exposure lock unavailable on this lens.")
                                        if(!s.canLockFocus)Caption("Focus lock unavailable on this lens.")
                                    }
                                    if(eye.supported){
                                        SwitchLine("Eye and face priority",eye.message,priority){toggleEye()}
                                        if(priority){
                                            Caption("Uses reported eyes first. When missing, a local estimate requires two matching preview samples. Otherwise focus stays on the face.")
                                            Section("Preferred eye in the viewfinder")
                                            Strip{for(side in EyeSide.entries)Choice(side.label,eyeSide==side){eyeSide=side}}
                                        }
                                    }
                                    if(priority && !focusPinned)Caption("Tap a detected face to follow it, including during recording. Tap elsewhere before recording to meter.")
                                    if(eye.selected)Choice("Return to auto subject",true){session?.automaticSubject()}
                                }
                                "Recording"->{
                                    Section("Recording format",title)
                                    lenses.firstOrNull{it.id==id}?.let{LensDetails(it)}
                                    Choice("HD 30",profile==null){selected=null;mic=false}
                                    for(p in options)Choice(if(p.mode=="FAST")"Slow ${p.requestedFps/30}×" else p.label,p==profile){selected=p;mic=false}
                                    if(options.isEmpty())Caption("Use Hardware to check additional formats for this lens.")
                                    Section("Picture",if(supportsLooks)frames[crop].label else "Native")
                                    if(supportsLooks){
                                        SettingLink("Format","Frame","Choose the recorded aspect ratio"){sheet="Frame"}
                                        SettingLink("Looks","Video colour",if(styled)"$display · baked into the file" else "Original · clean SDR"){sheet="Looks"}
                                    }else Caption(if(fast!=null)"High speed uses a separate clean, silent burst." else "HLG uses a clean, silent HDR stream.")
                                    Section("Sound")
                                    SwitchLine("Microphone","Applies to the next take. Changing format disarms the mic.",mic,
                                        profile==null || profile?.mode=="VIDEO"){toggleMic()}
                                    SettingLink("Lab","Hardware","Check lenses, RAW, HDR and frame rates"){leave();sheet="";hardware()}
                                }
                                "Settings"->{
                                    if(open)Choice("Close camera"){leave();sheet=""}
                                    Section("Capture")
                                    if(!photo)SettingLink("Video","Recording","$title · "+if(mic)"Microphone armed" else "Silent"){sheet="Recording"}
                                    SettingLink("Adjust",if(photo)"Photo controls" else "Camera controls",
                                        if(photo)"Lens, sequence, timer and flash" else "Lens, metering and composition"){sheet="Quick controls"}
                                    SettingLink("Eye","Subject focus","Eye preference, autofocus and exposure locks",fast==null){sheet="Focus"}
                                    SettingLink("Lab","Hardware","Available lenses, sensor checks and formats"){leave();sheet="";hardware()}
                                    Section("Image")
                                    CreativeSections("",supportsLooks){sheet=it}
                                    SettingLink("Presets","Recipes","Saved looks, favourites and sharing",supportsLooks){sheet="Recipes"}
                                    Section("Review and defaults")
                                    SwitchLine("Review after capture","Open the editor or play the last clip",autoReview){autoReview=it;prefs.edit{putBoolean("review",it)}}
                                    Choice("Save startup look"){prefs.edit{putString("default",encodePrint(recipe))};message="Startup look saved";sheet=""}
                                    Choice("Restore startup look"){choose(decodePrint(prefs.getString("default",null))?:Emulsion());sheet=""}
                                    Choice("Resume last look on startup"){prefs.edit{remove("default")};message="Last look will be restored";sheet=""}
                                    Personalize()
                                    Caption("Originals stay in app storage. Publish from Gallery to keep a separate copy outside the app.")
                                    SettingLink("Lab","Cinema and Studio","Manual controls, diagnostics and storage"){leave();back()}
                                }
                                else->{
                                    Strip{
                                        Choice("Grid",grid){toggleGrid()}
                                        if(photo)Choice(if(timer==0)"Timer" else "Timer · ${timer}s",timer!=0){
                                            timer=when(timer){0->3;3->10;else->0}
                                        }
                                        Choice("Focus",priority,fast==null){sheet="Focus"}
                                        Choice("Recipes",enabled=supportsLooks){sheet="Recipes"}
                                        Choice("Settings"){sheet="Settings"}
                                    }
                                    Section("Camera",if(open)session?.frameSize(if(photo)crop else 0)?:"Opening" else "Closed")
                                    Strip{
                                        for(l in lenses)Choice("${decimal(l.focal)} mm",l.id==id){id=l.id}
                                        front?.let{f->Choice("Front",id==f){mic=false;shots=1;id=f}}
                                    }
                                    lenses.firstOrNull{it.id==id}?.let{LensDetails(it)}
                                    if(!open)Caption("Open the camera for metering, zoom and available flash controls.")
                                    if(fast==null && session!=null && zoomMax>zoomMin){
                                        Choice("Zoom · "+decimal(actual?:zoom)+"×"){sheet="Zoom"}
                                    }
                                    session?.camera?.cameraInfo?.exposureState?.let{state->
                                        if(state.isExposureCompensationSupported)Choice("Camera EV · "+decimal(requestedEv*state.exposureCompensationStep.toFloat())){sheet="Camera EV"}
                                    }
                                    if(photo){
                                        Section("Sequence")
                                    }else{
                                        SettingLink("Video","Recording",title){sheet="Recording"}
                                        if(fast!=null)Caption("Frame with the HD preview. The shutter then starts a separate ${fast.seconds}s silent burst at ${fast.requestedFps} fps. Zoom and tap focus do not carry over.")
                                        if(profile?.mode=="HDR")Caption("HLG10 · silent HDR. Playback needs a compatible display.")
                                        if(profile==null || profile.mode=="VIDEO")Section("Sound")
                                    }
                                    if(photo)Strip {
                                        for(n in listOf(1,3,5,10))Choice("$n JPEG",shots==n && bracket==0f,!busy){shots=n;bracket=0f}
                                        if(shots>1 && bracket==0f)Choice(if(interval==0)"No gap" else "$interval s gap",true,!busy){
                                            interval=when(interval){3->5;5->10;10->0;else->3}
                                        }
                                    }
                                    if(photo && open){
                                        if(shots==1 && timer==0 && flash==ImageCapture.FLASH_MODE_OFF && !zsl)
                                            Caption("Hold the shutter for up to 10 JPEGs. Each copy finishes before the next shot.")
                                        if(exposure?.isExposureCompensationSupported==true){
                                            Strip{
                                                for(delta in listOf(1f,2f)){
                                                    val set=bracketFor(delta)
                                                    val spacing=actualSpacing(delta)
                                                    Choice("3 at ±${decimal(spacing)} EV",bracket==delta,set!=null || bracket==delta){
                                                        bracket=if(bracket==delta)0f else delta
                                                        shots=if(bracket>0f)3 else 1
                                                    }
                                                }
                                            }
                                            Caption("Brackets need flash off, unlocked exposure and room either side of the current EV.")
                                        }
                                        if(session?.zslSupported==true || buffered){
                                            Choice(if(buffered)"Buffered shutter requested" else "Try buffered shutter",buffered,!held && !busy){
                                                buffered=!buffered
                                            }
                                            Caption("Reopens the camera. Single Original JPEG, Native, no timer or flash. Standard capture otherwise.")
                                        }
                                    }
                                    if(photo)Section("Timer and flash")
                                    if(photo)Strip{
                                        for(n in listOf(0,3,10))Choice(if(n==0)"Now" else "$n s",timer==n,!busy){timer=n}
                                        if(session?.camera?.cameraInfo?.hasFlashUnit()==true)
                                            Choice("Flash "+when(flash){0->"auto";1->"on";else->"off"},flash!=2,!busy && !exposureHeld && bracket==0f){
                                                flash=(flash+1)%3}
                                    } else Strip {
                                        Choice(if(mic)"Mic armed" else "Mic off",mic,!busy && (profile==null || profile.mode=="VIDEO")){
                                            if(mic)mic=false
                                            else if(activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)mic=true
                                            else permission.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                        val sample=reading
                                        if(sample!=null)MeterText("${sample.seconds}s · ${sample.state} · ${sample.input}",accent)
                                        else MeterText(title,muted)
                                    }

                                    if(photo){
                                        Section("Classic styles","After capture")
                                        Strip{for(t in listOf("Original","Natural","Portrait","Night","Silver","Detail"))
                                            Choice(t,t==classic && (legacy || !styled)){
                                                classic=t
                                                if(t=="Original")choose(Emulsion())
                                            }}
                                    }else Caption(if(supportsLooks)"SDR looks are recorded into the movie. Choose Original for a clean recording." else "Only the native, clean frame is available in this mode.")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun CameraEv(s:QuickSession,requested:Int,save:(Int)->Unit,feedback:(String)->Unit){
    val state=s.camera.cameraInfo.exposureState
    if(!state.isExposureCompensationSupported)return
    val range=state.exposureCompensationRange
    if(range.upper<=range.lower)return
    var ev by remember(s){mutableIntStateOf(requested.coerceIn(range.lower,range.upper))}
    ArcDial("Camera exposure compensation",ev.toFloat(),range.lower.toFloat(),range.upper.toFloat(),1f,
        decimal(state.exposureCompensationStep.toFloat()*ev)+" EV"){v->
        val step=v.roundToInt()
        if(ev!=step){
            ev=step;save(step)
            val result=s.camera.cameraControl.setExposureCompensationIndex(step)
            result.addListener({
                if(ev==step)runCatching{result.get()}.onFailure{
                    ev=s.camera.cameraInfo.exposureState.exposureCompensationIndex
                    save(ev);feedback("Exposure compensation unavailable")
                }
            },java.util.concurrent.Executor{android.os.Handler(android.os.Looper.getMainLooper()).post(it)})
        }
    }
}
