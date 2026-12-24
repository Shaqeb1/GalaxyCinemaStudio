package studio.galaxy.model

import kotlin.math.*

// Keep RC2 IDs 0–4 stable across clipboard, sidecars and batch jobs.
data class Frame(val label:String,val across:Int=0,val down:Int=0){
    val ratio get()=if(down==0)null else across.toDouble()/down
    fun crop(width:Int,height:Int,rotation:Int=0):Window{
        require(width>0 && height>0 && rotation%90==0)
        val aspect=ratio?.let{if(rotation%180!=0)1/it else it}?:return Window(0,0,width,height)
        val w=min(width,(height*aspect).roundToInt().coerceAtLeast(1))
        val h=min(height,(width/aspect).roundToInt().coerceAtLeast(1))
        return Window((width-w)/2,(height-h)/2,w,h)
    }
}
data class Window(val left:Int,val top:Int,val width:Int,val height:Int)
val frames=listOf(Frame("Native"),Frame("1:1",1,1),Frame("16:9",16,9),Frame("9:16",9,16),Frame("2.39:1",239,100),
    Frame("4:3",4,3),Frame("3:4",3,4),Frame("3:2",3,2),Frame("2:3",2,3),Frame("4:5",4,5),Frame("5:4",5,4),
    Frame("65:24",65,24),Frame("24:65",24,65))
val movieFrames=listOf(0,2,3,5,6,1,4)
val stillFrames=listOf(0,5,6,7,8,1,2,3,9,10,11,12,4)

// A codec may align a viewport to its own block size. Validate the *displayed* axes,
// allowing small alignment differences, without silently accepting a full uncropped stream.
fun Frame.acceptsVideo(w:Int,h:Int,rotation:Int):Boolean{
    if(w<=0 || h<=0 || w%2!=0 || h%2!=0 || rotation%90!=0)return false
    val target=ratio?:return true
    val actual=if(rotation%180==0)w.toDouble()/h else h.toDouble()/w
    return abs(actual/target-1)<.035
}

/** Monitor-only anamorphic desqueeze presets. Never applied to encoder surfaces implicitly. */
enum class Desqueeze(val factor:Float,val label:String) {
    OFF(1.0f,"1.0×"),
    X133(1.33f,"1.33×"),
    X155(1.55f,"1.55×"),
    X200(2.0f,"2.0×");
    // Optical squeeze runs along the sensor's horizontal axis, before display rotation.
    fun fit(w:Int,h:Int,turn:Int,screenW:Int,screenH:Int)=
        fitVideo(monitorWidth(w,h),h,turn,screenW,screenH)
    fun monitorWidth(sourceWidth:Int,sourceHeight:Int):Int {
        require(sourceWidth>0 && sourceHeight>0)
        return (sourceWidth*factor).roundToInt().coerceAtLeast(sourceWidth)
    }
}

fun Fit.safeArea(fraction:Float):Window {
    val local=safeAreaWindow(width,height,fraction)
    return local.copy(left=x+local.left,top=y+local.top)
}

/** Centred safe-area rectangle (e.g. 0.90 action safe, 0.80 title safe) for monitoring guides. */
fun safeAreaWindow(width:Int,height:Int,fraction:Float):Window {
    require(width>0 && height>0 && fraction in .1f..1f)
    val w=(width*fraction).roundToInt().coerceAtLeast(1)
    val h=(height*fraction).roundToInt().coerceAtLeast(1)
    return Window((width-w)/2,(height-h)/2,w,h)
}
