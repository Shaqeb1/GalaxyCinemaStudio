package studio.galaxy.discovery

import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import kotlin.math.roundToInt

internal class Production(private val activity:MainActivity) {
    private val prefs=activity.getSharedPreferences("local-director",0)
    var slot by mutableIntStateOf(prefs.getInt("slot",0))
    private fun load()=runCatching{Json.decodeFromString<Project>(prefs.getString("project$slot",null)!!)}.getOrNull()?:Project()
    var project by mutableStateOf(load())
        private set
    fun saveProject(p:Project){
        project=p
        prefs.edit{putString("project$slot",Json.encodeToString(p))}
    }
    fun choose(n:Int){
        slot=n;prefs.edit{putInt("slot",n)}
        project=load();ghost=null;prompt=false
    }
    var ghost by mutableStateOf<ImageBitmap?>(null)
    var opacity by mutableFloatStateOf(.35f)
    var scale by mutableFloatStateOf(1f)
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var prompt by mutableStateOf(false)
    var mirror by mutableStateOf(false)
    var speed by mutableFloatStateOf(32f)
    var size by mutableFloatStateOf(24f)
    var delaySeconds by mutableIntStateOf(2)
    var motion by mutableStateOf(false)
    var grid by mutableStateOf(prefs.getBoolean("grid",false))
    var scopes by mutableStateOf(prefs.getBoolean("scopes",false))
    var confirmPublish by mutableStateOf(prefs.getBoolean("confirm",true))
    fun save(){prefs.edit{putBoolean("grid",grid);putBoolean("scopes",scopes);putBoolean("confirm",confirmPublish)}}
}

@Composable private fun Adjust(label:String,value:Float,range:ClosedFloatingPointRange<Float>,change:(Float)->Unit) {
    MeterText("$label  ${decimal(value)}",accent)
    ArcDial(label,value,range.start,range.endInclusive,if(range.endInclusive>5f)1f else .01f,decimal(value),0f.coerceIn(range),change=change)
}

