package studio.galaxy.model

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ClipEditTest {
    @Test fun previewSeeksWithinFramesActuallyKept(){
        val cut=Cut(start=20,end=80,speed=4)
        assertEquals(2_000_000L,cut.previewTimeUs(100,10_000_000L,0f))
        assertEquals(7_600_000L,cut.previewTimeUs(100,10_000_000L,1f))
        assertNull(cut.previewTimeUs(0,1L,.5f))
        assertNull(cut.previewTimeUs(100,0L,.5f))
        val window=ClipAudioWindow(1000,4000,30,7000)
        assertEquals(5999L,window.pts(6999))
        assertNull(window.pts(7000))
    }
    @Test fun previewAppliesLutStrengthBeforeBalance(){
        val c=rgb(220,120,20)
        val swap=Cube.fixture(1)
        assertEquals(c,ClipColour(swap,0f,Film()).sample(c))
        assertEquals(rgb(20,120,220),ClipColour(swap,1f,Film()).sample(c))
        assertEquals(rgb(120,120,120),ClipColour(swap,.5f,Film()).sample(c))
        val grey=ClipColour(swap,1f,Film(saturation=-100)).sample(c)
        assertEquals(grey shr 16 and 255,grey and 255)
        assertEquals(rgb(46,46,46),ClipColour(swap,1f,Film(fade=100)).sample(rgb(0,0,0)))
    }
    @Test fun projectRoundTripKeepsFullRenderSettings(){
        val cut=Cut(10,85,2,true,VideoOptions(true,2),-1,3)
        val project=clipProject("gpu-2160-clean-${"f".repeat(32)}.mp4",cut,4,64,
            Film(grain=27,halation=12),"e".repeat(64),321L)
        val restored=Json.decodeFromString(ClipProject.serializer(),Json.encodeToString(ClipProject.serializer(),project))
        assertEquals(project,restored)
        assertEquals(cut,restored.toCut())
        assertThrows(IllegalArgumentException::class.java){project.copy(sourceName=project.sourceName.replace(".mp4","-partial.mp4"))}
    }
    @Test fun keepsAacPacketTimingRelativeToFirstRetainedFrame(){
        val window=ClipAudioWindow(333333,999999,30)
        assertNull(window.pts(333332))
        assertEquals(0L,window.pts(333333))
        assertEquals(8000L,window.pts(341333))
        assertEquals(699998L,window.pts(1033331))
        assertNull(window.pts(1033332))
        assertNull(window.pts(-1))
    }
    @Test fun checksActualDimensionsRateAndAudioBeforeOfferingEdit(){
        fun source(mime:String="audio/mp4a-latm",w:Int=1920,fps:Int=30,checked:Boolean=true)=buildJsonObject{
            put("name","sound-${"b".repeat(32)}.mp4")
            put("audio",true);put("checked",checked)
            put("track",buildJsonObject{
                put("frames",300);put("durationUs",10_000_000L)
                put("mime","video/avc");put("colorPass",true);put("baselinePass",true)
                put("audioTrack",true);put("audioMime",mime);put("width",w);put("height",1080)
                put("fps",fps);put("rotation-degrees",90)
            })
        }
        val row=checkNotNull(editableClip(source()))
        assertEquals(JsonPrimitive(90),row["rotation"])
        assertEquals(row,editableClip(row))
        assertEquals(JsonPrimitive(30),row["fpsTarget"])
        assertNull(editableClip(source(mime="audio/opus")))
        assertNull(editableClip(source(w=1080)))
        assertNull(editableClip(source(fps=60)))
        assertNull(editableClip(source(checked=false)))
    }
}
