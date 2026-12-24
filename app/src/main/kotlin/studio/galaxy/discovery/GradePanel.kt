package studio.galaxy.discovery

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.*


import studio.galaxy.model.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput

@Composable private fun Wheels(g:Grade,apply:(Grade)->Unit){
    var band by remember{mutableIntStateOf(1)}
    Strip{for((i,name) in listOf("Shadows","Mids","Highlights").withIndex())Choice(name,band==i){band=i}}
    val x=g.wheels[band*2];val y=g.wheels[band*2+1]
    val update by rememberUpdatedState<(Int,Int)->Unit>{a,b->apply(g.wheel(band,a,b))}
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
        Canvas(Modifier.size(128.dp).pointerInput(band){
            fun set(p:Offset){
                val dx=p.x*2/size.width-1;val dy=1-p.y*2/size.height
                val m=max(1f,hypot(dx,dy))
                update((dx*100/m).roundToInt(),(dy*100/m).roundToInt())
            }
            detectDragGestures(onDragStart={set(it)}){change,_->change.consume();set(change.position)}
        }){
            val r=size.minDimension/2
            drawCircle(Brush.sweepGradient(listOf(Color.Red,Color.Yellow,Color.Green,Color.Cyan,Color.Blue,Color.Magenta,Color.Red)),r)
            drawCircle(Brush.radialGradient(listOf(panel,Color.Transparent),radius=r),r)
            val point=center+Offset(x*r/100,-y*r/100)
            drawCircle(bg,8.dp.toPx(),point);drawCircle(paper,6.dp.toPx(),point,style=Stroke(2.dp.toPx()))
        }
        Column(Modifier.weight(1f)){
            MeterText("Red   $x")
            ArcDial("Red",x.toFloat(),-100f,100f,1f,x.toString()){update(it.roundToInt(),y)}
            MeterText("Blue   $y")
            ArcDial("Blue",y.toFloat(),-100f,100f,1f,y.toString()){update(x,it.roundToInt())}
        }
    }
    Choice("Reset wheel"){update(0,0)}
}

@Composable internal fun GradePanel(g:Grade,apply:(Grade)->Unit){
    var index by remember{mutableIntStateOf(0)}
    Tabs(listOf("Wheels")+controls,if(index<0)"Wheels" else controls[index]){index=controls.indexOf(it)}
    if(index<0){Wheels(g,apply);return}
    if(index in 10..12)Strip{
        sectors.forEachIndexed{i,name->
            Row(Modifier.height(48.dp).background(if(i==g.sector)slate else bg,CircleShape)
                .clickable{apply(g.select(i))}.padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                Box(Modifier.size(12.dp).background(Color.hsv(i*60f,.62f,.99f),CircleShape))
                Text(name,color=if(i==g.sector)paper else muted)
            }
        }
    }
    if(index in 6..8){
        val channel=index-6
        Canvas(Modifier.fillMaxWidth().height(90.dp).background(bg)){
            for(i in 1..3){
                val x=size.width*i/4;val y=size.height*i/4
                drawLine(edge,Offset(x,0f),Offset(x,size.height));drawLine(edge,Offset(0f,y),Offset(size.width,y))
            }
            var last:Offset?=null
            for(i in 0..64){
                val v=i/64f
                val p=Offset(v*size.width,(1-g.adjust(v,v,v)[channel])*size.height)
                last?.let{drawLine(accent,it,p,2.dp.toPx())};last=p
            }
        }
        for(i in 0..1){
            val at=channel*2+i
            MeterText((if(i==0)"Lower quarter" else "Upper quarter")+"   "+g.knots[at])
            ArcDial(if(i==0)"Lower quarter" else "Upper quarter",g.knots[at].toFloat(),-100f,100f,1f,g.knots[at].toString()){apply(g.knot(at,it.roundToInt()))}
        }
    }
    val n=g.levels[index]
    Row(verticalAlignment=Alignment.CenterVertically){
        MeterText("${controls[index]}   $n",accent)
        Spacer(Modifier.weight(1f))
        if(g.enabled)TextButton(onClick={apply(Grade())}){Text("Reset colour")}
    }
    ArcDial(controls[index],n.toFloat(),if(index==13)0f else -100f,100f,1f,n.toString()){apply(g.set(index,it.roundToInt()))}
}
