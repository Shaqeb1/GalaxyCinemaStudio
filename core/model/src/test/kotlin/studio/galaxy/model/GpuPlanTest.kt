package studio.galaxy.model

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GpuPlanTest {
    private val empty=buildJsonObject {}
    private val rear=buildJsonObject {put("id","0");put("publicId",true);put("facing","Rear")}
    private val codec=buildJsonObject {
        put("mime","video/avc");put("hardware",true);put("surfaceInput",true)
        put("1920x1080@30",true);put("3840x2160@30",true)
    }
    private val video=Candidate("0",1920,1080,status=Evidence.ADVERTISED)
    private val base=Trial(video,false,"utc",Evidence.CONFIGURED,buildJsonObject {put("baselinePass",true)})
    private val report=Report(appVersion="0.6.0",scannedUtc="a",device=empty,cameras=listOf(rear),encoders=listOf(codec),
        candidates=listOf(video),trials=listOf(base,base.copy(requested=video.copy(width=3840,height=2160))))
    private val clean=GpuPlan("0",1080,Master.CLEAN)
    private fun pass(p:GpuPlan)=buildJsonObject {
        put("key",p.key);put("scanUtc","a");put("appVersion","0.6.0")
        put("seconds",p.seconds);put("complete",true);put("status","CONFIGURED")
    }
    @Test fun patternsNeverUnlockCamera() {
        val pattern=clean.copy(cameraId=null)
        assertNull(gpuGate(pattern,null,emptyList()))
        assertNotNull(gpuGate(clean.copy(master=Master.GRADED),report,listOf(pass(pattern))))
        assertNotNull(gpuGate(clean,null,emptyList()))
        assertTrue(runCatching{pattern.copy(seconds=300)}.isFailure)
    }
    @Test fun restrictSources() {
        assertNotNull(gpuGate(clean.copy(cameraId="5"),report,emptyList()))
        assertNotNull(gpuGate(clean,report.copy(cameras=listOf(JsonObject(rear+("facing" to JsonPrimitive("Front"))))),emptyList()))
        assertNotNull(gpuGate(clean,report.copy(trials=report.trials+base.copy(status=Evidence.FAILED)),emptyList()))
        assertNotNull(gpuGate(clean,report.copy(encoders=emptyList()),emptyList()))
        assertNull(gpuGate(clean,report,emptyList()))
        assertNull(gpuGate(clean.copy(master=Master.PREVIEW),report.copy(encoders=emptyList()),emptyList()))
    }
    @Test fun uhdNeedsSameLensPass() {
        val uhd=clean.copy(height=2160)
        assertNotNull(gpuGate(uhd,report,emptyList()))
        assertNotNull(gpuGate(uhd,report.copy(trials=listOf(base)),listOf(pass(clean))))
        assertNull(gpuGate(uhd,report,listOf(pass(clean))))
        assertNotNull(gpuGate(uhd.copy(master=Master.GRADED),report,listOf(pass(clean))))
        assertNull(gpuGate(uhd.copy(master=Master.GRADED),report,listOf(pass(clean),pass(uhd))))
    }
    @Test fun exactSettingsAndFailures() {
        val graded=clean.copy(master=Master.GRADED)
        val long=graded.copy(seconds=30)
        val history=listOf(pass(clean),pass(graded))
        assertNotNull(gpuGate(long,report,history.take(1)))
        assertNull(gpuGate(long,report,history))
        assertNotNull(gpuGate(long.copy(strength=50),report,history))
        assertNotNull(gpuGate(long.copy(look=1),report,history))
        assertNotNull(gpuGate(long,report.copy(scannedUtc="new"),history))
        assertNotNull(gpuGate(long,report,history+JsonObject(pass(graded)+("status" to JsonPrimitive("FAILED")))))
        assertNotNull(gpuGate(long,report,history+JsonObject(pass(graded)+("complete" to JsonPrimitive(false)))))
    }
    @Test fun routing() {
        assertEquals(0f,clean.outputStrength(false),0f)
        assertEquals(1f,clean.outputStrength(true),0f)
        val p=clean.copy(master=Master.GRADED,strength=75)
        assertEquals(.75f,p.outputStrength(false),0f)
        assertEquals(.75f,p.outputStrength(true),0f)
        assertEquals("NONE",clean.candidate().effects)
        assertNotEquals(clean.key,p.key)
        assertTrue(runCatching{clean.copy(height=720)}.isFailure)
        assertTrue(runCatching{clean.copy(strength=0)}.isFailure)
    }
    @Test fun timestampsPreserveGaps() {
        val c=FrameClock()
        val origin=1_000_000_000L
        assertEquals(0L,c.accept(origin))
        assertNull(c.accept(origin-1))
        assertNull(c.accept(origin+999))
        assertEquals(33_333_333L,c.accept(origin+33_333_333L))
        assertEquals(100_000_000L,c.accept(origin+100_000_000L))
        assertEquals(1,c.longGaps);assertEquals(2,c.rejected);assertEquals(3,c.frames)
    }
    @Test fun shortClockAndStorage() {
        val c=FrameClock()
        repeat(901){c.accept(900000000000L+it*1_000_000_000L/30)}
        assertEquals(30_000_000_000L,c.elapsedNs)
        assertEquals(0,c.longGaps);assertEquals(0,c.rejected)
        assertEquals(clean.reserve+93_750_000L,clean.copy(seconds=30).requiredBytes)
        for(h in listOf(1080,2160)) for(t in listOf(60,300,900,1800))
            assertTrue(runCatching{clean.copy(height=h,seconds=t)}.isFailure)
    }
    @Test fun landscapeAndPortrait() {
        assertEquals(Fit(0,0,1080,1920),fitVideo(1920,1080,90,1080,1920))
        assertEquals(Fit(0,180,1080,1920),fitVideo(1920,1080,270,1080,2280))
        assertEquals(Fit(240,0,1920,1080),fitVideo(1920,1080,0,2400,1080))
        for(angle in 0..270 step 90){
            val m=viewRotation(angle)
            assertEquals(1f,m[0]*m[3]-m[1]*m[2],0f)
        }
        assertTrue(runCatching{viewRotation(45)}.isFailure)
    }
    @Test fun stopsBeforeRunningOutOfSpace() {
        assertNull(gpuSafety(2,clean.requiredBytes,clean,true))
        assertNotNull(gpuSafety(3,Long.MAX_VALUE,clean,true))
        assertNotNull(gpuSafety(2,clean.requiredBytes-1,clean,true))
        assertNotNull(gpuSafety(1,clean.reserve/2-1,clean,false))
        assertNull(gpuSafety(2,0,clean.copy(master=Master.PREVIEW),false))
    }
    @Test fun fileEvidence() {
        val track=buildJsonObject {
            put("baselinePass",true);put("audioTrack",false);put("mime","video/avc")
            put("frames",360);put("rotation-degrees",90)
        }
        fun checkFile(t:JsonObject=track,p:GpuPlan=clean,angle:Int=90,n:Int=360,rejected:Int=0,failures:Int=0,chart:JsonObject?=null)=
            gpuFileFailure(t,p,angle,360,n,rejected,failures,chart)
        assertNull(checkFile())
        assertNotNull(checkFile(angle=270))
        assertNotNull(checkFile(n=359))
        assertNotNull(checkFile(rejected=1))
        assertNotNull(checkFile(failures=1))
        assertNotNull(checkFile(JsonObject(track+("audioTrack" to JsonPrimitive(true)))))
        assertNotNull(checkFile(JsonObject(track- "audioTrack")))
        assertNotNull(checkFile(JsonObject(track+("baselinePass" to JsonPrimitive(false)))))
        assertNotNull(checkFile(p=clean.copy(cameraId=null)))
        assertNull(checkFile(p=clean.copy(cameraId=null),chart=buildJsonObject{put("passed",true)}))
    }
    @Test fun chartReference() {
        assertEquals(rgb(192,64,32),patternColor(1,1,0f))
        assertEquals(rgb(32,64,192),patternColor(1,1,1f))
        assertEquals(rgb(112,64,112),patternColor(1,1,.5f))
        assertEquals(0,maxChannelError(gray(128),patternColor(4,2,0f)))
        assertTrue(maxChannelError(0xffff00ff.toInt(),patternColor(4,2,1f))>100)
    }
}
