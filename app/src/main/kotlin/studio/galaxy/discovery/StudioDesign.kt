package studio.galaxy.discovery

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.*

internal val bg=Color(0xFF07080A)
internal val carbon=Color(0xFF0E1014)
internal val panel=Color(0xFF17191E)
internal val slate=Color(0xFF252830)
internal val edge=Color(0xFF42464E)
internal val paper=Color(0xFFFAFAFC)
internal val muted=Color(0xFFC4C7CE)
internal val accent=Color(0xFFFFD452)
internal val signalColor=Color(0xFFFFD452)
internal val tally=Color(0xFFFF3B30)
internal val red=Color(0xFFFF97A5)
internal val rounded=RoundedCornerShape(18.dp)
internal val sheetShape=RoundedCornerShape(30.dp)

private val scheme=darkColorScheme(
    background=bg,onBackground=paper,surface=panel,onSurface=paper,
    primary=accent,onPrimary=carbon,primaryContainer=Color(0xFF58401A),onPrimaryContainer=paper,
    secondary=signalColor,onSecondary=carbon,secondaryContainer=Color(0xFF343431),onSecondaryContainer=paper,
    tertiary=Color(0xFFFFD34F),onTertiary=bg,error=red,onError=bg,
    surfaceVariant=slate,onSurfaceVariant=muted,outline=Color(0xFF888882),outlineVariant=edge,
    surfaceContainerLowest=bg,surfaceContainerLow=carbon,surfaceContainer=panel,
    surfaceContainerHigh=slate,surfaceContainerHighest=edge,surfaceTint=accent,
    inverseSurface=paper,inverseOnSurface=carbon,inversePrimary=Color(0xFF795000))
private fun type(size:Int,line:Int,weight:FontWeight=FontWeight.Normal,tracking:Float=0f)=
    TextStyle(fontFamily=FontFamily.SansSerif,fontSize=size.sp,lineHeight=line.sp,fontWeight=weight,
        letterSpacing=tracking.sp,fontFeatureSettings="tnum")
private val studioType=Typography(
    headlineLarge=type(33,39,FontWeight.SemiBold,-1.1f),
    headlineMedium=type(26,32,FontWeight.SemiBold,-.65f),
    headlineSmall=type(22,28,FontWeight.SemiBold,-.4f),
    titleLarge=type(20,25,FontWeight.SemiBold,-.45f),
    titleMedium=type(16,21,FontWeight.Medium,-.2f),
    titleSmall=type(14,19,FontWeight.SemiBold),
    bodyLarge=type(16,23),bodyMedium=type(14,20),bodySmall=type(12,17),
    labelLarge=type(14,18,FontWeight.SemiBold),labelMedium=type(12,16,FontWeight.Medium,.2f),
    labelSmall=type(11,14,FontWeight.SemiBold,.65f))
