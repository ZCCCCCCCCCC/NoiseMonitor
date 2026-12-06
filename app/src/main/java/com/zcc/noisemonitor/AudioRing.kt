package com.zcc.noisemonitor

import kotlin.math.max

internal class PcmWindow(val rate:Int, seconds:Int) {
    private val ring=ShortArray(rate*seconds)
    var end=0L; private set
    fun add(buf:ShortArray,n:Int) { for(i in 0 until n) ring[((end+i)%ring.size).toInt()]=buf[i]; end+=n }
    fun bytes(from:Long,until:Long):ByteArray? {
        if(from<max(0L,end-ring.size) || until>end || until<=from) return null
        val p=ByteArray(((until-from)*2).toInt())
        for(i in 0 until p.size/2) {
            val v=ring[((from+i)%ring.size).toInt()].toInt(); p[2*i]=v.toByte(); p[2*i+1]=(v shr 8).toByte()
        }
        return p
    }
    fun clear() { ring.fill(0); end=0 }
}
