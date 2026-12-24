package studio.galaxy.model

// Column-major texture transform multiplied on the right by a centred scale.
fun centerCrop(matrix:FloatArray,ratio:Float) {
    require(matrix.size==16 && ratio in 1f..10f)
    if(ratio==1f)return
    val scale=1f/ratio
    val offset=(1f-scale)*.5f
    for(i in 0..3){
        matrix[12+i]+=(matrix[i]+matrix[4+i])*offset
        matrix[i]*=scale
        matrix[4+i]*=scale
    }
}

// The texture and capture result may arrive in either order. Never infer a
// match from nearby timestamps or block the encoder waiting for the HAL.
class ResultWindow(private val delay:Int=12){
    init{require(delay in 1..20)}
    private data class Pending(val pts:Long,val stamp:Long,val arrival:Long,val early:String?)
    private val waiting=ArrayDeque<Pending>()
    var late=0;private set
    var matched=0;private set
    var count=0;private set
    fun add(pts:Long,stamp:Long,arrival:Long,lookup:(Long)->String?,write:(String)->Unit){
        waiting.addLast(Pending(pts,stamp,arrival,lookup(stamp)))
        if(waiting.size>delay)emit(lookup,write)
    }
    fun flush(lookup:(Long)->String?,write:(String)->Unit){
        while(waiting.isNotEmpty())emit(lookup,write)
    }
    private fun emit(lookup:(Long)->String?,write:(String)->Unit){
        val row=waiting.removeFirst()
        val meta=row.early?:lookup(row.stamp)
        if(meta!=null){
            require(meta.substringBefore(',').toLong()==row.stamp)
            matched++
            if(row.early==null)late++
        }
        write("${row.pts},${row.stamp},${row.arrival},${meta?:",,,,"}\n")
        count++
    }
}
