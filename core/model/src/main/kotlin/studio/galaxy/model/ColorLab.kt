package studio.galaxy.model

import kotlinx.serialization.Serializable
import kotlin.math.*

val extraLooks=listOf("Natural DSLR","Neutral Cinema","Tungsten Night","Warm Portrait","Classic Negative","Cinematic Teal","Soft Dream","Vintage Chrome","Bleach Bypass","Super 8","Retro CCD","Neon Night","Landscape","Muted Editorial","Monochrome Noir",
    "Signature","Nordic","Golden Hour","Silver","Cinema 35","Nocturne","Pastel","Vintage 70","Documentary","Chrome")
private val stocks=arrayOf(
    intArrayOf(4,6,0,1,1),intArrayOf(-4,-8,1,0,2),intArrayOf(9,-12,-9,3,4),
    intArrayOf(-8,-6,10,3,3),intArrayOf(18,-18,4,-8,9),intArrayOf(9,-6,5,-6,15),
    intArrayOf(-21,-9,6,8,3),intArrayOf(17,18,6,0,7),intArrayOf(28,-66,0,-4,5),
    intArrayOf(-9,-21,14,4,10),intArrayOf(16,14,-4,8,7),intArrayOf(15,26,-11,14,14),
    intArrayOf(11,19,-1,-1,2),intArrayOf(-10,-38,3,-2,6),intArrayOf(25,-100,0,0,0),
    intArrayOf(5,-2,2,0,1),intArrayOf(-6,-22,-6,0,6),intArrayOf(-8,6,13,1,4),
    intArrayOf(14,-100,0,0,3),intArrayOf(13,-13,4,1,7),intArrayOf(17,-8,-5,-3,0),
    intArrayOf(-19,-25,4,2,11),intArrayOf(2,-13,12,-3,16),intArrayOf(1,-3,0,0,0),intArrayOf(21,23,1,-1,1))
fun stockColor(kind:Int,r:Float,g:Float,b:Float):FloatArray{
    val p=stocks[kind-9]
    val l=.2126f*r+.7152f*g+.0722f*b
    val lift=p[4]*.007f*(1-l)
    val mid=(l-.5f)*(1+p[0]*.01f)+.5f+lift
    val warm=p[2]*.009f*(.3f+l)
    val tint=p[3]*.005f
    fun ch(v:Float,d:Float)=(mid+(v-l)*(1+p[1]*.01f)+d*min(1f,l*5+.05f)).coerceIn(0f,1f)
    if(kind==27){
        val mono=((.29f*r+.61f*g+.10f*b-.5f)*1.1f+.5f+.018f*(1-l)).coerceIn(0f,1f)
        return floatArrayOf(mono,mono,mono)
    }
    val split=when(kind){25->-.045f*(1-l);26->.045f*l;28->.065f*(l-.55f);29->-.05f*(1-l);else->0f}
    val out=floatArrayOf(ch(r,warm+tint-lift*.7f+split),ch(g,-tint),ch(b,-warm+tint+lift*.4f-split))
    if(kind==24 && r>g && g>b && r-b in .07f.. .55f){
        out[0]=(out[0]+r)*.5f;out[1]=(out[1]+g)*.5f;out[2]=(out[2]+b)*.5f
    }
    return out
}

