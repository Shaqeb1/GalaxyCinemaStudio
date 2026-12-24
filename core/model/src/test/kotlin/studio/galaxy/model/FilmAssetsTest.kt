package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test

class FilmAssetsTest {
    private val swap="""TITLE "Reference"
LUT_3D_SIZE 2
0 0 0
0 0 1
0 1 0
0 1 1
1 0 0
1 0 1
1 1 0
1 1 1"""
    private val asset=assetId(swap.encodeToByteArray())
    private val r=Recipe("0",look=4,lut=asset,baked=true,dials=Dials(zoom=2f,aeLock=true,wbLock=true))
    @Test fun importedSwapResamples(){
        val c=sdrLook(swap.encodeToByteArray())
        assertEquals(17,c.size)
        assertArrayEquals(floatArrayOf(.3f,.6f,.4f),c.sample(.4f,.6f,.3f),.00001f)
    }
    @Test fun rejectWrongDomain(){
        for(v in listOf("DOMAIN_MIN -1 0 0\n"+swap,swap.replace("1 0 1","1 0 2"),
            swap.replace("1 0 1","NaN 0 1"),swap.dropLast(5))) {
            assertTrue(runCatching{sdrLook(v.encodeToByteArray())}.isFailure)
        }
    }
    @Test fun importsAreBounded(){
        assertEquals(32,ByteArray(32).inputStream().bounded(32).size)
        assertTrue(runCatching{ByteArray(33).inputStream().bounded(32)}.isFailure)
        assertTrue(runCatching{importRecipe(" ".repeat(16385))}.isFailure)
    }
    @Test fun recipeCarriesLookReference(){
        val copy=importRecipe(exportRecipe(r))
        assertEquals(r.storable(),copy)
        assertFalse(copy.dials.aeLock)
        assertEquals(asset,copy.plan().lut)
        assertTrue(copy.plan().grade)
        assertNotEquals(copy.plan().key,copy.copy(lut="f".repeat(64)).plan().key)
    }
    @Test fun invalidAssetOrRecipeNeverLoads(){
        val text=exportRecipe(r)
        for(v in listOf(text.replace(asset,"../look.cube"),text.replace("\"schema\": 1","\"schema\": 3"),
            text.replace("\"zoom\": 2.0","\"zoom\": 0.1"))) {
            assertTrue(runCatching{importRecipe(v)}.isFailure)
        }
        assertTrue(runCatching{r.copy(lut=null)}.isFailure)
        assertTrue(runCatching{r.plan().copy(cameraId=null)}.isFailure)
    }
    @Test fun galleryFileScope(){
        val suffix="e".repeat(32)
        for(kind in listOf("sound","silent","grade"))assertTrue(isStudioFile("$kind-$suffix.mp4"))
        assertTrue(isStudioFile("photo-$suffix.jpg"))
        for(name in listOf("../sound-$suffix.mp4","photo-$suffix.mp4","sound-$suffix.jpg","photo-$suffix.jpg.pending","sound-$suffix.mp4.json"))
            assertFalse(isStudioFile(name))
    }
    @Test fun tapMapping(){
        val center=Touch(540f,1200f,1080,2400)
        assertEquals(2000 to 1500,sensorPoint(center,1920,1080,90,4000,3000))
        assertNull(sensorPoint(center.copy(y=10f),1920,1080,90,4000,3000))
        val topLeft=center.copy(x=0f,y=240f)
        assertEquals(0 to 2625,sensorPoint(topLeft,1920,1080,90,4000,3000))
        assertEquals(3999 to 375,sensorPoint(topLeft,1920,1080,270,4000,3000))
        assertEquals(0 to 375,sensorPoint(Touch(0f,0f,1920,1080),1920,1080,0,4000,3000))
        assertEquals(3999 to 2625,sensorPoint(Touch(0f,0f,1920,1080),1920,1080,180,4000,3000))
    }
    @Test fun invalidPreviewAndCoordinate(){
        for(t in listOf(Touch(5f,5f,0,1),Touch(Float.NaN,0f,100,100),Touch(-1f,60f,100,100)))
            assertNull(sensorPoint(t,1920,1080,0,4000,3000))
    }
    @Test fun gradeStorage(){
        assertEquals(512L*1024*1024+40625000L,gradeBudget(12033000,20000000))
        assertTrue(gradeBudget(12033000,55000000)>gradeBudget(12033000,20000000))
        assertTrue(runCatching{gradeBudget(Long.MAX_VALUE,55000000)}.isFailure)
    }
    @Test fun limitsRespectLens(){
        val s=LensSpec("0",5.4f,null,null,0f,-2..2,1f,true,listOf(1),true,null,listOf(30))
        assertNotNull(s.issue(r))
        assertNull(s.copy(zoomMax=3f).issue(r))
        assertNotNull(s.issue(r.copy(dials=Dials(zoom=Float.NaN))))
    }
}
