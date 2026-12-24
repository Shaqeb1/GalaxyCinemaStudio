package studio.galaxy.model

import java.nio.ByteOrder
import java.nio.ByteBuffer
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CalibrationTest {
    @Test fun rearRotation() {
        assertEquals(listOf(6,1,8,3),listOf(0,90,180,270).map{rearExifOrientation(90,it)})
        assertTrue(runCatching{rearExifOrientation(90,5)}.isFailure)
    }
    @Test fun allSitesAndClipping() {
        val stats=dngProfile(RawPlane.fixture())
        assertEquals(stats,dngProfile(RawPlane.fixture(ByteOrder.BIG_ENDIAN)))
        assertEquals(8192,stats.getValue("sites").jsonPrimitive.int)
        val planes=stats.getValue("channels").jsonArray.map{it.jsonObject}
        assertEquals(listOf(1024,512,512,512),planes.map{it.getValue("atWhite").jsonPrimitive.int})
        assertEquals(listOf(512,1024,1024,1024),planes.map{it.getValue("atBlack").jsonPrimitive.int})
    }
    @Test fun deviceCfaAndOrientation() {
        for(order in listOf(ByteOrder.LITTLE_ENDIAN,ByteOrder.BIG_ENDIAN)) {
            for((name,mosaic) in listOf("GRBG" to byteArrayOf(1,0,2,1),"GBRG" to byteArrayOf(1,2,0,1))) {
                for(orientation in listOf(1,3,6,8,9)){
                    // Insert an orientation IFD entry and move the raw strip 12 bytes later.
                    val base=RawPlane.fixture(order)
                    val data=ByteArray(base.size+12)
                    val split=10+6*12
                    base.copyInto(data,0,0,split)
                    base.copyInto(data,split+12,split)
                    val b=ByteBuffer.wrap(data).order(order)
                    b.putShort(8,15)
                    b.putInt(10+5*12+8,b.getInt(10+5*12+8)+12)
                    b.position(split)
                    b.putShort(274).putShort(3).putInt(1).putShort(orientation.toShort())
                    b.position(10+11*12+8)
                    b.put(mosaic)
                    val d=dngProfile(data)
                    assertEquals(name,d.getValue("cfa").jsonPrimitive.content)
                    assertEquals(orientation,d.getValue("orientation").jsonPrimitive.int)
                    assertEquals(orientation!=9,d.getValue("orientationValid").jsonPrimitive.boolean)
                }
            }
        }
    }
    @Test fun invalidStripAndLevel() {
        for(index in listOf(5,8,13)){
            val data=RawPlane.fixture()
            val b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(10+index*12+8,if(index==13)64 else Int.MAX_VALUE)
            assertTrue(runCatching{dngProfile(data)}.isFailure)
        }
    }
    @Test fun rejectsTruncation() {
        val bytes=RawPlane.fixture()
        assertTrue(runCatching{dngProfile(bytes.copyOf(bytes.size-1))}.isFailure)
    }
    @Test fun silentMediaOnly() {
        val r=setOf("rear")
        val trial=Trial(Candidate("rear",1920,1080),false,"utc",Evidence.CONFIGURED,buildJsonObject {
            put("clip","probe-123.mp4");put("audioTrack",false);put("baselinePass",true)
        })
        assertTrue(eligibleTrial(trial,r))
        assertFalse(eligibleTrial(trial.copy(audio=true),r))
        assertFalse(eligibleTrial(trial,setOf("other")))
        assertFalse(eligibleTrial(trial.copy(status=Evidence.FAILED),r))
        for(change in listOf("audioTrack" to JsonPrimitive(true),"audioTrack" to JsonNull,"clip" to JsonPrimitive("../probe-123.mp4")))
            assertFalse(eligibleTrial(trial.copy(observations=JsonObject(trial.observations+change)),r))
    }
}
