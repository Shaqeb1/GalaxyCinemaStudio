package studio.galaxy.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.DataSpace
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES30.*
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.DynamicRange
import androidx.camera.core.ProcessingException
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import studio.galaxy.model.frames
import studio.galaxy.model.normalizeRearTexture
import studio.galaxy.model.Emulsion
import studio.galaxy.model.forMonitor
import studio.galaxy.model.emulsionLut
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** CameraX owns the session, recording and audio clock. This effect owns only its GL resources. */
internal class FinderEffect(
    ctx: Context, private val video: Boolean, initial: Emulsion, private val failed: (Throwable) -> Unit
) : SurfaceProcessor, AutoCloseable {
    private val app = ctx.applicationContext
    private val thread = HandlerThread("Finder GL").apply { start() }
    private val handler = Handler(thread.looper)
    private val closed = AtomicBoolean()
    // A late request after shutdown still needs a negative answer. No GL calls on this path.
    private val executor = Executor { if (!handler.post(it)) it.run() }
    val effect: CameraEffect = object : CameraEffect(
        if (video) CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE else CameraEffect.PREVIEW,
        executor, this@FinderEffect, { error -> fail(error.cause ?: error) }
    ) {}

    private data class Grade(val recipe: Emulsion, val data: FloatArray)
    private val compiler = CoroutineScope(Dispatchers.Default + Job())
    private val wanted = MutableStateFlow(initial)
    private val prepared = AtomicReference<Grade?>()
    private data class Framing(val crop:Int,val turn:Int)
    private data class Presented(val recipe:Emulsion,val framing:Framing)
    @Volatile private var framing = Framing(0,0)
    @Volatile private var shown: Presented? = null

    init {
        // StateFlow conflates rapid slider changes. One build and at most one pending upload.
        compiler.launch {
            try {
                wanted.collect { value ->
                    val data = emulsionLut(value)
                    if (isActive && value == wanted.value) prepared.set(Grade(value, data))
                }
            } catch (e: Exception) {
                if (isActive) fail(e)
            }
        }
    }

    // The rail asks only while visible. Never let the UI build up readbacks on the camera thread.
    private val pendingSample = AtomicReference<((Bitmap) -> Unit)?>(null)
    fun requestSwatch(receive: (Bitmap) -> Unit) =
        !closed.get() && pendingSample.compareAndSet(null, receive)

    fun update(value: Emulsion,crop:Int,turn:Int) {
        framing=if(video)Framing(0,0) else Framing(crop,turn)
        wanted.value=value
    }
    fun ready(value: Emulsion,crop:Int):Boolean {
        val frame=framing
        return !closed.get() && frame.crop==crop && wanted.value==value && shown==Presented(value,frame)
    }

    private fun fail(error: Throwable) {
        if (shutdown()) app.mainExecutor.execute { failed(error) }
    }

    // Everything below runs on the GL handler, except initiating shutdown.
    private val graphics = FinderGl()
    private val windows = linkedMapOf<SurfaceOutput, EGLSurface>()
    private var inputCount = 0
    private var latest: SurfaceTexture? = null
    private var stopping = false
    private var lastTime = Long.MIN_VALUE

    override fun onInputSurface(request: SurfaceRequest) {
        if (closed.get()) {
            request.willNotProvideSurface()
            return
        }
        var texture: SurfaceTexture? = null
        var surface: Surface? = null
        val names = IntArray(1)
        try {
            check(request.dynamicRange == DynamicRange.SDR) { "Finder looks require SDR" }
            graphics.open(app)
            glGenTextures(1, names, 0)
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, names[0])
            sampling(GL_TEXTURE_EXTERNAL_OES)
            val source = SurfaceTexture(names[0])
            texture = source
            source.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            val input = Surface(source)
            surface = input
            // Keep only one draw pending. updateTexImage latches the latest available buffer.
            var pending = false
            val draw = Runnable {
                pending = false
                if (!closed.get() && !source.isReleased) {
                    try {
                        glBindTexture(GL_TEXTURE_EXTERNAL_OES, names[0])
                        source.updateTexImage()
                        // Drain an older overlapping input without sending its frames downstream.
                        if (source === latest) render(source)
                    } catch (e: Exception) {
                        fail(e)
                    }
                }
            }
            source.setOnFrameAvailableListener({
                if (!pending && !closed.get()) pending = handler.post(draw)
            }, handler)
            request.provideSurface(input, executor) {
                source.setOnFrameAvailableListener(null)
                handler.removeCallbacks(draw)
                if (latest === source) latest = null
                input.release()
                source.release()
                glDeleteTextures(1, names, 0)
                inputCount--
                finishIfIdle()
            }
            inputCount++
            latest = source
        } catch (e: Exception) {
            surface?.release()
            texture?.release()
            if (names[0] != 0) glDeleteTextures(1, names, 0)
            request.willNotProvideSurface()
            throw ProcessingException().apply { initCause(e) }
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        if (closed.get()) {
            surfaceOutput.close()
            return
        }
        try {
            graphics.open(app)
            val surface = surfaceOutput.getSurface(executor) { disconnect(surfaceOutput) }
            windows[surfaceOutput] = graphics.window(surface)
        } catch (e: Exception) {
            surfaceOutput.close()
            throw ProcessingException().apply { initCause(e) }
        }
    }

    private fun disconnect(output: SurfaceOutput) {
        val window = windows.remove(output) ?: return
        try {
            graphics.release(window)
        } catch (e: Exception) {
            fail(e)
        } finally {
            // CameraX owns the native output Surface.
            output.close()
        }
    }

    private fun render(source: SurfaceTexture) {
        val ns = source.timestamp
        if (windows.isEmpty() || ns <= lastTime) return
        val next = prepared.getAndSet(null)
        if (next != null && next.recipe == wanted.value) graphics.upload(next.recipe, next.data, video)
        val recipe = graphics.active ?: return // Never send an ungraded first frame.
        // SurfaceTexture also declares depth and compressed payload constants. CameraX
        // supplies an SDR video stream here, never a depth map or a compressed still.
        @android.annotation.SuppressLint("WrongConstant")
        val transfer = if (Build.VERSION.SDK_INT >= 33) DataSpace.getTransfer(source.dataSpace) else 0
        if (Build.VERSION.SDK_INT >= 33) {
            check(transfer != DataSpace.TRANSFER_ST2084 && transfer != DataSpace.TRANSFER_HLG) {
                "HDR cannot be processed by an SDR look"
            }
        }
        val rec709 = Build.VERSION.SDK_INT >= 33 && transfer == DataSpace.TRANSFER_SMPTE_170M
        val seed = if (video) (ns % 4_096_000_000_000L) / 1e9f else 0f
        graphics.begin(source, rec709, seed)
        val area=framing
        for ((output, window) in windows) graphics.draw(output, window, ns,area.crop,area.turn)
        pendingSample.getAndSet(null)?.let { receive ->
            val output = windows.keys.firstOrNull { it.targets and CameraEffect.PREVIEW != 0 } ?: windows.keys.first()
            graphics.sample(output)?.let { bitmap ->
                app.mainExecutor.execute { if (!closed.get()) receive(bitmap) }
            }
        }
        lastTime = ns
        if(shown?.recipe!=recipe || shown?.framing!=area)shown = Presented(recipe,area)
    }

    override fun close() { shutdown() }

    private fun shutdown(): Boolean {
        if (!closed.compareAndSet(false, true)) return false
        compiler.cancel()
        handler.post {
            stopping = true
            windows.keys.toList().forEach(::disconnect)
            finishIfIdle()
        }
        return true
    }

    private fun finishIfIdle() {
        // Never abandon an input before CameraX's provideSurface result callback.
        if (stopping && inputCount == 0) {
            graphics.close()
            thread.quitSafely()
        }
    }
}

