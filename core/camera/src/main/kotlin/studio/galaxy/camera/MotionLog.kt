package studio.galaxy.camera

import android.content.Context
import android.hardware.*
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.*
import java.io.File
import java.util.zip.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*

private fun motionFile(ctx:Context,stem:String,part:String):File {
    require(isGpuStem(stem) && part in setOf("imu","frames","meta"))
    return File(gpuFolder(ctx),"$stem-$part."+if(part=="meta")"json" else "csv")
}

/** Preview and export share the same per-frame correction path. */
suspend fun clipMotion(ctx:Context,source:JsonObject,n:Int,mode:Int)=
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){readMotion(ctx,source,n,mode)}

internal fun readMotion(ctx:Context,source:JsonObject,n:Int,mode:Int):Array<Warp> {
    require(n in 3..180000)
    val stem=source.getValue("session").jsonPrimitive.content
    val meta=source.getValue("motion").jsonObject
    require(meta["error"]==JsonNull && meta["cameraClock"]==JsonPrimitive("REALTIME"))
    val time=LongArray(n);val skew=LongArray(n)
    motionFile(ctx,stem,"frames").bufferedReader().use{reader->
        reader.readLine()
        repeat(n){i->
            val row=checkNotNull(reader.readLine()).split(',')
            time[i]=row[1].toLong()
            if(row.getOrNull(3)?.toLongOrNull()==time[i])skew[i]=row.getOrNull(5)?.toLongOrNull()?:0
        }
        require(reader.readLine()==null)
    }
    val angle=Array(3){DoubleArray(n)}
    motionFile(ctx,stem,"imu").bufferedReader().use{reader->
        reader.readLine()
        var stamp=-1L;var z=DoubleArray(3);var i=0
        while(i<n){
            val row=checkNotNull(reader.readLine()){"Motion ends before video"}.split(',')
            if(row[1]!="gyro")continue
            val t=row[0].toLong();val a=DoubleArray(3){row[it+5].toDouble()}
            if(stamp>=0)require(t-stamp in 1..50_000_000L){"Gyro gap"}
            while(i<n && time[i]<=t){
                require(stamp>=0 && time[i]>=stamp){"Motion starts after video"}
                for(k in 0..2)angle[k][i]=z[k]+(a[k]-z[k])*(time[i]-stamp)/(t-stamp)
                i++
            }
            stamp=t;z=a
        }
    }
    if(mode==3)require(skew.count{it in 1..50_000_000L}>=n*.9){"Scanline correction needs 90% matched skew metadata"}
    val orientation=meta["sensorOrientation"]?.jsonPrimitive?.intOrNull?:0
    val focal=meta["focalRatio"]?.jsonPrimitive?.floatOrNull
    require(mode==1 || focal!=null){"Multi-axis correction needs a new take with lens data"}
    return motionPath(time,angle,skew,orientation,focal?:1f,mode)
}

