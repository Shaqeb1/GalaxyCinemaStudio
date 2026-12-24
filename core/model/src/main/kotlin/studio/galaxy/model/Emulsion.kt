package studio.galaxy.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.*

data class RenderingProfile(
    val id:String, val name:String, val family:String, val description:String, val intent:String,
    val contrast:Float=0f, val lift:Float=0f, val shoulder:Float=0f, val saturation:Float=1f,
    val warmth:Float=0f, val split:Float=0f, val pink:Float=0f,
    val greens:Float=0f, val blues:Float=0f, val reds:Float=0f, val guard:Float=.5f,
    val detail:Float=0f, val clarity:Float=0f, val grain:Float=0f, val size:Float=1f,
    val noise:Float=0f, val vignette:Float=0f, val softness:Float=0f, val bloom:Float=0f,
    val mono:Boolean=false, val version:Int=1,
    val inputs:Set<String> = setOf("sRGB","developed Bayer","SDR preview","SDR video"),
    val capability:String="ES3 external texture for live view and video. CPU for stills.",
    val quality:String="33³ float colour cube, half texture strength in motion"
) {
    val reference get()="docs/profiles.md#$id"
}

val collection=listOf(
    RenderingProfile("original","Original","Neutral","Unstyled SDR","Use the camera meter"),
    RenderingProfile("field","Field Notes","Documentary","Quiet reds, slate blues and firm blacks","Meter for the highlights",
        contrast=.16f,lift=.008f,shoulder=.24f,saturation=.78f,split=.026f,greens=-.12f,
        blues=.09f,reds=-.12f,detail=.12f,clarity=.18f,grain=.19f,size=1.15f,vignette=.07f),
    RenderingProfile("daybook","Daybook","Negative","Cyan shade, rose highlights and textured mids","Even daylight or open shade",
        contrast=.23f,lift=.034f,shoulder=.45f,saturation=.96f,split=.061f,pink=.052f,guard=.90f,greens=.1f,
        blues=-.18f,reds=.08f,detail=.06f,grain=.32f,size=1.56f,vignette=.12f),
    RenderingProfile("signal","Signal","Street","Dense reds, vivid blues and crisp edges","Protect lit signs and pavement",
        contrast=.21f,shoulder=.10f,saturation=1.13f,greens=-.10f,blues=.19f,reds=.18f,guard=.93f,
        detail=.28f,clarity=.24f,grain=.035f),
    RenderingProfile("blacktop","Blacktop","Street","Hard monochrome with a coarse silver texture","Meter the lit side of the subject",
        contrast=.41f,lift=.006f,shoulder=.3f,detail=.26f,clarity=.31f,grain=.58f,size=2.2f,vignette=.15f,mono=true),
    RenderingProfile("north","North Light","Studio","Neutral skin and a smooth white point","Balance for the light on your subject",
        contrast=-.055f,lift=.005f,shoulder=.34f,saturation=.97f,guard=.96f,greens=-.035f,detail=.035f),
    RenderingProfile("sunprint","Sunprint","Negative","Honeyed light and clear summer blues","Daylight or balanced flash",
        contrast=.095f,lift=.022f,shoulder=.5f,saturation=1.08f,warmth=.054f,greens=-.12f,blues=.12f,
        reds=.045f,guard=.84f,detail=.13f,grain=.27f,size=1.28f,bloom=.085f),
    RenderingProfile("petal","Petal","Negative","Open shadows and soft portrait colour","Expose for faces, retain bright fabric",
        contrast=-.12f,lift=.039f,shoulder=.62f,saturation=.89f,warmth=.019f,pink=.012f,greens=-.15f,
        blues=-.10f,guard=.95f,softness=.075f,grain=.18f,size=1.21f),
    RenderingProfile("pocket","Pocket 04","Digital","Cool whites, hard detail and shadow noise","Try direct flash and a 2048 px copy",
        contrast=.125f,shoulder=.025f,saturation=1.06f,warmth=-.026f,greens=.11f,blues=.18f,guard=.45f,
        detail=.61f,clarity=.16f,noise=.57f,vignette=.10f),
    // Extended research-backed interpretations (keep original 9 above in stable slots).
    RenderingProfile("velvet","Velvet 50","Slide","Deep foliage, luminous blues and crisp slide contrast","Expose for highlights in daylight",
        contrast=.29f,lift=-.004f,shoulder=.12f,saturation=1.24f,greens=.14f,blues=.22f,reds=.10f,guard=.88f,
        detail=.20f,clarity=.18f,grain=.045f,size=1.05f,vignette=.08f),
    RenderingProfile("tungsten","Tungsten 800","Cinema","Cool night shadows with warm practical highlights","Balance for tungsten or mixed night light",
        contrast=.14f,lift=.018f,shoulder=.42f,saturation=.93f,warmth=-.032f,split=.048f,pink=.018f,
        greens=-.08f,blues=.14f,reds=.06f,guard=.86f,detail=.09f,clarity=.12f,grain=.31f,size=1.42f,bloom=.09f,vignette=.11f),
    RenderingProfile("tribar","Tri-Bar 400","Mono","Rich midtone monochrome with classic silver grain","Flexible contrast for streets and portraits",
        contrast=.18f,lift=.024f,shoulder=.44f,detail=.15f,clarity=.19f,grain=.40f,size=1.68f,vignette=.09f,mono=true),
    RenderingProfile("vivid","Vivid 100","Negative","Ultra-fine grain, rich reds and clean daylight skies","Ideal for colour-driven outdoor scenes",
        contrast=.19f,lift=.010f,shoulder=.28f,saturation=1.18f,warmth=.016f,greens=.06f,blues=.17f,reds=.16f,guard=.92f,
        detail=.17f,clarity=.14f,grain=.055f,size=1.0f,vignette=.05f)
)
fun rendering(id:String)=collection.first{it.id==id}

