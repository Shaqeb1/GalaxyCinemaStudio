package studio.galaxy.camera

import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES30.*
import studio.galaxy.model.Cube
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Confined to one worker thread. Uses its own pbuffer and never a recording surface. */
internal class CinemaGpu(private val w:Int,private val h:Int):AutoCloseable {
    private val display=eglGetDisplay(EGL_DEFAULT_DISPLAY)
    private var context=EGL_NO_CONTEXT
    private var surface=EGL_NO_SURFACE
    private var program=0
    private val textures=IntArray(2)
    private val bytes=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.LITTLE_ENDIAN)
    private var size=0
    val renderer get()=glGetString(GL_RENDERER)
    private fun compile(type:Int,source:String):Int {
        val shader=glCreateShader(type)
        glShaderSource(shader,source);glCompileShader(shader)
        val ok=IntArray(1);glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0)
        check(ok[0]!=0) {glGetShaderInfoLog(shader).take(150)}
        return shader
    }
    fun open() {
        check(eglInitialize(display,null,0,null,0))
        val configs=arrayOfNulls<EGLConfig>(1)
        val attr=intArrayOf(EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,0x40,
            EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE)
        check(eglChooseConfig(display,attr,0,configs,0,1,IntArray(1),0) && configs[0]!=null)
        context=eglCreateContext(display,configs[0],EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE),0)
        surface=eglCreatePbufferSurface(display,configs[0],intArrayOf(EGL_WIDTH,w,EGL_HEIGHT,h,EGL_NONE),0)
        check(context!=EGL_NO_CONTEXT && surface!=EGL_NO_SURFACE && eglMakeCurrent(display,surface,surface,context))
        val vs=compile(GL_VERTEX_SHADER,"""#version 300 es
            void main() {
                vec2 p=vec2(float((gl_VertexID << 1) & 2),float(gl_VertexID & 2));
                gl_Position=vec4(p*2.0-1.0,0.0,1.0);
            }""")
        val fs=compile(GL_FRAGMENT_SHADER,"""#version 300 es
            precision highp float;
            uniform highp sampler2D src;
            uniform highp sampler3D lut;
            uniform float n;
            uniform int ramp;
            uniform float strength;
            out vec4 pixel;
            void main() {
                ivec2 p=ivec2(gl_FragCoord.xy);
                if(ramp==1) {
                    float v=float(p.x)/1023.0;
                    float l=v<=0.5 ? v*v/3.0 : (exp((v-0.55991073)/0.17883277)+0.28466892)/12.0;
                    float m=5.0*l/(1.0+4.0*l);
                    float s=m<=0.0031308 ? 12.92*m : 1.055*pow(m,1.0/2.4)-0.055;
                    pixel=vec4(s,s,s,1.0);
                } else {
                    vec3 c=texelFetch(src,p,0).bgr;
                    vec3 value=texture(lut,(c*(n-1.0)+0.5)/n).rgb;
                    pixel=vec4(mix(c,value,strength).bgr,1.0);
                }
            }""")
        program=glCreateProgram();glAttachShader(program,vs);glAttachShader(program,fs);glLinkProgram(program)
        glDeleteShader(vs);glDeleteShader(fs)
        val ok=IntArray(1);glGetProgramiv(program,GL_LINK_STATUS,ok,0)
        check(ok[0]!=0){glGetProgramInfoLog(program).take(150)}
        glUseProgram(program);glDisable(GL_DITHER);glViewport(0,0,w,h)
        glUniform1i(glGetUniformLocation(program,"src"),0)
        glUniform1i(glGetUniformLocation(program,"lut"),1)
        glGenTextures(2,textures,0)
        glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,textures[0])
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST)
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,w,h,0,GL_RGBA,GL_UNSIGNED_BYTE,null)
        glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_3D,textures[1])
        for(p in intArrayOf(GL_TEXTURE_MIN_FILTER,GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_3D,p,GL_LINEAR)
        for(p in intArrayOf(GL_TEXTURE_WRAP_S,GL_TEXTURE_WRAP_T,GL_TEXTURE_WRAP_R)) glTexParameteri(GL_TEXTURE_3D,p,GL_CLAMP_TO_EDGE)
        glPixelStorei(GL_UNPACK_ALIGNMENT,1)
        check(glGetError()==GL_NO_ERROR)
    }
    fun upload(cube:Cube) {
        require(cube.domainMin.all{it==0f} && cube.domainMax.all{it==1f})
        val input=ByteBuffer.allocateDirect(cube.data.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        input.put(cube.data).rewind()
        size=cube.size
        glActiveTexture(GL_TEXTURE1)
        glTexImage3D(GL_TEXTURE_3D,0,GL_RGB16F,size,size,size,0,GL_RGB,GL_FLOAT,input)
        glUniform1f(glGetUniformLocation(program,"n"),size.toFloat())
        check(glGetError()==GL_NO_ERROR){"3D texture upload"}
    }
    fun render(argb:IntArray,strength:Float=1f,ramp:Boolean=false):IntArray {
        require(argb.size==w*h && size>0 && (!ramp || w==1024))
        bytes.clear();bytes.asIntBuffer().put(argb)
        glActiveTexture(GL_TEXTURE0)
        glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,bytes)
        glUniform1f(glGetUniformLocation(program,"strength"),strength.coerceIn(0f,1f))
        glUniform1i(glGetUniformLocation(program,"ramp"),if(ramp) 1 else 0)
        glDrawArrays(GL_TRIANGLES,0,3)
        return readback()
    }
    // The same transform on an uploaded frame. Wait for the GPU on every draw.
    fun renderResident() {
        glDrawArrays(GL_TRIANGLES,0,3)
        glFinish()
        check(glGetError()==GL_NO_ERROR){"Resident draw"}
    }
    fun readback():IntArray {
        bytes.clear()
        glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,bytes)
        check(glGetError()==GL_NO_ERROR){"Pixel readback"}
        return IntArray(w*h).also {bytes.asIntBuffer().get(it)}
    }
    override fun close() {
        if(context!=EGL_NO_CONTEXT && eglGetCurrentContext()==context) {
            glDeleteTextures(2,textures,0);glDeleteProgram(program)
            eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
        }
        if(surface!=EGL_NO_SURFACE) eglDestroySurface(display,surface)
        if(context!=EGL_NO_CONTEXT) eglDestroyContext(display,context)
        eglTerminate(display)
    }
}
