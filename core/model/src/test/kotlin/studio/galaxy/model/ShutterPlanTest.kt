package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test

class ShutterPlanTest {
    @Test fun displayedBracketSpacingMatchesCameraSteps(){
        assertEquals(1f,bracketSpacing(bracketIndices(1,1f/3,-6,6,1f)!!,1f/3),.001f)
        assertEquals(2f,bracketSpacing(bracketIndices(-1,.5f,-6,6,2f)!!,.5f),.001f)
        assertEquals(1.2f,bracketSpacing(bracketIndices(0,.6f,-6,6,1f)!!,.6f),.001f)
    }
    @Test fun releaseDuringStorageCheckStopsTheNextBurstShot(){
        assertTrue(eligibleStill(true,true,0,false))
        assertTrue(eligibleStill(true,true,1,true))
        assertFalse(eligibleStill(true,true,1,false))
        assertTrue(eligibleStill(true,false,1,false))
        assertFalse(eligibleStill(false,true,0,true))
        assertFalse(eligibleStill(false,false,0,false))
    }
    @Test fun bracketUsesRealCameraStepsAndRefusesClippedSets(){
        assertEquals(listOf(1,-2,4),bracketIndices(1,1f/3,-6,6,1f))
        assertEquals(listOf(-1,-5,3),bracketIndices(-1,.5f,-6,6,2f))
        assertNull(bracketIndices(4,1f/3,-6,6,1f))
        assertNull(bracketIndices(0,Float.NaN,-6,6,1f))
        assertNull(bracketIndices(Int.MAX_VALUE,1f,0,Int.MAX_VALUE,1f))
    }
    @Test fun sequencePreflightIsBounded(){
        assertEquals(640L shl 20,sequenceReserveBytes(1,true))
        assertTrue(sequenceReserveBytes(10,true)>sequenceReserveBytes(10,false))
        assertThrows(IllegalArgumentException::class.java){sequenceReserveBytes(11,false)}
    }
    @Test fun lagPreferenceRequiresEveryCondition(){
        for(bits in 0..31)assertEquals(bits==31,allowZsl(bits and 1!=0,bits and 2!=0,bits and 4!=0,bits and 8!=0,bits and 16!=0))
    }
}
