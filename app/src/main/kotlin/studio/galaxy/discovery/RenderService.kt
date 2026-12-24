package studio.galaxy.discovery

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import studio.galaxy.camera.renderCopy
import studio.galaxy.model.*

/** Single explicitly requested local render. No camera, location or microphone access. */
internal data class RenderRequest(val row:JsonObject,val look:Int,val amount:Int,val lut:String?,val film:Film,val cut:Cut)
internal object RenderState {
    var request by mutableStateOf<RenderRequest?>(null)
    var percent by mutableIntStateOf(0)
    var result by mutableStateOf("")
    var revision by mutableIntStateOf(0)
    fun start(context:Context,next:RenderRequest){
        if(request!=null)return
        percent=0;result="";request=next
        try{context.startForegroundService(Intent(context,RenderService::class.java))}
        catch(e:Exception){finish("Could not start export · original preserved")}
    }
    fun finish(text:String){request=null;result=text;revision++}
}

class RenderService:Service(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val manager by lazy{getSystemService(NotificationManager::class.java)}
    private var task:Job?=null
    private var current:RenderRequest?=null
    private fun note(n:Int):Notification{
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
        val cancel=PendingIntent.getService(this,1,Intent(this,RenderService::class.java).setAction("cancel"),PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this,"renders").setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Cinema Explorer").setContentText("Rendering local copy · $n%")
            .setOngoing(true).setOnlyAlertOnce(true).setProgress(100,n,n==0).setContentIntent(open)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?,"Cancel",cancel).build()).build()
    }
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action=="cancel"){task?.cancel()?:stopSelf();return START_NOT_STICKY}
        if(task?.isActive==true)return START_NOT_STICKY
        val job=RenderState.request
        if(job==null){stopSelf();return START_NOT_STICKY}
        current=job
        val serviceType=if(Build.VERSION.SDK_INT>=35)ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        try{
            manager.createNotificationChannel(NotificationChannel("renders","Local exports",NotificationManager.IMPORTANCE_LOW))
            startForeground(81,note(0),serviceType)
        }catch(e:Exception){current=null;RenderState.finish("Background export unavailable");stopSelf();return START_NOT_STICKY}
        task=scope.launch{
            var result="Cancelled · original preserved"
            try{
                var last=-1
                renderCopy(applicationContext,job.row,job.look,job.amount,job.lut,job.film,job.cut){n->
                    if(n!=last){
                        last=n
                        scope.launch{
                            if(current===job){
                                RenderState.percent=n
                                if(n%5==0 && manager.areNotificationsEnabled())runCatching{startForeground(81,note(n),serviceType)}
                            }
                        }
                    }
                }
                result=when{
                    !job.cut.retainAudio(job.row.field("audio")=="true")->"Saved silent SDR copy · original unchanged"
                    job.cut.speed>1->"Saved SDR copy with retimed AAC · original unchanged"
                    else->"Saved SDR copy with AAC · original unchanged"
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){result=e.message?.take(110)?:"Export failed · original preserved"}
            finally{
                if(current===job){
                    current=null
                    RenderState.finish(result)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }
    override fun onTimeout(startId:Int,fgsType:Int){task?.cancel();stopSelf()}
    override fun onDestroy(){
        scope.cancel()
        if(current!=null && RenderState.request===current)RenderState.finish("Export interrupted · original preserved")
        current=null
        super.onDestroy()
    }
}
