package studio.galaxy.discovery

import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.core.graphics.createBitmap
import androidx.compose.ui.platform.LocalResources
import android.graphics.BitmapFactory
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import studio.galaxy.model.*
import kotlin.math.*

internal fun printPrefs(c:Context)=c.getSharedPreferences("print-v1",0)
internal fun decodePrint(s:String?)=s?.let{(decodeRecipeEnvelope(it) as? RecipeDecodeResult.Ok)?.emulsion}
internal fun encodePrint(e:Emulsion)=printJson.encodeToString(Emulsion.serializer(),e)

// Upgrade an existing recipe only when its owner explicitly edits or renames it.
// Duplicates and imports receive independent local identities.
internal fun portableRecipe(name:String,e:Emulsion,previous:String?=null):String {
    val old=previous?.let{runCatching{printJson.decodeFromString(RecipeEnvelope.serializer(),it)}.getOrNull()}
    val time=System.currentTimeMillis()
    return encodeRecipeEnvelope(RecipeEnvelope(recipeId=old?.recipeId?:java.util.UUID.randomUUID().toString(),
        name=name,profileId=e.id,profileVersion=e.version,overrides=e,
        createdAt=old?.createdAt?:time,updatedAt=time))
}

private val previewCache=android.util.LruCache<Emulsion,ImageBitmap>(12)
private val coverCache=android.util.LruCache<Emulsion,ImageBitmap>(1)
private val previewQueue=Semaphore(1)

