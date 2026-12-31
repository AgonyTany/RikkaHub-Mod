package me.rerere.mod

/**
 * Small, non-ZIP64 plugin archives have both a local record sequence and a central
 * directory. Validate the correspondence before streaming bounded entry contents.
 * No extraction, file handles, or extra path policy is introduced here.
 */
internal object ZipStructure {
    data class Entry(val name:String,val size:Long,val crc:Long,val compressed:Long,val offset:Int,val flags:Int,val method:Int)
    fun read(bytes:ByteArray):List<Entry> {
        require(bytes.size in 22..PluginPackage.MAX)
        fun word(i:Int):Int {
            require(i>=0 && i<=bytes.size-2) { "Truncated ZIP header" }
            return (bytes[i].toInt() and 255) or ((bytes[i+1].toInt() and 255) shl 8)
        }
        fun long(i:Int)=word(i).toLong() or (word(i+2).toLong() shl 16)
        fun range(start:Int,length:Int,limit:Int):Int {
            require(start>=0 && length>=0 && start<=limit && length<=limit-start) { "Invalid ZIP size or offset" }
            return start+length
        }
        fun number(value:Long,limit:Int):Int {
            require(value in 0..limit.toLong()) { "Unsupported ZIP size or offset" }
            return value.toInt()
        }
        val end=bytes.size-22
        require(long(end)==0x06054b50L && word(end+4)==0 && word(end+6)==0 && word(end+20)==0)
        val count=word(end+10)
        require(count in 1..160 && count==word(end+8))
        val central=number(long(end+16),end)
        require(range(central,number(long(end+12),end),end)==end)
        val entries=mutableListOf<Entry>()
        var position=central
        repeat(count) {
            range(position,46,end)
            require(long(position)==0x02014b50L && word(position+34)==0)
            val flags=word(position+8)
            val method=word(position+10)
            require(flags and 1==0 && method in setOf(0,8))
            val crc=long(position+16)
            val compressed=long(position+20)
            val size=long(position+24)
            require(compressed<=PluginPackage.MAX && size<=PluginPackage.MAX)
            val n=word(position+28)
            require(n in 1..256)
            val nameStart=position+46
            val nameEnd=range(nameStart,n,end)
            val extraEnd=range(nameEnd,word(position+30),end)
            val next=range(extraEnd,word(position+32),end)
            val name=bytes.copyOfRange(nameStart,nameEnd).decodeToString(throwOnInvalidSequence=true)
            val offset=number(long(position+42),central)
            entries.add(Entry(name,size,crc,compressed,offset,flags,method))
            position=next
        }
        require(position==end) { "ZIP central directory is incomplete" }
        val ordered=entries.sortedBy { it.offset }
        var cursor=0
        ordered.forEachIndexed { i,e ->
            require(e.offset==cursor) { "ZIP local entries do not match directory" }
            range(cursor,30,central)
            require(long(cursor)==0x04034b50L && word(cursor+6)==e.flags && word(cursor+8)==e.method)
            val nameEnd=range(cursor+30,word(cursor+26),central)
            val contentStart=range(nameEnd,word(cursor+28),central)
            val name=bytes.copyOfRange(cursor+30,nameEnd).decodeToString(throwOnInvalidSequence=true)
            require(name==e.name)
            val contentEnd=range(contentStart,number(e.compressed,central),central)
            val next=ordered.getOrNull(i+1)?.offset ?: central
            if(e.flags and 8==0) {
                require(long(cursor+14)==e.crc && long(cursor+18)==e.compressed && long(cursor+22)==e.size)
                require(contentEnd==next)
            } else {
                val descriptorSize=next-contentEnd
                require(descriptorSize in setOf(12,16))
                val descriptor=if(descriptorSize==16) {
                    require(long(contentEnd)==0x08074b50L);contentEnd+4
                } else contentEnd
                require(long(descriptor)==e.crc && long(descriptor+4)==e.compressed && long(descriptor+8)==e.size)
            }
            cursor=next
        }
        require(cursor==central)
        return ordered
    }
}
