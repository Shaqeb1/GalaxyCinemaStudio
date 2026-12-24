package studio.galaxy.discovery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import java.util.Locale
import kotlin.math.*

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

@Composable internal fun Signal(scope:LumaScope) {
    Row(Modifier.width(245.dp).height(85.dp).background(Color.Black.copy(.76f),RoundedCornerShape(6.dp))
        .padding(7.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        for(wave in listOf(false,true))Column(Modifier.weight(1f)) {
            MeterText(if(wave)"WAVEFORM" else "LUMA",signalColor,10)
            Canvas(Modifier.fillMaxWidth().weight(1f)) {
                val w=size.width/64
                val h=size.height/64
                for(i in 0..4)drawLine(Color.White.copy(.20f),Offset(0f,i*size.height/4),Offset(size.width,i*size.height/4))
                if(wave)scope.density.forEachIndexed {i,n->
                    if(n>0)drawRect(signalColor.copy(alpha=(sqrt(n.toFloat())*.23f).coerceAtMost(1f)),
                        Offset(i%64*w,i/64*h),Size(w+.25f,h+.25f))
                } else {
                    val peak=scope.bins.maxOrNull()?.coerceAtLeast(1)?:1
                    scope.bins.forEachIndexed{i,n->
                        val bar=size.height*sqrt(n.toFloat()/peak)
                        drawRect(Color.White,Offset(i*w,size.height-bar),Size(w,bar))
                    }
                }
            }
        }
    }
}

internal fun JsonObject.field(name:String)=this[name]?.jsonPrimitive?.contentOrNull.orEmpty()
