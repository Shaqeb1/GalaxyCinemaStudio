package studio.galaxy.discovery

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.AtomicFile
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import java.io.File
import java.time.Instant

class MainActivity : ComponentActivity() {
    // A startup preset applies once, even if switching to Cinema disposes QuickCapture.
    internal var sessionLook:Emulsion?=null
    internal var shutter:(()->Unit)?=null
    private var held=0
    private val preferences by lazy{Preferences(this)}
    override fun onKeyDown(keyCode:Int,event:android.view.KeyEvent):Boolean{
        if(keyCode==android.view.KeyEvent.KEYCODE_VOLUME_UP || keyCode==android.view.KeyEvent.KEYCODE_VOLUME_DOWN){
            if(held==keyCode)return true
            val click=shutter
            if(event.repeatCount==0 && click!=null && hasWindowFocus() && lifecycle.currentState==androidx.lifecycle.Lifecycle.State.RESUMED){
                held=keyCode
                click()
                return true
            }
        }
        return super.onKeyDown(keyCode,event)
    }
    override fun onKeyUp(keyCode:Int,event:android.view.KeyEvent):Boolean{
        if(held!=0 && held==keyCode){held=0;return true}
        return super.onKeyUp(keyCode,event)
    }
    override fun onPause(){held=0;super.onPause()}
    private var report by mutableStateOf<Report?>(null)
    private var status by mutableStateOf("Checking saved scan…")
    private var busy by mutableStateOf(true)
    private var mic by mutableStateOf(false)
    private var running by mutableStateOf<Candidate?>(null)
    private var probeJob:Job?=null
    private lateinit var preview:PreviewView
    private val storageLock=Mutex()
    private val cache by lazy { AtomicFile(File(filesDir,"discovery.json")) }
    private val cameraPermission=registerForActivityResult(RequestPermission()) {
        if(it) scan() else status="Camera access denied. Allow it in Settings to scan and run tests."
    }
    private val micPermission=registerForActivityResult(RequestPermission()) {
        mic=it
        status=if(it) "Microphone enabled for the next clip" else "Microphone unavailable. Silent testing is available."
    }
    private val jsonExport=registerForActivityResult(CreateDocument("application/json")) { save(it,false) }
    private val csvExport=registerForActivityResult(CreateDocument("text/csv")) { save(it,true) }

