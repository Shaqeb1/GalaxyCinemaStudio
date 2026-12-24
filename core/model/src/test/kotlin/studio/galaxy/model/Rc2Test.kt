package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlinx.serialization.json.*
import kotlin.math.*

class Rc2Test {
    private fun patch(background:Int,style:String):Int{
        val src=SdrRows(320,64){_,row->for(x in row.indices)row[x]=gray(if(x in 144..175)128 else background)}
        var p=0
        printPhoto(src,photoStyle(style)){y,row->if(y==32)p=row[160]}
        return p
    }
    @Test fun stableGreys(){
        for(style in listOf("Natural","Portrait")){
            assertEquals(gray(128),patch(48,style))
            assertEquals(gray(128),patch(208,style))
        }
        assertTrue(abs((patch(48,"Night") and 255)-(patch(208,"Night") and 255))<=12)
    }
    @Test fun stableColourPatches(){
        val input=intArrayOf(rgb(222,114,96),rgb(190,138,102),rgb(15,140,200),gray(255))
        for(p in input)printPhoto(SdrRows(40,1){_,r->r.fill(p)},photoStyle("Natural")){_,r->assertTrue(r.all{it==p})}
    }
    @Test fun measuredZoomOnly(){
        val steps=buildJsonArray{
            for((z,id) in listOf(1f to "5",2f to "5",3f to "6",4f to "6",3f to "6",1f to "5")){
                add(buildJsonObject{put("observed",buildJsonObject{
                    put("android.control.zoomRatio",z)
                    put("android.logicalMultiCamera.activePhysicalId",id)
                })})
            }
        }
        val t=Trial(Candidate("a",1,1,mode="LENS"),false,"",Evidence.CONFIGURED,buildJsonObject{put("steps",steps)})
        val r=Report(scannedUtc="",device=JsonObject(emptyMap()),cameras=emptyList(),encoders=emptyList(),candidates=emptyList(),trials=listOf(t))
        val stops=measuredStops(r,"a")
        assertEquals(listOf(1f,3f),stops)
        assertTrue(measuredStops(r,"b").isEmpty())
        assertEquals(3f,snapZoom(2.96f,1f,10f,stops),0f)
        assertEquals(2.8f,snapZoom(2.8f,1f,10f,stops),0f)
        assertTrue(measuredStops(r.copy(trials=listOf(t.copy(status=Evidence.FAILED))),"a").isEmpty())
    }
    @Test fun preferNativeFourThree(){
        assertEquals(4080 to 3060,stillTarget(listOf(4080 to 3060,8000 to 6000)+listOf(3840 to 2160)))
        assertNull(stillTarget(listOf(8192 to 6144)))
    }
    @Test fun compatibleLensSettings(){
        val target=LensSpec("2",1.74f,50..800,100L..30_000_000L,0f,-3..3,.3f,true,listOf(1),true,null,listOf(24,30))
        val r=Recipe("0",fps=24,baked=true,look=3,dials=Dials(manual=true,iso=200,focus=2f,zoom=4f,wbLock=true))
        val n=r.switchLens(target)
        assertEquals(24,n.fps);assertEquals(3,n.look);assertTrue(n.baked);assertEquals(1f,n.dials.zoom,0f)
        assertTrue(n.dials.manual);assertNull(n.dials.focus);assertFalse(n.dials.wbLock);assertNull(target.issue(n))
    }
    @Test fun neutralCorrectionOnlyWhenMetadataAgrees(){
        val m=floatArrayOf(1.03f,0f,0f,0f,1f,0f,0f,0f,.97f)
        val gains=floatArrayOf(2f,1f,1f,1.6f)
        val valid=neutralMatrix(m,gains,doubleArrayOf(.5,1.0,.625))
        assertEquals(valid[0],valid[4],.0001f);assertEquals(valid[4],valid[8],.0001f)
        assertSame(m,neutralMatrix(m,gains,null))
        assertSame(m,neutralMatrix(m,gains,doubleArrayOf(.5,1.0,1.0)))
    }
    @Test fun validateRawNoise(){
        val p=RawNoise.parse(Json.parseToJsonElement("[[0.001,0],[0.002,0],[0.003,0],[0.004,0]]"))!!
        assertEquals(.0002f,p.variance(0,.2f),1e-7f)
        assertTrue(p.variance(3,.2f)>p.variance(0,.2f))
        assertEquals(0f,rawReduction(.5f,null),0f)
        assertEquals(0f,rawReduction(0f,p),0f)
        assertTrue(rawReduction(.4f,p) in .1f.. .85f)
        for(bad in listOf("[]","null","[[1,2]]","[[0,0],[0,0],[0,0],[0,0]]","[[0.1,-1],[0,0],[0,0],[0,0]]"))
            assertNull(RawNoise.parse(Json.parseToJsonElement(bad)))
    }
    @Test fun noiseGatesEdgesAndHighlights(){
        assertEquals(.31f,filteredSite(.31f,.7f,.1f,.3f,.4f,.001f,0f),0f)
        assertTrue(filteredSite(.31f,.30f,.3f,.3f,.3f,.001f,.8f)<.307f)
        assertEquals(.31f,filteredSite(.31f,.8f,.7f,.01f,.99f,.001f,.8f),0f)
        assertEquals(.99f,filteredSite(.99f,.94f,.94f,.94f,.94f,.002f,.8f),0f)
    }
    @Test fun rawCacheIsRepeatable(){
        val p=RawNoise.parse(Json.parseToJsonElement("[[0.001,0],[0.002,0],[0.003,0],[0.004,0]]"))!!
        val f=SensorRows(ByteBuffer.wrap(RawPlane.fixture()),FloatArray(4){1f},floatArrayOf(1f,0f,0f,0f,1f,0f,0f,0f,1f),p,.6f)
        val lines=Array(f.height){y->FloatArray(3*f.width).also{f.read(y,it)}}
        val row=FloatArray(3*f.width)
        for(y in f.height-1 downTo 0){f.read(y,row);assertArrayEquals(lines[y],row,0f)}
    }
    private fun frame(ev:Float=1f,dx:Int=0,moved:Boolean=false,orientationValue:Int=1)=object:LinearRows{
        override val width=192
        override val height=144
        override val orientation=orientationValue
        override fun read(y:Int,row:FloatArray){
            for(x in 0 until width){
                val u=x-dx
                val v=if(u in 90..102 && y in 80..90)1.4f else .225f+.11f*sin(.27f*u+.05f*y)+.08f*cos(.19f*y-.13f*u)+.03f*sin(.0077f*u*y)
                val value=(v*ev).coerceIn(0f,1f)
                for(c in 0..2)row[x*3+c]=if(moved && x in 30..39 && y in 28..34 && c==0).98f else value
            }
        }
    }
    @Test fun hdrReclaimsShortExposureAndRejectsMotion(){
        val b=RawBurst(listOf(frame(),frame(.5f,4),frame(2f,0,true)),StackMode.HDR,listOf(1.0,.5,2.0))
        assertEquals(0,b.reference)
        assertEquals(4,b.shifts[1].dx)
        val line=FloatArray(b.width*3)
        b.read(85,line)
        assertTrue(line[96*3]>1.10f)
        b.read(32,line)
        assertEquals(line[33*3+1],line[33*3],.001f)
        assertTrue(b.rejected>0 && b.accepted>0)
    }
    @Test fun noTileSeamsOnAlignedFrames(){
        for(mode in listOf(StackMode.DENOISE,StackMode.NIGHT)){
            val f=frame()
            val b=RawBurst(List(mode.count){frame()},mode,List(mode.count){1.0})
            val a=FloatArray(f.width*3);val line=a.copyOf()
            for(y in listOf(0,62,63,64,65,127,128,143)){
                b.read(y,line);f.read(y,a);assertArrayEquals(a,line,.00001f)
            }
        }
    }
    @Test fun invalidSeries(){
        assertThrows(IllegalArgumentException::class.java){RawBurst(List(3){frame()},StackMode.HDR,List(3){1.0})}
        assertThrows(IllegalArgumentException::class.java){RawBurst(listOf(frame(),frame(),frame(),frame(orientationValue=6)),StackMode.DENOISE,List(4){1.0})}
    }
    @Test fun portraitUncertainBackgroundIsSkipped(){
        assertNull(portraitField(IntArray(160*160),160,160,80f,70f,22f,.6f))
        assertNull(portraitField(IntArray(160*160),160,160,80f,70f,3f,.6f))
    }
    @Test fun subjectAndBackgroundSeparated(){
        val px=IntArray(160*160){if(it%160 in 53..107 && it/160 in 36..110)0xffddb888.toInt() else 0xff367890.toInt()}
        val map=portraitField(px,160,160,80f,70f,22f,.6f)!!
        assertTrue(map.alpha[70*160+80]<.01f)
        assertTrue(map.alpha[5]>.55f)
        assertTrue(map.alpha.all{it in 0f.. .6f})
        assertEquals(px[5],map.background[5])
    }
}
