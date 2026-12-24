package studio.galaxy.discovery

import android.os.Build
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.util.Locale

private fun JsonObject.text(key:String)=get(key)?.jsonPrimitive?.contentOrNull ?: "Unknown"
private fun JsonObject.obj(key:String)=get(key) as? JsonObject ?: JsonObject(emptyMap())

@Composable internal fun Dashboard(r:Report?,status:String,busy:Boolean,active:Candidate?,audio:Boolean,
    preview:PreviewView,scan:()->Unit,cinema:()->Unit,toggle:(Boolean)->Unit,run:(List<Candidate>,Boolean)->Unit,cancel:()->Unit,
    json:()->Unit,csv:()->Unit) {
    var tab by rememberSaveable {mutableIntStateOf(2)}
    val scroll=rememberScrollState()
    var confirm by remember {mutableStateOf<List<Candidate>?>(null)}
    StudioTheme {
        StudioSurface {
            if(active!=null) {
                Column(Modifier.safeDrawingPadding().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Heading("Camera ${active.cameraId}",active.label)
                    if(active.sensorTest || active.mode=="FAST") Column(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.Center,
                        horizontalAlignment=Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(20.dp))
                        Text(if(active.mode=="RAW") "Hold still for RAW capture" else if(active.mode=="FAST") "High-speed recording" else "Reading sensor metadata")
                        Caption(if(active.mode=="RAW") "One DNG · device only" else if(active.mode=="FAST") "Silent · no preview" else "No photo or audio saved")
                    } else AndroidView(factory={preview},modifier=Modifier.fillMaxWidth().weight(1f))
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(status,Modifier.weight(1f),color=red,fontFamily=FontFamily.Monospace)
                        OutlinedButton(onClick=cancel){Text("Stop test")}
                    }
                }
            } else Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(scroll).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically){
                    PageTitle(if(r==null)"Camera scan" else "Hardware","Diagnostics",Modifier.weight(1f))
                    KeyIcon("Back",enabled=!busy,onTap=cinema)
                }
                if(r!=null && tab==2) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)){
                            Label("${Build.MODEL}   /   API ${Build.VERSION.SDK_INT}")
                            Caption(status)
                        }
                        TextButton(onClick=scan,enabled=!busy){Text("Rescan")}
                    }
                    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                } else Block {
                    Heading(Build.MODEL,"API ${Build.VERSION.SDK_INT}")
                    Caption("${Build.MANUFACTURER}  /  ${Build.SOC_MODEL}")
                    if(r!=null){
                        val free=r.device["freeBytes"]?.jsonPrimitive?.longOrNull
                        HorizontalDivider(color=edge)
                        Caption("${r.cameras.size} camera IDs    ·    ${r.encoders.size} encoder entries")
                        Caption("${r.device.obj("gpu").text("renderer")}    ·    ${free?.let { "${it shr 30} GiB free" } ?: "Storage unknown"}")
                    }
                    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Caption(status,signalColor)
                    Button(onClick=scan,enabled=!busy,shape=rounded,modifier=Modifier.fillMaxWidth()) {
                        Text(if(r==null) "Scan this device" else "Scan again",fontWeight=FontWeight.SemiBold)
                    }
                }
                if(r==null) {
                    Label("WHAT GETS CHECKED")
                    listOf("01" to "Lenses, RAW and manual controls","02" to "Recording sizes, frame rates and codecs",
                        "03" to "Graphics, motion sensors and audio inputs").forEach { (n,s)->
                        Row {Label(n);Spacer(Modifier.width(12.dp));Text(s,fontSize=15.sp)}
                    }
                    HorizontalDivider(color=panel)
                    Caption("The scan reads device capabilities. Recording starts only when you confirm a test. Audio is off by default.")
                    Caption("Reports stay on this phone until you export them. No account or internet access is required.")
                } else {
                    r.warnings.forEach {Caption(it,red)}
                    val sections=listOf("Lenses","Tests","Lab","Export")
                    Tabs(sections,sections[tab]){tab=sections.indexOf(it)}
                    when(tab) {
                        0 -> {
                            Label("ADVERTISED  /  ${r.cameras.size} IDS")
                            Caption("The phone reports these features. A recording test checks whether a combination opens and produces a file.")
                            for(camera in r.cameras) CameraRow(camera)
                            if(r.cameras.isEmpty()) Caption("No camera IDs returned.")
                        }
                        1 -> {
                            Block {
                                Heading("Recording test","12 SEC")
                                Caption("SDR · 30 fps target · no effects. A 1080p pass unlocks 4K on the same camera. A short test never certifies a production profile.")
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    Text("Include microphone",Modifier.weight(1f))
                                    Switch(checked=audio,onCheckedChange=toggle,enabled=!busy)
                                }
                            }
                            for(c in r.candidates.filter {it.mode=="VIDEO"}){
                                val last=r.trials.lastOrNull {it.requested==c}
                                val camera=r.cameras.firstOrNull {it.text("id")==c.cameraId}
                                val enabled=canStart(c,r.trials)
                                Block {
                                    Heading("${camera?.text("facing")}  ·  ID ${c.cameraId}","${c.height}p")
                                    val state=last?.status ?: c.status
                                    Label(state.name,if(state==Evidence.FAILED) red else muted)
                                    if(last!=null) {
                                        val o=last.observations
                                        last.failure?.takeIf {it!=o["summary"]?.jsonPrimitive?.content}?.let {Caption(it,red)}
                                        o["fps"]?.jsonPrimitive?.doubleOrNull?.let {
                                            Caption("${o.text("width")} × ${o.text("height")}   ·   ${String.format(Locale.US,"%.2f",it)} fps   ·   ${o.text("mime")}")
                                            Caption("${o.text("longGaps")} long intervals   ·   ${o.text("frames")} frames")
                                        }
                                    }
                                    if(enabled) OutlinedButton(onClick={confirm=listOf(c)},enabled=!busy){Text("Test ${c.height}p")}
                                    else Caption(c.reason ?: "Pass the 1080p check on this camera first.")
                                }
                            }
                            if(r.candidates.isEmpty()) Caption("No recording candidates returned.")
                        }
                        2 -> Lab(r,busy) { confirm=it }
                        else -> {
                            Block {
                                Heading("Local reports","${r.trials.size} TESTS")
                                Caption("Full JSON includes device model, firmware build, hardware capabilities and sampled camera results. CSV contains the recording matrix. Neither contains photos or clips.")
                                Button(onClick=json,enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Save JSON report")}
                                OutlinedButton(onClick=csv,enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Save CSV matrix")}
                                Caption("Scanned ${r.scannedUtc}")
                            }
                            Label("REVIEW REQUIRED")
                            Caption("Check playback, colour and sound sync on the device. The app retains the latest 60 matching test summaries. Test clips stay in the app’s Movies/Probes folder.")
                        }
                    }
                }
            }
        }
        confirm?.let { plan ->
            val c=plan.first()
            val mic=plan.size==1 && c.mode=="VIDEO" && audio
            val description=when {
                plan.size>1 -> plan.joinToString("\n") { "• "+it.label + if(it.seconds>0) " · ${it.seconds}s" else "" }
                c.mode=="RAW" -> "Save one sensor DNG with matched metadata."
                c.sensorTest -> "Check ${c.label.lowercase()} without saving images."
                else -> "${c.height}p · ${c.requestedFps} fps · ${c.dynamicRange} · ${c.seconds} seconds"
            }
            StudioPrompt(onDismissRequest={confirm=null},
                title={Text(if(plan.size>1) "Run short tests?" else c.label)},
                text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Label("CAMERA ${c.cameraId}  /  "+if(mic) "MICROPHONE ON" else "SILENT")
                    Text(description)
                    Caption("Aim at a non-sensitive scene. Any media stays in app storage. Keep the phone unlocked. Stop at any time.")
                }},
                confirmButton={TextButton(onClick={confirm=null;run(plan,mic)}){Text(if(mic) "Start with audio" else "Start silent")}},
                dismissButton={TextButton(onClick={confirm=null}){Text("Cancel")}})
        }
    }
}

