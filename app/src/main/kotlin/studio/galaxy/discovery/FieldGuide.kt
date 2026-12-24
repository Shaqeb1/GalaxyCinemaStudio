package studio.galaxy.discovery

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp

@Composable internal fun FieldGuide(close:()->Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest=close,
        properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp),contentAlignment=Alignment.BottomCenter){
            val available=maxHeight
            val wide=maxWidth>available
            Box(Modifier.widthIn(max=520.dp)){
                ControlSheet("Field guide",wide,available,null,null,close){
                    Section("Photo and Video")
                    Text("Tap the shutter to open the camera. Tap inside the frame to meter, then use the exposure button beside the marker. Pinch to zoom. Tap a selected zoom value to open its dial.")
                    Section("Looks and framing")
                    Text("Tap the three circles. Swipe to preview each look. Compare with Original, then release comparison before capture. Tap the ratio to change framing. Photo keeps the original and saves an edited copy when needed.")
                    Section("Subject focus")
                    Text("Tap the eye in Photo or Video. In Pro photo and Cinema, open Focus and turn on Face priority. Supported cameras can target an eye or fall back to the face. Check sharpness in Gallery.")
                    Section("Pro photo")
                    Text("Tap DNG to choose a tested lens and file pairing. Choose a readout to adjust it. Hold a dial to reset. Develop the original in Gallery.")
                    Section("Cinema")
                    Text("Start with a silent Video recording of at least 12 seconds at HD 30, Original and Native. In Cinema, Clean previews your grade and Bake records it. The monitor button opens scopes. Double-tap the image to hide controls.")
                    Section("Saving and privacy")
                    Text("Tap the square to save a recording. Cinema can make a separate sound copy when the microphone is armed. Publish a copy from Gallery before uninstalling. Trash hides files without freeing storage.")
                }
            }
        }
    }
}
