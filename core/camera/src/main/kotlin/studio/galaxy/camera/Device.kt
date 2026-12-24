package studio.galaxy.camera

import android.app.ActivityManager
import android.content.Context
import android.os.storage.StorageManager
import android.hardware.*
import android.hardware.display.DisplayManager
import android.media.*
import android.opengl.*
import android.os.*
import android.view.Display
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import kotlin.math.*

internal fun Any?.encoded(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is Boolean -> JsonPrimitive(this)
    is Number -> if (toDouble().isFinite()) JsonPrimitive(this) else JsonNull
    is IntArray -> toList().encoded()
    is LongArray -> toList().encoded()
    is FloatArray -> toList().encoded()
    is DoubleArray -> toList().encoded()
    is ByteArray -> toList().encoded()
    is Array<*> -> toList().encoded()
    is Iterable<*> -> JsonArray(map { it.encoded() })
    is android.util.Range<*> -> listOf(lower,upper).encoded()
    is android.util.Pair<*,*> -> listOf(first,second).encoded()
    is android.util.Size -> listOf(width,height).encoded()
    is android.hardware.camera2.params.RggbChannelVector -> listOf(red,greenEven,greenOdd,blue).encoded()
    is android.hardware.camera2.params.ColorSpaceTransform -> List(9) { getElement(it%3,it/3).toDouble() }.encoded()
    else -> JsonPrimitive(toString().take(512))
}

internal fun JsonObjectBuilder.field(name: String, value: () -> Any?) {
    put(name, runCatching { value().encoded() }.getOrDefault(JsonNull))
}

