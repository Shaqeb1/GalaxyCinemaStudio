package studio.galaxy.discovery

import androidx.compose.foundation.*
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


import androidx.core.content.edit

internal class Preferences(private val a:MainActivity){
    private val p=a.getSharedPreferences("finder-preferences",0)
    var gridMode by mutableIntStateOf(p.getInt("gridMode",1).coerceIn(1,4))
    var left by mutableStateOf(p.getBoolean("left",false))
    var haptic by mutableStateOf(p.getBoolean("haptic",true))
    var volume by mutableStateOf(p.getBoolean("volume",false))
    var restore by mutableStateOf(p.getBoolean("restore",true))
    var shortcut by mutableStateOf(p.getString("shortcut","Tools")?:"Tools")
    var highContrast by mutableStateOf(p.getBoolean("highContrast",false))
    var reducedMotion by mutableStateOf(p.getBoolean("reducedMotion",false))
    var welcome by mutableStateOf(!p.getBoolean("introduced",false))
    fun save()=p.edit{
        putInt("gridMode",gridMode);putBoolean("left",left);putBoolean("haptic",haptic);putBoolean("volume",volume)
        putBoolean("restore",restore);putString("shortcut",shortcut)
        putBoolean("highContrast",highContrast);putBoolean("reducedMotion",reducedMotion)
        putBoolean("introduced",!welcome)
    }
}
internal val LocalPrefs=staticCompositionLocalOf<Preferences>{error("Missing preferences")}
@Composable internal fun VolumeShutter(activity:MainActivity,available:Boolean,trigger:()->Unit){
    val latest by rememberUpdatedState(trigger)
    val enabled=LocalPrefs.current.volume && available
    DisposableEffect(activity,enabled){
        if(enabled)activity.shutter={latest()}
        onDispose{activity.shutter=null}
    }
}
@Composable internal fun Personalize(){
    val p=LocalPrefs.current
    Section("Handling")
    SwitchLine("Left-handed","Move the landscape shutter and mirror the Cinema shortcuts",p.left){p.left=it;p.save()}
    SwitchLine("Volume shutter","Use a volume key while the viewfinder is active",p.volume){p.volume=it;p.save()}
    SwitchLine("Touch feedback","Light feedback on shutter presses",p.haptic){p.haptic=it;p.save()}
    SwitchLine("High-contrast controls","Stronger dark backing on buttons over bright skies",p.highContrast){p.highContrast=it;p.save()}
    SwitchLine("Reduce motion","Shorten UI transitions and dial spring settling",p.reducedMotion){p.reducedMotion=it;p.save()}
    SwitchLine("Remember Cinema setup","Restore compatible controls. Audio and locks stay off.",p.restore){p.restore=it;p.save()}
    Section("Adjustment shortcut")
    Strip{for(t in listOf("Tools","Move","Presets","Format","Sound","WB","Focus"))Choice(panelTitles.getValue(t),t==p.shortcut){p.shortcut=t;p.save()}}
    Caption("The complete control list is always in Studio.")
}
@Composable internal fun Welcome(camera:()->Unit,later:()->Unit){
    androidx.activity.compose.BackHandler(onBack=later)
    BoxWithConstraints(Modifier.fillMaxSize().background(bg)){
        Image(androidx.compose.ui.res.painterResource(R.drawable.autumn),null,Modifier.fillMaxSize(),
            contentScale=androidx.compose.ui.layout.ContentScale.Crop)
        val wide=maxWidth>maxHeight
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(.64f)))))
        Column(Modifier.align(if(wide)Alignment.CenterEnd else Alignment.BottomCenter)
            .safeDrawingPadding().padding(14.dp).widthIn(max=420.dp).fillMaxWidth()
            .glassPanel().verticalScroll(rememberScrollState()).padding(21.dp),
            verticalArrangement=Arrangement.spacedBy(13.dp)){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                IrisMark(32)
                Text("Cinema Explorer",style=MaterialTheme.typography.headlineMedium)
            }
            Text("Swipe between four camera modes. Tap the three circles to preview a look, or tap a readout to open its dial.",
                style=MaterialTheme.typography.bodyLarge)
            Caption("Setup checks lenses on this phone. The microphone starts off. Originals stay in the app until you publish a copy.")
            Button(onClick=camera,modifier=Modifier.fillMaxWidth().heightIn(min=51.dp)){Text("Set up camera")}
            Box(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(CircleShape).clickable(role=Role.Button,onClick=later),
                contentAlignment=Alignment.Center){Text("Explore first",style=MaterialTheme.typography.titleMedium)}
        }
    }
}
