package studio.galaxy.discovery

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import studio.galaxy.model.Cut

@Composable
internal fun OutputChoices(selected: JsonObject, cut: Cut, change: (Cut) -> Unit) {
    val height = selected.getValue("file").jsonObject.field("height").toIntOrNull() ?: 1080
    if (height == 2160) {
        Section("Before cropping")
        Strip {
            Choice("4K", !cut.hd) { change(cut.copy(hd = false)) }
            Choice("1080p", cut.hd) { change(cut.copy(hd = true)) }
        }
    }
    val video = cut.video
    Section("Codec")
    Strip {
        Choice("AVC", !video.hevc) { change(cut.copy(video = video.copy(hevc = false))) }
        Choice("HEVC", video.hevc) { change(cut.copy(video = video.copy(hevc = true))) }
    }
    val bitrate = video.rate(if (cut.hd) 1080 else height) / 1_000_000
    Section("Quality", "$bitrate Mb/s")
    Strip {
        listOf("Compact", "Normal", "High").forEachIndexed { i, title ->
            Choice(title, video.tier == i) { change(cut.copy(video = video.copy(tier = i))) }
        }
    }
}
