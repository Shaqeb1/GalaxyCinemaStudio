package studio.galaxy.discovery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import androidx.lifecycle.*
import android.graphics.ImageDecoder
import android.net.Uri
import android.view.WindowManager
import java.text.SimpleDateFormat
import java.util.Date

@Composable internal fun assetActions(activity:MainActivity,recipe:Recipe?,applyRecipe:(Recipe)->Boolean,
                                     message:(String)->Unit):List<()->Unit> {
    val scope=rememberCoroutineScope()
    val prefs=remember{activity.getSharedPreferences("film-import",0)}
    val latest by rememberUpdatedState(applyRecipe)
    val lut=rememberLauncherForActivityResult(OpenDocument()){uri->
        if(uri!=null)scope.launch {
            try {
                val id=installLook(activity,uri)
                prefs.edit{putString("last",id)}
                if(recipe?.let{latest(it.storable().copy(look=4,lut=id,baked=false))}==true)
                    message("Imported SDR LUT · ${id.take(8)}")
            }catch(e:Exception){message(e.message?:"Invalid SDR cube")}
        }
    }
    val load=rememberLauncherForActivityResult(OpenDocument()){uri->
        if(uri!=null)scope.launch {
            try {
                val settings=withContext(Dispatchers.IO){
                    val data=checkNotNull(activity.contentResolver.openInputStream(uri)).use{it.bounded(16384)}
                    importRecipe(data.decodeToString(throwOnInvalidSequence=true))
                }
                latest(settings)
            }catch(e:Exception){message("Invalid recipe · ${e.message.orEmpty().take(60)}")}
        }
    }
    var data by remember {mutableStateOf("")}
    val save=rememberLauncherForActivityResult(CreateDocument("application/json")){uri->
        if(uri!=null && data.isNotEmpty())scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(activity.contentResolver.openOutputStream(uri,"wt")).use{it.write(data.encodeToByteArray())}
                }
                message("Recipe exported")
            }catch(e:Exception){message("Recipe export failed")}
        }
    }
    var export by remember{mutableStateOf<Recipe?>(null)}
    val cubeSave=rememberLauncherForActivityResult(CreateDocument("application/octet-stream")){uri->
        val item=export
        if(uri!=null && item!=null)scope.launch{
            try{
                withContext(Dispatchers.IO){
                    val base=if(item.look==4)readLook(activity,checkNotNull(item.lut)) else Cube.fixture(item.look)
                    val text=exportLook(base.graded(item.film.grade),if(item.look==0)100 else item.strength)
                    checkNotNull(activity.contentResolver.openOutputStream(uri,"wt")).use{it.write(text.encodeToByteArray())}
                }
                message("Colour LUT saved · excludes FX and WB trims")
            }catch(e:Exception){message("LUT export failed")}
        }
    }
    return listOf(
        {lut.launch(arrayOf("*/*"))},
        {load.launch(arrayOf("application/json","text/*","application/octet-stream"))},
        {if(recipe!=null){data=exportRecipe(recipe);save.launch("Galaxy-Cinema-recipe.json")}},
        {
            val id=prefs.getString("last",null)
            if(id!=null && recipe!=null)latest(recipe.copy(look=4,lut=id))
            else message("Import an SDR .cube first")
        },{export=recipe;cubeSave.launch("Cinema-Look.cube")})
}

@Composable internal fun AssetButtons(actions:List<()->Unit>,tab:String,enabled:Boolean){
    Strip {
        if(tab=="Look") {
            Choice("Import SDR .cube",enabled=enabled,click=actions[0])
            Choice("Last LUT",enabled=enabled,click=actions[3])
            Choice("Export colour LUT",enabled=enabled,click=actions[4])
        } else {
            Choice("Import JSON",enabled=enabled,click=actions[1])
            Choice("Export JSON",enabled=enabled,click=actions[2])
        }
    }
}

