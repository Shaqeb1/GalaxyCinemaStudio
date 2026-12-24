package studio.galaxy.discovery

import androidx.compose.foundation.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.*

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import studio.galaxy.model.*

internal val panelTitles=mapOf("Menu" to "Settings","Format" to "Recording","Sound" to "Sound & safety",
    "Look" to "Looks","Tools" to "Monitor","Move" to "Camera move","Presets" to "Setups",
    "WB" to "White balance","EV" to "Exposure","ISO" to "Sensitivity","Shutter" to "Shutter","Focus" to "Focus")

@Composable internal fun StudioSettings(d:Production,available:Boolean,open:(String)->Unit){
    var query by remember{mutableStateOf("")}
    OutlinedTextField(query,{query=it.take(50)},singleLine=true,modifier=Modifier.fillMaxWidth(),
        leadingIcon={Glyph("Search",muted,19)},placeholder={Text("Find a setting or tool")},shape=RoundedCornerShape(17.dp))
    fun matches(value:String)=value.contains(query.trim(),ignoreCase=true)
    val synonyms=mapOf("Format" to "4k 1080p fps hd avc hevc bitrate quality zoom","Tools" to "clipping false colour level histogram rgb zebra grid","Look" to "simulations recipes","Colour" to "grade tint saturation temperature fade warmth","Effects" to "texture optics","Sound" to "audio mic aac gyro imu","Pro" to "dng jpeg hdr","Director" to "storage files teleprompter","WB" to "kelvin temperature","EV" to "compensation")
    @Composable fun item(icon:String,title:String,desc:String,dest:String,requiresLens:Boolean=false){
        if(matches("$title $desc $dest ${synonyms[dest].orEmpty()}"))SettingLink(icon,title,desc,!requiresLens || available){open(dest)}
    }
    if(query.isBlank())Section("Capture")
    item("Format","Recording","Lens, resolution, frame rate and codec","Format",true)
    item("Microphone","Sound & safety","Microphone, recovery and motion logging","Sound",true)
    item("Monitor","Monitor","Scopes, zebra, peaking and frame guides","Tools",true)
    item("Lab","Hardware","Camera scan, sensor modes and recording checks","Hardware")
    if(query.isBlank())Section("Image")
    item("Looks","Looks","Profiles, custom LUTs and output routing","Look",true)
    item("Colour","Colour","White balance trims, contrast, wheels and hue","Colour",true)
    item("Effects","Effects","Grain, bloom, halation and vignette","Effects",true)
    if(query.isBlank())Section("Production")
    item("Move","Camera move","Focus and zoom between two marks","Move",true)
    item("Presets","Setups","Save, recall or import a recipe","Presets",true)
    if(query.isNotBlank())for(t in listOf("ISO","EV","WB","Shutter"))
        item("Adjust",panelTitles.getValue(t),t,t,true)
    if(query.isNotBlank() && matches("focus eye face priority autofocus manual distance"))SettingLink("Eye","Focus","Subject priority and manual distance",available){open("Focus")}
    if(query.isBlank())Section("Workspace")
    item("Director","Director","Shots, scripts, overlays and recovery","Director")
    item("Photo","Photo","Timer, interval, portrait and flash","Photo")
    item("Expand","Pro photo","RAW, bracketing and focus stacks","Pro")
    item("Video","Quick video","HD, eligible HLG and slow motion","Quick")
    if(query.isBlank() || matches("volume shutter vibration haptic shortcut left-handed remember preferences"))Personalize()
    if(query.isBlank())Section("Startup defaults")
    if(matches("grid thirds"))SwitchLine("Grid","Show thirds on launch",d.grid){d.grid=it;d.save()}
    if(matches("scopes histogram waveform"))SwitchLine("Start with scopes","Show the monitor on launch",d.scopes){d.scopes=it;d.save()}
    if(matches("publish privacy gallery"))SwitchLine("Confirm publishing","Ask before copying to the system gallery",d.confirmPublish){d.confirmPublish=it;d.save()}
    if(query.isBlank())Section("Support")
    item("Lab","Recording lab","GPU, patterns and calibration","Lab")
    item("Guide","Field guide","Gestures, controls and privacy","Guide")
    if(query.isNotEmpty())TextButton(onClick={query=""}){Text("Show all settings")}
    else Caption("Cinema Explorer  ·  1.1.0-rc10     /     Offline")
}

@Composable internal fun ModeBar(current:String,select:(String)->Unit){
    Row(Modifier.fillMaxWidth().height(48.dp),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){
        for(label in if(current=="Quick video")listOf("Photo","Quick video","Cinema") else listOf("Photo","Cinema","Pro photo")){
            val on=label==current
            Box(Modifier.clip(CircleShape).semantics{selected=on}.clickable(role=Role.Tab){select(label)}
                .height(48.dp).padding(horizontal=12.dp),contentAlignment=Alignment.Center){
                Text(label,color=if(on)accent else muted,style=MaterialTheme.typography.labelLarge,maxLines=1)
                if(on)Box(Modifier.align(Alignment.BottomCenter).padding(bottom=4.dp).size(5.dp).background(accent,CircleShape))
            }
        }
    }
}

@Composable internal fun ControlSheet(tab:String,wide:Boolean,limit:Dp,detail:String?,back:(()->Unit)?,done:()->Unit,body:@Composable ColumnScope.()->Unit){
    val prefs=LocalPrefs.current
    val h=if(wide)limit-8.dp else limit*when(tab){
        "Menu"->.91f
        "Look","Looks","Colour","Effects"->.62f
        "ISO","Shutter","WB","Focus","EV"->.55f
        else->.72f
    }
    val enter=remember{MutableTransitionState(prefs.reducedMotion).apply{targetState=true}}
    AnimatedVisibility(enter,enter=if(prefs.reducedMotion)EnterTransition.None else slideInVertically(tween(205,easing=FastOutSlowInEasing)){it/6}+fadeIn(tween(160))){
    Column(Modifier.fillMaxWidth().heightIn(max=h.coerceAtLeast(118.dp))
        .then(when(tab){"Looks","Look","Colour","Effects","Advanced tune"->Modifier.lookGlass(prefs.highContrast);else->Modifier.glassPanel(prefs.highContrast)})
        .pointerInput(Unit){detectTapGestures{}}.padding(start=16.dp,end=16.dp,top=6.dp,bottom=10.dp)){
        if(!wide)Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp,4.dp).background(Color.White.copy(.28f),CircleShape))
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            if(back!=null)GlassButton("Back",action=back)
            Text(panelTitles[tab]?:tab,style=MaterialTheme.typography.titleLarge,color=paper,modifier=Modifier.weight(1f))
            if(detail!=null)MeterText(detail,signalColor,12)
            GlassButton("Close",flat=true,action=done)
        }
        key(if(tab in creativeSections || tab=="Look")"Image" else tab){
            Column(Modifier.fillMaxWidth().weight(1f,fill=false).verticalScroll(remember(tab){ScrollState(0)}),
                verticalArrangement=Arrangement.spacedBy(6.dp),content=body)
        }
    }
}
}
