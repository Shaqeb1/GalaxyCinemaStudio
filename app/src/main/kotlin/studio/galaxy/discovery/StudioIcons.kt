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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.scale

@Composable internal fun Glyph(icon:String,ink:Color=paper,dp:Int=23){
    Canvas(Modifier.size(dp.dp)){
        val s=size.minDimension/24
        val st=Stroke(s*1.65f,cap=StrokeCap.Round,join=StrokeJoin.Round)
        fun p(x:Int,y:Int)=Offset(s*x,s*y)
        fun l(x:Int,y:Int,u:Int,v:Int)=drawLine(ink,p(x,y),p(u,v),st.width,StrokeCap.Round)
        fun c(x:Int,y:Int,r:Float)=drawCircle(ink,s*r,p(x,y),style=st)
        fun box(x:Int,y:Int,w:Int,h:Int,r:Int=3)=drawRoundRect(ink,p(x,y),Size(w*s,h*s),CornerRadius(r*s),style=st)
        when(icon){
            "Share"->{l(12,15,12,2);l(7,7,12,2);l(17,7,12,2);l(4,11,4,21);l(4,21,20,21);l(20,21,20,11)}
            "Flip"->{
                for(i in 0..1)rotate(i*180f){
                    drawArc(ink,200f,135f,false,p(3,4),Size(18*s,16*s),style=st)
                    l(20,4,20,9);l(20,9,15,9)
                }
            }
            "Eye"->{
                drawPath(Path().apply{
                    moveTo(1.5f*s,12*s);cubicTo(7*s,2*s,17*s,2*s,22.5f*s,12*s)
                    cubicTo(17*s,22*s,7*s,22*s,1.5f*s,12*s)
                },ink,style=st)
                c(12,12,3.6f)
            }
            "Timer"->{c(12,13,8.5f);l(10,1,14,1);l(12,1,12,4);l(12,13,16,9);l(18,6,20,4)}
            "Flash","Flash off"->{
                drawPath(Path().apply{
                    moveTo(14*s,2*s);lineTo(4*s,14*s);lineTo(11*s,14*s)
                    lineTo(10*s,22*s);lineTo(20*s,10*s);lineTo(13*s,10*s);close()
                },ink,style=st)
                if(icon=="Flash off")l(3,3,21,21)
            }
            "Open tools"->{l(5,15,12,8);l(12,8,19,15)}
            "Dismiss"->{l(5,9,12,16);l(12,16,19,9)}
            "Exposure"->{c(12,12,10f);l(5,19,19,5);l(6,9,11,9);l(8,6,8,11);l(13,16,18,16)}
            "Sun"->{c(12,12,5.5f);for(i in 0..7)rotate(i*45f){l(12,1,12,4)}}
            "Compare"->{c(12,12,9f);drawArc(ink,90f,180f,true,p(3,3),Size(18*s,18*s))}
            "Reset"->{drawArc(ink,209f,298f,false,p(3,4),Size(18*s,17*s),style=st);l(4,3,4,9);l(4,9,10,9)}
            "More"->{for(i in listOf(5,12,19))drawCircle(ink,s*1.7f,p(i,12))}
            "Gallery"->{box(3,3,18,18,5);drawCircle(ink,s*1.7f,p(8,9));l(4,17,9,13);l(9,13,12,15);l(12,15,16,11);l(16,11,21,16)}
            "Monitor"->{box(2,4,20,16,4);l(5,13,8,13);l(8,13,10,8);l(10,8,13,16);l(13,16,16,11);l(16,11,19,11)}
            "Settings","Menu"->{for(i in 0..7)rotate(i*45f){l(12,2,12,4)};c(12,12,8f);c(12,12,3f)}
            "Close"->{l(6,6,18,18);l(18,6,6,18)}
            "Back"->{l(15,5,8,12);l(8,12,15,19)}
            "Next"->{l(9,5,16,12);l(16,12,9,19)}
            "Looks"->{c(12,8,5.2f);c(8,15,5.2f);c(16,15,5.2f)}
            "Colour"->{
                c(12,12,9f)
                drawArc(ink,90f,180f,true,p(3,3),Size(18*s,18*s))
                drawCircle(ink,2.3f*s,p(15,12))
            }
            "Effects"->{
                fun star(x:Int,y:Int,r:Int){
                    val path=Path().apply{
                        moveTo(x*s,(y-r)*s)
                        quadraticTo(x*s,y*s,(x+r)*s,y*s)
                        quadraticTo(x*s,y*s,x*s,(y+r)*s)
                        quadraticTo(x*s,y*s,(x-r)*s,y*s)
                        quadraticTo(x*s,y*s,x*s,(y-r)*s)
                        close()
                    }
                    drawPath(path,ink,style=st)
                }
                star(10,14,8);star(18,6,4)
            }
            "Director"->{box(3,9,18,12,2);l(3,9,2,5);l(2,5,20,2);l(20,2,21,6);l(21,6,3,9);l(7,4,10,8);l(14,3,17,7);l(7,14,17,14)}
            "Presets"->{box(4,3,16,18);l(8,8,16,8);l(8,12,15,12);l(8,16,12,16)}
            "Format"->{box(2,5,20,14);l(6,9,6,15);l(18,9,18,15)}
            "Gallery view"->{for(i in listOf(3,13))for(j in listOf(3,13))box(i,j,8,8,2)}
            "Microphone","Mute"->{box(9,2,6,13);drawArc(ink,0f,180f,false,p(5,6),Size(14*s,13*s),style=st);l(12,19,12,22);if(icon=="Mute")l(3,3,21,21)}
            "Photo"->{box(2,6,20,14);l(8,6,10,3);l(10,3,14,3);l(14,3,16,6);c(12,13,4f)}
            "Video"->{box(2,5,14,14);l(16,10,22,6);l(22,6,22,18);l(22,18,16,14)}
            "Grid"->{for(i in listOf(8,16)){l(3,i,21,i);l(i,3,i,21)}}
            "Lab"->{for(i in 0..4){val x=4+i*4;val r=listOf(2,5,8,4,6)[i];l(x,12-r,x,12+r)}}
            "Guide"->{c(12,12,9f);l(12,11,12,16);drawCircle(ink,1.2f*s,p(12,7))}
            "Search"->{c(10,10,7f);l(15,15,21,21)}
            "Done"->{l(4,12,10,18);l(10,18,21,6)}
            "Play"->{drawPath(Path().apply{moveTo(7*s,4*s);lineTo(20*s,12*s);lineTo(7*s,20*s);close()},ink)}
            "Pause"->{l(8,5,8,19);l(16,5,16,19)}
            "Expand"->{for(i in 0..3)rotate(i*90f){l(3,9,3,3);l(3,3,9,3)}}
            "Move"->{c(5,16,3f);c(19,8,3f);l(8,16,12,16);l(12,16,12,8);l(12,8,16,8)}
            "Storage"->{box(2,4,20,16);l(3,13,21,13);l(6,16,8,16)}
            else->{for(i in 0..2){val y=5+7*i;val x=listOf(8,16,10)[i];l(2,y,x-3,y);l(x+3,y,22,y);c(x,y,2.5f)}}
        }
    }
}
@Composable internal fun KeyIcon(label:String,active:Boolean=false,enabled:Boolean=true,onTap:()->Unit){
    Box(Modifier.size(48.dp).semantics{contentDescription=label;selected=active}.clip(CircleShape)
        .clickable(enabled=enabled,role=Role.Button,onClick=onTap),contentAlignment=Alignment.Center){
        Box(Modifier.size(39.dp).background(if(active)accent else Color.White.copy(.075f),CircleShape),
            contentAlignment=Alignment.Center){Glyph(label,if(!enabled)muted.copy(.4f) else if(active)carbon else paper,21)}
    }
}