private fun sampling(target: Int) {
    glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
    glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
    glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    if (target == GL_TEXTURE_3D) glTexParameteri(target, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE)
}

internal class FinderGl : AutoCloseable {
    private var display = EGL_NO_DISPLAY
    private var context = EGL_NO_CONTEXT
    private lateinit var config: EGLConfig
    private var idle = EGL_NO_SURFACE
    private var program = 0
    private var sampleSurface = EGL_NO_SURFACE
    private val side = 120
    private val readback by lazy { ByteBuffer.allocateDirect(side * side * 4).order(ByteOrder.nativeOrder()) }
    private val cube = IntArray(1)
    private val values by lazy {
        ByteBuffer.allocateDirect(33 * 33 * 33 * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
    private val sourceMatrix = FloatArray(16)
    private val targetMatrix = FloatArray(16)
    private var transform = -1
    private var printArea = -1
    private var printTurn = -1
    private var pixels = -1
    private var time = -1
    private var transfer = -1
    var active: Emulsion? = null
        private set

    private fun current(surface: EGLSurface) {
        check(eglMakeCurrent(display, surface, surface, context)) { "Finder EGL context lost" }
    }

    private fun attach(type: Int, text: String) {
        val shader = glCreateShader(type)
        glShaderSource(shader, text)
        glCompileShader(shader)
        val status = IntArray(1)
        glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { "Finder shader · " + glGetShaderInfoLog(shader).take(180) }
        glAttachShader(program, shader)
        glDeleteShader(shader)
    }

    private fun uniform(name: String) = glGetUniformLocation(program, name)

    fun open(app: Context) {
        if (program != 0) return
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(display != EGL_NO_DISPLAY && eglInitialize(display, null, 0, null, 0))
        val attributes = intArrayOf(
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT or EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, 0x40,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
            0x3142, 1, EGL_NONE // EGL_RECORDABLE_ANDROID
        )
        val choices = arrayOfNulls<EGLConfig>(1)
        val status = IntArray(1)
        check(eglChooseConfig(display, attributes, 0, choices, 0, 1, status, 0) && status[0] > 0) {
            "No recordable ES 3 configuration"
        }
        config = checkNotNull(choices[0])
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
        check(context != EGL_NO_CONTEXT)
        // A 1 px pbuffer keeps GL current while PreviewView swaps its window or before the first output.
        idle = eglCreatePbufferSurface(display, config, intArrayOf(EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE), 0)
        check(idle != EGL_NO_SURFACE)
        current(idle)
        program = glCreateProgram()
        attach(GL_VERTEX_SHADER, """#version 300 es
            out vec2 uv;
            void main() {
                uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            }
        """)
        attach(GL_FRAGMENT_SHADER, app.assets.open("record/finder.glsl").bufferedReader().use { it.readText() })
        glLinkProgram(program)
        glGetProgramiv(program, GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "Finder link · " + glGetProgramInfoLog(program).take(180) }
        glUseProgram(program)
        glUniform1i(uniform("cameraTexture"), 0)
        glUniform1i(uniform("lut"), 1)
        transform = uniform("transform")
        printArea = uniform("printArea")
        printTurn = uniform("printTurn")
        pixels = uniform("pixels")
        time = uniform("seed")
        transfer = uniform("rec709")
        glGenTextures(1, cube, 0)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_3D, cube[0])
        sampling(GL_TEXTURE_3D)
        glTexStorage3D(GL_TEXTURE_3D, 1, GL_RGB16F, 33, 33, 33)
        glActiveTexture(GL_TEXTURE0)
        check(glGetError() == GL_NO_ERROR) { "Finder texture setup failed" }
    }

    fun window(surface: Surface): EGLSurface =
        eglCreateWindowSurface(display, config, surface, intArrayOf(EGL_NONE), 0).also {
            check(it != EGL_NO_SURFACE) { "Finder window unavailable · ${eglGetError()}" }
        }

    fun release(window: EGLSurface) {
        try {
            current(idle)
        } finally {
            eglDestroySurface(display, window)
        }
    }

    fun upload(e: Emulsion, data: FloatArray, video: Boolean) {
        values.clear()
        values.put(data).flip()
        glActiveTexture(GL_TEXTURE1)
        glTexSubImage3D(GL_TEXTURE_3D, 0, 0, 0, 0, 33, 33, 33, GL_RGB, GL_FLOAT, values)
        glActiveTexture(GL_TEXTURE0)
        val s = e.strength
        val texture = e.forMonitor(video)
        glUniform4f(uniform("surfaceFx"), s * e.detail, s * e.clarity, s * e.softness, s * e.bloom)
        glUniform4f(uniform("textureFx"), s * texture.grain, e.size, s * texture.noise, s * e.vignette)
        glUniform1f(uniform("halation"), s * e.halation)
        check(glGetError() == GL_NO_ERROR) { "Finder look upload failed" }
        active = e
    }

    fun begin(source: SurfaceTexture, rec709: Boolean, seed: Float) {
        source.getTransformMatrix(sourceMatrix)
        glUniform1i(transfer, if (rec709) 1 else 0)
        glUniform1f(time, seed)
    }

    fun inputTexture(width:Int,height:Int):SurfaceTexture {
        val ids=IntArray(1)
        glGenTextures(1,ids,0)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES,ids[0])
        sampling(GL_TEXTURE_EXTERNAL_OES)
        return SurfaceTexture(ids[0]).apply { setDefaultBufferSize(width,height) }
    }

