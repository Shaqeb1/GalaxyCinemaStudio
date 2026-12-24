package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test

class ClipStretchTest {
    private fun clock(speed:Int,rate:Int=48000,seconds:Int=1)=AudioRetiming(
        LongArray(30*seconds+1){5_000_000L+it*speed*1_000_000L/30},30,rate)

    @Test fun driftFollowsRetainedPicturesInsteadOfNominalSpeed(){
        val time=AudioRetiming(longArrayOf(500_000L,566_000L,631_000L,705_000L),30,48000)
        assertEquals(4800,time.outputFrames)
        assertEquals(9840,time.inputFrames)
        assertEquals(3168,time.sourceFrame(1600))
        assertEquals(4728,time.sourceFrame(2400))
        assertEquals(6288,time.sourceFrame(3200))
        assertEquals(9840,time.sourceFrame(4800))
        assertThrows(IllegalArgumentException::class.java){AudioRetiming(longArrayOf(11,11),30,48000)}
    }

    @Test fun streamingBlocksPreserveChannelAlignmentAndOutputLength(){
        for(rate in listOf(8000,44100,48000,96000))for(speed in listOf(2,4)){
            val time=clock(speed,rate)
            var written=0
            val processor=ClipStretch(time,2){data,n->
                assertTrue(n in 1..rate/50)
                for(i in 0 until n){
                    assertEquals(2400,data[i*2].toInt())
                    assertEquals(-4000,data[i*2+1].toInt())
                }
                written+=n
            }
            val input=ShortArray(2048){if(it%2==0)2400 else -4000}
            var offset=0
            while(offset<time.inputFrames){
                val n=minOf(1024,time.inputFrames-offset)
                processor.push(time.startUs+offset*1_000_000L/rate,input,n)
                offset+=n
            }
            processor.finish()
            assertEquals(rate,written)
        }
    }

    @Test fun periodicNumericMarkerSpacingSurvivesRetiming(){
        // Discrete correlation fixture. A pitch-shifting decimator changes this 83-frame spacing.
        for(speed in listOf(2,4)){
            val time=clock(speed,8000)
            val positions=mutableListOf<Int>()
            var output=0
            val processor=ClipStretch(time,1){samples,n->
                repeat(n){if(samples[it]>1000)positions+=output+it}
                output+=n
            }
            val input=ShortArray(time.inputFrames){if(it%83==0)10000 else 0}
            processor.push(time.startUs,input,input.size)
            processor.finish()
            assertEquals(8000,output)
            assertTrue(positions.size in 93..100)
            assertTrue(positions.zipWithNext().count{(a,b)->b-a==83}>=90)
        }
    }

    @Test fun trimsDecoderPrerollAndRejectsMissingOrDiscontinuousAudio(){
        val time=clock(2,8000)
        var count=0
        val processor=ClipStretch(time,1){samples,n->
            assertEquals(442,samples[0].toInt())
            count+=n
        }
        processor.push(time.startUs-20000,ShortArray(16160){if(it<160)999 else 442},16160)
        processor.finish()
        assertEquals(8000,count)
        assertThrows(IllegalStateException::class.java){ClipStretch(time,1){_,_->}.finish()}
        assertThrows(IllegalStateException::class.java){
            ClipStretch(time,1){_,_->}.push(time.startUs+500000,shortArrayOf(0),1)
        }
    }
}
