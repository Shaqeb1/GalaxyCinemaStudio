package studio.galaxy.discovery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import studio.galaxy.camera.readLook
import studio.galaxy.model.*
import kotlin.math.*

// The existing scope pass produces clean bottom-up RGBA with screen rotation applied.
// Undo the meter pass's 128:72 stretch before taking the centre square for the rail.
internal fun cinemaScene(bytes:ByteArray,fit:Fit):Bitmap {
    require(bytes.size==128*72*4 && fit.width>0 && fit.height>0)
    val factor=fit.width.toFloat()/fit.height
    val w=(128*min(1f,1f/factor)).roundToInt().coerceIn(1,128)
    val h=(72*min(1f,factor)).roundToInt().coerceIn(1,72)
    val startX=(128-w)/2
    val startY=(72-h)/2
    val pixels=IntArray(w*h){i->
        val p=((71-(startY+i/w))*128+startX+i%w)*4
        rgb(bytes[p].toInt() and 255,bytes[p+1].toInt() and 255,bytes[p+2].toInt() and 255)
    }
    return Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888).scale(96,96)
}

internal val LocalCinemaScene=staticCompositionLocalOf<Bitmap?>{null}
internal val LocalCinemaLut=staticCompositionLocalOf<String?>{null}
private val swatchWorker=Semaphore(1)
private val smallCubes=android.util.LruCache<Int,Cube>(12)

@Composable internal fun CinemaImage(kind:Int,source:Bitmap?,modifier:Modifier,full:Boolean=false,
    amount:Float=1f,grade:Grade=Grade(),balance:Film?=null,
    framing:ClipFrame?=null,outputUs:Long=0L){
    val context=LocalContext.current
    val resources=LocalResources.current
    val lut=LocalCinemaLut.current
    var rendered by remember(if(full)0 else kind,lut){mutableStateOf<ImageBitmap?>(null)}
    var failed by remember{mutableStateOf(false)}
    LaunchedEffect(kind,source,lut,amount,grade,balance,framing,outputUs){
        failed=false
        if(full)delay(75)
        rendered=try{withContext(Dispatchers.Default){
            swatchWorker.withPermit{
                val cube=(if(kind==4)readLook(context,requireNotNull(lut))
                    else smallCubes.get(kind)?:Cube.fixture(kind).also{smallCubes.put(kind,it)}).graded(grade)
                val image=source?:BitmapFactory.decodeResource(resources,if(full)R.drawable.autumn else R.drawable.maple,
                    BitmapFactory.Options().apply{inSampleSize=if(full)2 else 3})
                val w=image.width
                val h=image.height
                val out=createBitmap(w,h)
                if(balance!=null && framing!=null){
                    val input=IntArray(w*h)
                    image.getPixels(input,0,w,0,0,w,h)
                    val job=currentCoroutineContext()
                    val proof=clipProof(input,w,h,balance,cube,amount,framing.width,framing.height,outputUs){job.ensureActive()}
                    out.setPixels(proof,0,w,0,0,w,h)
                    return@withPermit out.displayClip(framing.rotation).asImageBitmap()
                }
                val line=IntArray(w)
                val mapped=FloatArray(3)
                for(y in 0 until h){
                    ensureActive()
                    image.getPixels(line,0,w,0,y,w,1)
                    for(i in line.indices){
                        val c=line[i]
                        val r=(c shr 16) and 255
                        val g=(c shr 8) and 255
                        val b=c and 255
                        cube.sampleUnit(r/255f,g/255f,b/255f,mapped)
                        fun code(v:Int,k:Int)=(v+(255f*mapped[k]-v)*amount).roundToInt().coerceIn(0,255)
                        line[i]=rgb(code(r,0),code(g,1),code(b,2))
                    }
                    out.setPixels(line,0,w,0,y,w,1)
                }
                if(source==null)image.recycle()
                out.asImageBitmap()
            }
        }}catch(e:CancellationException){throw e}catch(e:Exception){failed=true;null}
    }
    if(full)Crossfade(rendered,modifier,tween(if(LocalPrefs.current.reducedMotion)0 else 175),label="Cinema colour"){value->
        if(value!=null)Image(value,if(source!=null)"Clip colour preview" else null,Modifier.fillMaxSize(),
            contentScale=if(source!=null)ContentScale.Fit else ContentScale.Crop)
        else if(source!=null)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            Caption(if(failed)"Preview unavailable" else "Preparing colour…")
        }
    }else {
        val frame=rendered
        if(frame!=null)Image(frame,null,modifier.testTag("cinema-swatch-$kind"),contentScale=ContentScale.Crop)
        else Box(modifier,contentAlignment=Alignment.Center){
            Text(lookNames[kind].take(2).uppercase(),color=Color.White.copy(.75f),
                style=MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable internal fun CinemaSample(r:Recipe?,kind:Int,demoStrength:Int){
    Box(Modifier.fillMaxSize()){
        Image(androidx.compose.ui.res.painterResource(R.drawable.autumn),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        if(kind!=0 || r?.film?.grade?.enabled==true)CompositionLocalProvider(LocalCinemaLut provides r?.lut){
            CinemaImage(kind,null,Modifier.fillMaxSize(),true,if(kind==0)1f else (r?.strength?:demoStrength)/100f,r?.film?.grade?:Grade())
        }
    }
}

/** Preserve historical slots while leading with all shared photographic profiles. */
@Composable internal fun LookDeck(selected:Int,imported:Boolean,enabled:Boolean=true,
    strength:Int=100,grade:Grade=Grade(),select:(Int)->Unit){
    val ids=listOf(0)+allCinemaProfiles.keys+listOf(2,3)+(if(imported)listOf(4) else emptyList())+(5..33)
    val state=rememberLazyListState(ids.indexOf(selected).coerceAtLeast(0))
    val scene=LocalCinemaScene.current
    val importedId=LocalCinemaLut.current
    val tick=touchTick()
    val reduced=LocalPrefs.current.reducedMotion
    LaunchedEffect(selected,reduced){
        val i=ids.indexOf(selected)
        if(i>=0 && state.layoutInfo.visibleItemsInfo.none{it.index==i}){
            if(reduced)state.scrollToItem(i) else state.animateScrollToItem(i)
        }
    }
    LazyRow(Modifier.fillMaxWidth().horizontalFadeEdge(.06f),state=state){
        items(ids,key={it}){id->
            val on=id==selected
            val size by animateFloatAsState(if(on)1f else .86f,tween(if(reduced)0 else 165),label="Look")
            Column(Modifier.width(84.dp).semantics{this.selected=on}
                .clickable(enabled=enabled,role=Role.RadioButton){tick();select(id)},
                horizontalAlignment=Alignment.CenterHorizontally){
                Box(Modifier.size(64.dp).scale(size).border(if(on)2.dp else 1.dp,if(on)gold else Color.White.copy(.40f),CircleShape)
                    .padding(if(on)3.5.dp else 1.dp).clip(CircleShape).background(Color(0x8814171D)),contentAlignment=Alignment.Center){
                    if(id==4 && importedId==null)Glyph("Looks")
                    else CinemaImage(id,scene,Modifier.fillMaxSize(),
                        amount=if(on && id!=0)strength/100f else 1f,grade=if(on)grade else Grade())
                }
                Text(lookNames[id],Modifier.padding(vertical=4.dp),color=if(on)gold else Color.White.copy(.85f),
                    style=MaterialTheme.typography.labelSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
    Caption(if(scene!=null)"Current scene · colour only" else "Sample · colour only")
}
