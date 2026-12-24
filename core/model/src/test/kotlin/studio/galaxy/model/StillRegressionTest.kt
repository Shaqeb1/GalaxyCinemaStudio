package studio.galaxy.model

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class StillRegressionTest {
    @Test fun recipeHeaderAndRenderedProfileCannotDisagree() {
        val recipe=RecipeEnvelope(recipeId="test",name="Sun",profileId="sunprint",overrides=Emulsion("sunprint",strength=.42f))
        fun decode(value:RecipeEnvelope)=decodeRecipeEnvelope(encodeRecipeEnvelope(value))
        assertTrue(decode(recipe.copy(profileId="field")) is RecipeDecodeResult.Corrupt)
        assertTrue(decode(recipe.copy(strength=.7f)) is RecipeDecodeResult.Corrupt)
        // Unsupported headers must be reported even if this build cannot parse the body.
        assertTrue(decodeRecipeEnvelope("""{"schemaVersion":1,"profileId":"field","profileVersion":2,"overrides":{"version":2}}""") is RecipeDecodeResult.Unsupported)
        assertTrue(decodeRecipeEnvelope("""{"schemaVersion":null,"id":"field"}""") is RecipeDecodeResult.Corrupt)
        assertTrue(decodeRecipeEnvelope("""{"futureField":5}""") is RecipeDecodeResult.Corrupt)
    }

    @Test fun bothCompactAndFullRecipesRenderIdentically() {
        for(profile in collection){
            val e=Emulsion(profile.id,ev=.33f,strength=.7f)
            val wrapped=RecipeEnvelope(recipeId="test",name=profile.name,profileId=e.id,overrides=e)
            for(value in listOf(
                Json.encodeToString(Emulsion.serializer(),e),
                printJson.encodeToString(Emulsion.serializer(),e),
                Json.encodeToString(RecipeEnvelope.serializer(),wrapped),
                encodeRecipeEnvelope(wrapped)
            )){
                val decoded=decodeRecipeEnvelope(value) as RecipeDecodeResult.Ok
                assertEquals(e,decoded.emulsion)
            }
        }
    }

    @Test fun uncertainPortraitEdgesReduceTheActualCompositedAlpha() {
        fun synthetic(contrast:Int):PortraitField? {
            val pixels=IntArray(160*160){
                if(it%160 in 53..107 && it/160 in 36..110)contrast*0x010101 else 0
            }
            return portraitField(pixels,160,160,80f,70f,22f,.8f)
        }
        assertNull(synthetic(8))
        val weak=checkNotNull(synthetic(20))
        val strong=checkNotNull(synthetic(60))
        assertTrue(weak.confidence<strong.confidence)
        assertTrue(weak.alpha[5] in .05f.. .3f)
        assertEquals(.8f,strong.alpha[5],.01f)
        assertTrue(weak.alpha[70*160+80]<.01f)
    }
}