@Composable internal fun StudioTheme(content:@Composable ()->Unit){
    MaterialTheme(colorScheme=scheme,typography=studioType,
        shapes=Shapes(RoundedCornerShape(8.dp),RoundedCornerShape(13.dp),RoundedCornerShape(17.dp),rounded,sheetShape),
        content={CompositionLocalProvider(LocalContentColor provides paper,content=content)})
}
@Composable internal fun Caption(s:String,color:Color=muted){
    if(s.isNotBlank())Text(s,color=color,style=type(13,18))
}
@Composable internal fun Label(s:String,color:Color=accent){
    Text(s,color=color,style=type(11,15,FontWeight.SemiBold,1.1f))
}
@Composable internal fun MeterText(value:String,color:Color=paper,size:Int=12) {
    Text(value,color=color,style=type(size,size+4,FontWeight.Medium),maxLines=1,overflow=TextOverflow.Ellipsis)
}
@Composable internal fun Block(body:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().clip(sheetShape).background(Color.White.copy(.056f))
        .border(.7.dp,Color.White.copy(.12f),sheetShape).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp),content=body)
}
@Composable internal fun Heading(title:String,detail:String) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
        Label(detail)
    }
}
@Composable internal fun Section(title:String,detail:String=""){
    Row(Modifier.fillMaxWidth().padding(top=7.dp,bottom=2.dp),verticalAlignment=Alignment.CenterVertically){
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,color=paper)
        if(detail.isNotEmpty())MeterText(detail,signalColor)
    }
}
@Composable internal fun PageTitle(title:String,tag:String,modifier:Modifier=Modifier) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(3.dp)){
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
            IrisMark(17)
            Label(tag.uppercase())
        }
        Text(title,style=MaterialTheme.typography.headlineLarge,color=paper)
    }
}
@Composable internal fun Choice(name:String,active:Boolean=false,enabled:Boolean=true,click:()->Unit){
    val tick=touchTick()
    val input=remember{MutableInteractionSource()}
    val down by input.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if(down).95f else 1f,spring(stiffness=740f,dampingRatio=.9f),label="Option press")
    val ink by animateColorAsState(when{!enabled->muted.copy(.52f);active->gold;else->paper},tween(165),label="Option")
    val fill by animateColorAsState(when{!enabled->Color.White.copy(.02f);active->gold.copy(.13f);else->Color.White.copy(.055f)},tween(165),label="Selection")
    Box(Modifier.heightIn(min=48.dp).widthIn(min=48.dp).semantics{selected=active}
        .clip(CircleShape).clickable(input,null,enabled,role=Role.Button){tick();click()},contentAlignment=Alignment.Center){
        Row(Modifier.heightIn(min=38.dp).widthIn(min=48.dp).graphicsLayer{scaleX=pressScale;scaleY=pressScale}.background(fill,CircleShape)
            .border(.75.dp,if(active && enabled)gold.copy(.58f) else Color.White.copy(.12f),CircleShape)
            .padding(horizontal=14.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
            Text(name,style=MaterialTheme.typography.labelLarge,color=ink,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable internal fun Strip(content:@Composable RowScope.()->Unit){
    Row(Modifier.fillMaxWidth().horizontalFadeEdge().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(7.dp),content=content)
}

@Composable internal fun Tabs(labels:List<String>,current:String,select:(String)->Unit){
    val tick=touchTick()
    Strip{
        for(t in labels){
            val on=t==current
            val tint by animateColorAsState(if(on)gold else muted,tween(170),label="Tab")
            val size by animateFloatAsState(if(on)1f else .96f,spring(stiffness=550f),label="Tab selection")
            Column(Modifier.heightIn(min=48.dp).widthIn(min=48.dp).semantics{selected=on}
                .clip(CircleShape).clickable(role=Role.Tab){tick();select(t)}.padding(horizontal=9.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                Text(t,Modifier.scale(size),color=tint,style=MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(5.dp))
                Box(Modifier.size(4.dp).background(if(on)gold else Color.Transparent,CircleShape))
            }
        }
    }
}

@Composable internal fun SwitchLine(title:String,hint:String,on:Boolean,enabled:Boolean=true,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clip(RoundedCornerShape(14.dp))
        .semantics{toggleableState=androidx.compose.ui.state.ToggleableState(on)}.clickable(enabled=enabled,role=Role.Switch){change(!on)}.padding(vertical=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Column(Modifier.weight(1f)){
            Text(title,color=if(enabled)paper else muted,style=MaterialTheme.typography.titleMedium)
            Caption(hint)
        }
        Switch(checked=on,onCheckedChange=null,enabled=enabled)
    }
}
@Composable internal fun SettingLink(icon:String,title:String,detail:String="",enabled:Boolean=true,onTap:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=60.dp).clip(RoundedCornerShape(15.dp)).clickable(enabled=enabled,onClick=onTap)
        .padding(vertical=7.dp,horizontal=4.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Box(Modifier.size(39.dp).frost(Color.White.copy(.065f)),contentAlignment=Alignment.Center){
            Glyph(icon,if(enabled)accent else muted,21)
        }
        Column(Modifier.weight(1f)){
            Text(title,color=if(enabled)paper else muted,style=MaterialTheme.typography.titleMedium)
            Caption(detail)
        }
        Glyph("Next",muted,18)
    }
}
@Composable internal fun IrisMark(dp:Int=28){
    Canvas(Modifier.size(dp.dp)){
        val r=size.minDimension*.44f
        for(i in 0..5)rotate(i*60f){
            val a=center+Offset(-.85f*r,-.4f*r)
            drawLine(if(i<3)paper else accent,a,a+Offset(1.04f*r,0f),r*.28f,StrokeCap.Round)
        }
    }
}

// A quiet, image-independent surface for the library, Director and technical screens.
@Composable internal fun StudioSurface(content:@Composable ()->Unit){
    Surface(Modifier.fillMaxSize(),color=bg,contentColor=paper){
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF1C1F25),bg,bg)))){content()}
    }
}

internal fun Modifier.horizontalFadeEdge(fadeFraction:Float=.06f):Modifier =
    graphicsLayer(compositingStrategy=CompositingStrategy.Offscreen)
        .drawWithContent{
            drawContent()
            drawRect(
                brush=Brush.horizontalGradient(
                    0f to Color.Transparent,
                    fadeFraction to Color.Black,
                    (1f-fadeFraction) to Color.Black,
                    1f to Color.Transparent
                ),
                blendMode=BlendMode.DstIn
            )
        }

internal fun Modifier.lookGlass(highContrast:Boolean=false)=clip(sheetShape)
    .background(Brush.verticalGradient(if(highContrast)
        listOf(Color(0xD80A0B0E),Color(0xDC08090C),Color(0xE808090B))
        else listOf(Color(0xA0121318),Color(0x890C0E12),Color(0xA60A0B0F))))
    .border(.8.dp,Brush.verticalGradient(listOf(Color.White.copy(if(highContrast).46f else .34f),Color.White.copy(.09f))),sheetShape)

internal fun Modifier.glassPanel(highContrast:Boolean=false)=clip(sheetShape)
    .background(Brush.verticalGradient(if(highContrast)
        listOf(Color(0xE80B0C10),Color(0xF0090A0E))
        else listOf(Color(0xB80E1015),Color(0xD00B0C10))))
    .border(.8.dp,Brush.verticalGradient(listOf(Color.White.copy(if(highContrast).36f else .24f),Color.White.copy(.08f))),sheetShape)

@Composable internal fun StudioPrompt(onDismissRequest:()->Unit,confirmButton:@Composable ()->Unit,
    dismissButton:(@Composable ()->Unit)?=null,title:(@Composable ()->Unit)?=null,text:(@Composable ()->Unit)?=null){
    AlertDialog(onDismissRequest=onDismissRequest,confirmButton=confirmButton,dismissButton=dismissButton,
        title=title,text=text,containerColor=carbon.copy(.96f),shape=sheetShape,tonalElevation=0.dp,
        modifier=Modifier.border(.8.dp,Color.White.copy(.2f),sheetShape))
}