@Composable private fun StillView(activity:MainActivity,name:String,index:Int,count:Int,
    move:(Int)->Unit,edit:()->Unit,close:()->Unit) {
    var bitmap by remember {mutableStateOf<ImageBitmap?>(null)}
    var error by remember {mutableStateOf(false)}
    BackHandler {close()}
    LaunchedEffect(name) {
        bitmap=withContext(Dispatchers.IO) {
            runCatching {
                val file=checkNotNull(studioFile(activity,name))
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
                    val size=info.size
                    val shrink=maxOf(size.width,size.height)/1920f
                    if(shrink>1f)decoder.setTargetSize((size.width/shrink).roundToInt(),(size.height/shrink).roundToInt())
                }.asImageBitmap()
            }.getOrNull()
        }
        error=bitmap==null
    }
    var sharingError by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()){
        bitmap?.let { ZoomImage(it, "Photo ${index+1} of $count", move) }
        if(error) Box(Modifier.align(Alignment.Center)){Caption("Cannot read this photo",red)}
        else if(bitmap==null) CircularProgressIndicator(Modifier.align(Alignment.Center),color=gold)
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(10.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            GlassButton("Close",action=close)
            Box(Modifier.frost(Color.Black.copy(.62f)).padding(horizontal=14.dp,vertical=8.dp)){
                MeterText("${index+1} of $count",Color.White,14)
            }
            GlassButton("Share"){
                sharingError=runCatching{shareMedia(activity,name)}.isFailure
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(12.dp).galleryPane().padding(4.dp),
            horizontalAlignment=Alignment.CenterHorizontally){
            if(sharingError)Caption("Sharing unavailable",red)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                GlassButton("Previous photo","Back",enabled=index>0,flat=true){move(-1)}
                Choice("Edit",true,click=edit)
                GlassButton("Next photo","Next",enabled=index+1<count,flat=true){move(1)}
            }
        }
    }
}

