package studio.galaxy.discovery

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.graphics.scale
import androidx.camera.view.PreviewView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import studio.galaxy.camera.QuickSession
import studio.galaxy.model.*
import kotlin.math.*

@Composable internal fun liveScene(session:QuickSession?,view:PreviewView,effect:Boolean):Bitmap? {
    var result by remember(session){mutableStateOf<Bitmap?>(null)}
    LaunchedEffect(session,effect){
        val live=session?:return@LaunchedEffect
        val scope=this
        while(isActive){
            if(effect){
                live.requestSwatch{ ungraded->
                    if(scope.isActive){
                        val rotation=live.previewRotation
                        result=if(rotation==0)ungraded else Bitmap.createBitmap(ungraded,0,0,ungraded.width,ungraded.height,
                            Matrix().apply{postRotate(rotation.toFloat())},true)
                    }
                }
            }else if(view.previewStreamState.value==PreviewView.StreamState.STREAMING){
                // Only the direct Original route is safe to read back through PreviewView.
                val source=runCatching{view.bitmap}.getOrNull()
                if(source!=null)result=withContext(Dispatchers.Default){
                    val n=min(source.width,source.height)
                    Bitmap.createBitmap(source,(source.width-n)/2,(source.height-n)/2,n,n).scale(120,120)
                }
            }
            delay(1250)
        }
    }
    return result
}

@Composable internal fun LookRail(e:Emulsion,scene:Bitmap?,sample:Boolean,video:Boolean=false,pick:(Emulsion)->Unit){
    val prefs=printPrefs(LocalContext.current)
    val tick=touchTick()
    val reduced=LocalPrefs.current.reducedMotion
    val choose by rememberUpdatedState(pick)
    val index=collection.indexOfFirst{it.id==e.id}.coerceAtLeast(0)
    val state=rememberLazyListState(index)
    val scope=rememberCoroutineScope()
    val latest by rememberUpdatedState(index)
    var destination by remember{mutableIntStateOf(-1)}
    fun select(i:Int){
        if(i==latest)return
        val next=collection[i]
        tick()
        val recent=prefs.getString("recent","").orEmpty().split("|").filter{it.isNotEmpty()}
        prefs.edit{putString("recent",(listOf(next.name)+recent).distinct().take(6).joinToString("|"))}
        choose(Emulsion(next.id))
    }
    LaunchedEffect(state){
        snapshotFlow{
            val info=state.layoutInfo
            val mid=(info.viewportStartOffset+info.viewportEndOffset)/2
            info.visibleItemsInfo.minByOrNull{abs(it.offset+it.size/2-mid)}?.index
        }.distinctUntilChanged().collect{ i->
            if(i!=null && destination==-1 && state.isScrollInProgress)select(i)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(92.dp).horizontalFadeEdge(.06f),contentAlignment=Alignment.Center){
        val itemWidth=76.dp
        val padding=(maxWidth-itemWidth)/2
        LazyRow(Modifier.fillMaxSize(),state=state,flingBehavior=rememberSnapFlingBehavior(state),
            contentPadding=PaddingValues(horizontal=padding),verticalAlignment=Alignment.CenterVertically){
            itemsIndexed(collection,key={_,profile->profile.id}){i,profile->
                val on=i==index
                val zoom by animateFloatAsState(if(on)1f else .86f,tween(if(reduced)0 else 165),label="Look selection")
                val recipe=(if(on)e else Emulsion(profile.id)).forMonitor(video)
                Column(Modifier.width(itemWidth).semantics{contentDescription=profile.name;selected=on}
                    .clickable(role=Role.Button){
                        select(i)
                        scope.launch{
                            destination=i
                            try{
                                if(reduced)state.scrollToItem(i) else state.animateScrollToItem(i)
                            }finally{if(destination==i)destination=-1}
                        }
                    },horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Box(Modifier.size(64.dp).scale(zoom)
                        .border(if(on)2.dp else 1.dp,if(on)gold else Color.White.copy(.42f),CircleShape)
                        .padding(if(on)3.5.dp else 1.dp).clip(CircleShape).background(glassBase)){
                        if(scene!=null)SceneSwatch(scene,recipe,Modifier.fillMaxSize())
                        else if(sample)PrintSample(recipe,Modifier.fillMaxSize())
                        else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){MeterText(profile.name.take(2),paper,12)}
                    }
                    androidx.compose.material3.Text(profile.name,
                        color=if(on)gold else Color.White.copy(.85f),
                        fontSize=11.sp,
                        fontWeight=if(on)androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
                        maxLines=1,
                        overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
    }
}
private val glassBase=Color(0x8814171D)
