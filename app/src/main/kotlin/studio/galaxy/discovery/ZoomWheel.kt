package studio.galaxy.discovery

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import studio.galaxy.model.ZoomScale
import java.util.Locale
import kotlin.math.*

private fun ratioText(n:Float)=String.format(Locale.US,"%.2f",n).trimEnd('0').trimEnd('.')+"×"
private fun wheelRadius(w:Float,h:Float)=min(w*.54f,h*1.5f)
private fun wheelAngle(point:Offset,w:Float,h:Float):Float =
    atan2(point.x-w/2,wheelRadius(w,h)+h*.09f-point.y)

@Composable internal fun ZoomWheel(value:Float,low:Float,high:Float,
    measured:List<Float> = emptyList(),actual:Float?=null,change:(Float)->Unit){
    if(high<=low)return
    val scale=remember(low,high,measured){ZoomScale(low,high,measured)}
    val prefs=LocalPrefs.current
    val tick=touchTick()
    val send by rememberUpdatedState(change)
    val latest by rememberUpdatedState(value)
    var travel by remember(scale){mutableStateOf<Float?>(null)}
    val dial=remember(scale){Animatable(scale.position(value))}
    val released=remember(scale){floatArrayOf(Float.NaN)}
    val dragging by remember(scale){derivedStateOf{travel!=null}}
    LaunchedEffect(scale,value,dragging,prefs.reducedMotion){
        if(!dragging){
            if(released[0].isFinite()){
                dial.snapTo(released[0])
                released[0]=Float.NaN
            }
            if(prefs.reducedMotion)dial.snapTo(scale.position(value))
            else dial.animateTo(scale.position(value),spring(stiffness=520f,dampingRatio=1f,visibilityThreshold=.00015f))
        }
    }
    val desc=ratioText(value)
    val enabledStops=scale.stops
    fun set(ratio:Float):Boolean {
        if(!ratio.isFinite())return false
        val target=scale.snapped(ratio)
        if(target==latest)return false
        send(target)
        return true
    }
    val update by rememberUpdatedState<(Float)->Boolean>{set(it)}
    val print=remember{android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
        textAlign=android.graphics.Paint.Align.CENTER
        typeface=android.graphics.Typeface.DEFAULT_BOLD
    }}
    val labels=remember(scale){scale.stops.associateWith(::ratioText)}
    Box(Modifier.fillMaxWidth().height(132.dp).semantics{
        contentDescription="Zoom"
        stateDescription=desc
        progressBarRangeInfo=ProgressBarRangeInfo(value.coerceIn(low,high),low..high)
        setProgress{set(it)}
        customActions=enabledStops.map{n->CustomAccessibilityAction(ratioText(n)){set(n)}}
    }.pointerInput(scale){
        var start=0f
        var last=0f
        var stop:Float?=null
        fun angle(p:Offset)=wheelAngle(p,size.width.toFloat(),size.height.toFloat())
        detectDragGestures(onDragStart={p->
            start=p.y
            last=angle(p)
            travel=dial.value
            stop=latest.takeIf{it in enabledStops}
        },onDragCancel={travel?.let{released[0]=it};travel=null},onDragEnd={
            travel?.let{dialPosition->released[0]=dialPosition;update(scale.ratio(dialPosition))}
            travel=null
        }){event,_->
            event.consume()
            val a=angle(event.position)
            val pos=travel?:scale.position(latest)
            val fine=((start-event.position.y-20.dp.toPx())/96.dp.toPx()).coerceIn(0f,1f)
            val next=pos+(scale.drag(pos,last,a)-pos)*(1f-.8f*fine)
            last=a
            travel=next
            val n=scale.snapped(scale.ratio(next))
            val hit=n.takeIf{it in enabledStops}
            if(hit!=null && stop!=hit)tick()
            stop=hit
            update(n)
        }
    }.pointerInput(scale){
        detectTapGestures(onLongPress={update(1f)}){p->
            val a=wheelAngle(p,size.width.toFloat(),size.height.toFloat())
            val pos=dial.value+a/scale.sweep
            val closest=enabledStops.minByOrNull{abs(scale.position(it)-pos)}
            val target=if(closest!=null && abs(scale.position(closest)-pos)*scale.sweep<.12f)
                closest else scale.ratio(pos)
            if(update(target))tick()
        }
    },contentAlignment=Alignment.BottomCenter){
        Canvas(Modifier.fillMaxSize().clipToBounds()){
            val radius=wheelRadius(size.width,size.height)
            val origin=Offset(size.width/2,radius+size.height*.09f)
            val ink=Color.Black.copy(if(prefs.highContrast).84f else .54f)
            drawCircle(Brush.verticalGradient(0f to ink,.44f to ink,1f to Color.Transparent),
                radius+5.dp.toPx(),origin)
            drawCircle(Brush.verticalGradient(listOf(Color.White.copy(.36f),Color.Transparent)),
                radius+5.dp.toPx(),origin,style=Stroke(1.dp.toPx()))
            val pos=travel?:dial.value
            fun axis(theta:Float)=Offset(sin(theta),-cos(theta))
            val count=(scale.sweep*27).roundToInt()
            for(i in 0..count){
                val theta=(i.toFloat()/count-pos)*scale.sweep
                if(abs(theta)>1.38f)continue
                val v=axis(theta)
                drawLine(Color.White.copy(if(i%5==0).86f else .42f),origin+v*radius,
                    origin+v*(radius-(if(i%5==0)15.dp else 8.dp).toPx()),1.dp.toPx())
            }
            print.textSize=12.sp.toPx().coerceAtMost(16.dp.toPx())
            val selected=labels[value]
            val selectedAngle=(scale.position(value)-pos)*scale.sweep
            val left=if(selected!=null && abs(selectedAngle)<.4f)
                origin.x+sin(selectedAngle)*(radius-31.dp.toPx())-print.measureText(selected)/2-6.dp.toPx()
                else Float.POSITIVE_INFINITY
            var end=0f
            for((n,label) in labels){
                val theta=(scale.position(n)-pos)*scale.sweep
                if(abs(theta)>1.28f)continue
                val v=axis(theta)
                val pt=origin+v*(radius-31.dp.toPx())
                val half=print.measureText(label)/2
                if(n<value && pt.x+half>left)continue
                if(pt.x-half<end || pt.x+half>size.width || pt.y>size.height-8.dp.toPx())continue
                end=pt.x+half+6.dp.toPx()
                print.color=(if(value==n)gold else Color.White).toArgb()
                drawContext.canvas.nativeCanvas.drawText(label,pt.x,pt.y,print)
            }
            drawLine(gold,Offset(origin.x,2.dp.toPx()),Offset(origin.x,32.dp.toPx()),3.dp.toPx(),StrokeCap.Round)
        }
        Column(Modifier.padding(bottom=6.dp).frost(Color.Black.copy(.58f))
            .padding(vertical=7.dp,horizontal=19.dp),horizontalAlignment=Alignment.CenterHorizontally){
            MeterText(desc,gold,19)
            if(actual!=null && abs(actual-value)>.015f)MeterText("Camera "+ratioText(actual),Color.White,11)
        }
    }
}
