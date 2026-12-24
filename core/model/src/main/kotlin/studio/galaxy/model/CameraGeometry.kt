package studio.galaxy.model

import kotlin.math.abs

/** Back cameras. Surface.ROTATION_* has values 0..3. */
fun rearTurn(sensorDegrees:Int,displayQuarterTurns:Int):Int {
    require(sensorDegrees in 0..270 && sensorDegrees%90==0 && displayQuarterTurns in 0..3)
    return (sensorDegrees-90*displayQuarterTurns+360)%360
}

/**
 * A rear Camera2 producer may have already oriented the texture for the display.
 * Normalize its GL sampling matrix to the original sensor axes before either output.
 * Keep the GL Y flip and producer crop, including non-centred and sub-pixel insets.
 * Returns the rotation removed, or -1 for an unrecognised transform left intact.
 * Only call on the fresh matrix from updateTexImage, never on decoder or front inputs.
 */
fun normalizeRearTexture(m:FloatArray):Int {
    require(m.size==16)
    val a=m[0];val b=m[1];val c=m[4];val d=m[5]
    // For a non-mirrored rear stream the GL vertical flip gives negative determinant.
    if(!(a*d-b*c<0f))return -1
    val degrees=when {
        abs(b)<=abs(a)*.001f && abs(c)<=abs(d)*.001f -> if(a>0)0 else 180
        abs(a)<=abs(b)*.001f && abs(d)<=abs(c)*.001f -> if(c<0)90 else 270
        else->return -1
    }
    if(degrees==0)return 0
    // Right multiply by the inverse quarter turn about (0.5, 0.5).
    for(i in 0..3){
        val u=m[i];val v=m[i+4]
        when(degrees){
            90->{m[i]=-v;m[i+4]=u;m[i+12]+=v}
            180->{m[i]=-u;m[i+4]=-v;m[i+12]+=u+v}
            270->{m[i]=v;m[i+4]=-u;m[i+12]+=u}
        }
    }
    return degrees
}
