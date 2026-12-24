package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*

class TakeSafetyTest {
    private val plan=GpuPlan("0",1080,Master.GRADED,look=3)
    private val normal=LoadSample(0,null,2_000_000_000,0,0,30.0,0,0)

    @Test fun thermalHysteresis() {
        val guard=TakeSafety(plan)
        assertFalse(guard.sample(normal.copy(thermal=1)).reduced)
        assertTrue(guard.sample(normal.copy(thermal=2,elapsedMs=1000)).reduced)
        assertTrue(guard.sample(normal.copy(elapsedMs=2000)).reduced)
        assertTrue(guard.sample(normal.copy(elapsedMs=11999)).reduced)
        assertFalse(guard.sample(normal.copy(elapsedMs=12000)).reduced)
    }
    @Test fun terminalHeatStop() {
        for(level in 3..6) {
            val guard=TakeSafety(plan)
            assertEquals("Thermal stop",guard.sample(normal.copy(thermal=level)).stop)
            assertEquals("Thermal stop",guard.sample(normal).stop)
        }
    }
    @Test fun noForecastAndEarlyWarning() {
        val guard=TakeSafety(plan)
        assertFalse(guard.sample(normal).reduced)
        val advisory=guard.sample(normal.copy(headroom=.85f))
        assertTrue(advisory.reduced)
        assertNull(advisory.stop)
    }
    @Test fun previewThrottlingLeavesOutputAlone() {
        assertEquals(15,(1..30).count{shouldDrawPreview(it,true)})
        assertEquals(30,(1..30).count{shouldDrawPreview(it,false)})
        assertEquals(1f,plan.outputStrength(false),0f)
        assertEquals(0f,plan.copy(master=Master.CLEAN).outputStrength(false),0f)
    }
    @Test fun framePressureAfterWarmup() {
        val guard=TakeSafety(plan)
        assertFalse(guard.sample(normal.copy(fps=0.0)).reduced)
        assertTrue(guard.sample(normal.copy(elapsedMs=2000,fps=25.0)).reduced)
        assertTrue(TakeSafety(plan).sample(normal.copy(elapsedMs=3000,gapDelta=2)).reduced)
    }
    @Test fun sustainedBacklogStopsButTransientLoadClears() {
        val s=TakeSafety(plan)
        assertTrue(s.sample(normal.copy(lag=12)).reduced)
        assertNull(s.sample(normal.copy(lag=48,elapsedMs=1000)).stop)
        assertNull(s.sample(normal.copy(lag=0,elapsedMs=3000)).stop)
        assertNull(s.sample(normal.copy(lag=45,elapsedMs=4000)).stop)
        assertNull(s.sample(normal.copy(lag=50,elapsedMs=6999)).stop)
        assertEquals("Encoder backlog stop",s.sample(normal.copy(lag=51,elapsedMs=7000)).stop)
    }
    @Test fun storageForecastUsesMeasuredGrowth() {
        val guard=TakeSafety(plan)
        val s=normal.copy(free=plan.reserve+50_000_000L)
        assertEquals(16L,guard.sample(s).remaining)
        val next=guard.sample(s.copy(elapsedMs=1000,fileBytes=10_000_000))
        assertEquals(5L,next.remaining)
        assertEquals("Low storage forecast",next.notice)
        assertNull(next.stop)
        assertEquals("Storage stop",guard.sample(s.copy(free=plan.reserve-1)).stop)
    }
    @Test fun preflightMatchesLiveReserve() {
        for(h in listOf(1080,2160))for(t in listOf(12,30)) {
            val p=plan.copy(height=h,seconds=t)
            assertEquals(t.toLong(),p.remainingSeconds(p.requiredBytes))
            assertNull(gpuSafety(0,p.requiredBytes,p,true))
            assertNotNull(gpuSafety(0,p.requiredBytes-1,p,true))
            assertNull(gpuSafety(0,p.reserve,p,false))
            assertNotNull(gpuSafety(0,p.reserve-1,p,false))
        }
        assertNull(TakeSafety(plan.copy(master=Master.PREVIEW)).sample(normal.copy(free=0)).stop)
    }
    @Test fun journalScopeAndLegacyNames() {
        val stem="gpu-2160-graded-"+"ae".repeat(16)
        assertEquals(listOf("$stem.mp4","$stem-partial.mp4","$stem.part"),pendingNames(stem))
        assertTrue(isGpuMovie("$stem-partial.mp4"))
        assertTrue(isGpuMovie("gpu-1080-clean-1798052181353.mp4"))
        for(name in listOf("../$stem.mp4","$stem.part","$stem.mp4.mp4","audio.mp4","/sdcard/$stem.mp4")) {
            assertFalse(isGpuMovie(name))
            assertTrue(runCatching{pendingNames(name)}.isFailure)
        }
    }
    @Test fun crashBeforeFinalizationRetainsPartial() {
        val stem="gpu-1080-clean-"+"b".repeat(32)
        val entry=buildJsonObject {put("session",stem);put("audio",false)}
        val partial=interruptedTake(entry,emptyList(),"utc") {
            if(it=="$stem.part") 64L to "Unreadable or unfinished" else null
        }!!
        assertEquals(JsonPrimitive("FAILED"),partial["status"])
        assertEquals(JsonPrimitive(false),partial["complete"])
        assertEquals(JsonPrimitive("$stem.part"),partial["clip"])
        assertNull(interruptedTake(entry,listOf(partial),"utc"){error("duplicate inspection")})
    }
    @Test fun recoveredMasterNeverUnlocksACameraMode() {
        val stem="gpu-1080-graded-"+"0".repeat(32)
        val entry=buildJsonObject {put("session",stem)}
        val result=interruptedTake(entry,emptyList(),"utc"){100L to "AVC sample found"}!!
        assertEquals(JsonPrimitive("$stem.mp4"),result["clip"])
        assertEquals(JsonPrimitive(false),result["complete"])
        assertEquals(JsonPrimitive("RESTART"),result["stopReason"])
        val absent=interruptedTake(entry,emptyList(),"utc"){null}!!
        assertEquals(JsonPrimitive("No file found"),absent["recovery"])
    }
    @Test fun softContrastPreservesNeutralRamp() {
        val cube=Cube.fixture(3)
        var previous=-1f
        for(i in 0..255){
            val v=i/255f
            val mapped=cube.sample(v,v,v)
            assertTrue(mapped[0]>previous)
            assertTrue(mapped.all{it in 0f..1f && kotlin.math.abs(it-mapped[0])<0.001f})
            previous=mapped[0]
        }
        assertEquals(.025f,cube.sample(0f,0f,0f)[0],.0001f)
        assertEquals(.965f,previous,.0001f)
        assertNotEquals(plan.key,plan.copy(look=2).key)
    }
}
