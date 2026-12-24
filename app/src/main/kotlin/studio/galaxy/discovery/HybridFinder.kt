package studio.galaxy.discovery

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import studio.galaxy.model.*
import kotlin.math.*

@Composable internal fun MeterMark(point:Offset){
    Canvas(Modifier.fillMaxSize()){
        val radius=23.dp.toPx()
        for(x in listOf(-1,1))for(y in listOf(-1,1)){
            val a=point+Offset(radius*x,radius*y)
            for(v in listOf(Offset(-x*radius*.44f,0f),Offset(0f,-y*radius*.44f))){
                drawLine(Color.Black.copy(.48f),a,a+v,3.dp.toPx())
                drawLine(accent,a,a+v,1.5.dp.toPx())
            }
        }
    }
}

@Composable internal fun LensStrip(r:Recipe,lens:LensSpec,lenses:List<LensSpec>,select:(Recipe)->Unit){
    Row(Modifier.frost(Color.Black.copy(.42f)).horizontalScroll(rememberScrollState()).padding(horizontal=3.dp),
        verticalAlignment=Alignment.CenterVertically){
        @Composable fun lensKey(label:String,on:Boolean,action:()->Unit){
            Box(Modifier.size(48.dp).clip(CircleShape).semantics{selected=on}.clickable(role=Role.Button,onClick=action),contentAlignment=Alignment.Center){
                Box(Modifier.size(38.dp).background(if(on)paper.copy(.18f) else Color.Transparent,CircleShape),contentAlignment=Alignment.Center){
                    MeterText(label,if(on)gold else paper,13)
                }
            }
        }
        for(l in lenses.sortedBy{it.focal}){
            val main=lenses.first()
            val label=if(l.id==main.id)"1×" else if(l.focal<main.focal)"UW" else l.id
            val on=l.id==r.lens && abs(r.dials.zoom-2f)>.04f
            lensKey(if(on && r.dials.zoom>1.04f)decimal(r.dials.zoom)+"×" else label,on){
                if(l.id!=r.lens)select(r.switchLens(l))
                else select(r.copy(dials=r.dials.copy(zoom=1f)))
            }
        }
        if(lens.zoomMax>=2)lensKey("2×",abs(r.dials.zoom-2f)<=.04f){select(r.copy(dials=r.dials.copy(zoom=2f)))}
    }
}

@Composable internal fun DialsRow(r:Recipe,l:LensSpec,obs:Observed?,selected:String,compact:Boolean,tap:(String)->Unit){
    val d=r.dials
    val values=listOf(
        "ISO" to (if(d.manual)d.iso.toString() else obs?.iso?.toString()?:"Auto"),
        "Shutter" to ((if(d.manual)d.exposureNs else obs?.timeNs)?.let{speed(it)}?:"Auto"),
        "WB" to (d.kelvin?.let{"${it}K"}?:if(d.wbLock)"Lock" else wbName(d.wbMode)),
        "Focus" to (if(l.maxFocus==0f)"Fixed" else d.focus?.let{if(it==0f)"∞" else decimal(it)+" D"}?:if(d.facePriority)"Face AF" else "AF"),
        "EV" to (if(d.manual)"M" else if(d.aeLock)"Lock" else decimal(d.ev*l.evStep)))
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically){
        for((name,value) in values){
            val on=name==selected
            val ink by androidx.compose.animation.animateColorAsState(if(on)gold else Color.White,label="Dial readout")
            Column(Modifier.weight(1f).heightIn(min=50.dp).clip(CircleShape)
                .semantics(mergeDescendants=true){contentDescription="$name $value";this.selected=on}
                .clickable(role=Role.Button){tap(name)}.padding(vertical=4.dp),
                verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
                Text(name.uppercase(),fontSize=11.sp,letterSpacing=.5.sp,lineHeight=14.sp,color=ink.copy(.78f),maxLines=1)
                MeterText(value,ink,if(compact)13 else 14)
                Box(Modifier.size(4.dp).background(if(on)gold else Color.Transparent,CircleShape))
            }
        }
    }
}

@Composable internal fun PrecisionRuler(name:String,r:Recipe,l:LensSpec,obs:Observed?,changed:(Recipe)->Unit){
    val d=r.dials
    val iso=l.isoRange
    val time=l.shutterRange(r.fps)
    val stop=l.maxFocus
    val manual=if(d.manual)d else d.copy(manual=true,ev=0,aeLock=false,
        iso=(obs?.iso?:d.iso).coerceIn(iso?:100..100),
        exposureNs=(obs?.timeNs?:d.exposureNs).coerceIn(time?:1L..1L))
    fun update(next:Dials)=changed(r.copy(dials=next))
    // Equal movement represents equal exposure stops. Keep the other manual value fixed.
    if(name=="ISO" || name=="Shutter"){
        if(iso==null || time==null)return
        val sensitivity=name=="ISO"
        val lo=if(sensitivity)iso.first.toLong() else time.first
        val hi=if(sensitivity)iso.last.toLong() else time.last
        if(lo<=0L || hi<=lo)return
        val n=if(sensitivity)manual.iso.toLong() else manual.exposureNs
        val span=ln(hi.toDouble()/lo)
        val current=(ln(n.coerceIn(lo,hi).toDouble()/lo)/span).toFloat()
        val read=if(sensitivity)"ISO $n" else speed(n)
        ArcDial(name,current,0f,1f,.0025f,if(d.manual)read else "Auto · $read",current,
            restore={update(d.copy(manual=false,ev=0,aeLock=false))}){
            val v=(lo*exp(span*it)).roundToLong().coerceIn(lo,hi)
            update(if(sensitivity)manual.copy(iso=v.toInt()) else manual.copy(exposureNs=v))
        }
    }else when(name){
        "Focus"->if(stop>0){
            val n=(d.focus?:obs?.focus?:0f).coerceIn(0f,stop)
            ArcDial("Focus",n,0f,stop,stop/250f,if(d.focus==null)"AF" else if(n==0f)"∞" else decimal(n)+" D",
                restore={update(d.copy(focus=null))}){update(d.copy(focus=it,facePriority=false))}
        }
        "EV"->if(!d.manual && !d.aeLock && l.evRange.last>l.evRange.first){
            ArcDial("Camera EV",d.ev.toFloat(),l.evRange.first.toFloat(),l.evRange.last.toFloat(),1f,
                decimal(d.ev*l.evStep)+" EV"){update(d.copy(ev=it.roundToInt().coerceIn(l.evRange)))}
        }
        "WB"->if(d.kelvin==null){
            ArcDial("Monitor warmth",r.film.warmth.toFloat(),-100f,100f,1f,"Warmth  ${r.film.warmth}"){
                val film=r.film.copy(warmth=it.roundToInt())
                changed(r.copy(film=film,baked=r.baked && (r.look!=0 || film.enabled)))
            }
        }
    }
}