val controls=listOf("Lift","Gamma","Gain","Shadows","Highlights","Vibrance","Red curve","Green curve","Blue curve","Split tone","Hue","Saturation","Lightness","Skin guard","Blacks","Whites")
val sectors=listOf("Red","Yellow","Green","Cyan","Blue","Magenta")
@Serializable data class Grade(val levels:List<Int> = List(16){0},val sector:Int=0,
    val saved:List<Int> = List(18){0},val wheels:List<Int> = List(6){0},val knots:List<Int> = List(6){0}){
    init{require(levels.size==16 && levels.all{it in -100..100} && sector in 0..5)}
    init{
        require(saved.size==18 && wheels.size==6 && knots.size==6)
        require((saved+wheels+knots).all{it in -100..100})
    }
    val enabled get()=levels.any{it!=0} || saved.indices.any{it/3!=sector && saved[it]!=0} || wheels.any{it!=0} || knots.any{it!=0}
    fun select(next:Int):Grade {
        require(next in 0..5)
        val bank=saved.toMutableList()
        val fresh=levels.toMutableList()
        for(i in 0..2){bank[3*sector+i]=levels[i+10];fresh[i+10]=bank[3*next+i];bank[3*next+i]=0}
        return copy(levels=fresh,sector=next,saved=bank)
    }
    fun wheel(i:Int,x:Int,y:Int)=copy(wheels=wheels.toMutableList().also{it[2*i]=x;it[2*i+1]=y})
    fun knot(i:Int,v:Int)=copy(knots=knots.toMutableList().also{it[i]=v})
    fun set(i:Int,v:Int)=copy(levels=levels.toMutableList().also{it[i]=v})
    fun adjust(r:Float,g:Float,b:Float):FloatArray{
        val x=floatArrayOf(r,g,b)
        val hi=x.max();val lo=x.min();val c=hi-lo
        val y=.2126f*r+.7152f*g+.0722f*b
        fun a(i:Int)=levels[i]*.01f
        val hue=if(c<.00001f)0f else (6+when(hi){r->(g-b)/c;g->2+(b-r)/c;else->4+(r-g)/c})%6
        fun near(h:Float):Float{
            val d=abs(hue-h)
            return (1-min(d,6-d)).coerceIn(0f,1f)*min(1f,c*10)
        }
        fun zone(k:Int):Float{
            var total=0f
            for(j in 0..5)total+=near(j.toFloat())*(if(j==sector)levels[10+k] else saved[j*3+k])*.01f
            return total
        }
        val weights=floatArrayOf((1-y)*(1-y),2*y*(1-y),y*y)
        var red=0f;var blue=0f
        for(i in 0..2){red+=weights[i]*wheels[i*2]*.0015f;blue+=weights[i]*wheels[i*2+1]*.0015f}
        val keep=near(.48f)*a(13).coerceAtLeast(0f)
        val theta=zone(0)*.65f
        val u=(r-y)*cos(theta)-(b-y)*sin(theta)
        val v=(b-y)*cos(theta)+(r-y)*sin(theta)
        val sat=1+a(5)*.75f*(1-c)+zone(1)
        val tone=a(0)*.12f*(1-y)+a(3)*.22f*(1-y).pow(2)+a(4)*.22f*y*y+zone(2)*.22f
        return FloatArray(3){k->
            val chroma=when(k){0->u;2->v;else->-(.2126f*u+.0722f*v)/.7152f}
            val q=(y+chroma*sat+tone).coerceIn(0f,1f).pow(2f.pow(-a(1)*.7f))
            val curve=q*(1-q)*a(6+k)*.65f
            val split=(1-k)*(y-.5f)*a(9)*.19f
            val wheel=when(k){0->red;1->-(red*.2126f+blue*.0722f)/.7152f;else->blue}
            val bend=knots[k*2]*.0012f*(1-abs(q-.25f)*4).coerceAtLeast(0f)+knots[k*2+1]*.0012f*(1-abs(q-.75f)*4).coerceAtLeast(0f)
            val result=q*(1+a(2)*.34f)+wheel+bend+curve+split+a(14)*.15f*(1-q)+a(15)*.15f*q
            (x[k]*keep+result*(1-keep)).coerceIn(0f,1f)
        }
    }
}

fun Cube.graded(grade:Grade):Cube{
    if(!grade.enabled)return this
    val values=data.copyOf()
    for(i in values.indices step 3)grade.adjust(data[i],data[i+1],data[i+2]).copyInto(values,i)
    return Cube(size,domainMin,domainMax,values)
}
fun exportLook(cube:Cube,strength:Int):String=buildString{
    require(strength in 0..100)
    val n=cube.size
    appendLine("LUT_3D_SIZE $n")
    var i=0
    for(b in 0 until n)for(g in 0 until n)for(r in 0 until n){
        for(v in intArrayOf(r,g,b)){
            val x=v.toFloat()/(n-1)
            append((x+(cube.data[i++]-x)*strength*.01f).coerceIn(0f,1f))
            append(if(i%3==0)'\n' else ' ')
        }
    }
}