@Composable internal fun Takes(activity:MainActivity,back:()->Unit) {
    val scope=rememberCoroutineScope()
    val prefs=remember{activity.getSharedPreferences("library",0)}
    var grid by remember{mutableStateOf(prefs.getBoolean("grid",true))}
    var trash by remember{mutableStateOf(prefs.getStringSet("trash",emptySet()).orEmpty().toSet())}
    var labels by remember{mutableStateOf(prefs.all.filterKeys{it.startsWith("title/")}.mapNotNull{(k,v)->(v as? String)?.let{k.removePrefix("title/") to it}}.toMap())}
    var rename by remember{mutableStateOf<String?>(null)}
    var query by remember{mutableStateOf("")}
    var search by remember{mutableStateOf(false)}
    var item by remember{mutableStateOf<String?>(null)}
    var stars by remember{mutableStateOf(prefs.getStringSet("stars",emptySet()).orEmpty().toSet())}
    var selectedPhotos by remember{mutableStateOf(setOf<String>())}
    var batch by remember{mutableIntStateOf(9)}
    var publish by remember{mutableStateOf<String?>(null)}
    var editing by remember {mutableStateOf<String?>(null)}
    var review by remember {mutableStateOf<String?>(null)}
    var rows by remember {mutableStateOf<List<JsonObject>>(emptyList())}
    var studio by remember {mutableStateOf<List<JsonObject>>(emptyList())}
    var filter by remember {mutableStateOf("All")}
    var status by remember {mutableStateOf("Reading local captures…")}
    var refresh by remember {mutableIntStateOf(0)}
    var export by remember {mutableStateOf<JsonObject?>(null)}
    var cut by remember {mutableStateOf(Cut())}
    var work by remember {mutableStateOf<Job?>(null)}
    var optics by remember{mutableStateOf(Film())}
    var motionStem by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf("")}
    val motionSave=rememberLauncherForActivityResult(CreateDocument("application/zip")){uri->
        if(uri!=null)scope.launch{
            status=try{exportMotion(activity,motionStem,uri);"Motion archive exported"}
                catch(e:Exception){"Motion export failed"}
        }
    }
    var look by remember {mutableIntStateOf(3)}
    var amount by remember {mutableIntStateOf(65)}
    val imported=remember{activity.getSharedPreferences("film-import",0).getString("last",null)}
    var clipLut by remember{mutableStateOf(imported)}
    val projects=remember{activity.getSharedPreferences("clip-projects",0)}
    fun editClip(source:JsonObject,snapshot:JsonElement?=null){
        val name=source.field("clip")
        val saved=snapshot?.toString()?:projects.getString(name,null)
        val project=if(saved==null)null else runCatching{
            Json.decodeFromString(ClipProject.serializer(),saved).also{
                require(it.sourceName==name && it.look!=1)
                require(it.look!=4 || it.lut!=null)
            }
        }.getOrElse{status="Project incompatible · original preserved";return}
        cut=project?.toCut()?:Cut()
        look=project?.look?:3
        amount=project?.strength?.coerceAtLeast(1)?:65
        optics=project?.film?:Film()
        clipLut=project?.lut?:imported
        export=source
    }
    LaunchedEffect(RenderState.revision){
        if(RenderState.result.isNotEmpty()){status=RenderState.result;item=null;filter="Studio";refresh++}
    }
    LaunchedEffect(refresh) {
        try {
            rows=libraryMovies(activity)
            studio=studioRows(activity)
            if(refresh==0) {
                if(studio.isEmpty() && rows.isEmpty())grid=false
                status=""
            }
        }catch(e:Exception){status="Could not load the local library."}
    }
    fun runTask(block:suspend ()->String) {
        if(work!=null)return
        work=scope.launch {
            try{status=block()}
            catch(e:CancellationException){status="Cancelled · original preserved"}
            catch(e:Exception){status=(e.message?:"Operation failed").take(110)}
            finally{work=null}
        }
    }
    DisposableEffect(activity,work) {
        val listener=LifecycleEventObserver{_,e->if(e==Lifecycle.Event.ON_PAUSE)work?.cancel()}
        activity.lifecycle.addObserver(listener)
        if(work!=null)activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose{
            activity.lifecycle.removeObserver(listener)
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    BackHandler {if(work!=null)work?.cancel() else back()}
    val picker=rememberLauncherForActivityResult(OpenDocument()){uri->
        if(uri!=null)runTask{
            val name=importStill(activity,uri)
            refresh++;filter="Studio";item=null;editing=name
            "Imported into Gallery · original preserved"
        }
    }
    var importOptions by remember{mutableStateOf(false)}
    val clipPicker=rememberLauncherForActivityResult(OpenDocument()){uri->
        if(uri!=null)runTask{
            status="Copying and checking video…"
            val clip=importClip(activity,uri)
            filter="Studio";query="";item=null;refresh++
            val row=studioRows(activity).firstOrNull{it.assetName()==clip}?.let(::editableClip)
            if(row!=null)editClip(row)
            "Imported video · private copy retains original metadata"
        }
    }
    val edit=editing
    if(edit!=null){
        PhotoEditor(activity,edit,imported){saved->
            editing=null
            if(saved){item=null;filter="Studio";refresh++;status="Saved a new JPEG · original unchanged"}
        }
        return
    }
    val all=remember(rows,studio){(rows+studio).sortedByDescending{it.field("modified").toLongOrNull()?:0L}}
    val matched=when(filter){
        "All","Trash"->all
        "Studio"->studio
        "RAW"->studio.filter{it.field("name").endsWith(".dng")}
        "JPEG"->studio.filter{it.field("name").endsWith(".jpg")}
        "HEIF"->studio.filter{it.field("name").endsWith(".heic")}
        "Video"->all.filter{it.assetName().endsWith(".mp4")}
        "Stars"->studio.filter{it.field("name") in stars}+rows.filter{it.field("clip") in stars}
        else->rows.filter {when(filter){
        "Partial"->it.field("status")=="FAILED"
        "Patterns"->it.field("source")=="Pattern" && it.field("status")=="CONFIGURED"
        else->it.field("source")!="Pattern" && it.field("status")!="FAILED"
    }}}
    val visible=remember(matched,query,labels,trash,filter){
        val fmt=SimpleDateFormat("yyyy-MM-dd MMM d",Locale.US)
        matched.filter{row->
            val name=row.assetName()
            (name in trash)==(filter=="Trash") && (query.isBlank() || listOf(name,labels[name].orEmpty(),
                row.field("lens"),row.field("cameraId"),row.field("kind"),row.field("mode"),row.field("look"),row.field("stackMode"),
                row.field("source"),fmt.format(Date(row.field("modified").toLongOrNull()?:0L))).joinToString(" ").contains(query.trim(),true))
        }
    }
    val file=review
    if(file!=null){
        val photos=visible.map{it.assetName()}.filter{isProcessedPhoto(it)}
        if(isProcessedPhoto(file))key(file){StillView(activity,file,photos.indexOf(file),photos.size,{dir->
            photos.getOrNull(photos.indexOf(file)+dir)?.let{review=it;if(item!=null)item=it}
        },{ editing=file; review=null }){review=null}} else ClipReview(activity,file){review=null}
        return
    }
    val detail=item
    val contact=grid && detail==null && work==null
    BackHandler(enabled=detail!=null && work==null){item=null}
    val openPicker={picker.launch(arrayOf("image/jpeg","image/heic","image/heif"))}
    if(export==null)Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=12.dp,vertical=6.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            if(work==null)GlassButton(if(detail==null)"Close" else "Back"){
                if(detail!=null)item=null else back()
            } else GlassButton("Cancel operation","Close"){work?.cancel()}
            Column(Modifier.weight(1f).padding(horizontal=8.dp)){
                Text(if(detail==null)"Gallery" else "Details",color=paper,
                    style=MaterialTheme.typography.titleLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(detail==null)MeterText("${visible.size} on device",muted)
            }
            if(work==null && detail==null){
                GlassButton("Search",on=search){search=!search;if(!search)query=""}
                GlassButton(if(grid)"List view" else "Gallery view",if(grid)"Presets" else "Gallery view"){
                    grid=!grid;prefs.edit{putBoolean("grid",grid)}
                }
                TextButton(onClick={importOptions=!importOptions}){Text("Import")}
            }
        }
        if(importOptions && detail==null && work==null){
            Strip{
                Choice("JPEG or HEIF"){importOptions=false;openPicker()}
                Choice("MP4 video"){importOptions=false;clipPicker.launch(arrayOf("video/mp4"))}
                Choice("Cancel"){importOptions=false}
            }
            Caption("Video · SDR BT.709 AVC or HEVC, 1080p24/30 or 4K30, silent or AAC. Up to 2 GiB and one hour.")
            Caption("Studio stores a private copy. Sharing the original may include location metadata.")
        }
        androidx.compose.animation.AnimatedVisibility(visible=search && detail==null){
            OutlinedTextField(query,{query=it.take(64)},Modifier.fillMaxWidth(),singleLine=true,
                shape=androidx.compose.foundation.shape.CircleShape,leadingIcon={Glyph("Search",muted,18)},
                trailingIcon={if(query.isNotEmpty())GlassButton("Clear search","Close",flat=true){query=""}},
                placeholder={Text("Name, date, lens, look or mode")})
        }
        if(detail==null)Tabs(listOf("All","Studio","Camera","Stars","RAW","JPEG","HEIF","Video","Patterns","Partial","Trash"),filter){if(work==null)filter=it}
        if(filter=="Trash")Caption("Hidden from Gallery. Restore at any time. Files still occupy storage.")
        if(selectedPhotos.isNotEmpty() && work==null)Strip{
            Choice("Clear ${selectedPhotos.size}"){selectedPhotos=emptySet()}
            Choice("Save copies",true){
                val files=selectedPhotos.toList()
                runTask{
                    for((i,name) in files.withIndex()){
                        status="Rendering ${i+1} / ${files.size}"
                        printCopy(activity,name,PrintSettings(look=batch),null){}
                        selectedPhotos=selectedPhotos-name
                        refresh++
                    }
                    item=null;filter="Studio";"Saved ${files.size} JPEG copies"
                }
            }
            for(i in 9..lookNames.lastIndex)Choice(lookNames[i],batch==i){batch=i}
        }
        if(status.isNotBlank())Caption(status)
        if(visible.isEmpty() && work==null && status!="Reading local captures…"){
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp,Alignment.CenterVertically),
                horizontalAlignment=Alignment.CenterHorizontally){
                Box(Modifier.size(68.dp).frost(),contentAlignment=Alignment.Center){Glyph("Gallery",gold,30)}
                Text(when{query.isNotBlank()->"No matches";all.isEmpty()->"Your gallery is empty";else->"No captures here"},
                    style=MaterialTheme.typography.titleLarge)
                if(query.isNotBlank())Choice("Clear search"){query=""}
                else if(all.isEmpty()){
                    Caption("Capture a photo or import a JPEG, HEIF or SDR MP4. Originals stay in app storage.")
                    Choice("Import photo",true,click=openPicker)
                    Choice("Import video"){importOptions=true}
                }else if(filter!="All") Choice("All captures"){filter="All"} else Choice("View trash"){filter="Trash"}
            }
        }else if(contact)ContactSheet(activity,visible,stars,labels){item=it}
        else LazyColumn(contentPadding=PaddingValues(bottom=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            items(if(detail==null)visible else visible.filter{it.assetName()==detail},key={it.assetName()}){row->
                val local=row.field("name").isNotEmpty()
                val name=if(local)row.field("name") else row.field("clip")
                val raw=name.endsWith(".dng")
                val still=raw || isProcessedPhoto(name)
                val track=(row["file"]?:row["track"]) as? JsonObject
                val label=if(local)row.field("kind").ifBlank{"Studio file"} else "${row.field("source")} · ${row.field("mode")}"
                val date=if(local)SimpleDateFormat("MMM d · HH:mm",Locale.US).format(Date(row.field("modified").toLong())) else row.field("startedUtc").take(19).replace('T',' ')+" UTC"
                var more by remember(name){mutableStateOf(false)}
                val motion=row["motion"] as? JsonObject
                Column(Modifier.fillMaxWidth().galleryPane().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    val open=if(raw)"Develop" else if(still)"View" else "Play"
                    val preview=Modifier.clip(rounded).background(bg).clickable(
                        enabled=work==null,role=Role.Button,onClickLabel=open){
                        if(raw)editing=name else review=name
                    }
                    if(detail!=null && !raw){
                        Box(Modifier.fillMaxWidth().heightIn(max=340.dp).aspectRatio(1.38f).then(preview),
                            contentAlignment=Alignment.Center){GalleryPreview(activity,row)}
                    }
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        if(detail==null || raw)Box(Modifier.size(100.dp,90.dp).then(preview),contentAlignment=Alignment.Center){
                            GalleryPreview(activity,row)
                        }
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                            labels[name]?.let{Text(it,style=MaterialTheme.typography.titleMedium)}
                            MeterText(label.uppercase()+if(name.startsWith("sound-"))"  /  AUDIO" else "",accent)
                            Caption(date)
                            val dimensions=if(row.field("width").isBlank() || row.field("height").isBlank())"" else
                                "${row.field("width")} × ${row.field("height")}"
                            Caption(track?.field("summary")?:if(still)dimensions else row.field("failure"))
                            if(row.field("kind")=="Imported SDR")Caption("Original may include location data")
                        }
                    }
                    if((row.field("lapse").toIntOrNull()?:1)>1)Caption("Time-lapse · ${row.field("lapse")}×",accent)
                    if(row.field("partial")=="true")Caption("Partial file · inspect before publishing",accent)
                    if(row.field("checked")=="false")Caption("Check recording quality or audio",red)
                    Strip {
                        if(!raw)Choice(if(still)"View" else "Play",true,work==null){review=name}
                        if(still)Choice(if(raw)"Develop" else "Edit",raw,work==null){editing=name}
                        if(!still)editableClip(row)?.let{source->
                            Choice(if(projects.contains(name))"Resume edit" else "Grade",enabled=work==null){editClip(source)}
                        }
                        if(!still && row["project"] is JsonObject)Choice("Re-edit original",enabled=work==null){
                            val original=all.firstOrNull{it.assetName()==row.field("source") && it.assetName() !in trash}?.let{editableClip(it)}
                            if(original==null)status="Original unavailable · check Trash"
                            else editClip(original,row["project"])
                        }
                        Choice(if(name in stars)"★" else "Star",name in stars,work==null){
                            stars=if(name in stars)stars-name else stars+name
                            prefs.edit{putStringSet("stars",stars)}
                            if(filter=="Stars" && name !in stars)item=null
                        }
                        GlassButton(if(more)"Less" else "More","More",on=more){more=!more}
                    }
                    if(more || filter=="Trash")Strip{
                        Choice(if(name in trash)"Restore" else "Move to Trash",enabled=work==null){
                            trash=if(name in trash)trash-name else trash+name
                            selectedPhotos=selectedPhotos-name
                            prefs.edit{putStringSet("trash",trash)}
                            item=null
                        }
                        Choice("Rename",enabled=work==null){rename=name}
                        Choice("Share",enabled=work==null){runCatching{shareMedia(activity,name)}.onFailure{status="Sharing unavailable"}}
                    }
                    if(more){
                        HorizontalDivider()
                        Caption(name)
                        if(track!=null && row.field("audio")=="true")Caption("Audio offset · first ${track.field("firstAudioMinusVideoPtsUs").toLongOrNull()?.div(1000)?:"—"} ms · last ${track.field("lastAudioMinusVideoPtsUs").toLongOrNull()?.div(1000)?:"—"} ms · ${row.field("syncReference")}")
                        if(still)Caption("EXIF rotation tag · ${row.field("orientation").ifEmpty{"Unknown"}}")
                        if(row.field("timestampMatch")=="true"){
                            val r=row["readback"] as? JsonObject
                            val ns=r?.field("exposureNs")?.toLongOrNull()
                            Caption("Lens ${row.field("lens")}   ·   ISO ${r?.field("iso")}   ·   ${ns?.let{speed(it)}?:"—"}")
                            Caption(if(row.field("paired")=="true")"Pair ${name.substringAfter('-').take(6)} · timestamps matched" else "RAW timestamp matched")
                            if(row.field("mismatch").isNotEmpty())Caption(row.field("mismatch"),red)
                        }
                        if(row.field("operator")=="true"){
                            val pull=row["pull"] as? JsonObject
                            val path=when(pull?.field("zoomPath")){"GPU_CROP"->"GPU crop";"CAMERA"->"Camera move";else->"Camera"}
                            Caption("$path · ${row.field("sourceGaps")} source gaps · ${row.field("captureFailures")} failed frames")
                            if(row.field("safetyError").isNotEmpty())Caption(row.field("safetyError"),accent)
                        }
                        if(motion!=null)Caption("Motion · ${motion.field("gyro")} samples · ${motion.field("cameraClock")} · ${motion.field("matchedResults")}/${motion.field("frames")} matched · sync unverified")
                        if(row.field("soundRequested")=="true")Caption(if(row.field("soundClip").isNotEmpty())"AAC copy in Studio" else "Sound copy unavailable",accent)
                        if(!local && row.field("codec").isNotEmpty())Caption("${row.field("codec")} · ${(row.field("bitrate").toIntOrNull()?:0)/1000000} Mb/s target")
                        if(row.field("stack").isNotEmpty())Caption("${row.field("stackMode")} · frame ${1+(row.field("index").toIntOrNull()?:0)}")
                        if(name.startsWith("sound-"))Caption("Input · ${row.field("input")}   /   ${track?.field("audioMime").orEmpty().ifEmpty{"No audio track"}}")
                        if(row.field("channels").isNotBlank())Caption("${row.field("channels")} ch · ${row.field("sampleRate")} Hz · advance ${row.field("advanceMs")} ms · route matched ${row.field("routeMatched")}")
                        if(row.field("inPercent").isNotBlank())Caption("${row.field("inPercent")}–${row.field("outPercent")}% · ${row.field("speed")}× · roll ${row.field("roll")}")
                        if(row.field("look").isNotEmpty())Caption(row.field("look")+" · "+(row.field("strength").ifEmpty{row.field("bakedStrength")})+"%")
                    }
                    if(more)Strip{
                        if(still)Choice("Batch",name in selectedPhotos,work==null && (name in selectedPhotos || selectedPhotos.size<12)){
                            selectedPhotos=if(name in selectedPhotos)selectedPhotos-name else selectedPhotos+name
                        }
                        if(motion!=null && motion["error"]==JsonNull)Choice("Motion ZIP",enabled=work==null){
                            motionStem=row.field("session");motionSave.launch("Motion-${motionStem.takeLast(8)}.zip")
                        }
                        if(name.endsWith(".jpg") && row.field("index")=="0" && row.field("stack").isNotEmpty())
                            Choice("Merge stack",enabled=work==null){
                                status="Preparing stack…"
                                runTask{
                                    mergeStack(activity,row.field("stack")){n->activity.runOnUiThread{if(work!=null)status="Merging · $n%"}}
                                    refresh++;"Saved an SDR copy · originals preserved"
                                }
                            }
                        Choice("Publish",enabled=work==null){
                            if(activity.getSharedPreferences("local-director",0).getBoolean("confirm",true))publish=name
                            else {status="Copying…";runTask{publishCopy(activity,name,labels[name])}}
                        }

                    }
                }
            }
        }
    }
    rename?.let{name->
        var title by remember(name){mutableStateOf(labels[name].orEmpty())}
        StudioPrompt(onDismissRequest={rename=null},title={Text("Gallery name")},text={Column{
            OutlinedTextField(title,{text->title=text.filter{it.isLetterOrDigit() || it in " _-"}.take(64)},singleLine=true)
            Caption("Also used when publishing. The original file and sidecars keep their internal names.")
        }},confirmButton={TextButton(onClick={
            val v=title.trim().takeIf{it.isNotEmpty()}
            labels=if(v==null)labels-name else labels+(name to v)
            prefs.edit{putString("title/$name",v)}
            rename=null;item=null
        }){Text("Save")}},dismissButton={TextButton(onClick={rename=null}){Text("Cancel")}})
    }
    publish?.let{name->
        StudioPrompt(onDismissRequest={publish=null},title={Text("Publish a copy?")},
            text={Text("This copy can be seen by gallery and backup apps. Your original stays in Studio.")},
            confirmButton={TextButton(onClick={publish=null;status="Copying…";runTask{publishCopy(activity,name,labels[name])}}){Text("Publish copy")}},
            dismissButton={TextButton(onClick={publish=null}){Text("Cancel")}})
    }
    val selected=export
    if(selected!=null)BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
        BackHandler{export=null}
        val wide=maxWidth>=610.dp && maxWidth>maxHeight
        val proofHeight=if(wide)(maxHeight-168.dp).coerceIn(99.dp,350.dp) else 202.dp
        val pinned=!wide && maxHeight>=630.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale<=1.35f
        Column(Modifier.widthIn(max=if(wide)1080.dp else 640.dp).fillMaxWidth()
            .then(if(wide || pinned)Modifier else Modifier.verticalScroll(rememberScrollState()))
            .padding(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            var compare by remember{mutableStateOf(false)}
            var playing by remember(selected,cut,look,amount,optics,clipLut,compare){mutableStateOf(false)}
            var playbackError by remember(selected,cut){mutableStateOf<String?>(null)}
            val motion=(selected["motion"] as? JsonObject)?.field("cameraClock")=="REALTIME"
            val sections=listOf("Trim","Frame","Look","Effects","Output")+if(motion)listOf("Motion") else emptyList()
            var tab by remember{mutableStateOf("Trim")}
            val track=selected.getValue("file").jsonObject
            val total=track.field("frames").toIntOrNull()?:0
            val name=selected.field("clip")
            var scrub by remember(name){mutableFloatStateOf(0f)}
            val duration=track.field("durationUs").toLongOrNull()?:0L
            val time=cut.previewTimeUs(total,duration,scrub)
            val index=cut.previewIndex(total,scrub)
            val rate=selected.field("fpsTarget").toIntOrNull()?.takeIf{it>0}?:30
            val outputUs=if(index==null || time==null)0L else if(cut.speed==1)
                time-duration*cut.frame(total,cut.start)/total else
                (index-cut.frame(total,cut.start))/cut.speed*1_000_000L/rate
            val framing=cut.framing(track.field("height").toInt(),selected.field("rotation").toInt())
            val correction=cut.roll!=0
            var path by remember(name,cut.axes,correction){mutableStateOf<Array<Warp>?>(null)}
            var motionError by remember(name,cut.axes,correction){mutableStateOf(false)}
            LaunchedEffect(name,cut.axes,correction){
                if(correction){
                    path=try{clipMotion(activity,selected,total,cut.axes)}
                        catch(e:CancellationException){throw e}
                        catch(_:Exception){motionError=true;null}
                }
            }
            val stillTime=if(playing)null else time
            var frame by remember(name,stillTime){mutableStateOf<android.graphics.Bitmap?>(null)}
            var unavailable by remember(name,stillTime){mutableStateOf(false)}
            val missing=remember(look,clipLut){look==4 && clipLut?.let{hasLook(activity,it)}!=true}
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Grade a copy",Modifier.weight(1f),color=paper,style=MaterialTheme.typography.titleLarge)
                GlassButton(if(playing)"Pause preview" else "Play preview",if(playing)"Pause" else "Play",
                    on=playing,enabled=time!=null && !compare && !missing && (!correction || path!=null)){
                    playbackError=null
                    playing=!playing
                }
                GlassButton("Compare clip","Compare",on=compare){compare=!compare}
                GlassButton("Close"){export=null}
            }
            val preview:@Composable ()->Unit={
                if(time!=null){
                    LaunchedEffect(name,stillTime){
                        if(stillTime==null)return@LaunchedEffect
                        delay(130)
                        frame=try{clipFrame(activity,name,stillTime)}
                            catch(e:CancellationException){throw e}
                            catch(_:Exception){null}
                        unavailable=frame==null
                    }
                    val warp=index?.let{path?.getOrNull(it)}
                    val current=remember(frame,framing,warp,cut.roll){
                        frame?.let{frameThumbnail(it,framing,warp,cut.roll)}
                    }
                    Box(Modifier.fillMaxWidth().height(proofHeight)
                        .clip(rounded).background(Color.Black),
                        contentAlignment=Alignment.Center){
                        when{
                            motionError->Caption("Motion unavailable · turn off correction")
                            correction && warp==null->Caption("Reading motion…")
                            missing && !compare->Caption("LUT unavailable")
                            playing->ClipPlayback(activity,selected,cut,look,amount,clipLut,optics,scrub,path,
                                onPosition={scrub=it},onStop={playing=false;playbackError=it})
                            unavailable->Caption("Cannot decode frame")
                            current==null->Caption("Seeking…")
                            compare->Image(remember(current,framing.rotation){current.displayClip(framing.rotation).asImageBitmap()},
                                "Ungraded clip",Modifier.fillMaxSize())
                            else->CompositionLocalProvider(LocalCinemaLut provides clipLut){
                                CinemaImage(look,current,Modifier.fillMaxSize(),true,
                                    if(look==0)1f else amount/100f,optics.grade,optics,framing,outputUs)
                            }
                        }
                    }
                    Caption(when{
                        compare->"Ungraded · same framing"
                        playing->"Playing · silent preview · %.2f s · %d×".format(Locale.US,outputUs/1e6,cut.speed)
                        playbackError!=null->playbackError.orEmpty()
                        else->"Source ≈ %.2f s  /  Copy ≈ %.2f s  ·  Reduced preview".format(Locale.US,time/1e6,outputUs/1e6)
                    })
                    if(tab=="Trim")Slider(scrub,{playing=false;playbackError=null;scrub=it},
                        Modifier.semantics{contentDescription="Seek inside trim"})
                }
            }
            val controls:@Composable ()->Unit={
                Tabs(sections,tab){tab=it;compare=false}
                when(tab){
                    "Trim"->{
                        Section("Trim","In ${cut.start}%   Out ${cut.end}%")
                        RangeSlider(cut.start.toFloat()..cut.end.toFloat(),{
                            val start=it.start.roundToInt()
                            val end=it.endInclusive.roundToInt()
                            if(end-start>=5){
                                if(start!=cut.start)scrub=0f else if(end!=cut.end)scrub=1f
                                cut=cut.copy(start=start,end=end)
                            }
                        },valueRange=0f..100f)
                        Section("Speed","${cut.speed}×")
                        Strip{for(i in listOf(1,2,4,8,15,24,30,60))Choice("${i}×",cut.speed==i){cut=cut.copy(speed=i)}}
                        if(cut.speed>=15)Caption("Time-lapse copy · samples every ${cut.speed} frames. Keep at least one second of output.")
                    }
                    "Frame"->ClipFraming(cut,framing){cut=it}
                    "Look"->{
                        val thumb=remember(frame,framing,path,index,cut.roll){
                            frame?.let{frameThumbnail(it,framing,index?.let{n->path?.getOrNull(n)},cut.roll).displayClip(framing.rotation)}
                        }
                        CompositionLocalProvider(LocalCinemaLut provides clipLut,LocalCinemaScene provides thumb){
                            LookDeck(look,clipLut!=null,strength=amount,grade=optics.grade){look=it}
                        }
                        if(look!=0){
                            Section("Look strength")
                            ArcDial("Look strength",amount.toFloat(),1f,100f,1f,"$amount%",65f){amount=it.roundToInt()}
                        }
                    }
                    "Effects"->FilmDials(optics){optics=it}
                    "Output"->{
                        OutputChoices(selected,cut){cut=it}
                        if(selected.field("audio")=="true" && cut.speed==1)Strip{
                            Choice("Keep sound",!cut.mute){cut=cut.copy(mute=false)}
                            Choice("Mute copy",cut.mute){cut=cut.copy(mute=true)}
                        }
                        if(selected.field("audio")=="true" && cut.canStretch){
                            Strip{
                                Choice("Keep pitch",cut.stretchAudio){cut=cut.copy(stretchAudio=true)}
                                Choice("Mute copy",!cut.stretchAudio){cut=cut.copy(stretchAudio=false)}
                            }
                            Caption("Experimental · speeds up and re-encodes AAC. Fast speech can sound uneven. If encoding fails, choose Mute copy.")
                        }
                    }
                    "Motion"->{
                        Caption("Experimental motion correction · check the crop and direction on a copy.")
                        Strip{for(i in listOf(0,1,-1))Choice(when(i){0->"Off";1->"Smooth";else->"Reverse"},cut.roll==i){cut=cut.copy(roll=i)}}
                        if(cut.roll!=0)Strip{
                            listOf("Roll","Three axes","Axes + scanline").forEachIndexed{i,t->Choice(t,cut.axes==i+1){cut=cut.copy(axes=i+1)}}
                        }
                    }
                }
                HorizontalDivider(color=Color.White.copy(.16f))
                val frames=cut.count(total)
                val size=framing.baseHeight
                val mb=frames.toLong()*cut.video.rate(size)/rate/8000000
                Caption("${framing.displayWidth} × ${framing.displayHeight} · ${cut.video.label} · $frames frames · ≈ $mb MB",gold)
                val audio=selected.field("audio")=="true"
                val silentCopy=audio && !cut.retainAudio(audio)
                Caption(when{
                    audio && cut.canStretch && silentCopy->"Silent export · choose Keep pitch in Output for sound at ${cut.speed}×."
                    audio && cut.canStretch->"Retimed AAC · ${cut.speed}× with pitch correction."
                    audio && cut.speed!=1->"Silent export · audio available at 1×, 2× and 4×."
                    silentCopy->"Silent export · audio muted in Output."
                    audio->"SDR copy with original AAC sound. Trim applies to both tracks."
                    selected.field("soundClip").isNotBlank()->"Silent master · edit the Studio AAC copy to keep sound."
                    else->"Silent SDR copy in Studio."
                },if(silentCopy)gold else muted)
                Caption("Save to resume from this original. Rendering also saves the project and pauses camera access.")
                if(frames<rate)Caption("Choose at least one second of output.",red)
                if(missing)Caption("Original LUT missing · reimport it or choose another look.",red)
                fun persist(render:Boolean){
                    val request=RenderRequest(selected,look,amount,clipLut,optics,cut)
                    val project=clipProject(name,cut,look,amount,optics,clipLut,System.currentTimeMillis())
                    export=null
                    runTask{
                        withContext(Dispatchers.IO){
                            val data=Json.encodeToString(ClipProject.serializer(),project)
                            check(projects.edit().putString(name,data).commit()){"Cannot save clip project"}
                        }
                        if(render)RenderState.start(activity,request)
                        if(render)"Project saved · rendering copy" else "Project saved · original unchanged"
                    }
                }
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Choice(if(silentCopy)"Render silent copy" else "Render copy",true,
                        !playing && !compare && !missing && (!correction || path!=null) && frames>=rate && RenderState.request==null){persist(true)}
                    Choice("Save project"){persist(false)}
                    Choice("Reset"){cut=Cut();optics=Film();amount=65;look=0;clipLut=imported;compare=false}
                    Choice("Cancel"){export=null}
                }
            }
            val controlScroll=key(tab){rememberScrollState()}
            if(wide)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())){preview()}
                Column(Modifier.weight(1f).verticalScroll(controlScroll),verticalArrangement=Arrangement.spacedBy(8.dp)){controls()}
            }else{
                preview()
                Column(if(pinned)Modifier.verticalScroll(controlScroll) else Modifier,
                    verticalArrangement=Arrangement.spacedBy(8.dp)){controls()}
            }
        }
    }
}
