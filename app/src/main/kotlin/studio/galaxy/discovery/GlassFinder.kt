package studio.galaxy.discovery

import android.view.HapticFeedbackConstants
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import studio.galaxy.model.*
import kotlin.math.*

internal val gold=Color(0xFFFFD452)
private val glass=Color(0x30101216)
private val glassStrong=Color(0x990B0D11)
private val finderShadow=Shadow(Color.Black.copy(.88f),Offset(0f,1.5f),6f)
internal fun Modifier.frost(tint:Color=glass,highContrast:Boolean=false)=clip(CircleShape)
    .background(if(highContrast && tint==glass)glassStrong else tint)
    .border(if(highContrast).95.dp else .65.dp,
        Brush.verticalGradient(listOf(Color.White.copy(if(highContrast).42f else .24f),Color.White.copy(if(highContrast).16f else .05f))),
        CircleShape)

@Composable internal fun touchTick():()->Unit {
    val view=LocalView.current
    val prefs=LocalPrefs.current
    return {if(prefs.haptic)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)}
}

@Composable internal fun GlassButton(label:String,icon:String=label,on:Boolean=false,enabled:Boolean=true,
    note:String="",flat:Boolean=false,action:()->Unit) {
    val prefs=LocalPrefs.current
    val source=remember{MutableInteractionSource()}
    val pressing by source.collectIsPressedAsState()
    val zoom by animateFloatAsState(if(pressing && !prefs.reducedMotion).91f else 1f,
        if(prefs.reducedMotion)snap() else spring(stiffness=if(pressing)980f else 470f,dampingRatio=.86f),label="Touch")
    val ink by animateColorAsState(if(on)gold else Color.White,tween(if(prefs.reducedMotion)0 else 140),label="Tool status")
    val baseFill=if(prefs.highContrast)Color.Black.copy(.68f) else glass
    val wash by animateColorAsState(when{
        pressing->Color.Black.copy(if(prefs.highContrast).86f else .52f)
        on->Color.Black.copy(if(prefs.highContrast).78f else .38f)
        else->baseFill
    },tween(if(prefs.reducedMotion)0 else 155),label="Button surface")
    val tick=touchTick()
    Box(Modifier.size(48.dp).semantics{contentDescription=label;selected=on}
        .clip(CircleShape).clickable(source,null,enabled,role=Role.Button){tick();action()},contentAlignment=Alignment.Center){
        Box(Modifier.size(41.dp).graphicsLayer{scaleX=zoom;scaleY=zoom}.then(if(flat)Modifier else Modifier.frost(wash,prefs.highContrast))
            .alpha(if(enabled)1f else .44f),contentAlignment=Alignment.Center){
            Glyph(icon,ink,if(flat)25 else 21)
            if(note.isNotEmpty())Text(note,Modifier.align(Alignment.BottomEnd).background(Color.Black.copy(.85f),CircleShape)
                .padding(horizontal=3.dp),color=gold,fontSize=10.sp,fontWeight=FontWeight.Bold)
        }
    }
}

