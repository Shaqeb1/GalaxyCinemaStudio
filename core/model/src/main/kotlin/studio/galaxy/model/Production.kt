package studio.galaxy.model

import kotlin.math.*
import kotlinx.serialization.Serializable

@Serializable data class Shot(val id:String,val name:String,val notes:String="",val target:Int=12,
    val done:Boolean=false,val script:String="",val recipe:Recipe?=null) {
    init{require(id.matches(Regex("[a-f0-9]{32}")) && name.length<=60 && notes.length<=600 &&
        script.length<=10000 && target in 1..3600)}
}
@Serializable data class Project(val name:String="Untitled project",val shots:List<Shot> = emptyList(),
    val active:String?=null,val favorites:List<String> = emptyList()) {
    init {
        require(name.length<=80 && shots.size<=60 && shots.distinctBy{it.id}.size==shots.size)
        require(active==null || shots.any{it.id==active})
        require(favorites.size<=200 && favorites.all(::isGpuMovie))
    }
    fun move(id:String,direction:Int):Project {
        val index=shots.indexOfFirst{it.id==id}
        if(index<0 || index+direction !in shots.indices)return this
        return copy(shots=shots.toMutableList().apply{add(index+direction,removeAt(index))})
    }
    fun selected()=shots.firstOrNull{it.id==active}
    fun update(s:Shot)=copy(shots=shots.map{if(it.id==s.id)s else it})
    fun favorite(clip:String)=copy(favorites=if(clip in favorites)favorites-clip else (favorites+clip).takeLast(200))
}

// Relative angular motion only. Timestamp discontinuities start a new integration segment.
class AngularTrack {
    var previous=-1L;private set
    var samples=0;private set
    var gaps=0;private set
    var rejected=0;private set
    private var first=0L
    val hz get()=if(samples>1)(samples-1)*1e9/(previous-first) else 0.0
    val angle=DoubleArray(3)
    val filtered=DoubleArray(3)
    private val last=DoubleArray(3)
    fun push(t:Long,x:Float,y:Float,z:Float):Boolean {
        if(t<=previous || !x.isFinite() || !y.isFinite() || !z.isFinite()){rejected++;return false}
        val dt=if(samples==0)0.0 else (t-previous)*1e-9
        if(samples==0)first=t
        if(dt>.05)gaps++
        val blend=1-exp(-dt/.22)
        for(k in 0..2){
            val v=when(k){0->x;1->y;else->z}.toDouble()
            if(dt>.05){angle[k]=0.0;filtered[k]=0.0}
            else {
                angle[k]+=(v+last[k])*.5*dt
                filtered[k]+=(angle[k]-filtered[k])*blend
            }
            last[k]=v
        }
        previous=t;samples++
        return true
    }
}

fun audioOffsetUs(startNs:Long,firstFrameNs:Long):Long {
    require(startNs>0 && firstFrameNs>=startNs)
    return (firstFrameNs-startNs)/1000
}

fun bracket(base:Recipe,lens:LensSpec,read:Observed?):List<Recipe> {
    val d=base.dials
    val iso=if(d.manual)d.iso else checkNotNull(read?.iso){"Wait for auto ISO"}
    val time=if(d.manual)d.exposureNs else checkNotNull(read?.timeNs){"Wait for shutter"}
    val range=checkNotNull(lens.isoRange)
    val limits=checkNotNull(lens.shutterRange(base.fps))
    val center=time.coerceIn(limits)
    val shots=listOf(1.0,.5,2.0).map{factor->
        val duration=(center*factor).roundToLong().coerceIn(limits)
        val gain=(iso*factor*center/duration).roundToInt().coerceIn(range)
        base.copy(dials=d.copy(manual=true,iso=gain,exposureNs=duration,ev=0,aeLock=false,
            wbLock=lens.wbLock && d.wbMode==1,focus=d.focus?:read?.focus?.takeIf{lens.maxFocus>0 && it in 0f..lens.maxFocus}))
    }
    val values=shots.map{it.dials.exposureNs.toDouble()*it.dials.iso}
    require(values[1]<values[0]*.8 && values[2]>values[0]*1.25){"Insufficient exposure range for HDR"}
    return shots
}

data class Pull(val start:Dials,val end:Dials,val seconds:Int,val delay:Int,val smooth:Boolean,val crop:Boolean=false) {
    init {
        require(seconds in 1..30 && delay in 0..10)
        require(start.zoom in 1f..10f && end.zoom in 1f..10f)
        require((start.focus==null)==(end.focus==null))
    }
    val digital get()=crop && start.zoom!=end.zoom
    val baseZoom get()=if(digital)minOf(start.zoom,end.zoom) else start.zoom
    fun ratio(ns:Long):Float=if(digital)(zoomAt(ns)/baseZoom).coerceAtLeast(1f) else 1f
    private fun zoomAt(ns:Long):Float {
        val t=progress(ns)
        return start.zoom+(end.zoom-start.zoom)*t
    }
    private fun progress(ns:Long):Float {
        val fraction=((ns/1e9-delay)/seconds).coerceIn(0.0,1.0).toFloat()
        return if(smooth)fraction*fraction*fraction*(10f+fraction*(6f*fraction-15f)) else fraction
    }
    fun at(source:Dials,ns:Long):Dials {
        val t=progress(ns)
        return source.copy(zoom=if(digital)baseZoom else zoomAt(ns),
            focus=start.focus?.let{it*(1-t)+checkNotNull(end.focus)*t})
    }
}
