package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class PortraitSegmentationTest {
    @Test fun portraitProxyHasConsistentScale(){
        assertEquals(480 to 360,portraitSize(1280,960))
        assertEquals(480 to 360,portraitSize(4096,3072))
        assertEquals(360 to 480,portraitSize(3072,4096))
        assertEquals(160 to 113,portraitSize(161,113))
    }

    @Test fun guidedUpsamplingPreservesStrandsAcrossProxyBoundary(){
        val guide=intArrayOf(gray(15),gray(238),gray(15),gray(238))
        val field=PortraitField(2,2,floatArrayOf(0f,1f,0f,1f),IntArray(4){gray(160)})
        val composite=PortraitComposite(field,guide,8,4)
        val row=IntArray(8){gray(if(it<=4)15 else 238)}
        composite.apply(1,row)
        assertEquals(gray(15),row.first())
        assertTrue(luma(row[4])<30)
        assertTrue(luma(row[5]) in 159..162)
        assertEquals(gray(160),row.last())
    }

    private fun scene()=IntArray(160*160){
        val x=it%160
        val y=it/160
        if(x in 53..107 && y in 36..110 || x in 43..60 && y in 66..71)gray(36)
        else gray(if((x+y)%2==0)165 else 255)
    }

    @Test fun faceCoreAndHairStaySharpAndBackdropIsDiffused(){
        val source=scene()
        val mask=portraitField(source,160,160,80f,70f,22f,1f)!!
        assertTrue(mask.alpha[70*160+80]<.01f)
        assertTrue(mask.alpha[69*160+49]<.1f)
        assertTrue(mask.alpha[60*160+42]>.85f)
        assertTrue(luma(mask.background[15*160+15]) in 213..221)
        val row=source.copyOfRange(69*160,70*160)
        PortraitComposite(mask,source,160,160).apply(69,row)
        assertEquals(gray(36),row[80])
        assertTrue(luma(row[15]) in 213..221)
    }

    @Test fun wideSleevesCanReachBeyondTheFaceWithoutIncludingTheBackdrop(){
        val pixels=IntArray(240*200){
            val x=it%240
            val y=it/240
            if(x in 95..145 && y in 22..90 || y>=86 && x in 31..209)gray(35) else gray(214)
        }
        val mask=portraitField(pixels,240,200,120f,50f,20f,1f)!!
        assertTrue(mask.alpha[174*240+34]<.1f)
        assertTrue(mask.alpha[174*240+23]>.9f)
        assertTrue(mask.alpha[50*240+34]>.9f)
    }

    @Test fun cancellingSegmentationDoesNotModifyTheSource(){
        val source=scene()
        assertThrows(CancellationException::class.java){
            portraitField(source,160,160,80f,70f,22f,1f){throw CancellationException()}
        }
        assertArrayEquals(scene(),source)
    }
}