@Composable internal fun Director(activity:MainActivity,d:Production,history:List<JsonObject>,preset:Recipe?,
                                 recall:(Recipe)->Unit,back:()->Unit){
    var tab by remember{mutableStateOf("Shots")}
    var message by remember{mutableStateOf("")}
    var review by remember{mutableStateOf<String?>(null)}
    var photos by remember{mutableStateOf(emptyList<String>())}
    var storage by remember{mutableStateOf<StorageReport?>(null)}
    var busy by remember{mutableStateOf(false)}
    val p=d.project
    val shot=p.selected()
    val scope=rememberCoroutineScope()
    val clips=history.filter{it.field("status")=="CONFIGURED" && it.field("operator")=="true" && isGpuMovie(it.field("clip"))}
    val takes=clips.filter{it.field("shotId")==shot?.id}
    fun run(block:suspend ()->String){
        if(busy)return
        busy=true
        scope.launch{
            try{message=block()}
            catch(e:Exception){message="Operation unavailable · original retained"}
            finally{busy=false}
        }
    }
    var restore by remember{mutableStateOf<Project?>(null)}
    var script by remember{mutableStateOf<Pair<String,String>?>(null)}
    suspend fun readText(uri:android.net.Uri,max:Int):String=withContext(Dispatchers.IO){
        checkNotNull(activity.contentResolver.openInputStream(uri)).bufferedReader().use{reader->
            val buffer=CharArray(8192)
            val out=StringBuilder()
            while(true){
                val n=reader.read(buffer)
                if(n<0)break
                require(out.length+n<=max)
                out.append(buffer,0,n)
            }
            out.toString().removePrefix("\uFEFF")
        }
    }
    val projectFile=rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)run{
            val text=readText(uri,2500000)
            restore=withContext(Dispatchers.Default){
                val obj=Json.parseToJsonElement(text).jsonObject
                require(obj["schema"]==JsonPrimitive(1))
                Json.decodeFromJsonElement(Project.serializer(),obj.getValue("project")).also{project->
                    project.shots.forEach{it.recipe?.let{r->importRecipe(exportRecipe(r))}}
                }
            }
            "Project ready for review"
        }
    }
    val scriptFile=rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null && shot!=null)run{
            script=shot.id to readText(uri,10000)
            "Script ready for review"
        }
    }
    restore?.let{item->
        StudioPrompt(onDismissRequest={restore=null},title={Text("Restore ${item.name}?")},
            text={Text("Replace the shot list, settings and scripts in project ${d.slot+1} with ${item.shots.size} shots. Media and LUTs stay where they are.")},
            confirmButton={TextButton(onClick={d.saveProject(item);restore=null;d.prompt=false;d.ghost=null;message="Restored project"}){Text("Replace project")}},
            dismissButton={TextButton(onClick={restore=null}){Text("Cancel")}})
    }
    script?.let{(id,text)->
        StudioPrompt(onDismissRequest={script=null},title={Text("Replace this shot’s script?")},text={Text(text.take(300))},
            confirmButton={TextButton(enabled=shot?.id==id,onClick={shot?.let{d.saveProject(p.update(it.copy(script=text)))};script=null;message="Script imported"}){Text("Use text")}},
            dismissButton={TextButton(onClick={script=null}){Text("Cancel")}})
    }
    val export=rememberLauncherForActivityResult(CreateDocument("application/json")){uri->
        if(uri!=null)run{
            withContext(Dispatchers.IO){
                val data=buildJsonObject{
                    put("schema",1);put("project",Json.encodeToJsonElement(Project.serializer(),p))
                    put("takes",JsonArray(clips.filter{r->p.shots.any{it.id==r.field("shotId")}}.map{r->
                        JsonObject(r.filterKeys{it in setOf("shotId","clip","soundClip","startedUtc","seconds","recipe","codec","bitrate","rotation","cameraId","observed","pull","safetyFrames")})
                    }))
                }
                checkNotNull(activity.contentResolver.openOutputStream(uri,"wt")).use{it.write(data.toString().encodeToByteArray())}
            }
            "Project manifest saved"
        }
    }
    LaunchedEffect(tab){
        if(tab=="Overlay")photos=studioRows(activity).map{it.field("name")}.filter{it.endsWith(".jpg")}.take(12)
        if(tab=="Settings")storage=runCatching{auditStorage(activity)}.getOrNull()
    }
    BackHandler{back()}
    val file=review
    if(file!=null){ClipReview(activity,file){review=null};return}
    val vertical=rememberScrollState()
    LaunchedEffect(tab){vertical.scrollTo(0)}
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            PageTitle("Director","Production",Modifier.weight(1f))
            KeyIcon("Close",onTap=back)
        }
        Tabs(listOf("Shots","Script","Overlay","Settings"),tab){tab=it;message=""}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotEmpty())Caption(message,accent)
        Column(Modifier.weight(1f).verticalScroll(vertical),verticalArrangement=Arrangement.spacedBy(9.dp)){
            when(tab){
                "Shots"->{
                    val projects=listOf("Project 1","Project 2","Project 3")
                    Tabs(projects,projects[d.slot]){d.choose(projects.indexOf(it))}
                    Block{
                        val done=p.shots.count{it.done}
                        Heading("Shot list","$done / ${p.shots.size}")
                        LinearProgressIndicator(progress={done.toFloat()/p.shots.size.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth(),color=accent,trackColor=edge)
                        Caption(if(p.shots.isEmpty())"Add a shot to link takes and scripts." else "${p.shots.filterNot{it.done}.sumOf{it.target}} seconds of planned footage remaining")
                    }
                    OutlinedTextField(p.name,{d.saveProject(p.copy(name=it.take(80)))},Modifier.fillMaxWidth(),label={Text("Project title")},singleLine=true)
                    Strip{
                        Choice("+ Shot",enabled=p.shots.size<60){
                            val s=Shot(newTag(),"Scene 1 · Shot ${p.shots.size+1}")
                            d.saveProject(p.copy(shots=p.shots+s,active=s.id))
                        }
                        Choice("Clear selection",enabled=shot!=null){d.saveProject(p.copy(active=null));d.prompt=false}
                        Choice("Restore",enabled=!busy){projectFile.launch(arrayOf("application/json","text/plain"))}
                        Choice("Export JSON",enabled=!busy){export.launch("Cinema-project.json")}
                    }
                    Strip{
                        Choice("Next unfinished shot",enabled=p.shots.any{!it.done}){
                            val ordered=p.shots.dropWhile{it.id!=p.active}.drop(1)+p.shots
                            d.saveProject(p.copy(active=ordered.first{!it.done}.id));d.prompt=false;d.ghost=null
                        }
                    }
                    Caption("The selected shot tags the next Cinema takes. Export includes scripts, notes and recent take details.")
                    for(s in p.shots){
                        val n=clips.count{it.field("shotId")==s.id}
                        Row(Modifier.fillMaxWidth().background(if(shot==s)accent.copy(.12f) else panel,rounded)
                            .clickable{d.saveProject(p.copy(active=s.id));d.prompt=false;d.ghost=null}.padding(14.dp)){
                            Text((if(s.done)"✓  " else "")+s.name,Modifier.weight(1f),color=if(shot==s)accent else Color.White)
                            MeterText("$n takes",muted)
                        }
                    }
                    if(shot!=null)key(shot.id){
                        fun edit(v:Shot)=d.saveProject(p.update(v))
                        OutlinedTextField(shot.name,{edit(shot.copy(name=it.take(60)))},Modifier.fillMaxWidth(),label={Text("Scene / shot")},singleLine=true)
                        OutlinedTextField(shot.notes,{edit(shot.copy(notes=it.take(600)))},Modifier.fillMaxWidth(),label={Text("Framing and continuity notes")})
                        Adjust("Target seconds",shot.target.toFloat(),1f..120f){edit(shot.copy(target=it.roundToInt()))}
                        Strip{
                            Choice(if(shot.done)"Done" else "Mark done",shot.done){edit(shot.copy(done=!shot.done))}
                            Choice("Earlier",enabled=shot!=p.shots.first()){d.saveProject(p.move(shot.id,-1))}
                            Choice("Later",enabled=shot!=p.shots.last()){d.saveProject(p.move(shot.id,1))}
                            Choice("Duplicate",enabled=p.shots.size<60){
                                val next=shot.copy(id=newTag(),done=false)
                                d.saveProject(p.copy(shots=p.shots+next,active=next.id))
                            }
                            Choice("Save setup",enabled=preset!=null){edit(shot.copy(recipe=preset?.storable()));message="Lens and look saved"}
                            Choice("Recall",enabled=shot.recipe!=null){shot.recipe?.let(recall)}
                        }
                        for((i,r) in takes.withIndex()){
                            val n=r.field("clip")
                            Strip{
                                MeterText("Take ${i+1}  ·  ${r.field("seconds")}s")
                                Choice("Play"){review=n}
                                Choice("Star",n in p.favorites){d.saveProject(p.favorite(n))}
                            }
                        }
                        Caption("Take list uses the latest 80 Cinema history entries. Originals remain in local storage.")
                    }
                }
                "Script"->if(shot==null)Caption("Select or add a shot first.") else {
                    MeterText(shot.name,accent)
                    OutlinedTextField(shot.script,{d.saveProject(p.update(shot.copy(script=it.take(10000))))},
                        Modifier.fillMaxWidth(),label={Text("Teleprompter script")},minLines=4,maxLines=10)
                    Strip{
                        Choice("Import TXT",enabled=!busy){scriptFile.launch(arrayOf("text/plain"))}
                        Choice("Prompter",d.prompt,shot.script.isNotBlank()){d.prompt=!d.prompt}
                        Choice("Mirror",d.mirror){d.mirror=!d.mirror}
                    }
                    Adjust("Scroll speed · dp/s",d.speed,8f..100f){d.speed=it}
                    Adjust("Type size · sp",d.size,16f..44f){d.size=it}
                    Adjust("Start delay · s",d.delaySeconds.toFloat(),0f..10f){d.delaySeconds=it.roundToInt()}
                    Caption("Scrolling starts with recording. Tap the text to pause or resume. The script stays off the saved image.")
                }
                "Overlay"->{
                    Caption("Choose a local reference. Only the monitor shows this layer.")
                    fun ghost(name:String)=run {
                        d.ghost=withContext(Dispatchers.IO){
                            if(name.endsWith(".jpg")){
                                ImageDecoder.decodeBitmap(ImageDecoder.createSource(checkNotNull(studioFile(activity,name)))){decoder,info,_->
                                    decoder.setTargetSampleSize((maxOf(info.size.width,info.size.height)/960).coerceAtLeast(1))
                                }.asImageBitmap()
                            }else{
                                val reader=MediaMetadataRetriever()
                                try{
                                    reader.setDataSource(checkNotNull(reviewMovie(activity,name)).path)
                                    val w=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
                                    val h=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
                                    checkNotNull(reader.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,w/2,h/2)).asImageBitmap()
                                }finally{reader.release()}
                            }
                        }
                        "Reference loaded"
                    }
                    Strip{
                        takes.lastOrNull()?.let{Choice("Last shot take"){ghost(it.field("clip"))}}
                        clips.lastOrNull()?.let{Choice("Latest take"){ghost(it.field("clip"))}}
                        for((i,n) in photos.withIndex())Choice(if(i==0)"Latest JPEG" else "JPEG ${i+1}"){ghost(n)}
                    }
                    d.ghost?.let{Image(it,"Ghost reference",Modifier.fillMaxWidth().height(135.dp))}
                    Strip{
                        Choice("Remove",enabled=d.ghost!=null){d.ghost=null}
                        Choice("Reset position"){d.scale=1f;d.x=0f;d.y=0f}
                    }
                    Adjust("Opacity",d.opacity,.05f.. .85f){d.opacity=it}
                    Adjust("Scale",d.scale,.5f..2f){d.scale=it}
                    Adjust("Horizontal",d.x,-.5f.. .5f){d.x=it}
                    Adjust("Vertical",d.y,-.5f.. .5f){d.y=it}
                }
                else->{
                    Section("Camera defaults")
                    SwitchLine("Grid","Show thirds on return",d.grid){d.grid=it;d.save()}
                    SwitchLine("Scopes","Show the monitor on return",d.scopes){d.scopes=it;d.save()}
                    SwitchLine("Confirm publishing","Ask before copying to the system gallery",d.confirmPublish){d.confirmPublish=it;d.save()}
                    Caption("The microphone always starts off.")
                    Section("Storage and recovery")
                    storage?.let{s->
                        Caption("${s.count} files · ${decimal(s.bytes/1048576f)} MiB in Studio and GPU storage · ${decimal(s.free/1073741824f)} GiB free")
                        Caption("Rebuild reads intact frames from a safety file. Recover copy requires a readable container. Review the separate copy in Studio. Originals stay untouched.")
                        if(s.pending.isEmpty())Caption("No unfinished files found.")
                        for(name in s.pending){
                            Caption(if(name.endsWith(".safety"))"Silent video safety file · $name" else name)
                            Choice(if(name.endsWith(".safety"))"Rebuild silent copy" else "Recover copy",enabled=!busy){run{rescue(activity,name);"Copy saved in Studio · review required"}}
                        }
                    }
                    Caption("1.1.0-rc10 · development build · offline. Uninstalling can remove app-specific originals.")
                }
            }
        }
    }
}

