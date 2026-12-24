package studio.galaxy.discovery

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import studio.galaxy.camera.playClip
import studio.galaxy.model.*

@Composable
internal fun ClipPlayback(activity:MainActivity,source:JsonObject,cut:Cut,look:Int,strength:Int,
                          lut:String?,film:Film,position:Float,path:Array<Warp>?,
                          onPosition:(Float)->Unit,onStop:(String?)->Unit){
    var output by remember{mutableStateOf<SurfaceTexture?>(null)}
    val latestStop by rememberUpdatedState(onStop)
    val latestProgress by rememberUpdatedState(onPosition)
    DisposableEffect(activity){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE)latestStop(null)
        }
        activity.lifecycle.addObserver(observer)
        onDispose{activity.lifecycle.removeObserver(observer)}
    }
    AndroidView(factory={context->
        TextureView(context).apply{
            keepScreenOn=true
            contentDescription="Graded video preview"
            surfaceTextureListener=object:TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture:SurfaceTexture,w:Int,h:Int){output=texture}
                override fun onSurfaceTextureDestroyed(texture:SurfaceTexture):Boolean{
                    if(output===texture)output=null
                    return true
                }
                override fun onSurfaceTextureSizeChanged(texture:SurfaceTexture,w:Int,h:Int){}
                override fun onSurfaceTextureUpdated(texture:SurfaceTexture){}
            }
        }
    },modifier=Modifier.fillMaxSize())
    LaunchedEffect(output){
        val texture=output?:return@LaunchedEffect
        val target=Surface(texture)
        val owner=coroutineContext.job
        try{
            var previous=-1f
            playClip(activity,source,target,cut,look,strength,lut,film,position,path){fraction->
                if(previous<0 || fraction==1f || fraction-previous>=.00002f){
                    previous=fraction
                    if(owner.isActive)latestProgress(fraction)
                }
            }
            latestStop(null)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){
            if(owner.isActive)latestStop("Playback unavailable · scrub to review frames.")
        }finally{target.release()}
    }
}