@Composable private fun Lab(r:Report,busy:Boolean,choose:(List<Candidate>)->Unit) {
    val rear=r.cameras.filter { it.text("publicId")=="true" && it.text("facing")=="Rear" }
    if(rear.isEmpty()){Caption("No public rear camera detected.");return}
    var chosen by rememberSaveable { mutableStateOf(rear.first().text("id")) }
    val id=rear.firstOrNull {it.text("id")==chosen}?.text("id") ?: rear.first().text("id")
    val options=r.candidates.filter {it.cameraId==id}
    var group by rememberSaveable { mutableIntStateOf(0) }
    val short=options.filter {it.status==Evidence.ADVERTISED && it.mode !in setOf("SOAK","FAST") && (it.sensorTest || it.height==1080)}
        .sortedBy { listOf("LENS","MANUAL","RAW","VIDEO","RATE","HDR").indexOf(it.mode) }
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        for(camera in rear) {
            val cid=camera.text("id")
            val focal=(camera.obj("characteristics")["android.lens.info.availableFocalLengths"] as? JsonArray)?.firstOrNull()
            Choice("Rear $cid · ${focal ?: "?"} mm",id==cid){chosen=cid}
        }
    }
    Block {
        Heading("Short checks","SILENT")
        Caption("One lens at a time. Sensor checks, one DNG if available, then short 1080p clips. Advanced video waits for a 30 fps pass.")
        Button(onClick={choose(short)},enabled=!busy && short.isNotEmpty(),shape=rounded,modifier=Modifier.fillMaxWidth()){
            Text("Run short set · ${short.size} checks")
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        listOf("Sensor","FPS","HDR").forEachIndexed {i,name->
            Choice(name,group==i){group=i}
        }
    }
    Caption(when(group) {
        0 -> "Check lens handoffs, ISO, shutter, focus and white balance. RAW files stay on this phone."
        1 -> "1080p · fixed targets. Direct Camera2 high-speed tests run separately without preview. The 30 fps baseline is in Tests."
        else -> "HEVC Main10 · HLG · BT.2020. The file must report all three."
    })
    for(c in options.filter { when(group){0->it.sensorTest;1->it.mode in listOf("RATE","FAST");else->it.mode=="HDR"} }) {
        val t=r.trials.lastOrNull { it.requested==c }
        val ready=canStart(c,r.trials)
        Block {
            Heading(c.label,when{t?.status==Evidence.FAILED->"REVIEW";t!=null->"CHECKED";ready->"READY";else->"LOCKED"})
            val o=t?.observations
            if(o!=null) {
                o["summary"]?.let {Caption(it.jsonPrimitive.content,signalColor)}
                t.failure?.let {Caption(it,red)}
                if(c.mode=="LENS") {
                    val stops=(o["steps"] as? JsonArray).orEmpty().map { it.jsonObject }
                    val changes=stops.map { it.text("requestedZoom")+"×" to it.obj("observed").text("android.logicalMultiCamera.activePhysicalId") }
                    Caption(changes.filterIndexed { i,v -> i==0 || changes[i-1].second!=v.second }
                        .joinToString("  ·  "){"${it.first} → ID ${it.second}"})
                }
                if(c.mode=="MANUAL") for(step in (o["steps"] as? JsonArray).orEmpty()) {
                    val row=step.jsonObject
                    val actual=row.obj("observed")
                    Caption("ISO ${row.text("iso")} → ${actual.text("android.sensor.sensitivity")}  ·  ${actual["android.sensor.exposureTime"]?.jsonPrimitive?.longOrNull?.div(1e6)} ms")
                    Caption(listOf("isoMatch","shutterMatch","focusMatch","wbMatch").filter { it in row }.joinToString("  ·  "){
                        it.removeSuffix("Match")+" "+if(row.text(it)=="true") "✓" else "×"
                    })
                }
                if(!c.sensorTest && "frames" in o) Caption("${o.text("frames")} frames · ${o.text("longGaps")} long gaps · ${o.text("mime")}")
            }
            if(ready) OutlinedButton(onClick={choose(listOf(c))},enabled=!busy) { Text("Run ${c.label}") }
            else Caption(c.reason ?: if(c.height==2160) "Pass the 1080p and 2160p SDR checks first." else "Pass the 1080p SDR check first.")
        }
    }
}

@Composable private fun CameraRow(camera:JsonObject) {
    val cc=camera.obj("characteristics")
    val cx=camera.obj("cameraX")
    Block {
        Heading(camera.text("facing")+" camera","ID "+camera.text("id"))
        if(camera.text("publicId")=="false") Caption("Physical camera behind a logical camera")
        if(cc.isEmpty()) Caption("Metadata unavailable") else {
            val lengths=(cc["android.lens.info.availableFocalLengths"] as? JsonArray)?.joinToString(" / ")
            Caption("Focal length  ${lengths ?: "—"} mm")
            Caption("RAW ${cc.text("raw")}    ·    Manual sensor ${cc.text("manualSensor")}")
            Caption("Manual processing ${cc.text("manualProcessing")}    ·    High speed ${cc.text("constrainedHighSpeed")}")
            val formats=(cx["video"] as? JsonArray)?.firstOrNull {it.jsonObject.text("sdr")=="true"}
                ?.jsonObject?.get("qualities") as? JsonArray
            Caption("SDR  "+(formats?.joinToString("   "){it.jsonPrimitive.content}?.ifBlank { "Unavailable" } ?: "Unavailable"),signalColor)
        }
    }
}
