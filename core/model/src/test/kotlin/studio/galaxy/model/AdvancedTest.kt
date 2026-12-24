package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*

class AdvancedTest {
    private val base=Candidate("rear",1920,1080,status=Evidence.ADVERTISED)
    private val ok=Trial(base,false,"utc",Evidence.CONFIGURED,buildJsonObject {put("baselinePass",true)})
    @Test fun batchRate() {
        assertEquals(240.0,sequenceFps(listOf(11L to 0L,15L to 16666667L,19L to 33333333L))!!,0.01)
        assertNull(sequenceFps(listOf(1L to 44L,2L to 44L)))
        assertNull(sequenceFps(emptyList()))
    }
    @Test fun rateGate() {
        assertFalse(requestedRateAvailable(25,listOf(15..30),emptyList()))
        assertTrue(requestedRateAvailable(120, emptyList(),listOf(120..120)))
        assertFalse(requestedRateAvailable(120,listOf(120..120),listOf(30..120)))
        assertTrue(requestedRateAvailable(24,listOf(24..24),emptyList()))
    }
    @Test fun boundedZoom() {
        val points=zoomStops(0.57f,3.2f)
        assertTrue(points.first()==0.57f && points.last()==3.2f && 3f in points)
        assertTrue(zoomStops(1f,1f).isEmpty())
        assertTrue(zoomStops(Float.NaN,8f).isEmpty())
    }
    @Test fun shortCheckCannotPassAsEndurance() {
        val p=base.copy(mode="SOAK",seconds=60)
        assertFalse(cadenceOk(p,12000000,timing(List(360){it*33333L},30)))
        assertTrue(cadenceOk(p,60000000,timing(List(1800){it*33333L},30)))
    }
    @Test fun speedMustBeNative() {
        val p=base.copy(mode="RATE",seconds=6,requestedFps=120)
        assertFalse(cadenceOk(p,6000000,timing(List(180){it*33333L},120)))
        assertTrue(cadenceOk(p,6000000,timing(List(720){it*8333L},120)))
    }
    @Test fun baselineIsSpecificToCameraAndMode() {
        val hlg=base.copy(mode="HDR",dynamicRange="HLG10")
        val raw=base.copy(mode="RAW",height=3060)
        assertTrue(canStart(raw,emptyList()))
        assertFalse(canStart(hlg, listOf(ok.copy(requested=hlg))))
        assertFalse(canStart(hlg, listOf(ok.copy(requested=base.copy(cameraId="other")))))
        assertTrue(canStart(hlg,listOf(ok)))
        assertFalse(canStart(hlg.copy(height=2160),listOf(ok)))
    }
}
