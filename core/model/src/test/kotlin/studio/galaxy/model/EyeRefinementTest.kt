package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test

class EyeRefinementTest {
    private val pair=EyePair(AfPoint(43f,39f),AfPoint(81f,41f))
    private val face=AfFace(7,92,AfPoint(60f,52f),7200f,emptyList(),40f,45f)
    @Test fun refinementRequiresContrastInBothPatches(){
        val pixels=IntArray(120*100){0xffa0a0a0.toInt()}
        fun refine(confidence:Float=.9f)=refineEyes(pixels,120,100,AfPoint(60f,40f),40f,confidence)
        assertNull(refine())
        pixels[39*120+43]=0xff101010.toInt()
        assertNull(refine())
        pixels[41*120+81]=0xff101010.toInt()
        assertEquals(pair,refine())
        assertEquals(pair,refine(.517f))
        assertNull(refine(.49f))
        assertNull(refine(.35f))
        assertNull(refineEyes(pixels,120,100,AfPoint(5f,40f),40f,.9f))
    }
    @Test fun requireUniqueAgreementsInBothDirections(){
        val different=pair.map{it.copy(y=it.y+60f)}
        assertEquals(listOf(pair),consistentEyes(listOf(pair),listOf(pair,different)))
        assertTrue(consistentEyes(listOf(pair,pair),listOf(pair)).isEmpty())
        assertTrue(consistentEyes(listOf(pair),listOf(pair,pair)).isEmpty())
        assertEquals(2,consistentEyes(listOf(pair,different),listOf(different,pair)).size)
    }
    @Test fun acceptsStablePairButRejectsStaleOrAbruptChanges(){
        val history=EyeHistory()
        history.offer(listOf(pair),100)
        assertTrue(history.current(200).isEmpty())
        history.offer(listOf(pair),400)
        assertEquals(listOf(pair),history.current(600))
        assertTrue(history.current(851).isEmpty())
        history.offer(listOf(pair.map{it.copy(x=it.x+30f)}),920)
        assertTrue(history.current(930).isEmpty())
        history.offer(listOf(pair),2000)
        assertTrue(history.current(2010).isEmpty())
    }
    @Test fun supplementOnlyUniqueFaceAndPreferCameraEyes(){
        val overlapping=face.copy(id=8)
        val native=face.copy(eyes=listOf(AfPoint(45f,37f)))
        assertEquals(listOf(native),supplementEyes(listOf(native),listOf(pair)))
        val both=listOf(face,overlapping)
        assertEquals(both,supplementEyes(both,listOf(pair)))
        val refined=supplementEyes(listOf(face),listOf(pair))
        val right=prioritySelection(refined,120,100,0,null,EyeSide.RIGHT)!!
        assertTrue(right.estimated && right.target.eye)
        assertFalse(right.target.covers(right.target.copy(estimated=false)))
        assertEquals(81f/120,right.target.x,.0001f)
        assertEquals(EyeSide.RIGHT,right.eyeSide)
    }
}
