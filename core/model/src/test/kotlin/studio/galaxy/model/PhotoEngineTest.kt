package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.*
import kotlin.math.abs

class PhotoEngineTest {
    private val unit=floatArrayOf(1f,0f,0f,0f,1f,0f,0f,0f,1f)
    private val one=FloatArray(4){1f}
    private val flat=PrintSettings(smooth=0f,detail=0f,shoulder=0f)
    private fun print(src:LinearRows,s:PrintSettings=flat,step:Int=1,lut:Cube?=null):List<IntArray>{
        val out=mutableListOf<IntArray>()
        printPhoto(src,s,lut,step){i,row->assertEquals(out.size,i);out+=row.copyOf()}
        return out
    }
    private fun row(vararg p:Int)=SdrRows(p.size,1){_,line->p.copyInto(line)}
    @Test fun allSdrCodesRoundTrip(){
        val ramp=IntArray(256){rgb(it,255-it,(it*73)%256)}
        assertArrayEquals(ramp,print(row(*ramp)).single())
    }
    @Test fun inputEndianAndEdges(){
        for(order in listOf(ByteOrder.BIG_ENDIAN,ByteOrder.LITTLE_ENDIAN)){
            val bytes=RawPlane.fixture(order)
            val out=print(SensorRows(ByteBuffer.wrap(bytes),one,unit))
            assertEquals(64,out.size)
            for(line in out){
                assertEquals(gray(0),line.first())
                assertEquals(rgb(255,0,0),line[47])
                assertEquals(gray(188),line[80])
                assertEquals(gray(255),line.last())
            }
            assertArrayEquals(RawPlane.fixture(order),bytes)
        }
    }
    @Test fun bayerPatternsAndTransform(){
        for(pattern in listOf("0112","2110","1021","1201")){
            val bytes=RawPlane.fixture()
            val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(33422,b.getShort(8+2+10*12).toInt() and 65535)
            pattern.forEachIndexed{i,v->b.put(8+2+10*12+8+i,v.digitToInt().toByte())}
            b.position(8+2+14*12+4)
            repeat(64){y->repeat(128){x->
                b.putShort((if(pattern[(y%2)*2+x%2]=='0')2080 else 64).toShort())
            }}
            val matrix=floatArrayOf(0f,0f,1f,0f,1f,0f,1f,0f,0f)
            val out=print(SensorRows(ByteBuffer.wrap(bytes),floatArrayOf(2f,1f,1f,1f),matrix))
            for(line in out)assertTrue(line.all{it==rgb(0,0,255)})
        }
    }
    @Test fun invalidBayerAndMatrix(){
        val bytes=RawPlane.fixture()
        val broken=bytes.copyOf().apply{this[8+2+10*12+8]=1}
        assertThrows(IllegalArgumentException::class.java){SensorRows(ByteBuffer.wrap(broken),one,unit)}
        assertThrows(IllegalArgumentException::class.java){SensorRows(ByteBuffer.wrap(bytes),one,FloatArray(9))}
        assertThrows(IllegalArgumentException::class.java){SensorRows(ByteBuffer.wrap(bytes),floatArrayOf(Float.NaN,1f,1f,1f),unit)}
        assertThrows(IllegalArgumentException::class.java){SensorRows(ByteBuffer.wrap(bytes.copyOf(bytes.size-1)),one,unit)}
    }
    @Test fun oddWidthPreviewPreservesCrop(){
        val src=SdrRows(13,9){y,l->for(i in l.indices)l[i]=rgb(i,y,5)}
        val full=print(src,PrintSettings())
        val sampled=print(src,PrintSettings(),4)
        assertEquals(3,sampled.size)
        assertEquals(4,sampled[0].size)
        for(y in sampled.indices)for(x in sampled[y].indices)assertEquals(full[y*4][x*4],sampled[y][x])
    }
    @Test fun lutInterpolationAndStrength(){
        val swap=Cube.fixture(1)
        val src=row(rgb(99,23,205),rgb(255,0,0))
        assertArrayEquals(intArrayOf(rgb(205,23,99),rgb(0,0,255)),print(src,flat.copy(look=4,strength=100),lut=swap).single())
        assertEquals(rgb(152,23,152),print(src,flat.copy(look=4,strength=50),lut=swap).single()[0])
        assertThrows(IllegalArgumentException::class.java){print(src,flat.copy(look=4))}
    }
    @Test fun shoulderAndEv(){
        val src=row(*IntArray(256){gray(it)})
        val v=print(src,flat.copy(shoulder=1f,ev=1f)).first().map{luma(it)}
        assertTrue(v.zipWithNext().all{it.second>=it.first})
        assertTrue(v[100]>120 && v[255]<255 && v[0]==0)
        assertThrows(IllegalArgumentException::class.java){PrintSettings(ev=Float.NaN)}
        assertThrows(IllegalArgumentException::class.java){PrintSettings(detail=-.1f)}
    }
    @Test fun chromaSmoothingKeepsNeutralEdge(){
        val src=row(gray(0),gray(110),rgb(129,104,100),gray(110),gray(255))
        val out=print(src,flat.copy(smooth=1f)).single()
        assertTrue(abs(luma(out[2])-luma(rgb(129,104,100)))<=2)
        assertTrue((out[2] shr 16 and 255)<129)
        assertTrue(luma(out.last())>=254)
    }
    @Test fun captureRequiresEvidenceAndMatchingTimestamps(){
        val p=Candidate("2",4000,3000,mode="RAW")
        val obs=buildJsonObject{put("passed",true);put("timestampMatch",true);put("dngVersionTag",true)}
        val t=Trial(p,false,"now",Evidence.CONFIGURED,obs)
        val report=Report(scannedUtc="",device=obs,cameras=listOf(),encoders=listOf(),candidates=listOf(p),trials=listOf(t))
        assertEquals(p,rawCandidate(report,"2"))
        assertNull(rawCandidate(report,"0"))
        assertNull(rawCandidate(report.copy(trials=listOf(t,t.copy(status=Evidence.FAILED))),"2"))
        assertNull(rawCandidate(report.copy(trials=listOf(t.copy(observations=JsonObject(obs-"timestampMatch")))),"2"))
        assertTrue(matchedStill(123,123,123))
        assertFalse(matchedStill(null,123,123))
        assertFalse(matchedStill(124,123,123))
        assertFalse(matchedStill(123,123,124))
        assertFalse(matchedStill(0,0,0))
    }
    @Test fun namesStayLocal(){
        val id="d".repeat(32)
        assertTrue(isStudioFile("raw-$id.dng"))
        assertTrue(isStudioFile("edit-$id.jpg"))
        for(n in listOf("raw-$id.jpg","photo-$id.dng","raw-$id.dng.pending","../raw-$id.dng","sensor-123.dng","edit-$id.mp4"))
            assertFalse(isStudioFile(n))
    }
}