private fun gpu(): JsonObject {
    val d=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    check(d != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(d,null,0,null,0))
    var ctx=EGL14.EGL_NO_CONTEXT
    var surface=EGL14.EGL_NO_SURFACE
    try {
        val configs=arrayOfNulls<EGLConfig>(1)
        val cfg=intArrayOf(EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,EGL14.EGL_RENDERABLE_TYPE,
            EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_NONE)
        check(EGL14.eglChooseConfig(d,cfg,0,configs,0,1,IntArray(1),0) && configs[0]!=null)
        ctx=EGL14.eglCreateContext(d,configs[0],EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,3,EGL14.EGL_NONE),0)
        surface=EGL14.eglCreatePbufferSurface(d,configs[0],
            intArrayOf(EGL14.EGL_WIDTH,1,EGL14.EGL_HEIGHT,1,EGL14.EGL_NONE),0)
        check(EGL14.eglMakeCurrent(d,surface,surface,ctx))
        return buildJsonObject {
            put("renderer",GLES20.glGetString(GLES20.GL_RENDERER))
            put("version",GLES20.glGetString(GLES20.GL_VERSION))
            field("extensions") { GLES20.glGetString(GLES20.GL_EXTENSIONS)?.split(' ') }
            field("max3dTextureSize") { IntArray(1).also { GLES30.glGetIntegerv(GLES30.GL_MAX_3D_TEXTURE_SIZE,it,0) }[0] }
        }
    } finally {
        EGL14.eglMakeCurrent(d,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
        if(surface!=EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(d,surface)
        if(ctx!=EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(d,ctx)
        EGL14.eglTerminate(d)
    }
}

private suspend fun motionRates(manager: SensorManager): JsonObject {
    val samples=mutableMapOf<Int,MutableList<Long>>()
    val listener=object: SensorEventListener {
        override fun onAccuracyChanged(s: Sensor?,accuracy: Int) {}
        override fun onSensorChanged(e: SensorEvent) {
            synchronized(samples) { samples[e.sensor.type]?.add(e.timestamp) }
        }
    }
    try {
        for (type in listOf(Sensor.TYPE_GYROSCOPE,Sensor.TYPE_ACCELEROMETER)) {
            val sensor=manager.getDefaultSensor(type) ?: continue
            synchronized(samples) { samples[type]=mutableListOf() }
            manager.registerListener(listener,sensor,10_000,Handler(Looper.getMainLooper()))
        }
        delay(1200)
    } finally { manager.unregisterListener(listener) }
    return buildJsonObject {
        put("requestedPeriodUs",10000)
        synchronized(samples) {
            for ((type,ts) in samples) if (ts.size>1 && ts.last()>ts.first())
                put(if(type==Sensor.TYPE_GYROSCOPE) "gyroHz" else "accelHz",1e9*(ts.size-1)/(ts.last()-ts.first()))
        }
    }
}

internal suspend fun device(c: Context): JsonObject {
    val sm=c.getSystemService(SensorManager::class.java)
    val rates=runCatching { motionRates(sm) }.getOrNull()
    return buildJsonObject {
        put("model",Build.MODEL); put("manufacturer",Build.MANUFACTURER); put("device",Build.DEVICE)
        put("product",Build.PRODUCT); put("soc",Build.SOC_MODEL); put("socManufacturer",Build.SOC_MANUFACTURER)
        put("firmwareFingerprint",Build.FINGERPRINT); put("sdk",Build.VERSION.SDK_INT)
        field("ramBytes") { ActivityManager.MemoryInfo().also { c.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem }
        field("freeBytes") { StatFs(c.filesDir.absolutePath).availableBytes }
        field("allocatableBytes") { c.getSystemService(StorageManager::class.java).getAllocatableBytes(StorageManager.UUID_DEFAULT) }
        field("displayRefreshHz") { c.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            ?.supportedModes?.map { it.refreshRate }?.distinct() }
        field("gpu") { gpu() }
        field("vulkan") { c.packageManager.systemAvailableFeatures.filter { it.name?.contains("vulkan")==true }
            .map { "${it.name}=${it.version}" } }
        put("thermalStatusApi",true)
        field("thermalStatus") { c.getSystemService(PowerManager::class.java).currentThermalStatus }
        field("sensors") { sm.getSensorList(Sensor.TYPE_ALL).map {
            buildJsonObject {
                put("name",it.name); put("type",it.stringType); put("minDelayUs",it.minDelay)
                field("resolution"){it.resolution}; field("range"){it.maximumRange}
            }
        } }
        field("motionSampling"){ rates }
        field("audioInputs") { c.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS).map {
            buildJsonObject { put("type",it.type); field("sampleRates"){it.sampleRates};field("channels"){it.channelCounts};field("encodings"){it.encodings} }
        } }
    }
}

internal val sizes=listOf(1920 to 1080,3840 to 2160)
internal data class Encoders(val details: List<JsonObject>,val hardware30: Set<Int>)
internal fun encoders(): Encoders {
    val results=mutableListOf<JsonObject>()
    val approved=mutableSetOf<Int>()
    for (codec in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder && !it.isAlias }) {
        for (mime in codec.supportedTypes.filter { it.startsWith("video/") }) {
            results += buildJsonObject {
                put("name",codec.name); put("mime",mime); put("hardware",codec.isHardwareAccelerated)
                val caps=runCatching { codec.getCapabilitiesForType(mime) }.getOrNull() ?: return@buildJsonObject
                val v=caps.videoCapabilities ?: return@buildJsonObject
                val surface=MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats
                put("surfaceInput",surface)
                field("profiles"){ caps.profileLevels.map { listOf(it.profile,it.level) } }
                field("colorFormats"){caps.colorFormats}; field("bitrates"){v.bitrateRange}
                field("widths"){v.supportedWidths}; field("heights"){v.supportedHeights}
                field("bitrateModes"){(0..3).filter { caps.encoderCapabilities?.isBitrateModeSupported(it)==true }}
                field("performancePoints"){v.supportedPerformancePoints}
                for ((w,h) in sizes) for (fps in listOf(24,25,30,50,60,120,240)) {
                    val ok=runCatching { v.areSizeAndRateSupported(w,h,fps.toDouble()) }.getOrDefault(false)
                    put("${w}x${h}@$fps",ok)
                    if (ok && fps==30 && surface && codec.isHardwareAccelerated && mime in listOf("video/avc","video/hevc")) approved+=w
                }
            }
        }
    }
    return Encoders(results,approved)
}
