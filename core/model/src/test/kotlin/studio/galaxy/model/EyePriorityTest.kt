package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test

class EyePriorityTest {
    @Test fun rearMarkersInvertTouchIncludingRotationAndLetterboxing(){
        for(turn in listOf(0,90,180,270)){
            val fit=fitVideo(1920,1080,turn,1080,2250)
            val marker=AfTarget(42,true,.25f,.75f).inView(turn,1f,fit,1080,2250)!!
            val point=sensorPoint(Touch(marker.x*1080,marker.y*2250,1080,2250),1920,1080,turn,4000,3000)!!
            assertNull(marker.face)
            assertTrue(marker.eye)
            assertEquals(1000f,point.first.toFloat(),1f)
            assertEquals(2062.5f,point.second.toFloat(),1f)
        }
        assertNull(AfTarget(null,false,.2f,.5f).inView(0,2f))
        assertEquals(.25f,AfTarget(null,false,.375f,.5f).inView(0,2f)!!.x,0f)
    }
    private val first=AfFace(42,89,AfPoint(53f,100f),500f,listOf(AfPoint(45f,92f),AfPoint(58f,92f)))
    private fun select(vararg faces:AfFace,previous:AfTarget?=null)=
        priorityTarget(faces.toList(),100,200,1,previous)

    @Test fun tapRetainsSubjectAcrossCompetitionAndShortOcclusion(){
        val a=first.copy(halfWidth=16f,halfHeight=20f)
        val b=a.copy(id=5,centre=AfPoint(72f,100f),score=99)
        assertEquals(a,tappedFace(listOf(b,a),60f,99f))
        assertNull(tappedFace(listOf(a),99f,105f))
        val choice=SubjectChoice()
        choice.select(a,0)
        assertEquals(listOf(a),choice.candidates(listOf(b,a),200))
        assertTrue(choice.candidates(listOf(b),500).isEmpty())
        assertEquals(listOf(a),choice.candidates(listOf(b,a),800))
        assertEquals(listOf(b),choice.candidates(listOf(b),1700))
        assertFalse(choice.active)
        val simple=a.copy(id=null,eyes=emptyList())
        choice.select(simple,1800)
        val nearby=simple.copy(centre=AfPoint(57f,95f))
        assertEquals(listOf(nearby),choice.candidates(listOf(b.copy(id=null),nearby),1900))
        choice.clear()
        assertFalse(choice.active)
    }

    @Test fun lockConfirmationRequiresFreshEvidenceForEachRequest(){
        assertEquals(LockReading.OFF,lockReading(null,1000,900,true))
        assertEquals(LockReading.REQUESTED,lockReading(800,1000,799,true))
        assertEquals(LockReading.CONFIRMED,lockReading(800,1000,900,true))
        assertEquals(LockReading.UNCONFIRMED,lockReading(800,3000,900,true))
        assertEquals(LockReading.UNCONFIRMED,lockReading(800,3000,2960,false))
        assertEquals("AE locked · AF unconfirmed",CameraLocks(LockReading.CONFIRMED,LockReading.UNCONFIRMED).text)
    }

    @Test fun pinnedMeteringCannotOutliveReleaseOrOverrideANewerTap(){
        val requests=MeteringRequests()
        val hold=requests.begin(true)
        assertTrue(requests.pinned)
        val tap=requests.begin(false)
        assertFalse(requests.current(hold))
        assertFalse(requests.pinned)
        assertTrue(requests.current(tap))
        val next=requests.begin(true)
        requests.reset()
        assertFalse(requests.current(next))
        assertFalse(requests.current(tap))
        assertFalse(requests.pinned)
    }