// Same fixed, licensed photograph for all swatches. Never feed a graded view back into the renderer.
@Composable internal fun PrintSample(e:Emulsion,modifier:Modifier,cover:Boolean=false){
    val resources=LocalResources.current
    val cache=if(cover)coverCache else previewCache
    val image by produceState(cache.get(e),e,cover){
        if(cover && cache.get(e)==null)delay(110)
        value=cache.get(e)?:withContext(Dispatchers.Default){
            previewQueue.withPermit{
                ensureActive()
                cache.get(e)?:run {
                    val b=BitmapFactory.decodeResource(resources,if(cover)R.drawable.autumn else R.drawable.maple)
                    val result=createBitmap(b.width,b.height)
                    val src=SdrRows(b.width,b.height){y,r->b.getPixels(r,0,b.width,0,y,b.width,1)}
                    printPhoto(src,e.print()){y,r->if(y%32==0)ensureActive();result.setPixels(r,0,b.width,0,y,b.width,1)}
                    b.recycle()
                    result.asImageBitmap().also{cache.put(e,it)}
                }
            }
        }
    }
    if(cover)Box(modifier){
        Image(painterResource(R.drawable.autumn),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        Crossfade(image,Modifier.fillMaxSize(),tween(160),label="Preview look"){frame->
            if(frame!=null)Image(frame,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        }
    }else if(image!=null){
        Image(checkNotNull(image),null,modifier,contentScale=ContentScale.Crop)
    }else{
        Box(modifier.background(Brush.radialGradient(listOf(Color(0xFF282C34),Color(0xFF14171D)))),contentAlignment=Alignment.Center){
            Text(rendering(e.id).name.take(2).uppercase(),color=Color.White.copy(.42f),fontSize=11.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold)
        }
    }
}

@Composable internal fun Looks(e:Emulsion,chosen:String,select:(String)->Unit,change:(Emulsion)->Unit,scene:android.graphics.Bitmap?=null,video:Boolean=false){
    val context=LocalContext.current
    val prefs=printPrefs(context)
    var exchange by remember{mutableStateOf("")}
    var incoming by remember{mutableStateOf<Emulsion?>(null)}
    var notice by remember{mutableStateOf("")}
    var names by remember{mutableStateOf(prefs.getStringSet("names",emptySet()).orEmpty().toSet())}
    var stars by remember{mutableStateOf(prefs.getStringSet("stars",emptySet()).orEmpty().toSet())}
    var recent by remember{mutableStateOf(prefs.getString("recent","").orEmpty().split("|").filter{it.isNotEmpty()})}
    var tab by remember{mutableStateOf("All")}
    var dialog by remember{mutableStateOf("")}
    var text by remember{mutableStateOf("")}
    fun saved(n:String)=decodePrint(prefs.getString("saved/$n",null))
    fun pick(name:String,next:Emulsion){
        dialog=""
        incoming=null
        notice=""
        select(name)
        recent=(listOf(name)+recent).distinct().take(6)
        prefs.edit{putString("recent",recent.joinToString("|"))}
        change(next)
    }
    val available=names.sorted().mapNotNull{n->saved(n)?.let{n to it}}.toMap()
    val entries=collection.associate{it.name to Emulsion(it.id)}+available
    val key=chosen.takeIf{entries[it]==e}?:entries.entries.find{it.value==e}?.key?:rendering(e.id).name
    val personal=available[chosen]?.id==e.id
    val target=if(personal)chosen else key
    val profile=rendering(e.id)
    val options=when(tab){
        "Saved"->available.keys.toList()
        "Favourites"->entries.keys.filter{it in stars}
        "Recent"->recent.filter{it in entries}
        "All"->entries.keys.toList()
        else->entries.keys.filter{rendering(entries.getValue(it).id).family==tab}
    }
    Tabs(listOf("All","Saved","Favourites","Recent")+collection.map{it.family}.distinct(),tab){tab=it}
    if(tab=="Saved" && available.size<names.size)Caption("Some recipes need another version or are unreadable. Their names and data are reserved.")
    if(options.isEmpty())Caption(when(tab){"Saved"->"Save a copy of your current adjustments below.";"Recent"->"Choose a look to start a history.";else->"Mark a look as a favourite to find it here."})
    key(tab){
        Strip{
            for(n in options){
                val recipe=entries.getValue(n)
                val on=target==n
                Column(Modifier.width(112.dp).clip(rounded).semantics{selected=on}
                    .clickable(role=Role.Button){pick(n,recipe)}.padding(3.dp)){
                    Box(Modifier.fillMaxWidth().height(78.dp).clip(rounded).background(slate)
                        .border(if(on)2.dp else 1.dp,if(on)accent else edge,rounded)){
                        val sample=recipe.forMonitor(video)
                        if(scene!=null)SceneSwatch(scene,sample,Modifier.fillMaxSize()) else PrintSample(sample,Modifier.fillMaxSize())
                        if(on || n in stars)Text(if(on)"✓" else "★",Modifier.align(Alignment.TopEnd).padding(6.dp)
                            .background(bg,CircleShape).padding(horizontal=6.dp,vertical=2.dp),color=accent)
                    }
                    Text(n,Modifier.padding(vertical=5.dp),color=if(on)accent else paper,style=MaterialTheme.typography.labelLarge,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
        }
    }
    Heading(target+if(entries[target]!=e)" · edited" else "",profile.family)
    Caption(profile.description+"  ·  "+profile.intent)
    Caption(if(scene==null)"Photo + SDR video   /   Sample image" else "Photo + SDR video   /   Current scene")
    if(notice.isNotEmpty())Caption(notice)
    if(dialog.isEmpty())Strip{
        Choice("Save recipe",true){dialog="Save recipe";text=""}
        Choice(if(target in stars)"★ Favourite" else "☆ Favourite",target in stars){
            stars=if(target in stars)stars-target else stars+target
            prefs.edit{putStringSet("stars",stars)}
        }
        if(personal){
            Choice("Restore"){saved(chosen)?.let(change)}
            Choice("Rename"){dialog="Rename";text=chosen}
            Choice("Duplicate"){dialog="Duplicate";text=chosen.take(17)+" copy"}
            Choice("Update",enabled=entries[chosen]!=e){dialog="Update";text=chosen}
        }
        Choice("Copy JSON"){
            val data=portableRecipe(target,e,if(personal)prefs.getString("saved/$chosen",null) else null)
            notice=try{
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Camera recipe",data))
                "Current recipe copied · no photos or framing included"
            }catch(_:Exception){"Clipboard unavailable"}
        }
        Choice("Import JSON"){notice="";exchange="";dialog="Paste recipe"}
    }
    if(dialog=="Paste recipe"){
        OutlinedTextField(exchange,{exchange=it.take(16385)},Modifier.fillMaxWidth(),
            maxLines=4,label={Text("Paste recipe JSON")})
        Strip{
            Choice("Check recipe",true,exchange.isNotBlank()){
                val result=decodeRecipeEnvelope(exchange)
                notice=when(result){
                    is RecipeDecodeResult.Ok->{
                        if(result.migratedFromLegacy)"Use Copy JSON to transfer a versioned recipe."
                        else{
                            incoming=result.emulsion
                            text=result.name.orEmpty().filterNot{it.isISOControl() || it=='|'}.take(24)
                            dialog="Import copy"
                            "Importing ${rendering(result.emulsion.id).name} · choose a new name"
                        }
                    }
                    is RecipeDecodeResult.Corrupt->result.reason
                    is RecipeDecodeResult.Unsupported->result.reason
                }
            }
            Choice("Cancel"){dialog="";exchange="";notice=""}
        }
    }else if(dialog.isNotEmpty()){
        val name=text.trim()
        val ok=name.isNotBlank() && '|' !in name && name.none{it.isISOControl()} &&
            (dialog=="Update" || (entries.keys+names).none{it.equals(name,true)})
        Section(dialog)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                if(dialog=="Update")Text("Replace the saved adjustments in “$chosen”? Existing pictures are unchanged.")
                else OutlinedTextField(text,{text=it.take(24)},singleLine=true,label={Text("Unique recipe name")},isError=!ok && text.isNotBlank())
            }
            TextButton(enabled=ok,onClick={
                val value=incoming?:if(dialog=="Duplicate" || dialog=="Rename")saved(chosen)?:e else e
                val previous=if(dialog=="Rename" || dialog=="Update")prefs.getString("saved/$chosen",null) else null
                val record=portableRecipe(name,value,previous)
                prefs.edit{
                    if(dialog=="Rename"){
                        names=names-chosen
                        remove("saved/$chosen")
                        if(chosen in stars)stars=stars-chosen+name
                        putStringSet("stars",stars)
                        recent=recent-chosen
                    }
                    names=names+name
                    putStringSet("names",names)
                    putString("saved/$name",record)
                }
                dialog="";tab="Saved";pick(name,value)
            }){Text("Save")}
            TextButton(onClick={dialog="";incoming=null;notice=""}){Text("Cancel")}
        }
    }
}

@Composable internal fun Tune(e:Emulsion,change:(Emulsion)->Unit){
    val base=Emulsion(e.id)
    val mono=rendering(e.id).mono
    var group by remember(mono){mutableStateOf("Light")}
    val signed=-1f..1f
    @Composable fun dial(label:String,v:Float,range:ClosedFloatingPointRange<Float> = 0f..1f,apply:(Float)->Emulsion){
        val value=when(label){
            "Exposure"->String.format(java.util.Locale.US,"%.2f EV",v)
            "Grain size"->decimal(v)
            else->"${(100*v).roundToInt()}%"
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
            MeterText(value,accent,14)
        }
        val home=when(label){
            "Red"->base.redMix
            "Blue"->base.blueMix
            "Strength"->base.strength
            else->adjustments(base).first{it.title==label}.home
        }
        ArcDial(label,v,range.start,range.endInclusive,.01f,value,home,
            restore={change(apply(home))}){change(apply(round(it*100)/100))}
    }
    Heading(rendering(e.id).name,if(e.modified)"Edited" else "Default")
    Tabs(listOf("Light","Tone",if(mono)"Mixer" else "Colour","Detail","Texture","Optics"),group){group=it}
    when(group){
        "Light"->{
            dial("Strength",e.strength){e.copy(strength=it)}
            dial("Exposure",e.ev,-3f..3f){e.copy(ev=it)}
            dial("Warmth",e.warmth,signed){e.copy(warmth=it)}
            dial("Tint",e.tint,signed){e.copy(tint=it)}
            Caption("Adjust the print after capture. Use Camera EV for metering.")
        }
        "Tone"->{
            dial("Contrast",e.contrast,signed){e.copy(contrast=it)}
            dial("Shadows",e.shadows,signed){e.copy(shadows=it)}
            dial("Highlights",e.highlights,signed){e.copy(highlights=it)}
        }
        "Mixer"->{
            dial("Red",e.redMix,0f.. .6f){e.copy(redMix=it)}
            dial("Blue",e.blueMix,0f.. .4f){e.copy(blueMix=it)}
            Caption("Green  ${((1-e.redMix-e.blueMix)*100).roundToInt()}%")
        }
        "Colour"->dial("Saturation",e.saturation,signed){e.copy(saturation=it)}
        "Detail"->{
            dial("Sharpen",e.detail){e.copy(detail=it)}
            dial("Local contrast",e.clarity){e.copy(clarity=it)}
        }
        "Texture"->{
            dial("Grain",e.grain){e.copy(grain=it)}
            dial("Grain size",e.size,.6f..4f){e.copy(size=it)}
            dial("Digital noise",e.noise){e.copy(noise=it)}
        }
        "Optics"->{
            dial("Bloom",e.bloom){e.copy(bloom=it)}
            dial("Halation",e.halation){e.copy(halation=it)}
            dial("Vignette",e.vignette){e.copy(vignette=it)}
            dial("Softness",e.softness){e.copy(softness=it)}
        }
    }
    Strip{
        Choice("Reset "+group.lowercase()){change(when(group){
            "Light"->e.copy(strength=1f,warmth=0f,tint=0f,ev=0f)
            "Tone"->e.copy(contrast=0f,highlights=0f,shadows=0f)
            "Mixer"->e.copy(redMix=base.redMix,blueMix=base.blueMix)
            "Colour"->e.copy(saturation=0f)
            "Detail"->e.copy(detail=base.detail,clarity=base.clarity)
            "Texture"->e.copy(grain=base.grain,size=base.size,noise=base.noise)
            else->e.copy(bloom=base.bloom,softness=base.softness,vignette=base.vignette,halation=0f)
        })}
        Choice("Reset look"){change(base)}
    }
}

@Composable internal fun FramePicker(current:Int,video:Boolean=false,change:(Int)->Unit){
    Section(if(video)"Recorded frame" else "Print crop",frames[current].label)
    for(row in (if(video)movieFrames else stillFrames).chunked(4))Strip{
        for(i in row)Choice(frames[i].label,current==i){change(i)}
    }
    Caption(if(video)"CameraX aligns the cropped frame to the encoder. Check dimensions after opening." else "Full original retained. Grid lines are never printed.")
}