    fun proFrame(window:EGLSurface,source:SurfaceTexture,width:Int,height:Int,rotation:FloatArray) {
        current(window)
        source.updateTexImage()
        @android.annotation.SuppressLint("WrongConstant")
        val space=if(Build.VERSION.SDK_INT>=33) DataSpace.getTransfer(source.dataSpace) else 0
        if(Build.VERSION.SDK_INT>=33)check(space!=DataSpace.TRANSFER_ST2084 && space!=DataSpace.TRANSFER_HLG){"SDR preview required"}
        begin(source,Build.VERSION.SDK_INT>=33 && space==DataSpace.TRANSFER_SMPTE_170M,0f)
        normalizeRearTexture(sourceMatrix)
        android.opengl.Matrix.multiplyMM(targetMatrix,0,sourceMatrix,0,rotation,0)
        glUniformMatrix4fv(transform,1,false,targetMatrix,0)
        glUniform2f(pixels,width.toFloat(),height.toFloat())
        glViewport(0,0,width,height)
        glDrawArrays(GL_TRIANGLES,0,3)
        check(glGetError()==GL_NO_ERROR && eglSwapBuffers(display,window)){"Pro preview unavailable"}
    }

    fun sample(output: SurfaceOutput?,width:Int=0,height:Int=0): Bitmap? {
        if (sampleSurface == EGL_NO_SURFACE) {
            sampleSurface = eglCreatePbufferSurface(display, config, intArrayOf(EGL_WIDTH,side,EGL_HEIGHT,side,EGL_NONE),0)
            if (sampleSurface == EGL_NO_SURFACE) return null
        }
        current(sampleSurface)
        val flag = uniform("swatch")
        glUniform1i(flag,1)
        try {
            glViewport(0,0,side,side)
            output?.updateTransformMatrix(targetMatrix,sourceMatrix)
            glUniformMatrix4fv(transform,1,false,targetMatrix,0)
            glUniform2f(pixels,output?.size?.width?.toFloat()?:width.toFloat(),output?.size?.height?.toFloat()?:height.toFloat())
            glDrawArrays(GL_TRIANGLES,0,3)
            readback.clear()
            glReadPixels(0,0,side,side,GL_RGBA,GL_UNSIGNED_BYTE,readback)
            if (glGetError()!=GL_NO_ERROR) return null
            readback.rewind()
            return Bitmap.createBitmap(side,side,Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(readback) }
        } finally {
            glUniform1i(flag,0)
        }
    }