@Composable internal fun FinderShutter(ready:Boolean,open:Boolean,photo:Boolean,recording:Boolean,cancel:Boolean,
    setup:Boolean=false,burst:((Boolean)->Unit)?=null,click:()->Unit){
    val prefs=LocalPrefs.current
    val label=when{cancel->"Cancel capture";setup->"Open Cinema setup";!open->"Open preview";photo->"Take photo";recording->"Stop and save";else->"Start recording"}
    val input=remember{MutableInteractionSource()}
    val pressed by input.collectIsPressedAsState()
    var held by remember{mutableStateOf(false)}
    val holdAction by rememberUpdatedState(burst)
    LaunchedEffect(pressed,held){
        if(!pressed && held){held=false;holdAction?.invoke(false)}
    }
    val scale by animateFloatAsState(if(pressed && !prefs.reducedMotion).89f else 1f,
        if(prefs.reducedMotion)snap() else spring(dampingRatio=.84f,stiffness=if(pressed)1100f else 520f),label="Shutter press")
    val morph by animateFloatAsState(if(recording || cancel)1f else 0f,
        if(prefs.reducedMotion)snap() else spring(dampingRatio=1f,stiffness=520f),label="Stop")
    val opacity by animateFloatAsState(if(ready)1f else .34f,tween(if(prefs.reducedMotion)0 else 135),label="Shutter availability")
    val standby=!open || setup
    val tone by animateColorAsState(when{standby->gold;photo->Color.White;else->tally},
        tween(if(prefs.reducedMotion)0 else 180),label="Mode")
    val tick=touchTick()
    Canvas(Modifier.size(80.dp).semantics{contentDescription=label}.clip(CircleShape)
        .combinedClickable(input,null,ready,role=Role.Button,onLongClickLabel="Hold for up to 10 JPEGs",
            onLongClick=if(burst!=null || held){{held=true;holdAction?.invoke(true)}}else null){tick();click()}){
        val r=size.minDimension*.46f
        if(recording){
            drawCircle(tally.copy(.22f),r+3.dp.toPx())
        }
        drawCircle(Color.Black.copy(.36f),r)
        drawCircle(Color.White.copy(if(ready)1f else .6f),r,style=Stroke(3.4.dp.toPx()))
        if(standby){
            // Opening a preview or setup cannot start a take. Reserve the solid disc for capture.
            val ink=tone.copy(alpha=opacity)
            val edge=r*.49f*scale
            val line=Stroke(2.4.dp.toPx(),cap=StrokeCap.Round)
            for(i in 0..3)rotate(i*90f){
                drawArc(ink,180f,90f,false,center-Offset(edge,edge),Size(edge*.63f,edge*.63f),style=line)
            }
            drawCircle(ink,edge*.44f,style=line)
            return@Canvas
        }
        val f=r*(.84f-.43f*morph)*scale
        drawRoundRect(tone.copy(alpha=opacity),center-Offset(f,f),Size(f*2,f*2),CornerRadius(f*(1f-.66f*morph)))
    }
}

@Composable internal fun FinderModes(photo:Boolean,switch:(String)->Unit)=FinderModes(if(photo)"Photo" else "Video",switch)

@Composable internal fun FinderModes(active:String,switch:(String)->Unit){
    val prefs=LocalPrefs.current
    val modes=listOf("Video","Photo","Pro photo","Cinema")
    val tick=touchTick()
    val action by rememberUpdatedState(switch)
    val index=modes.indexOf(active).coerceAtLeast(0)
    val direction=androidx.compose.ui.platform.LocalLayoutDirection.current
    val weights=listOf(1f,1f,1.29f,1f)
    val animSpec=if(prefs.reducedMotion)snap<Float>() else spring(stiffness=480f,dampingRatio=.94f,visibilityThreshold=.0005f)
    val start by animateFloatAsState(weights.take(index).sum()/4.29f,animSpec,label="Mode position")
    val span by animateFloatAsState(weights[index]/4.29f,animSpec,label="Mode width")
    val capsuleFill=if(prefs.highContrast)Color.Black.copy(.72f) else Color.Black.copy(.30f)
    val capsuleEdge=Color.White.copy(if(prefs.highContrast).38f else .16f)
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal=8.dp)
        .drawBehind{
            val inset=5.dp.toPx()
            val x=if(layoutDirection==LayoutDirection.Ltr)start else 1f-start-span
            val width=(span*size.width-2*inset).coerceAtLeast(0f)
            val topLeft=Offset(x*size.width+inset,inset)
            val rectSize=Size(width,size.height-2*inset)
            drawRoundRect(capsuleFill,topLeft,rectSize,CornerRadius(size.height/2))
            drawRoundRect(capsuleEdge,topLeft,rectSize,CornerRadius(size.height/2),style=Stroke(.7.dp.toPx()))
            drawCircle(gold,1.7.dp.toPx(),Offset((x+span/2)*size.width,size.height-8.dp.toPx()))
        }.pointerInput(active,direction){
        var distance=0f
        detectHorizontalDragGestures(onDragStart={distance=0f},onDragEnd={
            val target=index+if((distance>0)==(direction==LayoutDirection.Ltr))-1 else 1
            if(abs(distance)>32.dp.toPx() && target in modes.indices){tick();action(modes[target])}
        }){_,d->distance+=d}
    },horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
        for((i,t) in modes.withIndex()){
            val chosen=t==active
            val ink by animateColorAsState(if(chosen)gold else Color.White.copy(.88f),tween(if(prefs.reducedMotion)0 else 180),label="Mode highlight")
            val scale by animateFloatAsState(if(chosen)1f else .94f,tween(if(prefs.reducedMotion)0 else 180),label="Mode scale")
            Box(Modifier.weight(weights[i]).fillMaxHeight().semantics{selected=chosen}
                .clip(CircleShape).clickable(role=Role.Tab){if(!chosen){tick();switch(t)}},contentAlignment=Alignment.Center){
                Text(t,Modifier.scale(scale),color=ink,fontSize=13.5.sp,fontWeight=if(chosen)FontWeight.Bold else FontWeight.Medium,
                    style=androidx.compose.ui.text.TextStyle(shadow=finderShadow),maxLines=1)
            }
        }
    }
}

