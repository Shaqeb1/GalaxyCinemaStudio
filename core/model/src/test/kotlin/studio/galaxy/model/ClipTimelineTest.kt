package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.Json

class ClipTimelineTest {
    @Test fun retimedPlaybackUsesKeptFramesAndOriginalGrainPhase(){
        val samples=LongArray(300){it*33367L+1290}.reversedArray()
        val timeline=ClipTimeline(samples,Cut(10,90,4),30,.5f)
        assertEquals(150,timeline.start)
        assertEquals(150,timeline.index(timeline.seekUs))
        assertEquals(1000000000L,timeline.outputNs(150))
        assertEquals(33333333L,timeline.elapsedNs(154))
        assertFalse(timeline.keep(146))
        assertFalse(timeline.keep(151))
        assertTrue(timeline.keep(266))
        assertEquals(1f,timeline.fraction(266),0f)
        assertFalse(timeline.keep(270))
    }
    @Test fun preservesTimingAndRestartsAtTrimAfterEnd(){
        val stamps=longArrayOf(0,40000,81000,110000,160000)
        val timeline=ClipTimeline(stamps,Cut(20,100),24,1f)
        assertEquals(40000L,timeline.seekUs)
        assertEquals(41000000L,timeline.elapsedNs(2))
        assertThrows(IllegalArgumentException::class.java){ClipTimeline(longArrayOf(4,4),Cut(),30,0f)}
    }
    @Test fun stretchIsExplicitAndIndependentOfNormalSpeedMute(){
        val project=clipProject("sound-${"a".repeat(32)}.mp4",Cut(speed=4,mute=true,stretchAudio=true),0,65,Film(),null,1)
        val encoded=Json.encodeToString(ClipProject.serializer(),project)
        val cut=Json.decodeFromString(ClipProject.serializer(),encoded).toCut()
        assertTrue(cut.retainAudio(true))
        assertTrue(cut.copy(speed=2).retainAudio(true))
        assertFalse(cut.retainAudio(false))
        assertFalse(cut.copy(speed=1).retainAudio(true))
        assertFalse(cut.copy(speed=8).retainAudio(true))
        assertFalse(Json.decodeFromString(ClipProject.serializer(),encoded.replace(",\"stretchAudio\":true","")).toCut().retainAudio(true))
    }
}
