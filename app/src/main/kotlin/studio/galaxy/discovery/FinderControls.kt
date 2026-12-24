package studio.galaxy.discovery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.camera.*
import studio.galaxy.model.*
import java.util.Locale
import kotlin.math.*

internal fun decimal(n:Number)=String.format(Locale.US,"%.1f",n.toDouble())
internal fun wbName(i:Int)=when(i){1->"Auto";2->"Bulb";3->"Tube";4->"Warm tube";5->"Day";6->"Cloud";7->"Dusk";8->"Shade";else->"Mode $i"}
internal fun speed(ns:Long)="1/"+(1e9/ns.coerceAtLeast(1)).roundToInt()

/** Camera2 request limits. A supported request key is not evidence of a working stream. */
@Composable internal fun LensDetails(lens:LensSpec,fps:Int?=null,observed:Observed?=null){
    var expanded by remember(lens.id){mutableStateOf(false)}
    val iso=lens.isoRange
    val exposure=if(fps==null)lens.exposure else lens.shutterRange(fps)
    val exposureText=if(iso!=null && exposure!=null)"ISO ${iso.first}–${iso.last}" else "Auto exposure"
    val focusText=if(lens.maxFocus>0f)"Manual focus" else "No manual focus"
    SettingLink("Lab",if(expanded)"Hide sensor details" else "Sensor details · ID ${lens.id}",
        "$exposureText  ·  $focusText"){expanded=!expanded}
    if(!expanded)return
    val locks=listOfNotNull("AE".takeIf{lens.aeLock},"WB".takeIf{lens.wbLock})
    val priority=when(lens.faces){
        2->"Face regions with optional eye coordinates"
        1->"Face regions"
        else->"Face metering unavailable"
    }
    val wb=lens.kelvin?.let{"${it.first}–${it.last} K"}?:"No sensor Kelvin control"
    val rows=buildList{
        if(exposure!=null && iso!=null){
            fun duration(ns:Long)=if(ns>=100_000_000L)decimal(ns/1e9)+" s" else speed(ns)+" s"
            val limit=fps?.let{" at $it fps"}.orEmpty()
            add("Shutter$limit   ${duration(exposure.first)} – ${duration(exposure.last)}")
        }
        if(lens.evRange.first!=lens.evRange.last)add("Compensation   ${decimal(lens.evRange.first*lens.evStep)} to ${decimal(lens.evRange.last*lens.evStep)} EV")
        add("White balance   $wb")
        add("Locks   "+locks.joinToString(" · ").ifEmpty{"None reported"})
        if(lens.maxFocus>0f)add("Focus   ∞ to ${decimal(lens.maxFocus)} D")
        add(priority)
    }
    for(row in rows)Text(row,style=MaterialTheme.typography.bodyMedium,color=paper)
    val live=observed?.let{v->listOfNotNull(v.iso?.let{"ISO $it"},v.timeNs?.let{speed(it)+" s"},
        v.focus?.let{decimal(it)+" D"},v.kelvin?.let{"$it K"}).joinToString(" · ")}.orEmpty()
    if(live.isNotEmpty())Caption("Camera readback   $live",gold)
    Caption("Camera2 limits for this lens. Available controls depend on the mode and stream configuration.")
}

