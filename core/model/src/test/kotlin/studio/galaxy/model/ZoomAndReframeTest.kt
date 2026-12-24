package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlinx.serialization.json.Json

class ZoomAndReframeTest {
    @Test fun panMatchesScreenSpaceAndMirror(){
        val crop=Reframe(zoom=2f)
        val area=crop.placement(4000,3000,frames[0])
        assertEquals(-.5f,crop.dragged(area,.25f,0f,1f).x,.0001f)
        assertEquals(.5f,crop.copy(mirror=true).dragged(area,.25f,0f,1f).x,.0001f)
        val full=Reframe()
        assertEquals(full,full.dragged(full.placement(4000,3000,frames[0]),.6f,.5f,1f))
    }
    @Test fun logarithmicStopsAndSeam(){
        val s=ZoomScale(.5f,10f,listOf(3.25f,14f,.1f))
        assertEquals(.5f,s.ratio(-1f),0f)
        assertEquals(10f,s.ratio(2f),0f)
        assertEquals(3.25f,s.snapped(3.27f),0f)
        assertEquals(3.39f,s.snapped(3.39f),.0001f)
        for(i in 0..100)assertEquals(i/100f,s.position(s.ratio(i/100f)),.0001f)
        assertEquals(s.position(2f)-s.position(1f),s.position(1f)-s.position(.5f),.00001f)
        assertEquals(.5f-.02f/s.sweep,s.drag(.5f,PI.toFloat()-.01f,-PI.toFloat()+.01f),.0001f)
    }
    @Test fun cornersRemainInsideAtAllFramingExtremes(){
        for(frame in frames)for(w in listOf(1080,4000))for(deg in listOf(-15f,0f,7.5f,15f)){
            val h=1920
            val f=Reframe(1f,-1f,1f,deg)
            val p=f.placement(w,h,frame)
            val r=Math.toRadians(deg.toDouble())
            for(x in listOf(-.5,.5))for(y in listOf(-.5,.5)){
                val u=p.centreX+x*p.width*cos(r)+y*p.height*sin(r)
                val v=p.centreY-x*p.width*sin(r)+y*p.height*cos(r)
                assertTrue(u in -.001..w+.001 && v in -.001..h+.001)
            }
            assertEquals(f,f.rotated().rotated().rotated().rotated())
        }
    }
    @Test fun legacySettingsAndNewCropRoundTrip(){
        val p=Json.decodeFromString(PrintSettings.serializer(),"""{"crop":9}""")
        assertEquals(Reframe(),p.reframe)
        val next=p.copy(reframe=Reframe(1.6f,.8f,-.9f,7.4f,true))
        assertEquals(next,Json.decodeFromString(PrintSettings.serializer(),Json.encodeToString(PrintSettings.serializer(),next)))
        assertThrows(IllegalArgumentException::class.java){Reframe(degrees=Float.NaN)}
    }
}