internal class MotionLog(private val ctx:Context,private val stem:String,private val plan:GpuPlan):SensorEventListener {
    private val manager=ctx.getSystemService(SensorManager::class.java)
    private val worker=HandlerThread("Take motion")
    private val gyro=AngularTrack()
    private var imu:java.io.BufferedWriter?=null
    private var frames:java.io.BufferedWriter?=null
    private var frameCount=0
    private val matches=ResultWindow()
    private var lastStamp=-1L
    private var lastMatched=false
    private var accelCount=0
    private var accel=false
    private var lastAccel=-1L
    @Volatile private var problem:String?=null
    private var realtime=false
    private var orientation=0
    private var focalRatio:Float?=null
    private val base=SystemClock.elapsedRealtimeNanos()
    fun start(){
        try {
            val cc=ctx.getSystemService(CameraManager::class.java).getCameraCharacteristics(checkNotNull(plan.cameraId))
            realtime=cc[C.SENSOR_INFO_TIMESTAMP_SOURCE]==C.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
            orientation=cc[C.SENSOR_ORIENTATION]?:0
            val width=cc[C.SENSOR_INFO_PHYSICAL_SIZE]?.width?:0f
            if(width>0f)focalRatio=cc[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()?.let{it/width}?.takeIf{it in .1f..3f}
            val sensor=checkNotNull(manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)){"Gyroscope unavailable"}
            imu=motionFile(ctx,stem,"imu").bufferedWriter()
            frames=motionFile(ctx,stem,"frames").bufferedWriter()
            imu!!.write("device_ns,type,x,y,z,angle_x,angle_y,angle_z,smoothed_x,smoothed_y,smoothed_z\n")
            frames!!.write("pts_ns,texture_ns,arrival_ns,matched_result_ns,exposure_ns,rolling_skew_ns,ois,eis\n")
            worker.start()
            val handler=Handler(worker.looper)
            check(manager.registerListener(this,sensor,10000,handler)){"Gyroscope refused"}
            accel=manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let{manager.registerListener(this,it,10000,handler)}==true
        }catch(e:Exception){problem=e.message?:"Motion unavailable"}
    }
    override fun onAccuracyChanged(sensor:Sensor?,accuracy:Int)=Unit
    @Synchronized override fun onSensorChanged(event:SensorEvent) {
        if(problem!=null)return
        val w=imu?:return
        try{
            val t=event.timestamp
            val a=event.values
            val x=a[0];val y=a[1];val z=a[2]
            if(event.sensor.type==Sensor.TYPE_GYROSCOPE){
                if(!gyro.push(t,x,y,z))return
                w.write("$t,gyro,$x,$y,$z,${gyro.angle.joinToString(",")},${gyro.filtered.joinToString(",")}\n")
            }else if(t>lastAccel && x.isFinite() && y.isFinite() && z.isFinite()){
                lastAccel=t;accelCount++
                w.write("$t,accel,$x,$y,$z,,,,,,\n")
            }
        }catch(e:Exception){problem="Sensor write failed"}
    }
    fun frame(pts:Long,stamp:Long,now:Long,camera:TextureCamera){
        if(problem!=null)return
        try{
            lastStamp=stamp
            lastMatched=false
            matches.add(pts,stamp,now,{key->
                camera.frameMeta(key).also{if(key==stamp && it!=null)lastMatched=true}
            }){frames?.write(it)}
            frameCount++
        }catch(e:Exception){problem="Frame log failed"}
    }
    fun finish(camera:TextureCamera?):JsonObject {
        runCatching{manager.unregisterListener(this)}
        if(worker.isAlive){worker.quitSafely();worker.join(1500)}
        // Only wait after recording ends, while the camera callback is alive.
        if(problem==null && camera!=null && frameCount>0){
            try{
                if(!lastMatched){
                    val deadline=SystemClock.elapsedRealtime()+100
                    while(!camera.received(lastStamp) && SystemClock.elapsedRealtime()<deadline)SystemClock.sleep(4)
                }
                matches.flush(camera::frameMeta){frames?.write(it)}
            }catch(e:Exception){problem="Frame flush failed"}
        }
        synchronized(this){
            try{imu?.close()}catch(e:Exception){problem="Sensor flush failed"}
            imu=null
            try{frames?.close()}catch(e:Exception){problem="Frame flush failed"}
        }
        if(gyro.samples<2 || frameCount==0)problem=problem?:"Insufficient samples"
        val data=buildJsonObject {
            put("version",3);put("focalRatio",focalRatio);put("session",stem);put("lens",plan.cameraId);put("height",plan.height)
            put("cameraClock",if(realtime)"REALTIME" else "UNKNOWN");put("sensorOrientation",orientation)
            put("originElapsedNs",base);put("nominalHz",100);put("gyroHz",gyro.hz);put("gyro",gyro.samples)
            put("gapsOver50ms",gyro.gaps);put("rejected",gyro.rejected);put("accelAvailable",accel)
            put("accel",accelCount);put("frames",frameCount);put("matchedResults",matches.matched);put("lateMatches",matches.late);put("unmatched",frameCount-matches.matched);put("error",problem)
            put("axes","Android device XYZ, rad/s, m/s^2. Integrated and smoothed radians. No axis conversion.")
            put("timing","Result fields require exact timestamp match within a 12-frame window. Missing callbacks leave empty fields. Offset and lens calibration pending.")
        }
        motionFile(ctx,stem,"meta").writeText(data.toString())
        return data
    }
}

suspend fun exportMotion(ctx:Context,stem:String,uri:Uri)=withContext(Dispatchers.IO){
    val files=listOf("meta","frames","imu").map{motionFile(ctx,stem,it)}
    check(files.all{it.isFile && it.length()>0}){"Motion files unavailable"}
    ZipOutputStream(checkNotNull(ctx.contentResolver.openOutputStream(uri,"wt"))).use{out->
        for(f in files){
            ensureActive()
            out.putNextEntry(ZipEntry(f.name))
            f.inputStream().use{it.copyTo(out)}
            out.closeEntry()
        }
    }
}