    private fun permitted(name:String)=checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle=androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle=androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        preview=PreviewView(this).apply {
            implementationMode=PreviewView.ImplementationMode.COMPATIBLE
            scaleType=PreviewView.ScaleType.FIT_CENTER
        }
        setContent { CompositionLocalProvider(LocalPrefs provides preferences) {
            var screen by rememberSaveable { mutableIntStateOf(5) }
            if(RenderState.request!=null){
                StudioTheme{RenderProgress(this)}
            }
            if(preferences.welcome && !busy && screen in 4..7 && running==null){
                StudioTheme { Welcome({
                    preferences.welcome=false;preferences.save()
                    if(report==null || !permitted(Manifest.permission.CAMERA))scan()
                },{preferences.welcome=false;preferences.save()}) }
                return@CompositionLocalProvider
            }
            if(screen in 5..7 && running==null) {
                QuickCapture(this,report,screen,{screen=2}){screen=4}
                return@CompositionLocalProvider
            }
            if(screen==4 && running==null) {
                CameraDesk(this,report,!busy){screen=it}
                return@CompositionLocalProvider
            }
            if(screen==3 && running==null) {
                BackHandler {screen=4}
                GpuHome(this,report,!busy){screen=it}
                return@CompositionLocalProvider
            }
            if(screen==0 && running==null) {
                BackHandler {screen=3}
                CalibrationHome(this,report,!busy,status,{screen=it})
                return@CompositionLocalProvider
            }
            if(screen==1 && running==null) {
                BackHandler {screen=0}
                CinemaHome(this,report,!busy) {screen=2}
                return@CompositionLocalProvider
            }
            BackHandler(enabled=running==null && !busy) { mic=false;screen=4 }
            BackHandler(enabled=running!=null) { probeJob?.cancel() }
            Dashboard(report,status,busy,running,mic,preview,::scan,{mic=false;screen=4},
                { enabled ->
                    if(enabled && !permitted(Manifest.permission.RECORD_AUDIO)) micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    else mic=enabled
                },::startTest,{probeJob?.cancel()},
                {jsonExport.launch("cinema-capabilities.json")},{csvExport.launch("cinema-matrix.csv")})
        }}
        lifecycleScope.launch {
            val stored=withContext(Dispatchers.IO) { runCatching {
                val bytes=cache.readFully()
                val old=Report.codec.decodeFromString<Report>(bytes.decodeToString())
                if(old.appVersion in setOf("0.1.0","0.2.0")) {
                    val backup=File(filesDir,if(old.appVersion=="0.1.0")"discovery-v010.json" else "discovery-v020.json")
                    if(!backup.exists()) backup.writeBytes(bytes)
                }
                old
            }.getOrNull() }
            if(stored!=null && stored.schemaVersion==1 && stored.appVersion in setOf("0.2.0","0.3.0","0.4.0","0.5.0","0.6.0","0.7.0","0.8.0","0.9.0","0.15.0","0.15.1","0.15.2","0.15.3","0.16.0","0.30.0","0.30.1","0.31.0","1.0.0-rc1","1.0.0-rc2","1.1.0-rc1","1.1.0-rc2","1.1.0-rc3","1.1.0-rc4","1.1.0-rc5","1.1.0-rc6","1.1.0-rc7","1.1.0-rc8","1.1.0-rc9","1.1.0-rc10") && stored.cameraXVersion=="1.5.3" &&
                stored.device["firmwareFingerprint"]==JsonPrimitive(Build.FINGERPRINT) &&
                stored.device["model"]==JsonPrimitive(Build.MODEL)) report=stored.copy(appVersion="1.1.0-rc10",
                    candidates=stored.candidates.filterNot{it.mode=="SOAK"})
            busy=false
            status=if(report==null) "Ready for a local scan" else "Saved scan • rescan after a device change"
            if(report==null && !preferences.welcome && permitted(Manifest.permission.CAMERA))scan()
        }
    }

    internal fun qualify(id:String,began:String,track:JsonObject) {
        val r=report?:return
        if(busy || 30 in eligibleRates(r,id) || isDestroyed)return
        val trial=r.standardTrial(id,began,track)?:return
        val updated=r.copy(trials=r.trials+trial)
        report=updated
        lifecycleScope.launch{if(!persist(updated))status="Profile available until restart"}
    }
    internal fun ensureDiscovery(){
        if(report==null && !busy && permitted(Manifest.permission.CAMERA))scan()
    }
    private suspend fun persist(r:Report) = withContext(Dispatchers.IO) {
        storageLock.withLock {
            runCatching {
                val bytes=r.json().encodeToByteArray()
                val out=cache.startWrite()
                try { out.write(bytes); cache.finishWrite(out) }
                catch(e:Exception) { cache.failWrite(out);throw e }
            }.isSuccess
        }
    }

    private fun scan() {
        if(busy) return
        if(!permitted(Manifest.permission.CAMERA)) {cameraPermission.launch(Manifest.permission.CAMERA);return}
        busy=true
        status="Reading camera, codec and sensor data…"
        lifecycleScope.launch {
            try {
                val previous=report
                val fresh=discover(applicationContext)
                val r=fresh.copy(trials=previous?.trials.orEmpty().filter {it.requested in fresh.candidates})
                report=r
                status=when {
                    !persist(r)->"Scan complete • export before leaving"
                    r.cameras.isEmpty()->"No public cameras available. Check permission and camera privacy."
                    else->"Scan complete • results stored on this phone"
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){status="Scan failed • ${e.javaClass.simpleName}. Check camera access and retry."}
            finally {busy=false}
        }
    }

    private fun startTest(plan:List<Candidate>,includeAudio:Boolean) {
        var current=report ?: return
        if(busy || plan.isEmpty() || plan.any {it !in current.candidates}) return
        if(!permitted(Manifest.permission.CAMERA)) {status="Camera access required. Run the scan again.";return}
        val audio=includeAudio && mic && plan.size==1 && plan.first().mode=="VIDEO"
        mic=false
        if(audio && !permitted(Manifest.permission.RECORD_AUDIO)){status="Microphone access changed. Review audio and retry.";return}
        busy=true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        probeJob=lifecycleScope.launch {
            var done=0
            var failed=0
            try {
                for ((idx,candidate) in plan.withIndex()) {
                    ensureActive()
                    if(!canStart(candidate,current.trials)) continue
                    running=candidate
                    val started=Instant.now().toString()
                    val update:(String)->Unit={message->status=if(plan.size>1) "${idx+1}/${plan.size} · $message" else message}
                    update("Opening camera ${candidate.cameraId}…")
                    val trial=try {
                        if(candidate.sensorTest || candidate.mode=="FAST") sensorCheck(this@MainActivity,candidate,update)
                        else runProbe(this@MainActivity,this@MainActivity,preview,candidate,audio,update)
                    } catch(e:CancellationException){
                        Trial(candidate,audio,started,Evidence.FAILED,failure=if(isActive) "Request timeout" else "Interrupted before inspection")
                    } catch(e:Exception) {
                        Trial(candidate,audio,started,Evidence.FAILED,failure="Session ended · ${e.javaClass.simpleName}")
                    }
                    current=current.copy(trials=(current.trials+trial).takeLast(60))
                    report=current
                    done++
                    if(trial.status==Evidence.FAILED) failed++
                    status=trial.failure ?: trial.observations["summary"]?.jsonPrimitive?.content ?: "Trial saved"
                    val stored=withContext(NonCancellable){persist(current)}
                    if(!stored){status="Export this result before leaving";break}
                    if(trial.failure?.contains("thermal",true)==true || trial.failure?.contains("storage",true)==true) break
                    if(idx<plan.lastIndex) delay(850)
                }
                if(plan.size>1 && isActive) status="${done-failed} passed · $failed failed · ${plan.size-done} skipped"
            } finally {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                running=null
                busy=false
            }
        }
    }

    private fun save(uri:Uri?,csv:Boolean) {
        val r=report ?: return
        if(uri==null) return
        lifecycleScope.launch {
            busy=true
            val ok=withContext(Dispatchers.IO) {runCatching {
                checkNotNull(contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use {
                    it.write(if(csv) r.csv() else r.json())
                }
            }.isSuccess}
            status=if(ok) "Report exported" else "Export failed. Check the destination and available space."
            busy=false
        }
    }

    override fun onStop() {
        probeJob?.cancel()
        super.onStop()
    }
}