// Map displacement to the circular scale. Recomposition updates callbacks without cancelling a drag.
@Composable internal fun ArcDial(label:String,value:Float,min:Float,max:Float,step:Float,display:String,
    reset:Float=0f,restore:(()->Unit)?=null,change:(Float)->Unit){
    if(max<=min)return
    val prefs=LocalPrefs.current
    val tick=touchTick()
    val latest by rememberUpdatedState(value)
    val write by rememberUpdatedState(change)
    val lastTick=remember{longArrayOf(0L)}
    val span=max-min
    var travel by remember(label,min,max,step){mutableStateOf<Float?>(null)}
    var fineAmount by remember(label,min,max,step){mutableFloatStateOf(0f)}
    // Animate in scale units so a 0..1 strength dial and a 0..100 dial settle identically.
    // Only drawing is interpolated. Hardware and accessibility always receive the chosen step.
    val fraction=remember(label,min,max,step){Animatable((value-min)/span)}
    val released=remember(label,min,max,step){floatArrayOf(Float.NaN)}
    val dragging by remember(label,min,max,step){derivedStateOf{travel!=null}}
    LaunchedEffect(fraction,value,dragging,prefs.reducedMotion){
        if(!dragging){
            val from=released[0]
            released[0]=Float.NaN
            if(from.isFinite())fraction.snapTo(from)
            if(prefs.reducedMotion)fraction.snapTo((value-min)/span)
            else fraction.animateTo((value-min)/span,spring(stiffness=520f,dampingRatio=1f,visibilityThreshold=.00015f))
        }
    }
    val engagement by animateFloatAsState(if(dragging)1f else 0f,
        if(prefs.reducedMotion)snap() else spring(stiffness=650f,dampingRatio=.92f),label="Dial touch")
    val steps=(span/step).roundToInt().coerceAtLeast(1)
    val subdivisions=ceil(steps/110f).toInt()
    fun emit(target:Float):Boolean {
        val snapped=(min+round((target-min)/step)*step).coerceIn(min,max)
        val last=travel?.let{(min+round((it-min)/step)*step).coerceIn(min,max)}?:latest
        if(abs(snapped-last)<step*.1f)return false
        val time=android.os.SystemClock.elapsedRealtime()
        if(time-lastTick[0]>54 || abs(snapped-reset)<step*.1f){tick();lastTick[0]=time}
        write(snapped)
        return true
    }
    val undo by rememberUpdatedState(restore)
    val send by rememberUpdatedState<(Float)->Boolean>{emit(it)}
    Box(Modifier.fillMaxWidth().height(78.dp).semantics{
        contentDescription=label
        stateDescription=display
        progressBarRangeInfo=ProgressBarRangeInfo(value,min..max,((span/step).roundToInt()-1).coerceAtLeast(0))
        setProgress { send(it) }
        customActions=listOf(CustomAccessibilityAction("Reset"){undo?.let{it();true}?:send(reset)})
    }.pointerInput(label,min,max,step){
        var raw=0f
        var startY=0f
        fun finish(){released[0]=(raw-min)/span;travel=null;fineAmount=0f}
        detectHorizontalDragGestures(onDragStart={p->startY=p.y;raw=latest;travel=raw;fineAmount=0f},
            onDragEnd=::finish,onDragCancel=::finish){event,dx->
            event.consume()
            // Sliding above the dial after horizontal pickup progressively slows the scale.
            val fine=((startY-event.position.y-16.dp.toPx())/96.dp.toPx()).coerceIn(0f,1f)
            fineAmount=fine
            raw=(raw-dx*span/(size.width*1.45f)*(1f-.8f*fine)).coerceIn(min,max)
            send(raw)
            travel=raw
        }
    }.pointerInput(label,min,max,step){
        detectTapGestures(onLongPress={undo?.invoke()?:send(reset)}){p->
            val d=p.x/size.width-.5f
            if(abs(d)<.07f)undo?.invoke()?:send(reset)
            else send(latest+asin(d/.76f)*span/1.91f)
        }
    },contentAlignment=Alignment.BottomCenter){
        Canvas(Modifier.fillMaxSize()){
            val radius=size.width*.76f
            val centre=Offset(size.width/2,radius+10.dp.toPx())
            // Draw directly under the finger. The spring only settles to a supported value on release.
            val position=(travel?.let{(it-min)/span}?:fraction.value).coerceIn(0f,1f)
            val home=((reset-min)/span).coerceIn(0f,1f)
            val sweep=((home-position)*1.91f).coerceIn(-.65f,.65f)
            val track=radius+3.dp.toPx()
            if(abs(sweep)>.001f && restore==null)drawArc(gold.copy(.52f+engagement*.32f),-90f,
                sweep*180f/PI.toFloat(),false,centre-Offset(track,track),Size(2*track,2*track),
                style=Stroke(1.25.dp.toPx(),cap=StrokeCap.Round))
            for(j in 0..((steps+subdivisions-1)/subdivisions)){
                val i=(j*subdivisions).coerceAtMost(steps)
                val t=i.toFloat()/steps
                val theta=(t-position)*1.91f
                if(abs(theta)>.69f)continue
                val unit=Offset(sin(theta),-cos(theta))
                val notch=i/subdivisions
                val major=notch%10==0 || i==steps || steps<=16
                val lift=(.5f+.5f*cos((theta/.26f).coerceIn(-1f,1f)*PI.toFloat()))*engagement*5f
                val length=((if(major)17 else if(notch%5==0)12 else 7)+lift).dp.toPx()
                val ink=if(abs((min+span*t)-reset)<step*.35f)gold else Color.White
                drawLine(ink.copy(((.69f-abs(theta))*2f).coerceIn(0f,if(major)1f else .68f)),
                    centre+unit*radius,centre+unit*(radius-length),(if(major)1.7f else 1f).dp.toPx(),StrokeCap.Round)
            }
            drawLine(gold.copy(.24f+.22f*engagement),Offset(center.x,2.dp.toPx()),Offset(center.x,(33+4*engagement).dp.toPx()),6.dp.toPx(),StrokeCap.Round)
            drawLine(gold,Offset(center.x,3.dp.toPx()),Offset(center.x,(32+4*engagement).dp.toPx()),2.6.dp.toPx(),StrokeCap.Round)
        }
        if(dragging && fineAmount>.08f){
            val scaleFactor=1f-.8f*fineAmount
            Box(Modifier.align(Alignment.TopCenter).padding(top=1.dp)
                .background(Color.Black.copy(.72f),CircleShape)
                .border(.6.dp,gold.copy(.55f),CircleShape)
                .padding(horizontal=7.dp,vertical=1.dp)){
                Text(if(fineAmount==1f)"FINE · 1/5×" else "FINE · ${(scaleFactor*100).roundToInt()}%",
                    color=gold,fontSize=9.sp,fontWeight=FontWeight.SemiBold,letterSpacing=.5.sp)
            }
        }
        Text(display,Modifier.padding(bottom=9.dp).graphicsLayer{scaleX=1f+.045f*engagement;scaleY=scaleX},
            color=gold,fontSize=17.sp,fontWeight=FontWeight.SemiBold,style=androidx.compose.ui.text.TextStyle(shadow=finderShadow),maxLines=1)
    }
}

