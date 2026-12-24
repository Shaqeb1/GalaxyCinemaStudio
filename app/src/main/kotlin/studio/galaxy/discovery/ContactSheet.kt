package studio.galaxy.discovery

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import studio.galaxy.camera.isProcessedPhoto

internal fun JsonObject.assetName() = field("name").ifBlank { field("clip") }

internal fun Modifier.galleryPane() = glassPanel()

private val previewVersions = setOf("0.30.0", "0.30.1", "0.31.0", "1.0.0-rc1", "1.0.0-rc2",
    "1.1.0-rc1", "1.1.0-rc2", "1.1.0-rc3", "1.1.0-rc4", "1.1.0-rc5", "1.1.0-rc6","1.1.0-rc7","1.1.0-rc8","1.1.0-rc9","1.1.0-rc10")

@Composable
internal fun GalleryPreview(activity: MainActivity, row: JsonObject) {
    val name = row.assetName()
    val raw = name.endsWith(".dng")
    val photo = isProcessedPhoto(name)
    Glyph(if (raw || photo) "Photo" else "Video", muted, 26)
    // Preserve the opt-in playback policy for audio clips. Never demosaic a DNG in the grid.
    if (!raw && (photo || row.field("audio") == "false") &&
        (row.field("version") in previewVersions || row.field("appVersion") in previewVersions)) {
        Miniature(activity, name, photo)
    }
}

@Composable
internal fun ContactSheet(a: MainActivity, rows: List<JsonObject>, stars: Set<String>,
                          labels: Map<String,String>, pick: (String) -> Unit) {
    val tile = RoundedCornerShape(13.dp)
    LazyVerticalGrid(
        GridCells.Adaptive(94.dp),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items(rows, key = { it.assetName() }) { row ->
            val name = row.assetName()
            val kind = when {
                name.endsWith(".dng") -> "DNG"
                name.endsWith(".heic") -> "HEIF"
                isProcessedPhoto(name) -> "JPEG"
                row.field("audio") == "true" -> "Video + mic"
                else -> "Video"
            }
            val starred = name in stars
            val status = if (starred) "Starred, " else ""
            Box(Modifier.aspectRatio(.89f).clip(tile).background(panel)
                .semantics { contentDescription = status + kind + ", " + (labels[name] ?: name) }
                .clickable(role = Role.Button, onClickLabel = "Open details") { pick(name) },
                contentAlignment = Alignment.Center) {
                GalleryPreview(a, row)
                if (starred) {
                    Text("★", Modifier.align(Alignment.TopEnd).padding(5.dp)
                        .frost(Color.Black.copy(.64f)).padding(horizontal = 6.dp, vertical = 3.dp),
                        color = gold, style = MaterialTheme.typography.labelMedium)
                }
                Text(labels[name] ?: kind, Modifier.align(Alignment.BottomStart).padding(5.dp)
                    .frost(Color.Black.copy(.62f)).padding(horizontal = 8.dp, vertical = 3.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
