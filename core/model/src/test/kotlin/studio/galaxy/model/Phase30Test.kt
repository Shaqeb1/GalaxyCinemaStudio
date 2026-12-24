package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test

class Phase30Test {
    @Test fun everyLookAndTrimProducesFiniteSDR(){
        assertEquals(34+cinemaProfiles.size+extendedCinemaProfiles.size,lookNames.size)
        assertEquals("Chrome",lookNames[33])
        for(i in 9..lookNames.lastIndex){
            val cube=Cube.fixture(i)
            assertTrue(cube.data.all{it in 0f..1f})
            assertSame(cube,cube.graded(Grade()))
        }
        for(i in 0..15)for(v in listOf(-100,100)){
            val g=Grade().set(i,v)
            val data=Cube.fixture(0,5).graded(g)
            assertTrue(data.data.all{it in 0f..1f})
        }
    }
    @Test fun cubeAndRecipeRoundTrip(){
        val g=Grade(sector=4).set(3,40).set(10,-50)
        val r=Recipe("0",look=21,baked=true,film=Film(grade=g))
        assertEquals(r,importRecipe(exportRecipe(r)))
        val c=Cube.fixture(21).graded(g)
        val read=Cube.parse(exportLook(c,100))
        assertArrayEquals(c.data,read.data,.00001f)
        assertArrayEquals(Cube.fixture(0).data,Cube.parse(exportLook(c,0)).data,.00001f)
    }
    @Test fun cutMatchesSubmittedFrames(){
        for(n in listOf(1,24,30,299,362,1231))for(speed in listOf(1,2,4,8))for(start in 0..95 step 5){
            val c=Cut(start,100,speed)
            assertEquals(c.count(n),(0 until n).count{c.draw(it,n)})
            assertFalse(c.draw(n,n))
        }
        assertThrows(IllegalArgumentException::class.java){Cut(60,50)}
        assertThrows(IllegalArgumentException::class.java){Cut(speed=3)}
    }
    @Test fun rollRequiresContinuousTime(){
        val t=LongArray(30){it*33_333_333L}
        assertTrue(rollPath(t,DoubleArray(30){1.5}).all{it==0f})
        val pulse=rollPath(t,DoubleArray(30){if(it==15).2 else 0.0})
        assertEquals(3f,pulse[15],0f)
        assertTrue(pulse[14]<0 && pulse[14]==pulse[16])
        t[2]=t[1]
        assertThrows(IllegalArgumentException::class.java){rollPath(t,DoubleArray(30))}
    }
    @Test fun scopesConserveSamples(){
        val gray=lumaScope(ByteArray(128*72*4){128.toByte()})
        assertEquals(9216,gray.vectors[32*64+32])
        assertEquals(3*9216,gray.parade.sum())
        assertEquals(9216,gray.bins[32])
        assertTrue(lumaScope(ByteArray(16){-1},2,2).hint.contains("clipping"))
    }
    @Test fun trackMovesOrDrops(){
        val seed=kotlin.random.Random(81)
        val ref=IntArray(9216){seed.nextInt(64)}
        val moved=IntArray(9216){ref[(it+9216-4-2*128)%9216]}
        val track=DetailTrack(ref,65,32)
        assertTrue(track.update(moved))
        assertEquals(69,track.u)
        assertEquals(34,track.v)
        assertFalse(track.update(IntArray(9216)))
    }
    @Test fun focusSweepSelectsDetail(){
        val layers=List(5){IntArray(64*64){0xff505050.toInt()}}
        layers[4][32]=0xff888888.toInt()
        layers[4][33]=0xffffffff.toInt()
        val k=StackKernel(StackMode.FOCUS,64,64,List(5){Alignment(0,0,1.0)},List(5){1.0})
        k.band(layers,0,0,64){y,row->if(y==0)assertTrue((row[32] and 255)>130)}
    }
    @Test fun memoryPressureReducesPreviewWithoutStoppingMaster(){
        val guard=TakeSafety(GpuPlan("0",1080,Master.CLEAN))
        val event=LoadSample(0,null,2_000_000_000,0,1000,30.0,0,0,true)
        val state=guard.sample(event)
        assertTrue(state.reduced)
        assertNull(state.stop)
        assertTrue(guard.sample(event.copy(elapsedMs=2000,lowMemory=false)).reduced)
        assertFalse(guard.sample(event.copy(elapsedMs=12000,lowMemory=false)).reduced)
    }
    @Test fun projectsKeepSelection(){
        val a=Shot("a".repeat(32),"A")
        val b=Shot("b".repeat(32),"B")
        val p=Project(shots=listOf(a,b),active=a.id)
        assertSame(p,p.move(a.id,-1))
        val q=p.move(a.id,1)
        assertEquals(listOf(b,a),q.shots)
        assertEquals(a,q.selected())
    }
}
