package studio.galaxy.discovery

import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.*
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import kotlinx.coroutines.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import java.util.Locale

private fun gib(bytes:Long)=String.format(Locale.US,"%.2f GiB",bytes/1073741824.0)
private fun minutes(seconds:Long)=String.format(Locale.US,"%02d:%02d",seconds/60,seconds%60)

@Composable internal fun CapacityStrip(plan:GpuPlan,value:Capacity?) {
    if(value==null){Caption("Reading device status…");return}
    val warning=gpuSafety(value.thermal,value.bytes,plan,true)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Label(heatLabel(value.thermal).uppercase(),if(value.thermal>=2)red else signalColor)
        Caption(gib(value.bytes)+" free")
        if(plan.recording)Caption("${plan.bitrate/1_000_000} Mb/s")
    }
    if(plan.recording) {
        val total=plan.remainingSeconds(value.bytes)
        Caption("Storage estimate · ${minutes(total)} available at this rate with 512 MiB reserved")
    }
    if(warning!=null)Caption(warning,red)
}

@Composable internal fun TakeMeter(plan:GpuPlan,p:GpuProgress) {
    val safety=p.health?:return
    if(plan.recording) {
        LinearProgressIndicator(progress={ (p.seconds.toFloat()/plan.seconds).coerceIn(0f,1f) },
            modifier=Modifier.fillMaxWidth(),color=if(safety.notice==null)signalColor else red)
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Label(heatLabel(p.thermal).uppercase(),if(p.thermal>=2)red else signalColor)
        if(plan.recording) {
            Caption("${p.bytes/1_048_576} MiB · ${p.encoded} encoded")
            Caption(gib(p.free)+" free")
        }
    }
    if(safety.notice!=null)Caption(safety.notice.orEmpty()+
        if(safety.reduced)" · Preview at half rate, exposure aids suspended" else "",red)
}

@Composable internal fun ClipReview(activity:MainActivity,name:String,close:()->Unit) {
    val withAudio=name.startsWith("sound-") && isStudioFile(name)
    var player by remember {mutableStateOf<VideoView?>(null)}
    var playing by remember {mutableStateOf(false)}
    var prepared by remember {mutableStateOf(false)}
    var problem by remember {mutableStateOf("")}
    var time by remember {mutableIntStateOf(0)}
    var duration by remember {mutableIntStateOf(0)}
    var seek by remember {mutableStateOf<Float?>(null)}
    BackHandler {close()}
    DisposableEffect(activity) {
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE){player?.pause();playing=false;close()}
        }
        activity.lifecycle.addObserver(observer)
        onDispose {activity.lifecycle.removeObserver(observer);player?.stopPlayback();player=null}
    }
    LaunchedEffect(playing) {
        while(playing){time=player?.currentPosition?:0;delay(200)}
    }
    var show by remember{mutableStateOf(true)}
    fun seekTo(position:Int){
        time=position.coerceIn(0,duration)
        player?.seekTo(time)
        seek=null
    }
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()){
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            AndroidView(factory={ctx-> VideoView(ctx).apply {
                player=this
                if(!withAudio)setAudioFocusRequest(android.media.AudioManager.AUDIOFOCUS_NONE)
                setOnPreparedListener {mp->
                    if(!withAudio)mp.setVolume(0f,0f)
                    duration=mp.duration.coerceAtLeast(1)
                    prepared=true
                    if(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
                        start();playing=true
                    }
                }
                setOnErrorListener {_,_,_->problem="Could not decode this clip.";playing=false;prepared=false;true}
                setOnCompletionListener {playing=false;time=duration}
                val file=reviewMovie(ctx,name)?:studioFile(ctx,name)
                if(file==null)problem="Clip unavailable." else setVideoPath(file.absolutePath)
            }})
        }
        Box(Modifier.fillMaxSize().clickable(onClickLabel="Show or hide playback controls"){show=!show})
        if(show || !playing){
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(10.dp),
                verticalAlignment=Alignment.CenterVertically){
                GlassButton("Back",action=close)
                Spacer(Modifier.weight(1f))
                Row(Modifier.frost(Color.Black.copy(.64f)).padding(horizontal=14.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    Glyph(if(withAudio)"Microphone" else "Mute",Color.White,17)
                    MeterText(if(withAudio)"Audio" else "Silent",Color.White,14)
                }
                Spacer(Modifier.weight(1f))
                if(isStudioFile(name))GlassButton("Share"){
                    player?.pause();playing=false
                    runCatching{shareMedia(activity,name)}.onFailure{problem="Unable to share this recording"}
                } else Spacer(Modifier.width(48.dp))
            }
            Column(Modifier.align(Alignment.BottomCenter).padding(12.dp).widthIn(max=520.dp)
                .fillMaxWidth().galleryPane().padding(horizontal=12.dp,vertical=4.dp)){
                if(problem.isNotEmpty())Caption(problem,red)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    GlassButton(if(playing)"Pause" else "Play",enabled=prepared){
                        if(playing)player?.pause() else {
                            if(time>=duration)seekTo(0)
                            player?.start()
                        }
                        playing=!playing
                    }
                    MeterText(minutes((seek?.toInt()?:time)/1000L),paper,13)
                    Slider((seek?:time.toFloat()).coerceIn(0f,duration.coerceAtLeast(1).toFloat()),
                        onValueChange={seek=it},modifier=Modifier.weight(1f).semantics{
                            contentDescription="Playback position"
                            stateDescription=minutes((seek?.toInt()?:time)/1000L)
                        },enabled=prepared,valueRange=0f..duration.coerceAtLeast(1).toFloat(),
                        onValueChangeFinished={seekTo(seek?.toInt()?:time)})
                    MeterText(minutes(duration/1000L),muted,13)
                }
            }
        }
    }
}