@Composable internal fun RecordKey(rolling:Boolean,ready:Boolean,opening:Boolean=false,photo:Boolean=false,click:()->Unit){
    val prefs=LocalPrefs.current
    val view=androidx.compose.ui.platform.LocalView.current
    val label=when{opening->"Open preview";photo->"Take photo";rolling->"Stop and save";else->"Start recording"}
    val pulse by animateFloatAsState(if(rolling).92f else 1f,tween(150),label="Recording")
    val fill=if(!ready)edge else if(opening)accent else if(photo)paper else tally
    Box(Modifier.size(76.dp).semantics{contentDescription=label}.clip(CircleShape)
        .clickable(enabled=ready,role=Role.Button){
            if(prefs.haptic)view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            click()
        },contentAlignment=Alignment.Center){
        Canvas(Modifier.fillMaxSize().scale(pulse)){
            val radius=size.minDimension/2
            drawCircle(if(ready)paper else muted.copy(.45f),radius*.91f,style=Stroke(2.3.dp.toPx()))
            if(!rolling)drawCircle(Brush.linearGradient(listOf(lerp(fill,Color.White,.12f),fill,lerp(fill,carbon,.12f))),radius*.765f)
            else drawRoundRect(tally,center-Offset(radius*.4f,radius*.4f),Size(radius*.8f,radius*.8f),CornerRadius(6.dp.toPx()))
        }
        if(opening)Glyph(if(photo)"Photo" else "Video",carbon,25)
    }
}

@Composable internal fun Standby(title:String,enabled:Boolean,open:()->Unit){
    Box(Modifier.fillMaxSize().background(carbon),contentAlignment=Alignment.Center){
        Box(Modifier.fillMaxSize().padding(18.dp).border(1.dp,edge,rounded))
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)){
            IrisMark(32)
            Choice(title,true,enabled,open)
        }
    }
}
