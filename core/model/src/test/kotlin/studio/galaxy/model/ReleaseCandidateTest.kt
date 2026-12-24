package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*

class ReleaseCandidateTest{
    @Test fun soundCopiesAndQuickVideoRequireBothTrackEndpoints(){
        fun checkTrack(start:Long,end:Long)=buildJsonObject{
            put("firstAudioMinusVideoPtsUs",start)
            put("lastAudioMinusVideoPtsUs",end)
        }.audioEndpointsAligned()
        assertTrue(checkTrack(-20_000,34_000))
        assertFalse(checkTrack(-100_000,0))
        assertFalse(checkTrack(0,100_000))
        assertFalse(checkTrack(Long.MIN_VALUE,0))
        assertFalse(buildJsonObject{put("firstAudioMinusVideoPtsUs",0)}.audioEndpointsAligned())
    }
    @Test fun onlyArmedVideoCanShowRecordingOnStart(){
        for(phase in QuickVideoPhase.entries){
            val expected=if(phase==QuickVideoPhase.STARTING)QuickVideoPhase.RECORDING else phase
            assertEquals(expected,phase.onRecorderStart())
        }
    }
    @Test fun styledSummaryCannotMaskARecordingFailure(){
        for(summary in listOf(null,"1920 × 1080 · 30 fps")){
            val failed=quickVideoResult(null,true,false,summary,12,true)
            assertFalse(failed.autoReview)
            assertTrue(failed.message.contains("cadence"))
            val badCrop=quickVideoResult(null,false,false,summary,12,true)
            assertFalse(badCrop.autoReview)
            assertTrue(badCrop.message.contains("crop"))
            assertFalse(quickVideoResult("Thermal stop",true,true,summary,12,true).autoReview)
            val ok=quickVideoResult(null,true,true,summary,12,true)
            assertTrue(ok.autoReview)
            assertTrue(ok.message.contains(summary?:"Audio track"))
        }
    }
    @Test fun timeLapseUsesSourceFrameForGrainAndRetimesPresentationOnly(){
        for(speed in listOf(1,2,5,10,30,60)){
            val clock=IntervalClock(30,speed)
            val pairs=mutableListOf<Pair<Long,Long>>()
            for(i in 0..speed*2)clock.encodeFrame(i*1_000_000_000L/30){pts,source->pairs+=pts to source}
            assertEquals((0L..2L).map{it*1_000_000_000L/30 to it*speed*1_000_000_000L/30},pairs)
        }
    }
    private val hd=Candidate("0",1920,1080,status=Evidence.ADVERTISED)
    private val camera=buildJsonObject{put("id","0");put("publicId",true);put("facing","Rear")}
    private val file=buildJsonObject{put("baselinePass",true);put("colorPass",true);put("audioTrack",false);put("durationUs",12_000_000L)}
    private fun report(c:Candidate=hd)=Report(scannedUtc="scan",device=JsonObject(emptyMap()),cameras=listOf(camera),encoders=emptyList(),candidates=listOf(c))
    @Test fun quickTakeIsOnlyConfigured(){
        val r=report()
        assertEquals(Evidence.CONFIGURED,r.standardTrial("0","now",file)?.status)
        assertNull(r.standardTrial("1","now",file))
        assertNull(r.standardTrial("0","now",JsonObject(file+("durationUs" to JsonPrimitive(11999999)))))
        for(k in listOf("colorPass","baselinePass","audioTrack")){
            assertNull(r.standardTrial("0","now",JsonObject(file-k)))
            assertNull(r.standardTrial("0","now",JsonObject(file+(k to JsonPrimitive(k=="audioTrack")))))
        }
        assertNull(report(hd.copy(status=Evidence.UNTESTED)).standardTrial("0","now",file))
    }
    @Test fun quickProfilesRequireExactLatestPass(){
        for(p in listOf(hd.copy(mode="HDR",dynamicRange="HLG10"),hd.copy(mode="FAST",requestedFps=120),hd.copy(width=3840,height=2160))){
            val r=report(p)
            val t=Trial(p,false,"now",Evidence.CONFIGURED,JsonObject(file+("passed" to JsonPrimitive(true))))
            assertTrue(quickOptions(r,"0").isEmpty())
            assertEquals(listOf(p),quickOptions(r.copy(trials=listOf(t)),"0"))
            assertTrue(quickOptions(r.copy(trials=listOf(t,t.copy(failure="bad"))),"0").isEmpty())
            assertTrue(quickOptions(r.copy(trials=listOf(t)),"1").isEmpty())
        }
    }
    @Test fun independentHueAndWheelsPersist(){
        val g=Grade().set(10,35).select(2).set(11,60).wheel(1,-38,16).knot(2,33)
        assertEquals(35,g.select(0).levels[10])
        assertEquals(60,g.select(0).select(2).levels[11])
        assertEquals(g,g.select(4).select(2))
        val r=Recipe("0",look=33,film=Film(grade=g,grainSize=3))
        assertEquals(r,importRecipe(exportRecipe(r)))
        assertTrue(Cube.fixture(33).graded(g).data.all{it in 0f..1f})
        assertEquals(1,importRecipe("""{"schema":1,"settings":{"lens":"0"}}""").film.grainSize)
    }
    @Test fun recipesDoNotRestoreLiveLocks(){
        val r=Recipe("0",dials=Dials(facePriority=true,aeLock=true,wbLock=true))
        assertEquals(Dials(),importRecipe(exportRecipe(r)).dials)
        assertTrue(runCatching{Grade(knots=listOf(1))}.isFailure)
        assertTrue(runCatching{Film(grainSize=100)}.isFailure)
        assertTrue(runCatching{PrintSettings(quality=1)}.isFailure)
    }
    @Test fun allPhotoStylesRenderBoundedRows(){
        val row=SdrRows(17,15){y,c->for(x in c.indices)c[x]=rgb(x*15,y*15,90)}
        for(t in listOf("Natural","Portrait","Detail","Silver","Night")){
            var n=0
            printPhoto(row,photoStyle(t).copy(fringe=-1f,autoWhite=true)){_,line->
                assertEquals(17,line.size);assertTrue(line.all{it ushr 24==255});n++
            }
            assertEquals(15,n)
        }
    }
    @Test fun autoNeutralDoesNotTintSaturatedScene(){
        val e=estimateScene(SdrRows(15,15){_,row->row.fill(rgb(255,5,5))})
        assertEquals(1f,e.red,0f);assertEquals(1f,e.blue,0f);assertTrue(e.gain in .5f..2f)
    }
    @Test fun adaptiveExposureIsBounded(){
        val dark=estimateScene(SdrRows(16,16){_,row->row.fill(gray(20))})
        val bright=estimateScene(SdrRows(16,16){_,row->row.fill(gray(230))})
        assertTrue(dark.gain>bright.gain)
        assertTrue(dark.shadows>bright.shadows)
    }
    @Test fun historyCoalescesAndDiscardsRedoBranch(){
        val h=History(0)
        h.set(1,"ev",0);h.set(2,"ev",10);h.set(3,"wb",20)
        assertEquals(2,h.undo());assertEquals(0,h.undo());assertEquals(2,h.redo())
        h.set(4,"wb",40);assertFalse(h.canRedo);assertEquals(2,h.undo())
        for(n in 1..80)h.set(n,"",n.toLong())
        repeat(40){h.undo()};assertFalse(h.canUndo)
    }
    @Test fun motionKeepsCornersWithinFrame(){
        val times=LongArray(61){it*33333333L}
        val data=Array(3){k->DoubleArray(61){i->kotlin.math.sin(i*.41+k)*.18}}
        for(o in listOf(0,90,180,270))for(mode in 1..3){
            val path=motionPath(times,data,LongArray(61){15000000L},o,.65f,mode)
            assertEquals(1,path.map{it.crop}.distinct().size)
            for(p in path){
                val a=Math.toRadians(p.angle.toDouble())
                for(u in listOf(-1f,1f))for(v in listOf(-1f,1f)){
                    val x=u+p.shear*v
                    val tx=x*kotlin.math.cos(a)-v*kotlin.math.sin(a)*9/16+2*p.dx
                    val ty=v*kotlin.math.cos(a)+x*kotlin.math.sin(a)*16/9+2*p.dy
                    assertTrue(kotlin.math.abs(tx)<=p.crop && kotlin.math.abs(ty)<=p.crop)
                }
            }
        }
    }
    @Test fun motionGapRejected(){
        assertTrue(runCatching{motionPath(longArrayOf(0,1,200000000),Array(3){DoubleArray(3)},LongArray(3),0,1f,2)}.isFailure)
    }
    @Test fun intervalHasNoDriftOrDuplicateFrames(){
        for(rate in listOf(24,30))for(speed in listOf(1,2,5,10,30,60)){
            val clock=IntervalClock(rate,speed)
            val pts=(0 until rate*60).mapNotNull{clock.select(it*1000000000L/rate)}
            assertEquals(rate*60/speed,pts.size)
            assertEquals(pts.size,clock.submitted)
            assertTrue(pts.zipWithNext().all{it.second>it.first})
        }
        val c=IntervalClock(30,10)
        assertEquals(0L,c.select(0))
        assertNull(c.select(1))
        assertEquals(33333333L,c.select(2000000000))
        assertNull(c.select(2000000001))
    }
    @Test fun storageAndTimelapse(){
        assertEquals(0L,availableSeconds(512L*1024*1024,20_000_000))
        assertEquals(10L,availableSeconds(512L*1024*1024+31250000,20_000_000))
        for(rate in listOf(15,24,30,60)){
            val c=Cut(start=5,end=95,speed=rate)
            assertEquals(c.count(1542),(0 until 1542).count{c.draw(it,1542)})
        }
    }
    @Test fun manualFallbackAndRestoration(){
        val s=LensSpec("0",4f,null,null,0f,-1..1,.5f,false,listOf(1),false,null,listOf(30))
        val r=Recipe("0",height=2160)
        assertEquals(Recipe("0"),restoreSetup(r,listOf(s)){false})
        assertEquals(r,restoreSetup(r,listOf(s)){true})
        assertNull(restoreSetup(r,emptyList()){true})
        assertNotNull(s.issue(r.copy(dials=Dials(flicker=1))))
        assertNotNull(s.issue(r.copy(dials=Dials(facePriority=true))))
    }
}
