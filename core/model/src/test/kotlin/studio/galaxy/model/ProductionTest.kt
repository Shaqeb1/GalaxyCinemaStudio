package studio.galaxy.model

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

class ProductionTest {
    private val base=Recipe("0",look=6,film=Film(13,27,44,20),video=VideoOptions(true,2))
    private val lens=LensSpec("0",5f,50..3200,100_000L..100_000_000L,5f,-4..4,.5f,true,listOf(1),true,null,listOf(30),8f)
    @Test fun presetsKeepFilmAndCodec(){
        assertEquals(base,importRecipe(exportRecipe(base)))
        assertFalse(exportRecipe(base).contains("mic"))
        assertThrows(IllegalArgumentException::class.java){Film(101)}
        assertThrows(IllegalArgumentException::class.java){VideoOptions(tier=3)}
    }
    @Test fun tiersAndGates(){
        assertEquals(35_000_000,base.plan().bitrate)
        assertEquals(85_000_000,base.copy(height=2160).plan().bitrate)
        assertEquals("video/hevc",base.plan().video.mime)
        val combos=mutableSetOf<String>()
        for(t in 0..2)for(h in listOf(true,false))for(height in listOf(1080,2160)){
            val p=base.copy(height=height,video=VideoOptions(h,t)).plan()
            assertTrue(combos.add(p.key))
            assertEquals(p.key,p.copy(film=Film()).key)
            assertNotEquals(p.copy(master=Master.GRADED).key,p.copy(master=Master.GRADED,film=Film()).key)
        }
    }
    @Test fun fileCodecMustMatch(){
        val p=base.plan()
        val track=buildJsonObject{
            put("baselinePass",true);put("mime","video/avc");put("frames",360);put("audioTrack",false)
        }
        assertNotNull(gpuFileFailure(track,p,0,360,360,0,0,null))
        assertNull(gpuFileFailure(JsonObject(track+("mime" to JsonPrimitive("video/hevc"))),p,0,360,360,0,0,null))
    }
    @Test fun soundTrim(){
        assertEquals(25678L,audioOffsetUs(1000000L,26678999L))
        assertThrows(IllegalArgumentException::class.java){audioOffsetUs(25,24)}
    }
    @Test fun colourCatalog(){
        val outputs=mutableSetOf<List<Float>>()
        for(i in 5..8) {
            val cube=Cube.fixture(i)
            assertTrue(cube.data.all{it in 0f..1f})
            val c=cube.sample(.93f,.25f,.47f)
            assertTrue(outputs.add(c.toList()))
            if(i==5)assertTrue(c.all{it==c[0]})
            assertEquals(lookNames[i],base.copy(look=i).plan().lookLabel)
        }
    }
    @Test fun projectRoundTrip(){
        val s=Shot("a".repeat(32),"A","notes",script="test",recipe=base)
        val p=Project("Day",listOf(s),s.id)
        val key="gpu-1080-clean-"+s.id+".mp4"
        val edited=p.update(s.copy(done=true)).favorite(key)
        assertEquals(edited,Json.decodeFromString<Project>(Json.encodeToString(edited)))
        assertTrue(edited.selected()!!.done)
        assertTrue(edited.favorite(key).favorites.isEmpty())
        assertThrows(IllegalArgumentException::class.java){p.copy(active="bogus")}
        assertThrows(IllegalArgumentException::class.java){p.copy(shots=listOf(s,s))}
        assertThrows(IllegalArgumentException::class.java){p.favorite("../some.mp4")}
    }
    @Test fun focusPull(){
        val a=Dials(focus=0f,zoom=1f);val b=Dials(focus=5f,zoom=3f)
        val pull=Pull(a,b,4,2,true)
        val start=a.copy(iso=300)
        assertEquals(start,pull.at(start,1_000_000_000L))
        assertEquals(2.5f,pull.at(start,4_000_000_000L).focus!!,.001f)
        assertEquals(3f,pull.at(start,9_000_000_000L).zoom,0f)
        assertEquals(300,pull.at(start,9_000_000_000L).iso)
        assertTrue(pull.at(start,3_000_000_000L).zoom<1.5f)
        assertThrows(IllegalArgumentException::class.java){pull.copy(end=Dials())}
    }
    @Test fun gyroIntegration(){
        val t=AngularTrack()
        for(i in 0..100)assertTrue(t.push(i*10000000L,1f,-2f,0f))
        assertEquals(100.0,t.hz,.001)
        assertEquals(-2.0,t.angle[1],.0001)
        assertTrue(t.filtered[0] in .5.. .95)
        assertFalse(t.push(t.previous,0f,0f,0f))
        assertFalse(t.push(t.previous+1,Float.NaN,0f,0f))
        assertEquals(2,t.rejected)
        t.push(2_000_000_000L,1f,1f,1f)
        assertEquals(1,t.gaps);assertEquals(0.0,t.angle[0],0.0)
    }
    @Test fun bracketBounds(){
        val r=base.copy(dials=Dials(manual=true,iso=200,exposureNs=25_000_000))
        val list=bracket(r,lens,null)
        assertEquals(3,list.size)
        assertTrue(list.all{lens.issue(it)==null})
        assertEquals(300,list[2].dials.iso)
        assertEquals(12_500_000L,list[1].dials.exposureNs)
        assertThrows(IllegalArgumentException::class.java){bracket(r.copy(dials=r.dials.copy(iso=3200,exposureNs=33_333_333)),lens,null)}
    }
    private val n=160
    private fun texture(x:Int,y:Int):Int {
        val value=110+40*sin(.13*x+.08*y)+25*cos(.04*x-.18*y)+22*sin(.24*x+.16*y)
        return value.roundToInt()
    }
    private fun image(dx:Int=0,dy:Int=0,s:Double=1.0)=IntArray(n*n){
        gray((texture(it%n-dx,it/n-dy)*s).roundToInt().coerceIn(0,255))
    }
    @Test fun alignExposureChange(){
        val found=alignStill(image(),image(7,-3,.6),n,n)
        assertEquals(7,found.dx);assertEquals(-3,found.dy)
        assertTrue(found.score>.98)
        assertThrows(IllegalArgumentException::class.java){alignStill(image(),IntArray(n*n),n,n)}
    }
    @Test fun rejectMotionAndDenoise(){
        val a=image()
        val pics=listOf(a,image().also{it[100]=gray(255)},image(),image())
        val m=StackPlan(StackMode.DENOISE,n,n,pics,List(4){1.0})
        m.render{y,row->assertArrayEquals(a.copyOfRange(n*y,n*(y+1)),row)}
        assertEquals(1L,m.rejected)
    }
    @Test fun hdrAndExposureValidation(){
        val photos=listOf(image(),image(s=.72),image(s=1.38))
        assertThrows(IllegalArgumentException::class.java){StackPlan(StackMode.HDR,n,n,photos,List(3){1.0})}
        val m=StackPlan(StackMode.HDR,n,n,photos,listOf(1.0,.5,2.0))
        var checked=0
        m.render{_,row->for(v in row){assertTrue(luma(v) in 1..254);checked++}}
        assertEquals(n*n,checked)
    }
    @Test fun temporalBlends(){
        val pics=List(4){i->IntArray(n*n){gray(if(i==3)255 else 0)}}
        for(mode in listOf(StackMode.AVERAGE,StackMode.TRAIL)){
            val plan=StackPlan(mode,n,n,pics,List(4){1.0})
            plan.render{_,row->assertTrue(row.all{it==gray(if(mode==StackMode.AVERAGE)137 else 255)})}
        }
    }
    @Test fun invalidStacksReject(){
        assertThrows(IllegalArgumentException::class.java){StackPlan(StackMode.DENOISE,n,n,listOf(image()),listOf(1.0))}
        assertThrows(IllegalArgumentException::class.java){StackPlan(StackMode.HDR,n,n,List(3){image()},listOf(1.0,Double.NaN,2.0))}
    }
    @Test fun manualColourAndStandaloneEffects(){
        val f=Film(saturation=-100,contrast=25,warmth=-10,fade=5)
        val r=Recipe("0",baked=true,film=f)
        assertEquals(0,r.plan().look)
        assertTrue(r.plan().grade)
        assertEquals(r,importRecipe(exportRecipe(r)))
        assertThrows(IllegalArgumentException::class.java){f.copy(saturation=-101)}
        assertThrows(IllegalArgumentException::class.java){r.copy(film=Film())}
    }
    @Test fun advertisedEncoderRange(){
        val e=buildJsonObject{put("bitrates",JsonArray(listOf(JsonPrimitive(1000),JsonPrimitive(35000000))))}
        assertTrue(supportsBitrate(e,35000000))
        assertFalse(supportsBitrate(e,55000000))
    }
}
