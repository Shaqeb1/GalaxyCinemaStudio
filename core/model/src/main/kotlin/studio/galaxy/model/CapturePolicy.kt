package studio.galaxy.model

import kotlinx.serialization.json.*
import kotlin.math.*

/** A previous sweep provides useful stopping points, never evidence for the current frame. */
fun measuredStops(report:Report?,lens:String):List<Float>{
    val trial=report?.trials?.lastOrNull{it.requested.cameraId==lens && it.requested.mode=="LENS"}?:return emptyList()
    if(trial.failure!=null || trial.status !in setOf(Evidence.CONFIGURED,Evidence.VALIDATED))return emptyList()
    val steps=trial.observations["steps"] as? JsonArray?:return emptyList()
    val readings=steps.mapNotNull {item->
        val step=item as? JsonObject?:return@mapNotNull null
        val obs=step["observed"] as? JsonObject?:return@mapNotNull null
        val z=(obs["android.control.zoomRatio"] as? JsonPrimitive)?.floatOrNull?:return@mapNotNull null
        val id=(obs["android.logicalMultiCamera.activePhysicalId"] as? JsonPrimitive)?.contentOrNull?:return@mapNotNull null
        if(z !in .1f..10f || id.isBlank())null else z to id
    }
    val main=readings.firstOrNull{it.first==1f}?.second?:return emptyList()
    return readings.groupBy({it.second},{it.first}).mapNotNull{(id,values)->
        if(id==main)1f else values.minOrNull()?.takeIf{v->values.count{abs(it-v)<.01f}>=2}
    }.sorted()
}
fun snapZoom(value:Float,minimum:Float,maximum:Float,stops:List<Float>):Float{
    val z=value.coerceIn(minimum,maximum)
    return stops.filter{it in minimum..maximum}.minByOrNull{abs(it-z)}?.takeIf{abs(it-z)<=it*.022f}?:z
}

/** Release live locks and restart at the selected camera's native angle. */
fun Recipe.switchLens(target:LensSpec):Recipe{
    val saved=storable()
    val base=saved.copy(lens=target.id,dials=saved.dials.copy(zoom=1f))
    val d=base.dials
    val wbOk=if(d.kelvin==null)d.wbMode in target.wbModes else target.kelvin?.contains(d.kelvin)==true
    val manual=d.manual && target.isoRange?.contains(d.iso)==true && target.shutterRange(fps)?.contains(d.exposureNs)==true
    val adapted=d.copy(manual=manual,ev=d.ev.coerceIn(target.evRange),
        focus=d.focus?.takeIf{target.maxFocus>0 && it in 0f..target.maxFocus},
        wbMode=if(wbOk)d.wbMode else 1,kelvin=d.kelvin?.takeIf{wbOk},flicker=d.flicker?.takeIf{it in target.flickerModes})
    return base.copy(dials=adapted)
}

fun stillTarget(sizes:List<Pair<Int,Int>>):Pair<Int,Int>? =
    sizes.filter{(w,h)->w in 1..8192 && h in 1..8192 && w*h<=16_000_000}
        .maxWithOrNull(compareBy<Pair<Int,Int>>{(w,h)->abs(w*3-h*4)<8}.thenBy{it.first*it.second})
