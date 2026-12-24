package studio.galaxy.model

/** Presentation order, independent of decode order and of the keyframe used to start playback. */
class ClipTimeline(samples:LongArray,private val cut:Cut,private val fps:Int,position:Float) {
    private val pts=samples.sortedArray()
    private val first=cut.frame(pts.size,cut.start)
    val end=cut.frame(pts.size,cut.end)
    private val count=cut.count(pts.size)
    init {
        require(pts.size in 1..150000 && fps in listOf(24,30) && count>0)
        require(pts.first()>=0 && pts.last()<=3_601_000_000L)
        for(i in 1..pts.lastIndex)require(pts[i]>pts[i-1])
    }
    val start=checkNotNull(cut.previewIndex(pts.size,position)).let{if(it+cut.speed>=end)first else it}
    val seekUs=pts[start]
    val lastUs=pts[end-1]
    fun index(timeUs:Long)=pts.binarySearch(timeUs)
    fun keep(i:Int)=i in start until end && cut.draw(i,pts.size)
    fun fraction(i:Int)=((i-first)/cut.speed).toFloat()/(count-1).coerceAtLeast(1)
    fun outputNs(i:Int):Long{
        require(i in first until end && cut.draw(i,pts.size))
        return if(cut.speed==1)(pts[i]-pts[first])*1000L else
            ((i-first)/cut.speed)*1_000_000_000L/fps
    }
    fun elapsedNs(i:Int)=outputNs(i)-outputNs(start)
}
