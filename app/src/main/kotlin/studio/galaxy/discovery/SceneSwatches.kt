package studio.galaxy.discovery

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import studio.galaxy.camera.previewPhoto
import studio.galaxy.model.Emulsion
import studio.galaxy.model.PrintSettings
import studio.galaxy.model.SdrRows
import studio.galaxy.model.printPhoto
import kotlin.math.roundToInt

// Each visible cell owns at most one pending request. A new frame cancels the old
// request, including its wait for this single CPU slot. No scene is cached globally.
private val swatchSlot = Semaphore(1)
private const val swatchEdge = 160

private fun Bitmap.thumbnail(): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= swatchEdge) return this
    val factor = swatchEdge.toFloat() / longest
    return scale((width * factor).roundToInt().coerceAtLeast(1),
        (height * factor).roundToInt().coerceAtLeast(1))
}

private suspend fun applyRecipe(source: Bitmap, recipe: Emulsion): ImageBitmap {
    val task = currentCoroutineContext()
    task.ensureActive()
    val input = source.thumbnail()
    val w = input.width
    val h = input.height
    val rows = SdrRows(w, h) { y, row -> input.getPixels(row, 0, w, 0, y, w, 1) }
    val output = createBitmap(w, h)
    printPhoto(rows, recipe.print()) { y, row ->
        if (y % 16 == 0) task.ensureActive()
        output.setPixels(row, 0, w, 0, y, w, 1)
    }
    return output.asImageBitmap()
}

/** Supply a fresh ungraded SDR software bitmap for each frame. Shared input stays read-only. */
@Composable
internal fun SceneSwatch(source: Bitmap, recipe: Emulsion, modifier: Modifier) {
    // Keep the previous swatch while dragging, but never show it under another profile.
    var image by remember(recipe.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(source, recipe) {
        image = try {
            withContext(Dispatchers.Default) {
                swatchSlot.withPermit { applyRecipe(source, recipe) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }
    val current=image
    if(current!=null){
        Image(current,null,modifier,contentScale=ContentScale.Crop)
    }else{
        Box(modifier.background(Brush.radialGradient(listOf(Color(0xFF282C34),Color(0xFF14171D)))),contentAlignment=Alignment.Center){
            Text(studio.galaxy.model.rendering(recipe.id).name.take(2).uppercase(),
                color=Color.White.copy(.42f),fontSize=11.sp,fontWeight=FontWeight.SemiBold)
        }
    }
}

/** The caller passes the original filename resolved by reopenPhoto, never the edited bitmap. */
@Composable
internal fun editorScene(context: Context, file: String, settings: PrintSettings): Bitmap? {
    // Recipe edits do not invalidate the source. Apply the editor's framing without decorations.
    val crop = settings.crop
    val turns = settings.turns
    var source by remember(file, crop, turns, settings.reframe) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file, crop, turns, settings.reframe) {
        // Let the editor's primary preview take the shared camera lock first.
        delay(260)
        source = try {
            withContext(Dispatchers.Default) {
                val clean = Emulsion().print(crop).copy(turns = turns,reframe=settings.reframe)
                val base = previewPhoto(context.applicationContext, file, clean, null)
                base.thumbnail().also { if (it !== base) base.recycle() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing sidecar, interrupted read or thermal stop falls back to the sample image.
            null
        }
    }
    return source
}
