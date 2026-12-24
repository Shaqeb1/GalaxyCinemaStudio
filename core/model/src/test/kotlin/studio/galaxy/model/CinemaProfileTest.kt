package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class CinemaProfileTest {
    @Test fun strengthInterpolatesWithIdentityAtBothResolutions(){
        for(n in listOf(17,33))for(id in allCinemaProfiles.values){
            val base=Emulsion(id)
            val full=emulsionLut(base,n)
            val partial=emulsionLut(base.copy(strength=.25f),n)
            val off=emulsionLut(base.copy(strength=0f),n)
            for(i in off.indices step 7){
                val axis=when(i%3){0->i/3%n;1->i/3/n%n;else->i/3/n/n}
                val source=axis.toFloat()/(n-1)
                assertEquals(source,off[i],.000001f)
                assertEquals(source*.75f+full[i]*.25f,partial[i],.000001f)
            }
        }
    }
    @Test fun allProfilesHaveStableSlotsAndShareNodesWithPhoto(){
        assertEquals(34..41,cinemaProfiles.keys.first()..cinemaProfiles.keys.last())
        assertEquals(listOf("field","daybook","signal","blacktop","north","sunprint","petal","pocket"),cinemaProfiles.values.toList())
        assertEquals(collection.drop(1).map{it.id},allCinemaProfiles.values.toList())
        for((index,id) in allCinemaProfiles){
            val photo=emulsionLut(Emulsion(id))
            val movie=Cube.fixture(index)
            assertEquals(33,movie.size)
            assertArrayEquals(photo,movie.data,1e-5f)
        }
    }
    @Test fun fastThumbnailMatchesTrilinearReference(){
        val random=Random(77)
        val sample=FloatArray(3)
        for(i in listOf(0,2,3)+(5..lookNames.lastIndex)){
            val cube=Cube.fixture(i)
            repeat(64){n->
                val r=if(n<2)n.toFloat() else random.nextFloat()
                val g=random.nextFloat()
                val b=random.nextFloat()
                cube.sampleUnit(r,g,b,sample)
                assertArrayEquals(cube.sample(r,g,b),sample,0.000002f)
            }
        }
    }
    @Test fun cinemaProfileRoutesPreserveCleanAndBake(){
        for(i in allCinemaProfiles.keys){
            val recipe=Recipe("0",look=i,strength=73,film=Film(grain=13))
            assertEquals(0f,recipe.plan().outputStrength(false),0f)
            assertEquals(.73f,recipe.plan().outputStrength(true),.0001f)
            val baked=recipe.copy(baked=true)
            assertEquals(.73f,baked.plan().outputStrength(false),.0001f)
            assertEquals(rendering(allCinemaProfiles.getValue(i)).name,baked.plan().lookLabel)
            assertEquals(baked,importRecipe(exportRecipe(baked)))
        }
    }
}
