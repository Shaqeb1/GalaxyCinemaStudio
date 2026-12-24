package studio.galaxy.model

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Diagnostic subset of classic TIFF/DNG. Only a single uncompressed 16-bit RGGB IFD. */
class RawPlane(val width:Int,val height:Int,val black:Int,val white:Int,val samples:ShortArray) {
    fun normalized(i:Int)=(((samples[i].toInt() and 65535)-black).toDouble()/(white-black)).coerceIn(0.0,1.0)
    fun preview():IntArray {
        // One RGB sample per RGGB cell. No camera matrix, shading correction or creative grade.
        fun code(v:Double)=(v*255+0.5).toInt()
        return IntArray(width*height/4) { k->
            val p=(k/(width/2))*2*width+2*(k%(width/2))
            rgb(code(normalized(p)),code((normalized(p+1)+normalized(p+width))/2),code(normalized(p+width+1)))
        }
    }
    companion object {
        fun decode(bytes:ByteArray):RawPlane {
            require(bytes.size in 32..64*1024*1024)
            val b=ByteBuffer.wrap(bytes)
            b.order(when(b.short.toInt()){0x4949->ByteOrder.LITTLE_ENDIAN;0x4d4d->ByteOrder.BIG_ENDIAN;else->error("TIFF order")})
            fun u16()=b.short.toInt() and 65535
            require(u16()==42)
            val offset=b.int;require(offset in 8..bytes.size-6);b.position(offset)
            val entries=u16();require(entries in 1..512 && offset+6+entries*12<=bytes.size)
            val tags=mutableMapOf<Int,IntArray>()
            repeat(entries) {
                val id=u16();val type=u16();val n=b.int
                val next=b.position()+4
                if(id in setOf(256,257,258,259,262,273,277,278,279,33421,33422,50706,50714,50717)) {
                    require(id !in tags && n in 1..8192)
                    val size=when(type){1->1;3->2;4->4;else->error("Unsupported TIFF type")}
                    if(n*size>4) {
                        val at=b.int;require(at in 8..bytes.size-n*size);b.position(at)
                    }
                    tags[id]=IntArray(n) {when(size){1->b.get().toInt() and 255;2->u16();else->b.int}}
                }
                b.position(next)
            }
            fun tag(id:Int)=requireNotNull(tags[id]).single()
            require(tags[50706]?.firstOrNull()==1 && tag(258)==16 && tag(259)==1 && tag(262)==32803 && tag(277)==1)
            require(tags[33421].contentEquals(intArrayOf(2,2)) && tags[33422].contentEquals(intArrayOf(0,1,1,2)))
            val w=tag(256);val h=tag(257);val rows=tag(278)
            require(w in 2..8192 && h in 2..8192 && w%2==0 && h%2==0 && w*h<=bytes.size/2 && rows>0)
            val black=tag(50714);val white=tag(50717)
            require(black in 0..65534 && white in black+1..65535)
            val offsets=tags.getValue(273);val sizes=tags.getValue(279)
            require(offsets.size==(h-1)/rows+1 && sizes.size==offsets.size)
            val plane=ShortArray(w*h)
            var pos=0
            for(i in offsets.indices) {
                val count=w*minOf(rows,h-pos/w)
                require(sizes[i]==2*count && offsets[i] in 8..bytes.size-count*2)
                b.position(offsets[i]); b.asShortBuffer().get(plane,pos,count);pos+=count
            }
            return RawPlane(w,h,black,white,plane)
        }

        // Minimal in-memory TIFF fixture with DNG tags, independent of device storage and camera APIs.
        fun fixture(order:ByteOrder=ByteOrder.LITTLE_ENDIAN):ByteArray {
            val w=128;val h=64;val count=14;val start=8+2+12*count+4
            val b=ByteBuffer.allocate(start+w*h*2).order(order)
            b.putShort(if(order==ByteOrder.LITTLE_ENDIAN) 0x4949 else 0x4d4d).putShort(42).putInt(8).putShort(count.toShort())
            fun entry(tag:Int,type:Int,vararg v:Int) {
                b.putShort(tag.toShort()).putShort(type.toShort()).putInt(v.size)
                val next=b.position()+4
                for(i in v) when(type){1->b.put(i.toByte());3->b.putShort(i.toShort());4->b.putInt(i)}
                b.position(next)
            }
            entry(256,4,w);entry(257,4,h);entry(258,3,16);entry(259,3,1);entry(262,3,32803)
            entry(273,4,start);entry(277,3,1);entry(278,4,h);entry(279,4,w*h*2)
            entry(33421,3,2,2);entry(33422,1,0,1,1,2);entry(50706,1,1,4,0,0)
            entry(50714,3,64);entry(50717,4,4095);b.putInt(0)
            repeat(h) {y->repeat(w){x->
                val code=when(x/32){0->64;1->if(y%2==0 && x%2==0)4095 else 64;2->2080;else->4095}
                b.putShort(code.toShort())
            }}
            return b.array()
        }
    }
}