internal data class Adjustment(val title:String,val value:Float,val home:Float,val low:Float,val high:Float,
    val step:Float,val apply:(Float)->Emulsion){
    val reading:String get()=when(title){
        "Exposure"->java.lang.String.format(java.util.Locale.US,"%+.2f EV",value)
        "Grain size"->decimal(value)
        else->"${(value*100).roundToInt()}%"
    }
}
internal fun adjustments(e:Emulsion):List<Adjustment> = buildList {
    val ref=Emulsion(e.id)
    fun item(name:String,v:Float,home:Float=0f,min:Float=0f,max:Float=1f,step:Float=.01f,edit:(Float)->Emulsion){
        // Factory values such as .035 grain can lie between the dial's ordinary stops.
        add(Adjustment(name,v,home,min,max,step){edit(if(it==home)home else (round(it*100)/100).coerceIn(min,max))})
    }
    item("Exposure",e.ev,min=-3f,max=3f,step=.05f){e.copy(ev=it)}
    if(e.id!="original")item("Strength",e.strength,1f){e.copy(strength=it)}
    item("Warmth",e.warmth,min=-1f){e.copy(warmth=it)}
    item("Tint",e.tint,min=-1f){e.copy(tint=it)}
    item("Contrast",e.contrast,min=-1f){e.copy(contrast=it)}
    item("Shadows",e.shadows,min=-1f){e.copy(shadows=it)}
    item("Highlights",e.highlights,min=-1f){e.copy(highlights=it)}
    if(rendering(e.id).mono){
        item("Red mix",e.redMix,ref.redMix,max=.6f){e.copy(redMix=it)}
        item("Blue mix",e.blueMix,ref.blueMix,max=.4f){e.copy(blueMix=it)}
    }else item("Saturation",e.saturation,min=-1f){e.copy(saturation=it)}
    item("Grain",e.grain,ref.grain){e.copy(grain=it)}
    item("Grain size",e.size,ref.size,.6f,4f,.05f){e.copy(size=it)}
    item("Digital noise",e.noise,ref.noise){e.copy(noise=it)}
    item("Sharpen",e.detail,ref.detail){e.copy(detail=it)}
    item("Local contrast",e.clarity,ref.clarity){e.copy(clarity=it)}
    item("Bloom",e.bloom,ref.bloom){e.copy(bloom=it)}
    item("Halation",e.halation){e.copy(halation=it)}
    item("Softness",e.softness,ref.softness){e.copy(softness=it)}
    item("Vignette",e.vignette,ref.vignette){e.copy(vignette=it)}
}

