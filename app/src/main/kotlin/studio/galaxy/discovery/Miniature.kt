package studio.galaxy.discovery

import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import studio.galaxy.camera.*

private val thumbnails=android.util.LruCache<String,ImageBitmap>(16)
private val decoder=Semaphore(1)

/** One scaled still per settled seek. Share the Gallery decoder budget across dialogs. */
internal suspend fun clipFrame(ctx:MainActivity,name:String,timeUs:Long)=withContext(Dispatchers.IO){
    decoder.withPermit{
        ensureActive()
        val file=checkNotNull(reviewMovie(ctx,name)?:studioFile(ctx,name)){"Original clip missing"}
        val reader=MediaMetadataRetriever()
        try{
            reader.setDataSource(file.path)
            reader.getScaledFrameAtTime(timeUs,MediaMetadataRetriever.OPTION_CLOSEST,384,384)?.let{
                if(it.config==android.graphics.Bitmap.Config.HARDWARE)it.copy(android.graphics.Bitmap.Config.ARGB_8888,false) else it
            }
        }finally{reader.release()}
    }
}

@Composable internal fun Miniature(ctx:MainActivity,name:String,still:Boolean){
    val image by produceState<ImageBitmap?>(thumbnails.get(name),name){
        value=thumbnails.get(name)?:withContext(Dispatchers.IO){
            decoder.withPermit{
                runCatching{
                    val file=checkNotNull(if(still)studioFile(ctx,name) else reviewMovie(ctx,name)?:studioFile(ctx,name))
                    val bitmap=if(still)ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){d,info,_->
                        val n=maxOf(info.size.width,info.size.height)
                        d.setTargetSampleSize(maxOf(1,(n+319)/320))
                    } else {
                        val reader=MediaMetadataRetriever()
                        try{
                            reader.setDataSource(file.path)
                            reader.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,320,180)
                        }finally{reader.release()}
                    }
                    bitmap?.asImageBitmap()?.also{thumbnails.put(name,it)}
                }.getOrNull()
            }
        }
    }
    image?.let{Image(it,"Local preview",Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)}
}
