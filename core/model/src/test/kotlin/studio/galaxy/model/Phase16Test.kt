package studio.galaxy.model

import java.io.*
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class Phase16Test {
    @Test fun gpuPullKeepsPhysicalZoomAndUsesCaptureClock(){
        for((a,b) in listOf(1f to 2.1f,3f to 1.5f)){
            val p=Pull(Dials(zoom=a,focus=0f),Dials(zoom=b,focus=4f),4,1,true,true)
            for(i in 0L..180L){
                val t=i*33_333_333L
                val sensor=p.at(Dials(),t)
                assertEquals(minOf(a,b),sensor.zoom,0f)
                assertEquals(p.copy(crop=false).at(Dials(),t).zoom,sensor.zoom*p.ratio(t),.00001f)
                assertEquals(1f,p.copy(crop=false).ratio(t),0f)
            }
            assertEquals(a,p.baseZoom*p.ratio(900_000_000),.00001f)
            assertEquals(b,p.baseZoom*p.ratio(6_000_000_000),.00001f)
            assertEquals(2f,p.at(Dials(),3_000_000_000).focus!!,0f)
        }
    }
    @Test fun cropPreservesTextureCentreEvenWhenFlipped(){
        val t=floatArrayOf(.8f,0f,0f,0f,0f,-1f,0f,0f,0f,0f,1f,0f,.1f,1f,0f,1f)
        val before=t.copyOf()
        centerCrop(t,1f)
        assertArrayEquals(before,t,0f)
        centerCrop(t,2f)
        assertEquals(.3f,t[12],1e-6f)
        assertEquals(.75f,t[13],1e-6f)
        assertEquals(.5f,t[12]+t[0]/2,1e-6f)
        assertEquals(.5f,t[13]+t[5]/2,1e-6f)
        assertThrows(IllegalArgumentException::class.java){centerCrop(t,.1f)}
    }
    @Test fun delayedResultsKeepOrderAndGaps(){
        val rows=mutableListOf<String>()
        val map=mutableMapOf(2L to "2,30,7,0,1")
        val w=ResultWindow(3)
        fun add(t:Long)=w.add(t*10,t,t+1,map::remove){rows+=it}
        add(1);add(2);add(3)
        map[1]="1,40,5,1,0"
        add(4);add(5)
        map[5]="5,60,5,0,0"
        w.flush(map::remove){rows+=it}
        assertEquals(3,w.matched)
        assertEquals(2,w.late)
        assertEquals(5,w.count)
        assertEquals("30,3,4,,,,,\n",rows[2])
        assertEquals(listOf("1","2","3","4","5"),rows.map{it.split(",")[1]})
        assertTrue(rows.all{it.trim().split(",").size==8})
    }
    @Test fun noNearbyResultSubstitution(){
        val w=ResultWindow()
        w.add(0,500,505,{null}){}
        assertThrows(IllegalArgumentException::class.java){w.flush({"499,20,10,1,0"}){}}
    }
    private fun write(hevc:Boolean=false):ByteArray{
        val b=ByteArrayOutputStream()
        val h=SafetyHeader(hevc,1080,30,90,List(if(hevc)1 else 2){byteArrayOf(1,2,3)})
        val w=SafetyWriter(DataOutputStream(b),h)
        repeat(3){i->
            val data=ByteBuffer.allocateDirect(70001)
            data.position(1)
            data.put(1,(10+i).toByte())
            w.append(data,5000L+i*33333L,i==0)
            assertEquals(1,data.position())
        }
        return b.toByteArray()
    }
    private fun replay(bytes:ByteArray):Int{
        val stream=DataInputStream(bytes.inputStream())
        val h=safetyHeader(stream)
        assertEquals(1920,h.width)
        assertEquals(90,h.rotation)
        var i=0
        return replaySafety(stream){data,size,pts,key->
            assertEquals(70000,size)
            assertEquals(10+i,data[0].toInt())
            assertEquals(5000L+33333L*i,pts)
            assertEquals(i==0,key)
            i++
        }
    }
    @Test fun safetyStreamsSupportBothCodecs(){
        for(hevc in listOf(true,false))assertEquals(3,replay(write(hevc)))
    }
    @Test fun unsafeOrTornTailIsExcluded(){
        val b=write()
        for(n in listOf(1,4,100,70000,70016))assertEquals(2,replay(b.copyOf(b.size-n)))
        b[b.size-18]=1
        assertEquals(2,replay(b))
        b[28]=77
        assertThrows(IllegalArgumentException::class.java){replay(b)}
    }
    @Test fun syncFrameAndMonotoneTimeRequired(){
        val w=SafetyWriter(DataOutputStream(ByteArrayOutputStream()),SafetyHeader(true,2160,30,270,listOf(byteArrayOf(1))))
        val buf=ByteBuffer.wrap(byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java){w.append(buf,0,false)}
        w.append(buf,0,true)
        assertThrows(IllegalArgumentException::class.java){w.append(buf,0,true)}
        assertThrows(IllegalArgumentException::class.java){w.append(buf,1,false);w.append(buf,0,false)}
    }
    @Test fun fullAndBandedStacksAgreeAcrossBoundaries(){
        val w=131;val h=83
        for(m in StackMode.entries){
            val shifts=List(m.count){Alignment(it,-it,1.0)}
            val exposure=List(m.count){if(it==1).5 else if(it==2)2.0 else 1.0}
            val frames=List(m.count){i->IntArray(w*h){x->rgb((x+i)%256,100,x%193)}}
            val a=StackKernel(m,w,h,shifts,exposure)
            val b=StackKernel(m,w,h,shifts,exposure)
            val reference=mutableListOf<IntArray>()
            a.band(frames,0,0,h){_,row->reference+=row.copyOf()}
            for(y in 0 until h step 17){
                val top=maxOf(y-b.halo,0)
                val end=minOf(y+17,h)
                val strips=frames.map{it.copyOfRange(top*w,minOf(end+b.halo,h)*w)}
                b.band(strips,top,y,end){i,row->assertArrayEquals(reference[i],row)}
            }
            assertEquals(a.rejected,b.rejected)
        }
    }
    @Test fun nativeSizeStackIsBounded(){
        val shifts=List(4){Alignment(0,0,1.0)}
        val k=StackKernel(StackMode.AVERAGE,4080,3060,shifts,List(4){1.0})
        k.band(List(4){IntArray(4080){gray(74)}},3059,3059,3060){y,row->
            assertEquals(3059,y);assertTrue(row.all{it==gray(74)})
        }
        assertThrows(IllegalArgumentException::class.java){StackKernel(StackMode.AVERAGE,8192,8192,shifts,List(4){1.0})}
    }
    @Test fun edgeMeanFollowsFlatAxis(){
        assertEquals(.3f,edgeMean(.3f,.3f,.3f,.3f),.00001f)
        assertTrue(abs(edgeMean(.3f,.3f,0f,1f)-.3f)<.01f)
    }
    @Test fun tonalControlsAreIndependent(){
        fun pixel(s:PrintSettings):Int{
            val src=SdrRows(3,3){y,line->line.fill(gray(42));if(y==1)line[1]=gray(52)}
            var v=0
            printPhoto(src,s){y,row->if(y==1)v=row[1]}
            return v
        }
        val flat=PrintSettings(detail=0f,smooth=0f)
        assertEquals(gray(52),pixel(flat))
        val dark=pixel(flat.copy(denoise=.8f)) and 255
        assertTrue(dark in 42..51)
        val tinted=pixel(flat.copy(tint=.8f))
        assertTrue((tinted and 255)>(tinted shr 8 and 255))
        assertThrows(IllegalArgumentException::class.java){flat.copy(tint=1.5f)}
    }
    @Test fun softwareTrimRoundTripsWithoutArmingHardware(){
        val r=Recipe("0",baked=true,film=Film(tint=-30))
        assertEquals(r,importRecipe(exportRecipe(r)))
        assertEquals(0f,r.plan().outputStrength(false),0f)
        assertTrue(r.plan().film.enabled)
        assertThrows(IllegalArgumentException::class.java){Film(tint=101)}
    }
}