@Composable internal fun FinderPanel(tab:String,r:Recipe,lens:LensSpec,lenses:List<LensSpec>,
    observed:Observed?,flags:MonitorFlags,rolling:Boolean,options:(Recipe)->Unit,
    monitor:(MonitorFlags)->Unit,store:(Int)->Unit,load:(Int)->Unit,saved:List<String?>,photo:Boolean=false,
    zoomStops:List<Float> = emptyList()) {
    val d=r.dials
    val shutter=lens.shutterRange(r.fps)
    val range=lens.isoRange
    fun change(v:Dials)=options(r.copy(dials=v))
    fun manual()=d.copy(manual=true,aeLock=false,ev=0,
        iso=(observed?.iso?:d.iso).coerceIn(checkNotNull(range)),
        exposureNs=(observed?.timeNs?:d.exposureNs).coerceIn(checkNotNull(shutter)))
    when(tab) {
        "ISO","Shutter"->if(shutter!=null && range!=null) {
            Strip {
                Choice("Auto",!d.manual){change(d.copy(manual=false,aeLock=false,ev=0))}
                Choice("Manual",d.manual){if(!d.manual)change(manual())}
                if(d.manual && photo)MeterText("ISO ${d.iso}   ${speed(d.exposureNs)}",accent)
                if(d.manual && !photo)MeterText("ISO ${d.iso}   ${speed(d.exposureNs)}   ${decimal(shutterAngle(r.fps,d.exposureNs))}°",accent)
            }
            if(!d.manual)Caption("Manual starts at the current sensor reading and releases AE lock.")
            else if(tab=="ISO") {
                Strip { for(v in listOf(25,50,100,200,400,800,1600,3200,6400).filter{it in range})
                    Choice("$v",v==d.iso){change(d.copy(iso=v))} }
            } else {
                Strip {
                    if(!photo)for(a in listOf(45,90,144,172,180,270,360)){
                        val ns=shutterTime(r.fps,a.toFloat())
                        if(ns in shutter)Choice("$a°",ns==d.exposureNs){change(d.copy(exposureNs=ns))}
                    }
                    for(v in listOf(50,60,100,120,200,250,500,1000)) {
                        val ns=1_000_000_000L/v
                        if(ns in shutter)Choice("1/$v",ns==d.exposureNs){change(d.copy(exposureNs=ns))}
                    }
                }
            }
        } else Caption("This lens does not advertise manual sensor timing.")
        "EV"-> {
            Strip {
                Choice("Auto",!d.manual && !d.aeLock){change(d.copy(manual=false,aeLock=false,ev=0))}
                Choice("AE lock",d.aeLock,!d.manual && lens.aeLock){change(d.copy(aeLock=!d.aeLock))}
                MeterText("${decimal(d.ev*lens.evStep)} EV",accent)
            }
            if(d.manual || d.aeLock)Caption("Switch to unlocked auto exposure to adjust compensation.")
        }
        "Focus"-> {
            if(lens.faces>0)SwitchLine("Face priority","Tap a face to follow it. Uses reported eyes first, then a local estimate or the face.",d.facePriority,!rolling){
                change(d.copy(facePriority=it,focus=if(it)null else d.focus))
            }
            Strip {
                if(lens.maxFocus>0) {
                    Choice("AF",d.focus==null){change(d.copy(focus=null))}
                    Choice("Manual",d.focus!=null){change(d.copy(facePriority=false,focus=(observed?.focus?:0f).coerceIn(0f,lens.maxFocus)))}
                    Choice("∞",d.focus==0f){change(d.copy(focus=0f,facePriority=false))}
                } else MeterText("Fixed focus",muted)
                if(!photo)Choice("Peaking",flags.peaking){monitor(flags.copy(peaking=!flags.peaking,falseColor=false))}
            }
            d.focus?.let{v->
                Caption("Infinity    ·    ${decimal(v)} D    ·    Near")
            }
        }
        "WB"->{
            Strip {
                for(mode in lens.wbModes)Choice(wbName(mode),d.wbMode==mode){
                    change(d.copy(wbMode=mode,wbLock=false,kelvin=null))}
                lens.kelvin?.let { k->Choice("Kelvin",d.kelvin!=null){
                    change(d.copy(wbMode=0,kelvin=5600.coerceIn(k),wbLock=false))} }
            }
            val k=lens.kelvin
            if(k!=null && d.kelvin!=null){
                MeterText("${d.kelvin} K",accent)
                ArcDial("Kelvin",d.kelvin!!.toFloat(),k.first.toFloat(),k.last.toFloat(),50f,"${d.kelvin} K",5600f.coerceIn(k.first.toFloat(),k.last.toFloat())){
                    change(d.copy(kelvin=((it/50).roundToInt()*50).coerceIn(k)))}
            } else Strip {
                Choice("AWB lock",d.wbLock,lens.wbLock && d.wbMode==1){change(d.copy(wbLock=!d.wbLock))}
                if(k==null)MeterText("Native Kelvin unavailable",muted,11)
            }
            if(!photo && !rolling){
                val film=r.film
                fun balance(next:Film)=options(r.copy(film=next,baked=r.baked && (r.look!=0 || next.enabled)))
                Strip {
                    MeterText(if(r.baked)"Baked balance" else "Monitor balance",accent)
                    Choice("Reset trims"){balance(film.copy(warmth=0,tint=0))}
                }
                MeterText("Green   /   Magenta   ${film.tint}",muted)
                ArcDial("Tint",film.tint.toFloat(),-100f,100f,1f,"Tint  ${film.tint}"){balance(film.copy(tint=it.roundToInt()))}
                Caption("Software colour trims affect the monitor and baked takes only. Clean keeps the camera WB.")
            }
        }
        "Format"->{
            Section("Rear camera")
            Strip {
                for(l in lenses)Choice("ID ${l.id} · ${decimal(l.focal)} mm",l.id==r.lens,!rolling){
                    if(l.id!=r.lens)options(r.switchLens(l))}
            }
            LensDetails(lens,r.fps,observed)
            Section("Resolution and frame rate")
            Strip {
                Choice("1080p",r.height==1080,!rolling){options(r.copy(height=1080))}
                Choice("4K",r.height==2160,!rolling && r.fps==30){options(r.copy(height=2160))}
                for(rate in listOf(24,30))Choice("$rate fps",r.fps==rate,!rolling && rate in lens.rates && (r.height==1080 || rate==30)){
                    options(r.atRate(rate))}
            }
            if(lens.zoomMax>1f) {
                Section("Zoom","Hold to reset")
                ZoomWheel(d.zoom,1f,lens.zoomMax,zoomStops){change(d.copy(zoom=it))}
            }
            if(lens.flickerModes.isNotEmpty()){
                Section("Anti-banding","Auto exposure")
                Strip{
                    Choice("Default",d.flicker==null,!rolling){change(d.copy(flicker=null))}
                    for(i in lens.flickerModes.filter{it in 0..3})
                        Choice(listOf("Off","50 Hz","60 Hz","Auto")[i],d.flicker==i,!rolling && !d.manual){change(d.copy(flicker=i))}
                }
                if(d.manual)Caption("Try 1/50 or 1/100 at 50 Hz, 1/60 or 1/120 at 60 Hz.")
            }
            Section("Encoder and bitrate")
            Strip{
                for(h in listOf(false,true))Choice(if(h)"HEVC" else "AVC",r.video.hevc==h,!rolling){
                    options(r.copy(video=r.video.copy(hevc=h)))
                }
                for(t in 0..2){
                    val v=r.video.copy(tier=t)
                    Choice("${v.rate(r.height)/1000000} Mb/s",r.video.tier==t,!rolling){options(r.copy(video=v))}
                }
            }
            Caption("SDR · target bitrate · new codec or bitrate requires a clean check before baking")
        }
        "Look","Colour","Effects"->{
            Strip {
                Choice("Compare",flags.split){monitor(flags.copy(split=!flags.split))}
                Choice("Clean",!r.baked,!rolling){options(r.copy(baked=false))}
                Choice("Bake",r.baked,!rolling && (r.look!=0 || r.film.enabled)){options(r.copy(baked=true))}
            }
            if(tab=="Look")LookDeck(r.look,r.lut!=null,!rolling,r.strength,r.film.grade){options(r.copy(look=it,
                strength=if(it in allCinemaProfiles && r.look !in allCinemaProfiles)100 else r.strength,
                baked=r.baked && (it!=0 || r.film.enabled)))}
            if(r.look==0)Caption(if(r.baked)"Effects saved to video" else if(r.film.enabled)"Effects on monitor only" else "Choose a look or adjust effects to enable Bake.") else Caption("${if(r.baked)"Look saved to video" else "Look on monitor only"}  ·  ${r.strength}%")
            if(tab=="Look" && !rolling && r.look!=0)ArcDial("Look strength",r.strength.toFloat(),1f,100f,1f,"${r.strength}%",100f){options(r.copy(strength=it.roundToInt()))}
            if(tab!="Look" && !rolling)FilmDials(r.film,tab){options(r.copy(film=it,baked=r.baked && (r.look!=0 || it.enabled)))}
        }
        "Tools"->{
            Section("Exposure and focus")
            Strip {
                Choice("Peaking",flags.peaking){monitor(flags.copy(peaking=!flags.peaking,falseColor=false))}
                Choice("Zebra",flags.zebra){monitor(flags.copy(zebra=!flags.zebra,falseColor=false))}
                Choice("False colour",flags.falseColor){monitor(flags.copy(falseColor=!flags.falseColor))}
                Choice("Split",flags.split){monitor(flags.copy(split=!flags.split))}
            }
            Section("Composition")
            Strip{
                for((i,t) in listOf("Thirds","Golden","Centre","Diagonals").withIndex())
                    Choice(t,flags.guides && flags.gridMode==i+1){monitor(flags.copy(guides=true,gridMode=i+1))}
            }
            Section("Framing")
            Strip {
                Choice("Grid",flags.guides){monitor(flags.copy(guides=!flags.guides))}
                listOf("Full","2.39:1","1.85:1","1:1").forEachIndexed{i,name->
                    Choice(name,r.matte==i){options(r.copy(matte=i))}}
            }
            Caption("Guides and meters stay off the saved video.")
        }
        "Presets"->{
            for(i in 0..2) Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Box(Modifier.weight(1f)){MeterText("${i+1}  ${saved[i]?:"Empty"}",muted,11)}
                Choice("Load",enabled=saved[i]!=null && !rolling){load(i)}
                Choice("Save",enabled=!rolling){store(i)}
            }
            Caption("Saves lens, format, dials, look and guides. Locks reset on recall.")
        }
    }
}

