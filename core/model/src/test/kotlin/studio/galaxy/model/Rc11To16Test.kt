package studio.galaxy.model

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class Rc11To16Test {
    @Test fun eyeSideAndFocalEquivalenceWorkAccurately() {
        val face = AfFace(
            id = 12, score = 92, centre = AfPoint(50f, 100f), area = 600f,
            eyes = listOf(AfPoint(40f, 90f), AfPoint(62f, 90f))
        )
        val left = prioritySelection(listOf(face), 100, 200, 0, null, preferredEye = EyeSide.LEFT)!!
        val right = prioritySelection(listOf(face), 100, 200, 0, null, preferredEye = EyeSide.RIGHT)!!
        assertEquals(.40f, left.target.x, .001f)
        assertEquals(EyeSide.LEFT, left.eyeSide)
        assertEquals(.62f, right.target.x, .001f)
        assertEquals(EyeSide.RIGHT, right.eyeSide)
        assertEquals(92, left.confidence)

        // Calibrated 35 mm equivalent focal length (e.g. 6.7 mm on 9.8 mm wide sensor -> ~25 mm / 49 mm at 2x)
        assertEquals(25, equivalentFocalMm(6.7f, 9.8f, 1f))
        assertEquals(49, equivalentFocalMm(6.7f, 9.8f, 2f))
        assertNull(equivalentFocalMm(0f, 9.8f, 1f))
        assertNull(equivalentFocalMm(6.7f, Float.NaN, 1f))
    }

    @Test fun pinnedFaceRetainedOverLargerNewcomer() {
        val a = AfFace(5, 85, AfPoint(30f, 100f), 400f, emptyList())
        val b = AfFace(9, 95, AfPoint(60f, 100f), 1600f, emptyList())
        val selected = priorityTarget(listOf(a, b), 100, 200, 0, null, preferredFaceId = 5)
        assertEquals(5, selected?.face)
    }

    @Test fun recipeEnvelopeSupportsLegacyMigrationAndRejectsUnsupportedVersions() {
        val legacy = Emulsion("field", ev = .35f, strength = .8f)
        val legacyJson = Json.encodeToString(Emulsion.serializer(), legacy)
        val migrated = decodeRecipeEnvelope(legacyJson)
        assertTrue(migrated is RecipeDecodeResult.Ok)
        assertEquals(legacy, (migrated as RecipeDecodeResult.Ok).emulsion)
        assertTrue(migrated.migratedFromLegacy)

        val env = RecipeEnvelope(
            recipeId = "r-1", name = "Warm Day", profileId = "velvet",
            overrides = Emulsion("velvet", strength = .75f)
        )
        val envJson = encodeRecipeEnvelope(env)
        val decoded = decodeRecipeEnvelope(envJson)
        assertTrue(decoded is RecipeDecodeResult.Ok)
        assertEquals("Warm Day", (decoded as RecipeDecodeResult.Ok).name)
        assertFalse(decoded.migratedFromLegacy)

        assertTrue(decodeRecipeEnvelope("""{"schemaVersion":99,"recipeId":"x"}""") is RecipeDecodeResult.Unsupported)
        assertTrue(decodeRecipeEnvelope("""{"id":"unknown_stock","version":1}""") is RecipeDecodeResult.Unsupported)
        assertTrue(decodeRecipeEnvelope("""{"id":"field","version":5}""") is RecipeDecodeResult.Unsupported)
        assertTrue(decodeRecipeEnvelope("not json") is RecipeDecodeResult.Corrupt)
    }

    @Test fun extendedProfilesExistDistinctlyAndPreserveLegacySlots() {
        assertEquals(listOf("field","daybook","signal","blacktop","north","sunprint","petal","pocket"), cinemaProfiles.values.toList())
        assertEquals(42..45, extendedCinemaProfiles.keys.first()..extendedCinemaProfiles.keys.last())
        for ((slot, id) in extendedCinemaProfiles) {
            val table = emulsionLut(Emulsion(id))
            val cube = Cube.fixture(slot)
            assertArrayEquals(table, cube.data, 1e-5f)
        }
    }

    @Test fun computationalSafetyHelpersProtectHighlightsMemoryAndConfidence() {
        // Highlight reconstruction only touches partially clipped channels
        assertArrayEquals(floatArrayOf(.5f, .4f, .3f), reconstructHighlight(.5f, .4f, .3f), 1e-6f)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), reconstructHighlight(1f, 1f, 1f), 1e-6f)
        assertArrayEquals(floatArrayOf(1f, .06f, .02f), reconstructHighlight(1f, .06f, .02f), 1e-6f)
        val rec = reconstructHighlight(1f, .88f, .70f, .98f)
        assertEquals(.88f, rec[1], 1e-6f)
        assertTrue(rec[0] >= .98f && rec[0].isFinite())

        // Memory budget caps frame count safely
        assertEquals(6, stackMemoryBudget(StackMode.NIGHT, 1920, 1080, 1024L * 1024 * 1024))
        assertEquals(1, stackMemoryBudget(StackMode.NIGHT, 4096, 3072, 200L * 1024 * 1024))

        // Portrait confidence attenuates uncertain blur to zero
        assertEquals(0f, portraitBlurAmount(.8f, .003f), 0f)
        assertEquals(.8f, portraitBlurAmount(.8f, .05f), 1e-5f)
        assertTrue(portraitBlurAmount(.8f, .015f) in .1f.. .7f)
    }

    @Test fun cinemaDesqueezeSafeAreasAndClipProjectValidation() {
        assertEquals(1920, Desqueeze.OFF.monitorWidth(1920, 1080))
        assertEquals(2554, Desqueeze.X133.monitorWidth(1920, 1080))
        assertEquals(3840, Desqueeze.X200.monitorWidth(1920, 1080))

        val action = safeAreaWindow(1920, 1080, .9f)
        assertEquals(Window(96, 54, 1728, 972), action)

        val name = "silent-${"a".repeat(32)}.mp4"
        val proj = ClipProject(sourceName = name, trimStart = 10, trimEnd = 80, speed = 2, look = 42, strength = 70)
        assertEquals(Cut(start = 10, end = 80, speed = 2), proj.toCut())
        for (invalid in listOf("photo-${"a".repeat(32)}.jpg", "raw-${"a".repeat(32)}.dng", "../$name")) {
            assertThrows(IllegalArgumentException::class.java) { proj.copy(sourceName = invalid) }
        }
        assertEquals(proj, Json.decodeFromString(ClipProject.serializer(), Json.encodeToString(ClipProject.serializer(), proj)))
    }
}
