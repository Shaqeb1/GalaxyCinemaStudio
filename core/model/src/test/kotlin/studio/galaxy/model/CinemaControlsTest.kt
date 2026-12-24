package studio.galaxy.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CinemaControlsTest {
    private val spec=LensSpec("0",5.4f,25..3200,85000L..100000000L,10f,-20..20,.1f,
        true,listOf(1,2,3,5,6),true,2500..8500,listOf(30,24))
    private val r=Recipe("0")
    private val manual=Dials(manual=true,iso=400,exposureNs=10_000_000)
    private val reference=Observed(400,10000000,2f,0,0,0,1,false,true,null)
    private val valid=buildJsonObject{put("baselinePass",true)}
    private val rear=buildJsonObject{put("id","0");put("publicId",true);put("facing","Rear")}
    private val encoder=buildJsonObject {
        put("mime","video/avc");put("hardware",true);put("surfaceInput",true)
        put("1920x1080@30",true);put("1920x1080@24",true);put("3840x2160@30",true)
    }
    private val base=Trial(Candidate("0",1920,1080),false,"utc",Evidence.CONFIGURED,valid)
    private val rate=base.copy(requested=base.requested.copy(mode="RATE",requestedFps=24))
    private val report=Report(scannedUtc="a",device=valid,cameras=listOf(rear),encoders=listOf(encoder),
        candidates=emptyList(),trials=listOf(base,rate))
    private fun pass(plan:GpuPlan,seconds:Int=12)=buildJsonObject {
        put("key",plan.key);put("scanUtc","a");put("appVersion",report.appVersion)
        put("status","CONFIGURED");put("complete",true);put("seconds",seconds)
    }

    @Test fun shutterConversion() {
        assertEquals(16666667L,shutterTime(30,180f))
        assertEquals(20833333L,shutterTime(24,180f))
        assertEquals(360.0,shutterAngle(30,frameNs(30)),.0001)
        assertTrue(runCatching{shutterTime(30,361f)}.isFailure)
    }
    @Test fun retainedAngle() {
        val a=r.copy(dials=manual)
        val b=a.atRate(24)
        assertEquals(12500000,b.dials.exposureNs)
        assertEquals(a.dials.exposureNs,b.atRate(30).dials.exposureNs)
        assertEquals(manual.iso,b.dials.iso)
    }
    @Test fun manualLimits() {
        assertNull(spec.issue(r.copy(dials=manual)))
        for(wrong in listOf(manual.copy(iso=3201),manual.copy(iso=0),manual.copy(exposureNs=84000),
            manual.copy(exposureNs=34_000_000L),manual.copy(ev=-1),manual.copy(aeLock=true))) {
            assertNotNull(spec.issue(r.copy(dials=wrong)))
        }
        assertNull(spec.issue(r.atRate(24).copy(dials=manual.copy(exposureNs=34_000_000L))))
    }
    @Test fun manualCapabilities() {
        assertNull(spec.copy(isoRange=null,exposure=null).issue(r))
        assertNotNull(spec.copy(isoRange=null).issue(r.copy(dials=manual)))
        assertNotNull(spec.copy(id="2").issue(r))
        assertNotNull(spec.copy(rates=listOf(30)).issue(r.atRate(24)))
    }
    @Test fun fixedFocus() {
        val fixed=spec.copy(maxFocus=0f)
        assertNull(fixed.issue(r))
        assertNotNull(fixed.issue(r.copy(dials=Dials(focus=0f))))
        assertNull(spec.issue(r.copy(dials=Dials(focus=0f))))
        assertNotNull(spec.issue(r.copy(dials=Dials(focus=Float.NaN))))
        assertNotNull(spec.issue(r.copy(dials=Dials(focus=11f))))
    }
    @Test fun whiteBalanceModes() {
        val temp=r.copy(dials=Dials(kelvin=5400,wbMode=0))
        assertNull(spec.issue(temp))
        assertNotNull(spec.copy(kelvin=null).issue(temp))
        assertNotNull(spec.issue(temp.copy(dials=temp.dials.copy(wbLock=true))))
        assertNotNull(spec.issue(temp.copy(dials=temp.dials.copy(kelvin=1000))))
        assertNotNull(spec.issue(r.copy(dials=Dials(wbMode=0))))
        assertNotNull(spec.issue(r.copy(dials=Dials(wbMode=8))))
        assertNull(spec.issue(r.copy(dials=Dials(wbMode=5))))
    }
    @Test fun compensationAndLocks() {
        assertNotNull(spec.issue(r.copy(dials=Dials(ev=21))))
        assertNull(spec.issue(r.copy(dials=Dials(ev=-20))))
        assertNotNull(spec.copy(wbLock=false).issue(r.copy(dials=Dials(wbLock=true))))
        assertNotNull(spec.copy(aeLock=false).issue(r.copy(dials=Dials(aeLock=true))))
    }
    @Test fun presetsRoundTrip() {
        val v=r.copy(dials=Dials(aeLock=true,wbLock=true,focus=4f),matte=2,strength=33).storable()
        assertFalse(v.dials.wbLock);assertFalse(v.dials.aeLock)
        assertEquals(v,Json.decodeFromString<Recipe>(Json.encodeToString(v)))
        assertTrue(runCatching{r.copy(height=2160,fps=24)}.isFailure)
    }
    @Test fun readbacks() {
        assertNull(reference.mismatch(manual.copy(focus=2f)))
        assertNotNull(reference.copy(iso=null).mismatch(manual))
        assertNotNull(reference.copy(timeNs=12000000).mismatch(manual))
        assertNotNull(reference.copy(af=4).mismatch(manual.copy(focus=2f)))
        assertNotNull(reference.mismatch(manual.copy(wbMode=0,kelvin=4000)))
    }
    @Test fun gatedRates() {
        val plan=r.atRate(24).plan()
        assertEquals(24,plan.candidate().requestedFps)
        assertNull(gpuGate(plan,report,emptyList()))
        assertNotNull(gpuGate(plan,report.copy(trials=listOf(base)),emptyList()))
        assertNotNull(gpuGate(plan,report.copy(trials=report.trials+rate.copy(status=Evidence.FAILED)),emptyList()))
        assertNotNull(gpuGate(plan,report.copy(encoders=listOf(JsonObject(encoder-"1920x1080@24"))),emptyList()))
        assertTrue(runCatching{plan.copy(fps=60)}.isFailure)
    }
    @Test fun evidenceIsSeparatedByRateAndDuration() {
        val plan=r.atRate(24).copy(look=3).plan()
        val baked=plan.copy(master=Master.GRADED)
        assertNotNull(gpuGate(baked,report,listOf(pass(r.plan()))))
        assertNotNull(gpuGate(baked,report,listOf(pass(plan,4))))
        assertNull(gpuGate(baked,report,listOf(pass(plan))))
        assertEquals(0f,plan.outputStrength(false),0f)
        assertEquals(.65f,baked.outputStrength(false),.0001f)
    }
    @Test fun neutralBypassesBothSurfaces() {
        assertEquals(0f,r.plan().outputStrength(true),0f)
        assertEquals(0f,r.plan().outputStrength(false),0f)
        assertTrue(runCatching{r.copy(baked=true)}.isFailure)
    }
    @Test fun frameRateAwarePressure() {
        val s=LoadSample(0,null,2000000000,0,4000,24.0,0,0)
        assertFalse(TakeSafety(r.atRate(24).plan()).sample(s).reduced)
        assertTrue(TakeSafety(r.plan()).sample(s).reduced)
    }
    @Test fun operatorBudgetPersistsAfterStartup() {
        val p=r.plan()
        val low=LoadSample(0,null,p.reserve+1,0,19000,30.0,1,0)
        assertEquals("Low storage forecast",TakeSafety(p,true).sample(low).notice)
    }
    @Test fun mattePreservesAspect() {
        assertEquals(0f to 0f,matteLimits(0,1080,1920))
        for((w,h) in listOf(1920 to 1080,1080 to 1920))for((i,ratio) in listOf(1 to 2.39f,2 to 1.85f,3 to 1f)) {
            val (x,y)=matteLimits(i,w,h)
            assertEquals(ratio,x*w/(y*h),.00001f)
            assertEquals(.5f,maxOf(x,y),.00001f)
        }
    }
    @Test fun scopeUsesLumaAndHorizontalPosition() {
        val pixels=byteArrayOf(0,0,0,-1,-1,-1,-1,-1)
        val scope=lumaScope(pixels,2,1)
        assertEquals(1,scope.bins[0]);assertEquals(1,scope.bins[63])
        assertEquals(1,scope.density[63*64]);assertEquals(1,scope.density[32])
        assertEquals(2,scope.density.sum())
        assertTrue(runCatching{lumaScope(pixels)}.isFailure)
    }
    @Test fun scopeTotals() {
        val scope=lumaScope(ByteArray(128*72*4){it.toByte()})
        assertEquals(9216,scope.bins.sum())
        assertEquals(9216,scope.density.sum())
    }
}
