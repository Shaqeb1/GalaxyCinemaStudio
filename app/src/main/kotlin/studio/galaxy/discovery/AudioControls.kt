package studio.galaxy.discovery

import androidx.compose.runtime.*
import studio.galaxy.camera.*

@Composable internal fun AudioControls(activity:MainActivity,s:AudioSetup,change:(AudioSetup)->Unit){
    var devices by remember{mutableStateOf(audioInputs(activity))}
    Section("Input","48 kHz")
    Caption("Android may choose another input.")
    Strip{
        Choice("Auto input",s.device==null){change(s.copy(device=null))}
        devices.forEach{device->Choice("${device.productName} #${device.id}",s.device==device.id){change(s.copy(device=device.id))}}
        Choice("Refresh"){devices=audioInputs(activity)}
    }
    Strip{
        Choice("Mono",s.channels==1){change(s.copy(channels=1))}
        Choice("Stereo",s.channels==2){change(s.copy(channels=2))}
    }
    Section("AAC bitrate")
    Strip{
        for(k in listOf(96,128,192,256))Choice("$k kb/s",s.bitrate==k*1000){change(s.copy(bitrate=k*1000))}
    }
    Section("Sync offset")
    Strip{
        Choice("−10 ms",enabled=s.advanceMs> -250){change(s.copy(advanceMs=s.advanceMs-10))}
        Choice("Advance ${s.advanceMs} ms · reset"){change(s.copy(advanceMs=0))}
        Choice("+10 ms",enabled=s.advanceMs<250){change(s.copy(advanceMs=s.advanceMs+10))}
    }
    Caption("48 kHz requested · positive values trim more from the start. Review sync in Gallery.")
}
