package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test

class MonitorFitTest {
    @Test fun guidesAndFocusFollowSensorAxisStretch() {
        val wide=Desqueeze.X200.fit(1920,1080,0,1920,1080)
        assertEquals(Fit(0,270,1920,540),wide)
        assertEquals(Window(192,324,1536,432),wide.safeArea(.8f))
        assertNull(sensorPoint(Touch(960f,200f,1920,1080,wide),1920,1080,0,1920,1080))
        for(turn in listOf(0,90,180,270)) for(mode in Desqueeze.entries) {
            val f=mode.fit(1920,1080,turn,1080,1920)
            if(mode==Desqueeze.OFF)assertEquals(fitVideo(1920,1080,turn,1080,1920),f)
            if(turn==90 && mode==Desqueeze.X200)assertEquals(Fit(270,0,540,1920),f)
            val target=AfTarget(null,true,.25f,.75f)
            val point=requireNotNull(target.inView(turn,1f,f,1080,1920))
            val sensor=requireNotNull(sensorPoint(Touch(point.x*1080,point.y*1920,1080,1920,f),1920,1080,turn,1920,1080))
            assertEquals(480.0,sensor.first.toDouble(),1.0)
            assertEquals(810.0,sensor.second.toDouble(),1.0)
        }
    }
}