/** Versioned portable recipe envelope keeping source/crop metadata separate from reusable defaults. */
@Serializable
data class RecipeEnvelope(
    val schemaVersion:Int=1,
    val recipeId:String,
    val name:String,
    val profileId:String,
    val profileVersion:Int=1,
    val overrides:Emulsion,
    val strength:Float=overrides.strength,
    val seed:Long=0L,
    val createdAt:Long=0L,
    val updatedAt:Long=0L
)

sealed interface RecipeDecodeResult {
    data class Ok(val emulsion:Emulsion,val migratedFromLegacy:Boolean=false,val name:String?=null):RecipeDecodeResult
    data class Unsupported(val reason:String,val fallback:Emulsion=Emulsion("original")):RecipeDecodeResult
    data class Corrupt(val reason:String,val fallback:Emulsion=Emulsion("original")):RecipeDecodeResult
}

private val envelopeJson=Json{encodeDefaults=true;ignoreUnknownKeys=true}

fun encodeRecipeEnvelope(envelope:RecipeEnvelope):String =
    envelopeJson.encodeToString(RecipeEnvelope.serializer(),envelope)

fun decodeRecipeEnvelope(raw:String):RecipeDecodeResult {
    if(raw.isBlank() || raw.length>16384)return RecipeDecodeResult.Corrupt("Recipe data is empty or exceeds size limit")
    val element=runCatching{envelopeJson.parseToJsonElement(raw)}.getOrNull()
        ?: return RecipeDecodeResult.Corrupt("Malformed recipe JSON")
    val obj=element as? kotlinx.serialization.json.JsonObject
        ?: return RecipeDecodeResult.Corrupt("Expected a JSON object")
    // Validate the wrapper before deserializing overrides. A future Emulsion may
    // require fields or a profile version this build cannot construct.
    fun number(key:String,default:Int):Int?=if(key !in obj)default else
        (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeUnless{it.isString}?.content?.toIntOrNull()
    if("schemaVersion" in obj || "overrides" in obj || "profileId" in obj){
        val schema=number("schemaVersion",1)?:return RecipeDecodeResult.Corrupt("Invalid recipe schema")
        if(schema!=1)return RecipeDecodeResult.Unsupported("Unsupported recipe schema v$schema")
        val id=(obj["profileId"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf{it.isString}?.content
            ?:return RecipeDecodeResult.Corrupt("Missing profile id")
        val known=collection.firstOrNull{it.id==id}
            ?:return RecipeDecodeResult.Unsupported("Unknown profile '$id'")
        val version=number("profileVersion",1)?:return RecipeDecodeResult.Corrupt("Invalid profile version")
        if(version!=known.version)return RecipeDecodeResult.Unsupported("Unsupported version v$version for ${known.name}")
        val env=runCatching{envelopeJson.decodeFromJsonElement(RecipeEnvelope.serializer(),obj)}.getOrNull()
            ?: return RecipeDecodeResult.Corrupt("Invalid recipe envelope fields")
        if(env.overrides.id!=id || env.overrides.version!=version || env.strength!=env.overrides.strength)
            return RecipeDecodeResult.Corrupt("Recipe header and adjustments disagree")
        return RecipeDecodeResult.Ok(env.overrides,migratedFromLegacy=false,name=env.name)
    }
    // Legacy v1 Emulsion JSON without schemaVersion wrapper.
    // Legacy writers that omit default properties encode Original without an id.
    val id=if("id" !in obj)"original" else (obj["id"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf{it.isString}?.content
        ?: return RecipeDecodeResult.Corrupt("Missing profile id")
    val known=collection.firstOrNull{it.id==id}
        ?: return RecipeDecodeResult.Unsupported("Unknown legacy profile '$id'")
    val ver=number("version",1)?:return RecipeDecodeResult.Corrupt("Invalid profile version")
    if(ver!=known.version)return RecipeDecodeResult.Unsupported("Unsupported legacy profile version v$ver")
    val legacy=runCatching{Json.decodeFromJsonElement(Emulsion.serializer(),obj)}.getOrNull()
        ?: return RecipeDecodeResult.Corrupt("Invalid legacy profile parameters")
    return RecipeDecodeResult.Ok(legacy,migratedFromLegacy=true)
}

// Motion uses lower-amplitude texture. Keep the editable recipe in still units.
fun Emulsion.forMonitor(video:Boolean)=if(video)copy(grain=grain*.5f,noise=noise*.5f) else this

// Freeze the profile version and resolved dial values, including parameters at their defaults.
val printJson=Json{encodeDefaults=true}

@Serializable
data class Emulsion(
    val id:String="original",val version:Int=1,val strength:Float=1f,
    val ev:Float=0f,val warmth:Float=0f,val tint:Float=0f,
    val contrast:Float=0f,val shadows:Float=0f,val highlights:Float=0f,val saturation:Float=0f,
    val redMix:Float=.30f,val blueMix:Float=.08f,
    val detail:Float=rendering(id).detail,val clarity:Float=rendering(id).clarity,
    val grain:Float=rendering(id).grain,val size:Float=rendering(id).size,val noise:Float=rendering(id).noise,
    val softness:Float=rendering(id).softness,val bloom:Float=rendering(id).bloom,
    val halation:Float=0f,val vignette:Float=rendering(id).vignette
) {
    init {
        require(version==rendering(id).version && ev in -3f..3f && size in .6f..4f)
        require(listOf(warmth,tint,contrast,shadows,highlights,saturation).all{it in -1f..1f})
        require(listOf(strength,detail,clarity,grain,noise,softness,bloom,halation,vignette).all{it in 0f..1f})
        require(redMix in 0f.. .60f && blueMix in 0f.. .40f)
    }
    val modified get()=this!=Emulsion(id)
    fun print(crop:Int=0)=PrintSettings(smooth=0f,detail=0f,shoulder=0f,emulsion=this,crop=crop)
}

internal fun srgb(x:Float)=if(x<=.0031308f)12.92f*x else 1.055f*x.pow(1/2.4f)-.055f
private fun linearCode(x:Float)=if(x<=.04045f)x/12.92f else ((x+.055f)/1.055f).pow(2.4f)
private fun Float.unit()=coerceIn(0f,1f)

// Cube coordinates and returns are display codes. Exposure and relative WB use linear sRGB.
// Compress positive excursions together before building display-referred tone and chroma.
fun emulsionLut(e:Emulsion):FloatArray = emulsionLut(e,33)
internal fun emulsionLut(e:Emulsion,n:Int):FloatArray {
    require(n in 2..33)
    val maximumCode=(n-1).toFloat()
    val p=rendering(e.id)
    val lut=FloatArray(n*n*n*3)
    val gain=2f.pow(e.ev)
    val wb=2f.pow(.38f*e.warmth)
    val mag=2f.pow(.12f*e.tint)
    val levels=FloatArray(n){linearCode(it/maximumCode)*gain}
    val knee=1f-.48f*p.shoulder-.22f*max(0f,e.ev/3f)-.1f*max(abs(e.warmth),abs(e.tint))
    var k=0
    for(z in 0 until n)for(y in 0 until n)for(x in 0 until n){
        val r=levels[x]*wb*mag
        val g=levels[y]/(mag*mag)
        val b=levels[z]*mag/wb
        val peak=maxOf(r,g,b)
        val scale=if(peak<=knee)1f else (knee+(1-knee)*(peak-knee)/(peak+1-2*knee))/peak
        val a=srgb(r*scale)
        val d=srgb(g*scale)
        val c=srgb(b*scale)
        val l=if(p.mono)e.redMix*a+(1-e.redMix-e.blueMix)*d+e.blueMix*c else .2126f*a+.7152f*d+.0722f*c
        val mid=4*l*(1-l)
        val tone=(l+(p.contrast+.44f*e.contrast)*(l-.5f)*mid+
            p.lift*(1-l)*(1-l)+mid*(e.shadows*(1-l)+e.highlights*l)*.26f).unit()
        val red=((a-max(d,c))*5).unit()
        val green=((d-max(a,c))*6).unit()
        val blue=((c-max(d,a))*5).unit()
        // Soft amber-sector mask, independent of absolute brightness. No face inference.
        val skin=if(a>c)((a-c)*10).unit()*(1-abs((d-c)/(a-c)-.43f)*2.3f).unit() else 0f
        val protect=p.guard*skin
        val chroma=p.saturation*(1+p.greens*green+p.blues*blue+p.reds*red)*
            (1-.24f*p.shoulder*(1-mid))
        val sat=if(p.mono)0f else (chroma+(1-chroma)*protect)*(1+e.saturation)
        val split=p.split*4*l*(1-l)*(1-l)*(1-.65f*protect)
        val warm=p.warmth*mid*(1-.55f*protect)
        val pink=p.pink*mid*l*(1-.8f*protect)
        val u=(a-l)*sat+warm-split+pink
        val v=(d-l)*sat+warm*.22f+split*.16f-pink*.65f
        val w=(c-l)*sat-warm+split*.83f+pink*.33f
        // Contract towards the neutral axis, preserving direction at the gamut boundary.
        val upper=maxOf(u,v,w)
        val lower=minOf(u,v,w)
        val limit=min(if(upper>0f)(1-tone)/upper else 2f,if(lower<0f)-tone/lower else 2f)
        // Ease into the final 15% of available chroma, avoiding flat saturated plateaux.
        val fit=if(limit>=1.18f || p.id=="original")min(1f,limit)
            else limit*(1f-.15f*.15f*limit/(1f-.70f*limit)).coerceAtMost(1f)
        lut[k++]=x/maximumCode*(1-e.strength)+(tone+u*fit)*e.strength
        lut[k++]=y/maximumCode*(1-e.strength)+(tone+v*fit)*e.strength
        lut[k++]=z/maximumCode*(1-e.strength)+(tone+w*fit)*e.strength
    }
    return lut
}

private fun lattice(x:Int,y:Int):Float{
    var h=x*374761393+y*668265263
    h=(h xor (h ushr 13))*1274126177
    return ((h xor (h ushr 16)) and 65535)/65535f-.5f
}
private fun grainAt(x:Float,y:Float):Float{
    val i=x.toInt()
    val j=y.toInt()
    val u=x-i
    val v=y-j
    return (lattice(i,j)*(1-u)+lattice(i+1,j)*u)*(1-v)+
        (lattice(i,j+1)*(1-u)+lattice(i+1,j+1)*u)*v
}

private fun mapped(t:FloatArray,i:Int,u:Float,v:Float,w:Float):Float{
    val a=(t[i]*(1-u)+t[i+3]*u)*(1-v)+(t[i+99]*(1-u)+t[i+102]*u)*v
    val j=i+3267
    val b=(t[j]*(1-u)+t[j+3]*u)*(1-v)+(t[j+99]*(1-u)+t[j+102]*u)*v
    return a*(1-w)+b*w
}

private val codes=FloatArray(65536){srgb(it/65535f)*32}
private fun code(line:FloatArray,i:Int):Float=codes[(line[i].unit()*65535+.5f).toInt()]
private fun luma(row:FloatArray,i:Int)=(row[i]*.2126f+row[i+1]*.7152f+row[i+2]*.0722f)
private fun pack(x:Float)=(x.unit()*255+.5f).toInt()

// Immutable cubes for the visible scene swatches. Bound the cache to ~4 MiB.
// Public emulsionLut still returns an independent array for GPU uploads and tests.
private val swatchCubes=object:LinkedHashMap<Emulsion,FloatArray>(12,.75f,true){
    override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Emulsion,FloatArray>?)=size>10
}
private fun swatchCube(e:Emulsion):FloatArray {
    synchronized(swatchCubes){swatchCubes[e]?.let{return it}}
    val lut=emulsionLut(e)
    synchronized(swatchCubes){swatchCubes[e]=lut}
    return lut
}

// Stream once, retaining enough rows for the larger optical kernel during in-place export.
internal fun renderEmulsion(src:LinearRows,e:Emulsion,step:Int,area:Window,consume:(Int,IntArray)->Unit){
    val lut=if(max(src.width,src.height)<=180)swatchCube(e) else emulsionLut(e)
    val w=area.width
    val h=area.height
    val long=max(w,h)
    val radius=max(2,(long/410f).roundToInt())
    val input=FloatArray(src.width*3)
    val rows=Array(2*radius+1){FloatArray(w*3)}
    val tags=IntArray(rows.size){-1}
    fun line(n:Int):FloatArray{
        val y=n.coerceIn(0,h-1)
        val slot=y%rows.size
        val row=rows[slot]
        if(tags[slot]!=y){
            src.read((area.top+y)*step,input)
            for(x in 0 until w){
                val i=(area.left+x)*step*3
                if(src is SensorRows){
                    val peak=maxOf(input[i],input[i+1],input[i+2])
                    if(peak>.8f){
                        val f=(.8f+.2f*(peak-.8f)/(peak-.6f))/peak
                        for(k in i..i+2)input[k]*=f
                    }
                }
                val a=code(input,i)
                val b=code(input,i+1)
                val c=code(input,i+2)
                val u=min(31,a.toInt())
                val v=min(31,b.toInt())
                val t=min(31,c.toInt())
                val base=3*(u+33*v+1089*t)
                for(k in 0..2)row[3*x+k]=mapped(lut,base+k,a-u,b-v,c-t)
            }
            tags[slot]=y
        }
        return row
    }
    val out=IntArray(w)
    val freq=1800f/(long*e.size)
    for(y in 0 until h){
        val row=line(y)
        val up=line(y-1)
        val down=line(y+1)
        val above=line(y-radius)
        val below=line(y+radius)
        val dy=(y+.5f)/h-.5f
        for(x in 0 until w){
            val i=3*x
            val l=luma(row,i)
            val left=max(0,i-3)
            val right=min(w*3-3,i+3)
            val near=(luma(up,i)+luma(down,i)+luma(row,left)+luma(row,right))*.25f
            val far=(luma(above,i)+luma(below,i)+luma(row,max(0,i-radius*3))+luma(row,min(w*3-3,i+radius*3)))*.25f
            val edge=(l-near).coerceIn(-.045f,.045f)
            val glow=max(0f,far-.5f)*(1-l)
            val dx=(x+.5f)/w-.5f
            val radial=2*(dx*dx+dy*dy)
            val fine=if(e.grain==0f)0f else grainAt((x+.5f)*freq,(y+.5f)*freq)*e.grain*.15f*(.25f+3*l*(1-l))
            val noise=e.noise*.085f*(1-l)
            val delta=e.strength*(e.detail*edge+e.clarity*(l-far).coerceIn(-.065f,.065f)+
                e.bloom*glow*.68f-e.vignette*l*radial*radial*.78f+fine)
            val softness=e.softness*e.strength*.72f
            fun channel(k:Int):Int{
                val blur=(up[i+k]+down[i+k]+row[left+k]+row[right+k])*.25f
                val digital=if(noise==0f)0f else noise*lattice(x+543*k,y)
                val halo=if(k==0)e.halation*glow else 0f
                return pack(row[i+k]*(1-softness)+blur*softness+delta+e.strength*(digital+halo))
            }
            out[x]=rgb(channel(0),channel(1),channel(2))
        }
        consume(y,out)
    }
}
