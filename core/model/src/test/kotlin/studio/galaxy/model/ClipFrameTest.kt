package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*
import kotlin.math.*

class ClipFrameTest {
    @Test fun audioChoiceSurvivesSpeedChangesAndProjectRoundTrip(){
        val original=Cut()
        assertTrue(original.retainAudio(true))
        assertFalse(original.retainAudio(false))
        assertFalse(original.copy(speed=2).retainAudio(true))
        val mute=original.copy(mute=true)
        val p=clipProject("sound-${"e".repeat(32)}.mp4",mute.copy(speed=2),0,65,Film(),null,1)
        assertFalse(p.toCut().copy(speed=1).retainAudio(true))
    }
    private fun identity()=FloatArray(16){if(it%5==0)1f else 0f}
    @Test fun outputsStayEvenAndUseTheDisplayedAxes(){
        for(h in listOf(1080,2160))for(rot in 0..3)for(turn in 0..3)for(crop in movieFrames)
            for(hd in listOf(false,true)){
                val frame=ClipFrame(h,rot*90,crop,turn,hd,0f)
                assertEquals((rot+turn)%4*90,frame.rotation)
                assertTrue(frames[crop].acceptsVideo(frame.width,frame.height,frame.rotation))
                assertTrue(frame.width<=frame.baseWidth && frame.height<=frame.baseHeight)
                assertEquals(frame.width.toFloat()/frame.height,
                    if(frame.rotation%180==0)frame.displayWidth.toFloat()/frame.displayHeight
                    else frame.displayHeight.toFloat()/frame.displayWidth,1e-6f)
                val matrix=identity()
                frame.apply(matrix)
                assertEquals(.5f,matrix[12]+matrix[0]/2,.00001f)
                assertEquals(.5f,matrix[13]+matrix[5]/2,.00001f)
                assertEquals(frame.width.toFloat()/frame.height,matrix[0]*16/(matrix[5]*9),.00001f)
            }
    }
    @Test fun panIncreasesRightOrDownAfterRotation(){
        for(turn in 0..3)for(crop in movieFrames){
            val f=ClipFrame(1080,0,crop,turn,false,1f)
            if(!f.canPan)continue
            val m=identity()
            f.apply(m)
            val x=m[12]+m[0]/2
            val y=1-m[13]-m[5]/2
            val (u,v)=when(turn){0->x to y;1->1-y to x;2->1-x to 1-y;else->y to 1-x}
            if(f.horizontal)assertTrue(u>.5f && abs(v-.5f)<1e-5f)
            else assertTrue(v>.5f && abs(u-.5f)<1e-5f)
        }
    }
    @Test fun motionAndCropComposeWithProducerFlip(){
        val f=ClipFrame(2160,90,1,0,true,.42f)
        val warp=Warp(2.5f,.02f,-.035f,.013f,1.22f)
        val m=identity().apply{this[5]=-1f;this[13]=1f}
        f.apply(m,warp,1)
        for(x in 0..1)for(y in 0..1){
            val u=m[0]*x+m[4]*y+m[12]
            val v=m[1]*x+m[5]*y+m[13]
            assertTrue(u in 0f..1f && v in 0f..1f)
        }
        val noWarp=identity()
        f.apply(noWarp)
        assertNotEquals(noWarp[4],m[4])
    }
    @Test fun geometrySurvivesSavingAndRejectsInvalidTags(){
        val cut=Cut(crop=3,turns=1,pan=-.6f)
        val p=clipProject("silent-${"f".repeat(32)}.mp4",cut,0,50,Film(),null,0)
        assertEquals(cut,Json.decodeFromString(ClipProject.serializer(),Json.encodeToString(ClipProject.serializer(),p)).toCut())
        val f=cut.framing(1080,0)
        val valid=buildJsonObject{put("width",1920);put("height",1080);put("rotation-degrees",90)}
        assertTrue(f.matches(valid))
        assertFalse(f.matches(JsonObject(valid- "rotation-degrees")))
        assertFalse(f.matches(JsonObject(valid+("height" to JsonPrimitive(1082)))))
        assertThrows(IllegalArgumentException::class.java){cut.copy(pan=Float.NaN)}
        assertThrows(IllegalArgumentException::class.java){cut.copy(turns=4)}
        assertThrows(IllegalArgumentException::class.java){cut.copy(crop=11)}
    }
}