    fun draw(output: SurfaceOutput, window: EGLSurface, timestamp: Long,crop:Int,turn:Int) {
        current(window)
        val size = output.size
        glViewport(0, 0, size.width, size.height)
        output.updateTransformMatrix(targetMatrix, sourceMatrix)
        glUniformMatrix4fv(transform, 1, false, targetMatrix, 0)
        glUniform2f(pixels, size.width.toFloat(), size.height.toFloat())
        val rect=frames[crop].crop(size.width,size.height,turn)
        glUniform4f(printArea,rect.left.toFloat(),rect.top.toFloat(),rect.width.toFloat(),rect.height.toFloat())
        glUniform1i(printTurn,turn)
        glDrawArrays(GL_TRIANGLES, 0, 3)
        check(glGetError() == GL_NO_ERROR) { "Finder draw failed" }
        check(EGLExt.eglPresentationTimeANDROID(display, window, timestamp)) { "Finder timestamp rejected" }
        check(eglSwapBuffers(display, window)) { "Finder surface lost" }
    }

    override fun close() {
        if (display != EGL_NO_DISPLAY) {
            // Destroying our unshared context also drops any partially compiled shader or texture.
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
            if (sampleSurface != EGL_NO_SURFACE) eglDestroySurface(display, sampleSurface)
            if (idle != EGL_NO_SURFACE) eglDestroySurface(display, idle)
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
            eglTerminate(display)
        }
        eglReleaseThread()
    }
}
