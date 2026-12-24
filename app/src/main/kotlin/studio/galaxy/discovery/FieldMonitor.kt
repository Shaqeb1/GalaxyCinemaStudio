package studio.galaxy.discovery

import android.hardware.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.*
import kotlin.math.*
import studio.galaxy.model.*

@Composable internal fun ColourSignal(s:LumaScope) {
    Column(Modifier.width(245.dp).background(Color.Black.copy(.76f)).padding(6.dp)){
        MeterText("RGB PARADE             VECTORSCOPE",signalColor,10)
        Canvas(Modifier.fillMaxWidth().height(64.dp)){
            val h=size.height/64
            val w=(size.width-size.height)/192
            for(i in 0..4)drawLine(Color.White.copy(.23f),Offset(0f,i*16*h),Offset(w*192,i*16*h))
            s.parade.forEachIndexed{i,n->if(n>0){
                val c=i/4096
                val ink=when(c){0->Color(0xFFFF5566);1->Color(0xFF67E291);else->Color(0xff58a6ff)}
                drawRect(ink.copy((sqrt(n.toFloat())*.24f).coerceAtMost(1f)),Offset((c*64+i%64)*w,i%4096/64*h),Size(w+.2f,h+.2f))
            }}
            val center=Offset(size.width-32*h,32*h)
            drawCircle(Color.White.copy(.45f),30*h,center,style=Stroke(1f))
            for(i in 0..5){
                val a=i*PI/3
                drawLine(Color.White.copy(.24f),center,center+Offset(cos(a).toFloat(),sin(a).toFloat())*30f*h)
            }
            s.vectors.forEachIndexed{i,n->if(n>0)drawRect(signalColor.copy(min(1f,.25f*sqrt(n.toFloat()))),
                Offset(192*w+i%64*h,i/64*h),Size(h+.5f,h+.5f))}
        }
    }
}

@Composable internal fun SpiritLevel(activity:MainActivity) {
    var tilt by remember{mutableStateOf<Float?>(null)}
    DisposableEffect(activity){
        val m=activity.getSystemService(SensorManager::class.java)
        val listener=object:SensorEventListener {
            override fun onAccuracyChanged(sensor:Sensor?,accuracy:Int){}
            override fun onSensorChanged(event:SensorEvent){
                val x=event.values[0];val y=event.values[1]
                val angle=Math.toDegrees(atan2(x,y).toDouble()).toFloat()
                tilt=if(x*x+y*y<9)null else angle-90*round(angle/90)
            }
        }
        m.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let{m.registerListener(listener,it,SensorManager.SENSOR_DELAY_UI)}
        onDispose{m.unregisterListener(listener)}
    }
    tilt?.let{a->Canvas(Modifier.fillMaxSize()){
        val r=52.dp.toPx()
        val delta=Offset(r,0f)
        drawLine(Color.White.copy(.65f),center-delta*1.2f,center+delta*1.2f,1.dp.toPx())
        val dx=Offset(cos(a*PI/180).toFloat(),-sin(a*PI/180).toFloat())*r
        drawLine(if(abs(a)<1.2f)signalColor else accent,center-dx,center+dx,2.dp.toPx())
    }}
}
