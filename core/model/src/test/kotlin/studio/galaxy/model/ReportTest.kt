package studio.galaxy.model

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import studio.galaxy.testing.Fixtures

class ReportTest {
    private val empty = buildJsonObject {}
    private val fhd = candidate("rear",1920,1080,true,true,Fixtures.ranges,true,33_333_334)
    private val uhd = fhd.copy(width=3840,height=2160)
    private val good = Trial(fhd,false,"test",Evidence.CONFIGURED,buildJsonObject { put("baselinePass",true) })
    @Test fun roundTrip() {
        val r = Report(scannedUtc="test",device=empty,cameras=listOf(empty),encoders=emptyList(),
            candidates=listOf(fhd,uhd),trials=listOf(good))
        assertEquals(r,Report.codec.decodeFromString<Report>(r.json()))
        assertTrue(r.validatedProfiles.isEmpty())
        assertEquals(3,r.csv().trim().lines().size)
    }
    @Test fun ranges() {
        assertFalse(includesFps(emptyList(),30))
        assertTrue(includesFps(Fixtures.ranges,30))
        assertFalse(includesFps(Fixtures.ranges,31))
        assertFalse(includesFps(listOf(0..60),0))
    }
    @Test fun gating() {
        assertTrue(canStart(fhd,emptyList()))
        assertFalse(canStart(uhd,emptyList()))
        assertTrue(canStart(uhd,listOf(good)))
        assertFalse(canStart(uhd.copy(cameraId="other"),listOf(good)))
        assertFalse(canStart(uhd,listOf(good.copy(status=Evidence.FAILED))))
        assertFalse(canStart(uhd,listOf(good.copy(observations=empty))))
    }
    @Test fun failedRetestRevokesGate() {
        val failed=good.copy(status=Evidence.FAILED,failure="Interrupted")
        assertFalse(canStart(uhd,listOf(good,failed)))
        assertTrue(canStart(uhd,listOf(failed,good)))
        assertFalse(canStart(uhd.copy(height=4320),listOf(good)))
    }
    @Test fun unknownsAndCsvEscaping() {
        val r=Report(scannedUtc="t",device=empty,cameras=emptyList(),encoders=emptyList(),
            candidates=listOf(fhd.copy(cameraId="=1,2")))
        assertTrue(r.csv().contains("\"'=1,2\""))
        assertTrue(r.json().contains("\"schemaVersion\": 1"))
        assertTrue(Report.codec.decodeFromString<Report>(r.json().replaceFirst("{","{\"future\":0,")).trials.isEmpty())
    }
    @Test fun rejectSlowOrMissing() {
        assertNotNull(candidate("x",1920,1080,true,true,Fixtures.ranges,true,40_000_000).reason)
        assertNotNull(candidate("x",1920,1080,true,true,Fixtures.ranges,false,null).reason)
        assertNotNull(candidate("x",1920,1080,false,true,Fixtures.ranges,true,null).reason)
    }
    @Test fun timingStats() {
        val times=Fixtures.timestamps(301)
        assertEquals(30.0,timing(times.reversed(),30).getValue("fps").jsonPrimitive.double,0.001)
        assertEquals(1,timing(times.filterIndexed { i,_ -> i != 10 },30).getValue("longGaps").jsonPrimitive.int)
        assertTrue(timing(listOf(0,0),30).isEmpty())
    }
}