@Composable internal fun FilmDials(f:Film,section:String?=null,change:(Film)->Unit) {
    var item by remember(section){mutableIntStateOf(when(section){"Effects"->0;"Colour"->4;else->-1})}
    val values=listOf(f.grain,f.bloom,f.halation,f.vignette,f.contrast,f.saturation,f.warmth,f.fade,f.tint)
    var group by remember(section){mutableStateOf(if(section=="Colour")"Balance" else "Texture")}
    if(section!="Effects")Tabs(if(section=="Colour")listOf("Balance","Colour") else listOf("Texture","Balance","Colour"),group){group=it;item=-1}
    if(group=="Colour")GradePanel(f.grade){change(f.copy(grade=it))}
    else Strip{
        val labels=listOf("Grain","Bloom","Halation","Vignette","Contrast","Saturation","Warmth","Fade","Tint")
        for(i in if(group=="Texture")0..3 else 4..8){
            Choice(labels[i]+if(values[i]!=0)"   ${values[i]}" else "",item==i){item=if(item==i)-1 else i}
        }
    }
    if(item>=0)ArcDial("Film adjustment",values[item].toFloat(),if(item in 4..6 || item==8)-100f else 0f,100f,1f,values[item].toString()){
        val n=it.roundToInt()
        change(when(item){0->f.copy(grain=n);1->f.copy(bloom=n);2->f.copy(halation=n);3->f.copy(vignette=n)
            4->f.copy(contrast=n);5->f.copy(saturation=n);6->f.copy(warmth=n);7->f.copy(fade=n);else->f.copy(tint=n)})
    }
    if(group=="Texture" && item==0)Strip{
        MeterText("Grain size",muted)
        for(i in 1..4)Choice("$i px",i==f.grainSize){change(f.copy(grainSize=i))}
    }
    val restored=when(section){
        "Effects"->f.copy(grain=0,grainSize=1,bloom=0,halation=0,vignette=0)
        "Colour"->Film(grain=f.grain,grainSize=f.grainSize,bloom=f.bloom,halation=f.halation,vignette=f.vignette)
        else->Film()
    }
    if(f!=restored)TextButton(onClick={change(restored);item=-1}){
        Text(when(section){"Effects"->"Reset effects";"Colour"->"Reset colour";else->"Reset effects and colour"})
    }
}
