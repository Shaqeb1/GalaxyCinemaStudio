package studio.galaxy.model

import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class CinemaTest {
    private val identity="""LUT_3D_SIZE 2
0 0 0
1 0 0
0 1 0
1 1 0
0 0 1
1 0 1
0 1 1
1 1 1"""
    @Test fun interpolation() {
        val lut=Cube.parse("TITLE \"Ramp\"\n# red first\n"+identity)
        assertArrayEquals(floatArrayOf(.3f,.7f,1f),lut.sample(.3f,.7f,1f),.00001f)
        assertArrayEquals(floatArrayOf(.7f,0f,.3f),Cube.fixture(1).sample(.3f,0f,.7f),.00001f)
    }
    @Test fun domains() {
        val lut=Cube.parse("DOMAIN_MIN -1 -1 -1\nDOMAIN_MAX 1 1 1\n"+identity)
        assertArrayEquals(floatArrayOf(.5f,0f,1f),lut.sample(0f,-2f,2f),.00001f)
    }
    @Test fun invalidCubes() {
        for(s in listOf("","LUT_3D_SIZE 100",identity+"\n0 0 0",identity.dropLast(1),
            identity.replace("1 1 1","1 1 NaN"),"DOMAIN_MAX 0 0 0\n"+identity,
            "LUT_1D_SIZE 2\n"+identity,"a".repeat(2_000_001))) assertTrue(runCatching { Cube.parse(s) }.isFailure)
    }
    @Test fun sourceAndOverlay() {
        val input=IntArray(256*8){gray(it%256)}
        val copy=input.clone()
        val s=Signal(256,8,input)
        assertEquals(13*8,s.hot);assertEquals(0,s.edges)
        assertTrue(s.histogram.all{it==8});assertEquals(input.size,s.wave.sum())
        assertFalse(input.contentEquals(s.overlay(input,true,true)))
        assertArrayEquals(copy,input);assertArrayEquals(input,s.overlay(input,false,false))
    }
    @Test fun edges() {
        val input=IntArray(16*8){gray(if(it%16<8)0 else 255)}
        assertEquals(12,Signal(16,8,input).edges)
        assertEquals(0,Signal(16,8,IntArray(128)).edges)
    }
    @Test fun hlg() {
        assertEquals(0.0,hlgPreview(0.0),1e-6);assertEquals(1.0,hlgPreview(1.0),1e-6)
        assertEquals(0.59479,hlgPreview(.5),.001)
        assertTrue((0..1023).map{hlgPreview(it/1023.0)}.zipWithNext().all{it.first<it.second})
    }
    @Test fun motion() {
        val random=java.util.Random(37)
        val a=IntArray(64*48){random.nextInt(256)}
        val b=IntArray(a.size){a[(it+128-3+a.size)%a.size]}
        val shift=estimateShift(a,b,64,48)
        assertEquals(3,shift.x);assertEquals(-2,shift.y);assertEquals(0.0,shift.error,0.0)
        assertEquals(0.0,frameDifference(a,a),0.0);assertTrue(frameDifference(a,b)>0)
        assertEquals(0.0,estimateShift(IntArray(1024),IntArray(1024),32,32).margin,0.0)
    }
    @Test fun rawPlanes() {
        for(order in listOf(ByteOrder.LITTLE_ENDIAN,ByteOrder.BIG_ENDIAN)) {
            val raw=RawPlane.decode(RawPlane.fixture(order))
            assertEquals(8192,raw.samples.size)
            val preview=raw.preview()
            assertEquals(gray(0),preview[0]);assertEquals(rgb(255,0,0),preview[16])
            assertEquals(gray(128),preview[32]);assertEquals(gray(255),preview[48])
        }
    }
    @Test fun rejectTruncatedRaw() {
        val bytes=RawPlane.fixture()
        for(n in listOf(4,50,bytes.size-1)) assertTrue(runCatching {RawPlane.decode(bytes.copyOf(n))}.isFailure)
    }
}
