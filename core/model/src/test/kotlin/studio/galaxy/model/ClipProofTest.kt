package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ClipProofTest {
    private val neutral=Cube.fixture(0)
    private val w=96
    private val h=54

    @Test fun appliesPrimaryBalanceOnceAndPreservesInput() {
        val source=IntArray(w*h){rgb(it%256,(it/8)%256,it%119)}
        val original=source.copyOf()
        val film=Film(contrast=23,warmth=-32,tint=12,saturation=44,fade=10)
        val cube=Cube.fixture(34)
        val expected=ClipColour(cube,.77f,film)
        val proof=clipProof(source,w,h,film,cube,.77f,1920,1080,0L)
        assertArrayEquals(original,source)
        assertArrayEquals(IntArray(source.size){expected.sample(source[it])},proof)
    }

    @Test fun opticsUseOriginalSceneAndOutputScale() {
        val center=w*(h/2)+w/2
        val source=IntArray(w*h){gray(if(it==center)255 else 0)}
        fun proof(film:Film,factor:Int=1)=clipProof(source,w,h,film,neutral,0f,w*factor,h*factor,0L)
        val bloom=proof(Film(bloom=100))
        assertEquals(gray(12),bloom[center+7])
        assertEquals(gray(12),bloom[center+3*w-3])
        assertEquals(gray(0),bloom[center+3])
        assertEquals(gray(255),bloom[center])
        val halo=proof(Film(halation=100))
        assertEquals(rgb(21,5,1),halo[center-7])
        assertEquals(gray(0),proof(Film(bloom=100),4)[center+7])
        // A darkened grade must still spread energy from the original white source.
        assertEquals(gray(84),proof(Film(bloom=100,contrast=-100))[center+7])
        source.fill(gray(200))
        val vignette=proof(Film(vignette=100))
        assertEquals(gray(200),vignette[center])
        assertEquals(vignette.first(),vignette.last())
        assertTrue(luma(vignette.first()) in 63..69)
    }

    @Test fun outputGrainIsStableInTimeAndScalesWithExportResolution() {
        val pixels=IntArray(w*h){gray(128)}
        fun proof(size:Int,scale:Int,us:Long=0L)=clipProof(pixels,w,h,Film(grain=100,grainSize=size),
            neutral,0f,w*scale,h*scale,us)
        val full=proof(1,1)
        assertArrayEquals(full,proof(1,1,999L))
        assertFalse(full.contentEquals(proof(1,1,33_333L)))
        assertArrayEquals(full,proof(4,4))
        val blocks=proof(4,1)
        for(i in 0..3)assertEquals(blocks[0],blocks[3*w+i])
        fun energy(values:IntArray)=values.sumOf{abs(luma(it)-128)}
        assertTrue(energy(proof(1,10))<energy(proof(4,10)))
        assertTrue(energy(proof(1,5))<energy(full))
    }

    @Test fun aCancelledScrubStopsDuringTheProof() {
        var polls=0
        assertThrows(java.util.concurrent.CancellationException::class.java){
            clipProof(IntArray(w*h),w,h,Film(),neutral,0f,w,h,0L){
                if(++polls==2)throw java.util.concurrent.CancellationException()
            }
        }
        assertEquals(2,polls)
    }
}
