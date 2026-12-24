package studio.galaxy.discovery

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

internal val creativeSections=listOf("Looks","Colour","Effects")

/** A single moving selection behind three stationary touch targets. Only the canvas
 * reads animation state, so a spring frame doesn't rebuild the viewfinder. */
@Composable internal fun CreativeSections(current:String,enabled:Boolean=true,select:(String)->Unit){
    val prefs=LocalPrefs.current
    val tick=touchTick()
    val position=animateFloatAsState(creativeSections.indexOf(current).toFloat(),
        if(prefs.reducedMotion)snap() else spring(dampingRatio=.92f,stiffness=560f),label="Creative section")
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min=48.dp),contentAlignment=Alignment.Center){
        val compact=maxWidth<318.dp || LocalDensity.current.fontScale>1.12f
        Canvas(Modifier.matchParentSize()){
            val w=size.width/3f
            val x=if(layoutDirection==LayoutDirection.Rtl)2-position.value else position.value
            val pad=3.dp.toPx()
            val radius=CornerRadius(size.height*.5f)
            drawRoundRect(Color.Black.copy(if(prefs.highContrast).80f else .42f),cornerRadius=radius)
            if(current in creativeSections && enabled)drawRoundRect(Color.White.copy(.17f),Offset(x.coerceIn(0f,2f)*w+pad,pad),
                Size((w-2*pad).coerceAtLeast(0f),size.height-2*pad),radius)
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            for(name in creativeSections){
                val active=name==current
                val tint=when{!enabled->muted;active->gold;else->paper}
                Row(Modifier.weight(1f).heightIn(min=48.dp).clip(CircleShape)
                    .semantics{selected=active;contentDescription=name}
                    .clickable(enabled=enabled,role=Role.Tab){tick();select(name)}.padding(horizontal=3.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
                    if(!compact){
                        Glyph(name,tint,17)
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(name,color=tint,style=MaterialTheme.typography.labelLarge,
                        fontWeight=if(active)FontWeight.Bold else FontWeight.Medium,
                        maxLines=2,overflow=TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable internal fun CaptureFormat(label:String,enabled:Boolean=true,output:String?=null,action:()->Unit){
    Box(Modifier.heightIn(min=48.dp).widthIn(min=48.dp,max=104.dp)
        .clip(CircleShape).semantics{contentDescription="Recording format"}
        .clickable(enabled=enabled,role=Role.Button,onClick=action),contentAlignment=Alignment.Center){
        Row(Modifier.frost(Color.Black.copy(.62f)).padding(horizontal=9.dp,vertical=if(output==null)7.dp else 3.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
            Column(Modifier.weight(1f,fill=false),horizontalAlignment=Alignment.CenterHorizontally){
                MeterText(label,paper,14)
                if(output!=null)MeterText(output,if(output=="Baked")gold else paper,11)
            }
            Glyph("Dismiss",gold,14)
        }
    }
}
