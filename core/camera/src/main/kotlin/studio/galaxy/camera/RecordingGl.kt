package studio.galaxy.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES30.*
import android.view.Surface
import studio.galaxy.model.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class MonitorFlags(val guides:Boolean=true,val zebra:Boolean=true,val peaking:Boolean=false,val split:Boolean=false,val falseColor:Boolean=false,
                         val matte:Int=0,val scopes:Boolean=false,val threshold:Int=95,val punch:Boolean=false,val clips:Boolean=false,val gridMode:Int=1,
                         val swatches:Boolean=false,val desqueeze:Desqueeze=Desqueeze.OFF,val safeArea:Boolean=false)

/** All EGL/GL calls, including SurfaceTexture updates, happen on the same dedicated thread. */
internal class RecordingGl(private val ctx:Context,private var plan:GpuPlan,initialTurn:Int,private val rearSensor:Int?=null,
                           private val clip:ClipFrame?=null):AutoCloseable {
    private val display=eglGetDisplay(EGL_DEFAULT_DISPLAY)
    private var context=EGL_NO_CONTEXT
    private var screen=EGL_NO_SURFACE
    private var selectedConfig:EGLConfig?=null
    private var output=EGL_NO_SURFACE
    private val textures=IntArray(2)
    private var texture:SurfaceTexture?=null
    private var monitor=0
    private var master=0
    private val matrix=FloatArray(16).also{ android.opengl.Matrix.setIdentityM(it,0) }
    private val sensorRotation=viewRotation(0)
    var previewTurn=initialTurn;private set
    var textureTurn:Int?=null;private set
    var textureChanges=0;private set
    private var screenRotation=viewRotation(initialTurn)
    private val targetDisplay=if(rearSensor!=null)ctx.display else null
    private val dims=IntArray(2)
    private var previousWidth=0
    private var previousHeight=0
    var viewport=Fit(0,0,1,1)
        private set
    private var squeeze=Desqueeze.OFF
    private val locations=HashMap<Int,Map<String,Int>>()
    private fun asset(name:String)=ctx.assets.open("record/$name").bufferedReader().use{it.readText()}
    private fun compile(type:Int,source:String):Int {
        val shader=glCreateShader(type)
        glShaderSource(shader,source);glCompileShader(shader)
        val ok=IntArray(1);glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0)
        check(ok[0]!=0){"Shader · "+glGetShaderInfoLog(shader).take(140)}
        return shader
    }
    private fun program(part:String):Int {
        val prefix="#version 300 es\n"+if(plan.synthetic)"" else
            "#extension GL_OES_EGL_image_external_essl3 : require\n#define CAMERA_INPUT\n"
        val vs=compile(GL_VERTEX_SHADER,asset("surface.vert"))
        val config=if(clip==null)"" else "#define CLIP_RENDER\n"
        val fs=compile(GL_FRAGMENT_SHADER,prefix+config+asset("source.glsl")+"\n"+asset(part))
        val id=glCreateProgram()
        glAttachShader(id,vs);glAttachShader(id,fs);glLinkProgram(id);glDeleteShader(vs);glDeleteShader(fs)
        val ok=IntArray(1);glGetProgramiv(id,GL_LINK_STATUS,ok,0)
        check(ok[0]!=0){"Link · "+glGetProgramInfoLog(id).take(140)}
        glUseProgram(id)
        glUniform1i(glGetUniformLocation(id,"lut"),1)
        if(!plan.synthetic)glUniform1i(glGetUniformLocation(id,"cameraTexture"),0)
        locations[id]=listOf("primary","grainSize","tint","optics","texel","frameSeed","amount","rotation","textureMatrix","phase","guides","zebra","splitLook","peaking","falseColor","frameLimit","zebraLevel","clipWarning","clipPixels")
            .associateWith{glGetUniformLocation(id,it)}
        return id
    }
    private fun current(target:EGLSurface) {
        check(eglMakeCurrent(display,target,target,context)){"EGL current ${eglGetError()}"}
    }
    fun open(preview:Surface?,encoder:Surface?):SurfaceTexture? {
        check((preview?.isValid?:encoder?.isValid)==true && display!=EGL_NO_DISPLAY && eglInitialize(display,null,0,null,0))
        val configs=arrayOfNulls<EGLConfig>(1)
        val attrs=intArrayOf(EGL_SURFACE_TYPE,EGL_WINDOW_BIT,EGL_RENDERABLE_TYPE,0x40,
            EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,
            0x3142,1,EGL_NONE) // EGL_RECORDABLE_ANDROID
        check(eglChooseConfig(display,attrs,0,configs,0,1,IntArray(1),0) && configs[0]!=null){"No recordable ES3 config"}
        val config=configs[0]
        selectedConfig=config
        context=eglCreateContext(display,config,EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE),0)
        check(context!=EGL_NO_CONTEXT)
        fun window(s:Surface)=eglCreateWindowSurface(display,config,s,intArrayOf(EGL_NONE),0).also{
            check(it!=EGL_NO_SURFACE){"EGL window ${eglGetError()}"}
        }
        if(preview!=null)screen=window(preview)
        if(encoder!=null)output=window(encoder)
        current(if(preview==null)output else screen)
        glDisable(GL_DITHER)
        monitor=program("monitor.glsl")
        master=program("master.glsl")
        glGenTextures(2,textures,0)
        glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_3D,textures[1])
        for(k in intArrayOf(GL_TEXTURE_MIN_FILTER,GL_TEXTURE_MAG_FILTER))glTexParameteri(GL_TEXTURE_3D,k,GL_LINEAR)
        for(k in intArrayOf(GL_TEXTURE_WRAP_S,GL_TEXTURE_WRAP_T,GL_TEXTURE_WRAP_R))glTexParameteri(GL_TEXTURE_3D,k,GL_CLAMP_TO_EDGE)
        uploadLook(plan)
        if(!plan.synthetic) {
            glBindTexture(GL_TEXTURE_EXTERNAL_OES,textures[0])
            for(k in intArrayOf(GL_TEXTURE_MAG_FILTER,GL_TEXTURE_MIN_FILTER))glTexParameteri(GL_TEXTURE_EXTERNAL_OES,k,GL_LINEAR)
            for(k in intArrayOf(GL_TEXTURE_WRAP_S,GL_TEXTURE_WRAP_T))glTexParameteri(GL_TEXTURE_EXTERNAL_OES,k,GL_CLAMP_TO_EDGE)
            texture=SurfaceTexture(textures[0]).apply{setDefaultBufferSize(plan.width,plan.height)}
        }
        check(glGetError()==GL_NO_ERROR){"GPU setup"}
        return texture
    }
    private fun uploadLook(selection:GpuPlan) {
        glActiveTexture(GL_TEXTURE1)
        val cube=(selection.lut?.let{readLook(ctx,it)}?:Cube.fixture(selection.look)).graded(selection.film.grade)
        val values=ByteBuffer.allocateDirect(cube.data.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        values.put(cube.data).rewind()
        glTexImage3D(GL_TEXTURE_3D,0,GL_RGB16F,cube.size,cube.size,cube.size,0,GL_RGB,GL_FLOAT,values)
        glActiveTexture(GL_TEXTURE0)
    }
    fun configure(p:GpuPlan) {
        require(p.cameraId==plan.cameraId && p.height==plan.height && p.fps==plan.fps)
        if(p.look!=plan.look || p.lut!=plan.lut || p.film.grade!=plan.film.grade)uploadLook(p)
        plan=p
    }
    fun attach(input:Surface) {
        check(output==EGL_NO_SURFACE)
        output=eglCreateWindowSurface(display,selectedConfig,input,intArrayOf(EGL_NONE),0)
        check(output!=EGL_NO_SURFACE){"Encoder window unavailable"}
    }
    // SurfaceTexture replaces the matrix on every latch. Apply the crop once,
    // before both outputs, preserving the producer's orientation and trim.
    fun crop(ratio:Float)=centerCrop(matrix,ratio)
    fun marker(target:AfTarget?,zoom:Float)=target?.inView(previewTurn,zoom,viewport,previousWidth,previousHeight)

    fun frameClip(w:Warp?,direction:Int)=checkNotNull(clip).apply(matrix,w,direction)
    fun latch():Long {
        val st=checkNotNull(texture)
        st.updateTexImage()
        st.getTransformMatrix(matrix)
        if(rearSensor!=null){
            val degrees=normalizeRearTexture(matrix)
            if(textureTurn!=null && textureTurn!=degrees)textureChanges++
            textureTurn=degrees
        }
        return st.timestamp
    }
    private fun draw(id:Int,ns:Long,flags:MonitorFlags?,meter:Boolean=false) {
        glUseProgram(id)
        val u=locations.getValue(id)
        glUniformMatrix4fv(u.getValue("textureMatrix"),1,false,matrix,0)
        val displayClip=clip!=null && screen!=EGL_NO_SURFACE && output==EGL_NO_SURFACE
        glUniformMatrix2fv(u.getValue("rotation"),1,false,if(flags!=null || meter || displayClip)screenRotation else sensorRotation,0)
        glUniform1f(u.getValue("amount"),if(meter)0f else plan.outputStrength(flags!=null))
        val film=plan.film
        val power=if(!meter && (flags!=null || plan.grade))0.01f else 0f
        glUniform1f(u.getValue("grainSize"),film.grainSize.toFloat())
        glUniform1f(u.getValue("tint"),film.tint*power)
        glUniform4f(u.getValue("primary"),film.contrast*power,film.saturation*power,film.warmth*power,film.fade*power)
        glUniform4f(u.getValue("optics"),film.grain*power,film.bloom*power,film.halation*power,film.vignette*power)
        glUniform2f(u.getValue("texel"),1f/plan.width,1f/plan.height)
        if(clip!=null)glUniform2f(u.getValue("clipPixels"),clip.width.toFloat(),clip.height.toFloat())
        glUniform1f(u.getValue("frameSeed"),((ns/1_000_000L)%65536L).toFloat())
        if(plan.synthetic)glUniform1f(u.getValue("phase"),(ns%2_000_000_000L)/2e9f)
        if(flags!=null) {
            val limits=matteLimits(flags.matte,viewport.width,viewport.height)
            glUniform1f(u.getValue("zebraLevel"),flags.threshold/100f)
            glUniform1i(u.getValue("clipWarning"),if(flags.clips)1 else 0)
            glUniform2f(u.getValue("frameLimit"),limits.first,limits.second)
            glUniform1i(u.getValue("falseColor"),if(flags.falseColor)1 else 0)
            glUniform1i(u.getValue("guides"),if(flags.guides)flags.gridMode else 0)
            glUniform1i(u.getValue("zebra"),if(flags.zebra)1 else 0)
            glUniform1i(u.getValue("peaking"),if(flags.peaking)1 else 0)
            glUniform1i(u.getValue("splitLook"),if(flags.split)1 else 0)
        }
        glDrawArrays(GL_TRIANGLES,0,3)
        check(glGetError()==GL_NO_ERROR){"Surface draw"}
    }
    /** Present the export shader directly, without camera monitor overlays or an encoder. */
    fun showClip(ns:Long){
        val frame=checkNotNull(clip)
        check(screen!=EGL_NO_SURFACE && output==EGL_NO_SURFACE && previewTurn==frame.rotation)
        check(eglQuerySurface(display,screen,EGL_WIDTH,dims,0) && eglQuerySurface(display,screen,EGL_HEIGHT,dims,1))
        val fit=fitVideo(frame.width,frame.height,previewTurn,dims[0],dims[1])
        glClearColor(0f,0f,0f,1f)
        glClear(GL_COLOR_BUFFER_BIT)
        glViewport(fit.x,dims[1]-fit.y-fit.height,fit.width,fit.height)
        draw(master,ns,null)
        check(eglSwapBuffers(display,screen)){"Playback surface lost"}
    }
    fun encode(ns:Long,sourceNs:Long=ns) {
        current(output)
        glViewport(0,0,clip?.width?:plan.width,clip?.height?:plan.height)
        // Grain follows the monitored frame, even when time-lapse compresses output PTS.
        draw(master,sourceNs,null)
        check(EGLExt.eglPresentationTimeANDROID(display,output,ns)){"Encoder timestamp rejected"}
        check(eglSwapBuffers(display,output)){"Encoder surface lost"}
    }
    private val pbo=IntArray(1)
    private var fence=0L
    private var nextSample=0L
    private val rgba=ByteArray(128*72*4)
    private var nextScene=0L
    private fun meter(ns:Long,onScope:(LumaScope)->Unit,flags:MonitorFlags) {
        if(dims[0]<128 || dims[1]<72)return
        val now=android.os.SystemClock.elapsedRealtime()
        if(fence!=0L) {
            val status=glClientWaitSync(fence,0,0L)
            if(status==GL_TIMEOUT_EXPIRED)return
            glDeleteSync(fence);fence=0
            if(status!=GL_WAIT_FAILED) {
                glBindBuffer(GL_PIXEL_PACK_BUFFER,pbo[0])
                val buffer=glMapBufferRange(GL_PIXEL_PACK_BUFFER,0,rgba.size,GL_MAP_READ_BIT) as? ByteBuffer
                if(buffer!=null) {
                    buffer.get(rgba)
                    if(glUnmapBuffer(GL_PIXEL_PACK_BUFFER)){
                        val scene=if(flags.swatches && now>=nextScene){
                            nextScene=now+950
                            rgba.copyOf()
                        }else null
                        onScope(lumaScope(rgba).copy(fit=viewport,scene=scene))
                    }
                }
                glBindBuffer(GL_PIXEL_PACK_BUFFER,0)
            }
        }
        if(now<nextSample)return
        nextSample=now+if(flags.scopes)250L else 1000L
        glViewport(0,0,128,72)
        draw(master,ns,null,true)
        if(pbo[0]==0) {
            glGenBuffers(1,pbo,0)
            glBindBuffer(GL_PIXEL_PACK_BUFFER,pbo[0])
            glBufferData(GL_PIXEL_PACK_BUFFER,rgba.size,null,GL_STREAM_READ)
        } else glBindBuffer(GL_PIXEL_PACK_BUFFER,pbo[0])
        glReadPixels(0,0,128,72,GL_RGBA,GL_UNSIGNED_BYTE,0)
        glBindBuffer(GL_PIXEL_PACK_BUFFER,0)
        fence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0)
    }
    private val uncropped=FloatArray(16)
    fun preview(ns:Long,flags:MonitorFlags,onScope:((LumaScope)->Unit)?=null) {
        current(screen)
        check(eglQuerySurface(display,screen,EGL_WIDTH,dims,0) && eglQuerySurface(display,screen,EGL_HEIGHT,dims,1))
        val turn=if(rearSensor!=null && targetDisplay!=null)rearTurn(rearSensor,targetDisplay.rotation) else previewTurn
        if(turn!=previewTurn || dims[0]!=previousWidth || dims[1]!=previousHeight || squeeze!=flags.desqueeze) {
            if(turn!=previewTurn){
                previewTurn=turn
                screenRotation=viewRotation(turn)
            }
            // Any outstanding meter sample belongs to the old coordinate system.
            if(fence!=0L){glDeleteSync(fence);fence=0L}
            squeeze=flags.desqueeze
            viewport=squeeze.fit(plan.width,plan.height,turn,dims[0],dims[1])
            previousWidth=dims[0];previousHeight=dims[1]
        }
        if((flags.scopes || flags.swatches) && onScope!=null)meter(ns,onScope,flags)
        glClearColor(0f,0f,0f,1f);glClear(GL_COLOR_BUFFER_BIT)
        glViewport(viewport.x,previousHeight-viewport.y-viewport.height,viewport.width,viewport.height)
        if(flags.punch){matrix.copyInto(uncropped);crop(2f)}
        try{draw(monitor,ns,flags)}finally{if(flags.punch)uncropped.copyInto(matrix)}
        check(eglSwapBuffers(display,screen)){"Preview surface lost"}
    }
    override fun close(){
        texture?.release()
        if(context!=EGL_NO_CONTEXT && eglGetCurrentContext()==context) {
            if(fence!=0L)glDeleteSync(fence)
            if(pbo[0]!=0)glDeleteBuffers(1,pbo,0)
            glDeleteTextures(2,textures,0)
            if(monitor!=0)glDeleteProgram(monitor)
            if(master!=0)glDeleteProgram(master)
            eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
        }
        if(output!=EGL_NO_SURFACE)eglDestroySurface(display,output)
        if(screen!=EGL_NO_SURFACE)eglDestroySurface(display,screen)
        if(context!=EGL_NO_CONTEXT)eglDestroyContext(display,context)
        if(display!=EGL_NO_DISPLAY)eglTerminate(display)
        eglReleaseThread()
    }
}
