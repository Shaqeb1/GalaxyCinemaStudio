package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.Json

class EmulsionTest {
    @Test fun videoMonitoringReducesOnlyMovingTexture(){
        val saved=Emulsion("field",strength=.63f,grain=.6f,noise=.42f,detail=.21f,size=2.2f)
        assertEquals(saved.copy(grain=.3f,noise=.21f),saved.forMonitor(true))
        assertEquals(saved,saved.forMonitor(false))
        assertEquals(.6f,saved.grain,0f)
    }
    @Test fun profileCropExcludesBrightSurroundAndMatchesIndependentPrint(){
        val recipe=Emulsion("blacktop",halation=.6f,bloom=.4f,noise=.3f,vignette=.55f)
        fun print(width:Int,step:Int,settings:PrintSettings):List<Int>{
            val pixels=mutableListOf<Int>()
            val src=SdrRows(width*step,63*step){y,line->
                for(i in line.indices){
                    val x=i/step-(width-63)/2
                    line[i]=if(x in 0..62)rgb(x*3,2*y/step,68) else 0xffffff
                }
            }
            printPhoto(src,settings,step=step){_,row->pixels.addAll(row.toList())}
            return pixels
        }
        val ref=print(63,1,recipe.print())
        assertEquals(63*63,ref.size)
        for(step in listOf(1,2,3))assertEquals(ref,print(115,step,recipe.print(1)))
    }
    private fun render(e:Emulsion):List<Int> {
        val pixels=mutableListOf<Int>()
        printPhoto(SdrRows(256,16){_,r->for(i in r.indices)r[i]=rgb(i,i,255-i)},e.print()){_,row->pixels.addAll(row.toList())}
        return pixels
    }
    @Test fun savedPrint() {
        val recipe=Emulsion("field").print(3)
        val encoded=Json.encodeToString(PrintSettings.serializer(),recipe)
        val back=Json.decodeFromString(PrintSettings.serializer(),encoded)
        assertEquals(recipe,back)
        assertEquals(render(recipe.emulsion!!),render(back.emulsion!!))
        assertNotEquals(render(Emulsion()),render(back.emulsion))
        assertEquals(render(Emulsion()),render(Emulsion("field",strength=0f)))
        assertNull(Json.decodeFromString(PrintSettings.serializer(),"""{"crop":4}""").emulsion)
    }

    @Test fun profileContract(){
        assertEquals(collection.size,collection.map{it.id}.distinct().size)
        val rows=collection.map{p->
            val e=Emulsion(p.id)
            val roundTrip=Json.decodeFromString(Emulsion.serializer(),Json.encodeToString(Emulsion.serializer(),e))
            assertEquals(e,roundTrip)
            val table=emulsionLut(e)
            assertEquals(33*33*33*3,table.size)
            assertTrue(table.all{it.isFinite() && it in -.00001f..1.00001f})
            val neutral=(0..32).map{table[it*3*(1+33+1089)+1]}
            assertTrue(p.name,neutral.zipWithNext().all{(a,b)->a<=b})
            render(e)
        }
        assertEquals(rows.size,rows.distinct().size)
        assertTrue(rows.first().withIndex().all{(i,x)->val n=i%256;x==rgb(n,n,255-n)})
    }

    @Test fun mixedMonoAndTexture(){
        val mono=Emulsion("blacktop")
        assertTrue(render(mono).all{p->(p and 255)==(p shr 8 and 255) && (p and 255)==(p shr 16 and 255)})
        assertNotEquals(render(mono),render(mono.copy(redMix=.56f)))
        assertNotEquals(render(mono),render(mono.copy(size=3.8f)))
        val settings=mono.copy(contrast=.22f,grain=.58f).print(9).copy(turns=1,border=1,stamp="2026·12·24")
        assertEquals(settings,Json.decodeFromString(PrintSettings.serializer(),Json.encodeToString(PrintSettings.serializer(),settings)))
        assertThrows(IllegalArgumentException::class.java){mono.copy(version=2)}
        assertThrows(IllegalArgumentException::class.java){mono.copy(strength=Float.NaN)}
        assertThrows(IllegalArgumentException::class.java){settings.copy(crop=88)}
    }

    @Test fun rotatedOutputMatchesGuides(){
        assertEquals(Window(0,0,4032,3024),frames[0].crop(4032,3024,90))
        assertEquals(Window(873,0,2285,2856),frames[9].crop(4032,2856))
        for(frame in frames.drop(1))for(angle in listOf(0,90,180,270)){
            val a=frame.crop(4032,3024,angle)
            val b=frame.crop(1008,756,angle)
            assertTrue(kotlin.math.abs(a.width-b.width*4)<=2)
            assertTrue(kotlin.math.abs(a.height-b.height*4)<=2)
            assertTrue(4032-2*a.left-a.width in 0..1)
            assertTrue(3024-2*a.top-a.height in 0..1)
            val actual=if(angle%180==0)a.width.toDouble()/a.height else a.height.toDouble()/a.width
            assertEquals(frame.ratio!!,actual,.002)
        }
    }

    @Test fun encodedGeometry(){
        assertTrue(frames[4].acceptsVideo(1920,804,0))
        assertTrue(frames[3].acceptsVideo(1920,1080,90))
        assertFalse(frames[2].acceptsVideo(1920,1080,90))
        assertFalse(frames[0].acceptsVideo(0,1080,90))
        assertFalse(frames[1].acceptsVideo(1081,1081,0))
        assertFalse(frames[1].acceptsVideo(1080,1080,17))
    }
}
