package studio.galaxy.discovery

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.*


@Composable internal fun RenderProgress(activity:MainActivity){
    StudioPrompt(onDismissRequest={},title={Text("Rendering copy")},text={
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
            LinearProgressIndicator(progress={RenderState.percent/100f},modifier=Modifier.fillMaxWidth())
            Caption("${RenderState.percent}%   ·   The camera will be available after export. You can switch apps while it runs.")
        }
    },confirmButton={TextButton(onClick={activity.moveTaskToBack(true)}){Text("Run in background")}},
      dismissButton={TextButton(onClick={
        activity.startService(android.content.Intent(activity,RenderService::class.java).setAction("cancel"))
      }){Text("Cancel export")}})
}
