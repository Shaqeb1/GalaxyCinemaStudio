package studio.galaxy.camera

import android.content.Context
import android.graphics.Bitmap
import android.opengl.Matrix
import android.view.Surface
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import studio.galaxy.model.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

// One Camera2 owner, one EGL thread, one replaceable frame and one pending colour upload.
class ProMonitor(initial:Emulsion) {
    val wanted=MutableStateFlow(initial)
    val displayed=MutableStateFlow<Emulsion?>(null)
    val scene=MutableStateFlow<Bitmap?>(null)
    @Volatile var browsing=false

    suspend fun run(ctx:Context,plan:PhotoPlan,output:Surface,session:suspend (Surface)->Unit){
        val dispatcher=Executors.newSingleThreadExecutor{Thread(it,"Pro finder")}.asCoroutineDispatcher()
        try{
            withContext(dispatcher){
                val gl=FinderGl()
                try{
                    gl.open(ctx)
                    val window=gl.window(output)
                    try{
                        val source=gl.inputTexture(plan.preview.width,plan.preview.height)
                        val input=Surface(source)
                        val frames=Channel<Unit>(Channel.CONFLATED)
                        try{
                            source.setOnFrameAvailableListener{frames.trySend(Unit)}
                            val matrix=FloatArray(16)
                            Matrix.setIdentityM(matrix,0)
                            Matrix.translateM(matrix,0,.5f,.5f,0f)
                            Matrix.rotateM(matrix,0,plan.turn.toFloat(),0f,0f,1f)
                            Matrix.translateM(matrix,0,-.5f,-.5f,0f)
                            val w=if(plan.turn%180==0)plan.preview.width else plan.preview.height
                            val h=if(plan.turn%180==0)plan.preview.height else plan.preview.width
                            val pending=AtomicReference<Pair<Emulsion,FloatArray>?>(null)
                            coroutineScope {
                                launch(Dispatchers.Default){
                                    wanted.collect{look->
                                        val table=emulsionLut(look)
                                        if(look==wanted.value)pending.set(look to table)
                                    }
                                }
                                launch(Dispatchers.Main){session(input);error("Camera session ended")}
                                var next=0L
                                while(isActive){
                                    withTimeoutOrNull(12000){frames.receive()}?:error("No preview frames")
                                    pending.getAndSet(null)?.let{(look,table)->
                                        if(look==wanted.value)gl.upload(look,table,false)
                                    }
                                    if(gl.active==null){source.updateTexImage();continue}
                                    gl.proFrame(window,source,w,h,matrix)
                                    displayed.value=gl.active
                                    val now=android.os.SystemClock.elapsedRealtime()
                                    if(browsing && now>=next){
                                        next=now+1100
                                        scene.value=gl.sample(null,w,h)
                                    }
                                    if(!browsing)scene.value=null
                                }
                            }
                        }finally{
                            source.setOnFrameAvailableListener(null)
                            frames.close()
                            input.release()
                            source.release()
                            displayed.value=null
                            scene.value=null
                        }
                    }finally{gl.release(window)}
                }finally{gl.close()}
            }
        }finally{dispatcher.close()}
    }
}
