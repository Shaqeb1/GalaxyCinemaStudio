package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MotionStackTest {
    @Test fun fineTextureOddShiftWithMovingForeground() {
        val w=160
        val rng=Random(801)
        val source=IntArray(w*w){gray(rng.nextInt(50,220))}
        val other=IntArray(w*w){index->
            val x=index%w
            val y=index/w
            when {
                x in 70..104 && y in 74..101 -> gray(rng.nextInt(50,220))
                x>=11 && y+7<w -> source[(y+7)*w+x-11]
                else -> gray(32)
            }
        }
        val shift=alignStill(source,other,w,w)
        assertEquals(11,shift.dx)
        assertEquals(-7,shift.dy)
        assertTrue(shift.score>.80)
    }

    private fun output(mode:StackMode,base:Int,sample:Int):Pair<Int,Long>{
        val shots=List(mode.count){i->IntArray(64){if(i==0)base else sample}}
        val exposure=if(mode==StackMode.HDR)listOf(1.0,.5,2.0) else List(mode.count){1.0}
        val k=StackKernel(mode,64,64,List(mode.count){Alignment(0,0,1.0)},exposure)
        var pixel=0
        k.band(shots,0,0,1){_,row->pixel=row[0]}
        return pixel to k.rejected
    }

    @Test fun equalLumaMovingColoursLeaveTheReferenceIntact(){
        val red=rgb(244,0,0)
        val green=rgb(0,72,0)
        assertEquals(luma(red),luma(green))
        for(mode in listOf(StackMode.NIGHT,StackMode.DENOISE)){
            val (pixel,count)=output(mode,red,green)
            assertEquals(output(mode,red,red).first,pixel)
            assertEquals(64L*(mode.count-1),count)
        }
        assertEquals(rgb(244,72,0),output(StackMode.TRAIL,red,green).first)
        assertEquals(0L,output(StackMode.DENOISE,gray(115),gray(128)).second)
    }

    @Test fun bracketDoesNotBlendBlackMotionIntoWhiteOrWhiteIntoBlack(){
        val (bright,rejected)=output(StackMode.HDR,gray(255),gray(0))
        assertEquals(128L,rejected)
        assertTrue(luma(bright)>215)
        assertEquals(gray(0),output(StackMode.HDR,gray(0),gray(255)).first)
    }

    @Test fun shortExposureRequiresAgreementOnUnclippedBrightChannels(){
        val random=Random(123)
        val chart=FloatArray(128*128){random.nextFloat()*.3f+.12f}
        fun frame(scale:Float)=object:LinearRows{
            override val width=128
            override val height=128
            override val orientation=1
            override fun read(y:Int,row:FloatArray){
                for(x in 0 until width)for(c in 0..2){
                    val value=when {
                        y==48 && x==30 -> if(scale==.5f && c==0)1.55f else .93f
                        y==48 && x==60 -> 1.55f
                        else -> chart[y*width+x]
                    }
                    row[3*x+c]=(value*scale).coerceAtMost(1f)
                }
            }
        }
        val hdr=RawBurst(listOf(frame(1f),frame(.5f),frame(2f)),StackMode.HDR,listOf(1.0,.5,2.0))
        val row=FloatArray(128*3)
        hdr.read(48,row)
        assertEquals(.93f,row[3*30],.001f)
        assertTrue(row[3*60]>1.25f)
    }
}