@Composable internal fun BoxScope.DirectorOverlay(d:Production,rolling:Boolean,seconds:Int){
    val shot=d.project.selected()
    d.ghost?.let{bitmap->
        Box(Modifier.fillMaxSize().clipToBounds()){
            Image(bitmap,"Continuity guide",Modifier.fillMaxSize().graphicsLayer{
                alpha=d.opacity;scaleX=d.scale;scaleY=d.scale;translationX=size.width*d.x;translationY=size.height*d.y
            })
        }
    }
    if(shot==null)return
    Box(Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color.Black.copy(.68f)).padding(5.dp)){
        MeterText("${shot.name.take(24)}  /  ${shot.target}s",if(rolling && seconds>=shot.target)tally else accent)
    }
    if(d.prompt && shot.script.isNotBlank())key(shot.id,rolling){
        val state=rememberScrollState()
        var paused by remember{mutableStateOf(false)}
        val density=androidx.compose.ui.platform.LocalDensity.current.density
        LaunchedEffect(rolling,paused){
            if(!rolling || paused)return@LaunchedEffect
            if(state.value==0)delay(1000L*d.delaySeconds)
            val start=withFrameNanos{it}
            val origin=state.value
            while(isActive){
                val next=withFrameNanos{origin+((it-start)*1e-9*d.speed*density).toInt()}
                state.scrollTo(next.coerceAtMost(state.maxValue))
                if(next>=state.maxValue)break
            }
        }
        Box(Modifier.align(Alignment.Center).fillMaxWidth(.94f).fillMaxHeight(.48f)
            .background(Color.Black.copy(.42f)).clickable(onClickLabel="Pause or resume script"){paused=!paused}){
            Text(shot.script,Modifier.fillMaxWidth().graphicsLayer{scaleX=if(d.mirror)-1f else 1f}
                .verticalScroll(state,enabled=!rolling || paused).padding(12.dp),color=Color.White,
                fontSize=d.size.sp,lineHeight=(d.size*1.28f).sp)
        }
    }
}