private val spatialControls=setOf("Grain","Grain size","Digital noise","Sharpen","Local contrast","Bloom","Halation","Softness","Vignette")

internal fun Emulsion.resetSection(effects:Boolean):Emulsion{
    val base=Emulsion(id)
    val image=if(effects)this else base
    val texture=if(effects)base else this
    return image.copy(grain=texture.grain,size=texture.size,noise=texture.noise,detail=texture.detail,
        clarity=texture.clarity,bloom=texture.bloom,halation=texture.halation,softness=texture.softness,vignette=texture.vignette)
}

@Composable internal fun FinderTune(e:Emulsion,change:(Emulsion)->Unit,effects:Boolean?=null){
    val options=remember(e,effects){adjustments(e).filter{effects==null || (it.title in spatialControls)==effects}}
    var current by remember(e.id,effects){mutableIntStateOf(0)}
    val item=options[current]
    val state=rememberLazyListState()
    val reduced=LocalPrefs.current.reducedMotion
    LaunchedEffect(current,e.id,reduced,effects){
        val target=(current-1).coerceAtLeast(0)
        if(reduced || current==0)state.scrollToItem(target) else state.animateScrollToItem(target)
    }
    LazyRow(Modifier.fillMaxWidth().horizontalFadeEdge(.07f),state=state,
        contentPadding=PaddingValues(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
        itemsIndexed(options){index,choice->
            val on=index==current
            Column(Modifier.height(48.dp).semantics{selected=on}.clickable(role=Role.Tab){current=index}.padding(horizontal=11.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                Text(choice.title+if(choice.home!=choice.value)" •" else "",
                    color=if(on)gold else Color.White.copy(.88f),
                    fontWeight=if(on)FontWeight.SemiBold else FontWeight.Medium,
                    fontSize=13.5.sp,
                    style=androidx.compose.ui.text.TextStyle(shadow=finderShadow),
                    maxLines=1)
                Spacer(Modifier.height(3.dp))
                Box(Modifier.size(width=if(on)14.dp else 0.dp,height=2.dp).background(if(on)gold else Color.Transparent,CircleShape))
            }
        }
    }
    ArcDial(item.title,item.value,item.low,item.high,item.step,item.reading,item.home,
        restore={change(item.apply(item.home))}){change(item.apply(it))}
}

@Composable internal fun AnimatedFocus(point:Offset){
    val scale=remember{Animatable(1.55f)}
    val reduced=LocalPrefs.current.reducedMotion
    LaunchedEffect(point,reduced){
        if(reduced)scale.snapTo(1f)
        else {scale.snapTo(1.45f);scale.animateTo(1f,spring(stiffness=550f,dampingRatio=.84f))}
    }
    Canvas(Modifier.fillMaxSize()){
        val radius=25.dp.toPx()*scale.value
        for(i in listOf(-1,1))for(j in listOf(-1,1)){
            val corner=point+Offset(i*radius,j*radius)
            for(edge in listOf(Offset(-i*radius*.44f,0f),Offset(0f,-j*radius*.44f))){
                drawLine(Color.Black.copy(.5f),corner,corner+edge,3.dp.toPx())
                drawLine(gold,corner,corner+edge,1.7.dp.toPx())
            }
        }
    }
}

@Composable internal fun SubjectMarker(position:Offset,eye:Boolean,confirmed:Boolean){
    val centre=remember{Animatable(position,Offset.VectorConverter)}
    val reduced=LocalPrefs.current.reducedMotion
    LaunchedEffect(position,reduced){
        if(reduced || (position-centre.value).getDistance()>.12f)centre.snapTo(position)
        else centre.animateTo(position,tween(105,easing=LinearOutSlowInEasing))
    }
    val extent by animateDpAsState(if(eye)12.dp else 29.dp,tween(if(reduced)0 else 160),label="Subject size")
    val colour by animateColorAsState(if(confirmed)gold else Color.White,tween(if(reduced)0 else 120),label="AF response")
    Canvas(Modifier.fillMaxSize()){
        // Snap across large jumps so switching people never draws a marker between them.
        val p=centre.value
        val focus=Offset(p.x*size.width,p.y*size.height)
        val radius=extent.toPx()
        for((ink,width) in listOf(Color.Black.copy(.55f) to 3.4f,colour to 1.6f)){
            val line=Stroke(width.dp.toPx(),cap=StrokeCap.Round)
            if(eye)drawCircle(ink,radius,focus,style=line)
            else for(i in 0..3)drawArc(ink,i*90f+24f,42f,false,focus-Offset(radius,radius),Size(radius*2,radius*2),style=line)
        }
        if(confirmed)drawCircle(colour,2.dp.toPx(),focus)
    }
}