    @Test fun missingOrCroppedLandmarkNeverPretendsToBePreferredEye(){
        val lone=first.copy(eyes=listOf(AfPoint(58f,92f)))
        val selected=prioritySelection(listOf(lone),100,200,1,null,EyeSide.LEFT)!!
        assertTrue(selected.target.eye)
        assertEquals(EyeSide.AUTO,selected.eyeSide)
        val cropped=first.copy(eyes=listOf(AfPoint(45f,40f),AfPoint(58f,92f)))
        val fallback=prioritySelection(listOf(cropped),100,200,1,null,EyeSide.LEFT)!!
        assertEquals(EyeSide.RIGHT,fallback.eyeSide)
        assertEquals(.58f,fallback.target.x,.001f)
    }

    @Test fun preferNearestVisibleEyeAndStayOnSamePerson() {
        val eye=select(first)!!
        assertTrue(eye.eye)
        assertEquals(.45f,eye.x,0f)
        assertEquals(.46f,eye.y,0f)
        val newcomer=first.copy(id=7,area=1100f)
        assertEquals(7,select(newcomer,first)?.face)
        val moved=first.copy(eyes=listOf(AfPoint(41f,93f),AfPoint(52f,93f)))
        assertEquals(.41f,select(newcomer,moved,previous=eye)!!.x,0f)
    }
    @Test fun fallbackRequiresVisibleCredibleFaceAndNeverInventsEyes() {
        val simple=first.copy(id=null,eyes=emptyList())
        assertEquals(AfTarget(null,false,.53f,.5f),select(simple))
        assertFalse(select(first.copy(eyes=listOf(AfPoint(20f,20f))))!!.eye)
        assertNull(select(simple.copy(centre=AfPoint(53f,151f))))
        assertNull(select(simple.copy(score=49)))
        assertNull(select(simple.copy(area=0f)))
        assertNull(priorityTarget(listOf(first),0,100,0,null))
    }
    @Test fun manualWinsAndMovingTargetsAreRateLimited() {
        val gate=PriorityGate()
        val point=select(first)!!
        assertTrue(gate.request(point,10))
        assertFalse(gate.request(point.copy(x=.85f),910))
        assertFalse(gate.request(point.copy(x=.46f),1010))
        assertTrue(gate.request(point.copy(x=.85f),1100))
        gate.manual(1200)
        assertNull(gate.target)
        assertFalse(gate.request(point,5199))
        assertTrue(gate.request(point,5200))
        assertFalse(gate.lost(5799))
        assertTrue(gate.lost(5800))
        gate.clear()
        assertFalse(gate.lost(7000))
    }
    @Test fun simpleDetectorRetainsNearbyFaceUntilItExitsTheCrop(){
        val a=first.copy(id=null,eyes=emptyList())
        val b=a.copy(centre=AfPoint(85f,90f),area=1400f)
        val last=select(a)
        val near=a.copy(centre=AfPoint(55f,99f),score=61)
        assertEquals(.55f,select(b,near,previous=last)!!.x,.001f)
        assertEquals(.85f,select(b,near.copy(centre=AfPoint(55f,154f)),previous=last)!!.x,.001f)
        assertEquals(.85f,select(b,near.copy(score=30),previous=last)!!.x,.001f)
    }
    @Test fun cameraConfirmationOnlyAppliesToTheMeteredEye(){
        val gate=PriorityGate()
        val point=AfTarget(4,true,.4f,.5f)
        assertTrue(gate.request(point,0))
        assertTrue(point.covers(point.copy(x=.42f)))
        for(next in listOf(point.copy(face=5),point.copy(eye=false),point.copy(y=.58f))){
            assertFalse(gate.request(next,150))
            assertFalse(gate.target!!.covers(next))
        }
        assertTrue(gate.request(point.copy(y=.58f),1000))
    }
    @Test fun stationaryFaceGetsRefreshWithoutHuntingOnEachFrame(){
        val gate=PriorityGate()
        val point=select(first)!!
        assertTrue(gate.request(point,0))
        for(t in 150L..3450L step 150L)assertFalse(gate.request(point,t))
        assertFalse(gate.lost(3600))
        assertTrue(gate.request(point,3600))
    }
}
