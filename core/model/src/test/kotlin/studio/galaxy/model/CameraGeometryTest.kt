package studio.galaxy.model

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class CameraGeometryTest {
    // The four rear BufferQueue transforms including GL's mandatory vertical flip.
    private fun texture(degrees:Int,left:Float=0f,top:Float=0f,w:Float=1f,h:Float=1f):FloatArray{
        val m=FloatArray(16)
        m[10]=1f;m[15]=1f
        when(degrees){
            0->{m[0]=w;m[5]=-h;m[13]=h}
            90->{m[1]=-h;m[4]=-w;m[12]=w;m[13]=h}
            180->{m[0]=-w;m[5]=h;m[12]=w}
            270->{m[1]=h;m[4]=w}
        }
        m[12]+=left;m[13]+=top
        return m
    }
    // Screen and sensor positions are top-left based. Convert to GL before sampling.
    private fun sample(m:FloatArray,turn:Int,x:Float,y:Float):Pair<Float,Float>{
        val r=viewRotation(turn)
        val u=.5f+r[0]*(x-.5f)+r[2]*(.5f-y)
        val v=.5f+r[1]*(x-.5f)+r[3]*(.5f-y)
        return (u*m[0]+v*m[4]+m[12]) to (u*m[1]+v*m[5]+m[13])
    }
    private val turns=listOf(0,90,180,270)
    @Test fun removeOnlyProducerRotation(){
        for(t in turns){
            val m=texture(t,.03f,.08f,.95f,.87f)
            assertEquals(t,normalizeRearTexture(m))
            assertArrayEquals(texture(0,.03f,.08f,.95f,.87f),m,1e-6f)
            assertEquals(0,normalizeRearTexture(m))
            centerCrop(m,2.07f)
            val ref=texture(0,.03f,.08f,.95f,.87f)
            centerCrop(ref,2.07f)
            assertArrayEquals(ref,m,1e-6f)
        }
    }
    @Test fun portraitRegression(){
        val m=texture(90)
        val wrong=sample(m,90,.6f,.5f)
        assertEquals(.4f,wrong.first,.00001f)
        assertEquals(.5f,wrong.second,.00001f)
        normalizeRearTexture(m)
        val right=sample(m,90,.6f,.5f)
        assertEquals(.5f,right.first,.00001f)
        assertEquals(.4f,right.second,.00001f)
        assertEquals(.6f,sample(m,90,.5f,.6f).first,.00001f)
        assertEquals(Fit(0,210,1080,1920),fitVideo(1920,1080,90,1080,2340))
        assertNull(sensorPoint(Touch(500f,50f,1080,2340),1920,1080,90,1920,1080))
    }
    @Test fun circleAndPanStayIsotropicAndMeteringMatches(){
        for(sensor in turns)for(display in 0..3)for(producer in turns)for(height in listOf(1080,2160)){
            val width=height*16/9
            val m=texture(producer)
            normalizeRearTexture(m)
            val t=rearTurn(sensor,display)
            val sw=if(display%2==0)1080 else 2340
            val sh=if(display%2==0)2340 else 1080
            val fit=fitVideo(width,height,t,sw,sh)
            fun distance(x:Float,y:Float):Double{
                val (u,v)=sample(m,t,x,y)
                val touch=Touch(fit.x+x*fit.width,fit.y+y*fit.height,sw,sh)
                val point=checkNotNull(sensorPoint(touch,width,height,t,width,height))
                assertEquals(u*width,point.first.toFloat(),1.01f)
                assertEquals(v*height,point.second.toFloat(),1.01f)
                return hypot((u-.5)*width,(v-.5)*height)
            }
            val horizontal=distance(.5f+90f/fit.width,.5f)
            val vertical=distance(.5f,.5f+90f/fit.height)
            assertEquals(1.0,horizontal/vertical,.002)
        }
    }
    @Test fun encoderSamplesSensorAxesRegardlessOfDisplay(){
        for(t in turns){
            val m=texture(t);normalizeRearTexture(m)
            for(x in listOf(.1f,.5f,.8f))for(y in listOf(.2f,.4f,.7f)){
                val p=sample(m,0,x,y)
                assertEquals(x,p.first,1e-6f);assertEquals(y,p.second,1e-6f)
            }
        }
    }
    @Test fun unknownTransformsPassThrough(){
        for(m in listOf(texture(0).also{it[4]=.3f},texture(0).also{it[5]=1f},FloatArray(16))){
            val original=m.copyOf()
            assertEquals(-1,normalizeRearTexture(m))
            assertArrayEquals(original,m,0f)
        }
    }
}
