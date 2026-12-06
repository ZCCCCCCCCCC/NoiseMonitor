package com.zcc.noisemonitor

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val CLIP_SECONDS=20
internal val clipName=Regex("NoiseMonitor-WAV-[0-9]+-[0-9]+\\.wav")
internal class WavClip(val rate:Int, val requestedAt:Long) {
    init { require(rate in 8000..192000) }
    val goal=CLIP_SECONDS*rate
    private val pcm=ByteArray(goal*2)
    var samples=0; private set
    var hasSignal=false; private set
    var startWall=0L
    var startElapsed=0L
    val remaining get()=(goal-samples+rate-1)/rate
    val isComplete get()=samples==goal

    fun feed(buf:ShortArray,n:Int) {
        require(n in 0..buf.size)
        val count=minOf(n,goal-samples)
        for(i in 0 until count) {
            val v=buf[i].toInt()
            if(v!=0) hasSignal=true
            val j=(samples+i)*2
            pcm[j]=v.toByte(); pcm[j+1]=(v shr 8).toByte()
        }
        samples+=count
    }
    fun clear() { pcm.fill(0); samples=0; hasSignal=false }
    fun save(dir:File,name:String):File {
        check(isComplete && hasSignal)
        require(clipName.matches(name))
        if(!dir.mkdirs()) check(dir.isDirectory)
        val out=File(dir,name)
        val tmp=File(dir,"$name.part")
        var completed=false
        try {
            require(!out.exists())
            FileOutputStream(tmp).use {
                it.write(header(rate,pcm.size))
                it.write(pcm)
                it.fd.sync()
            }
            check(tmp.renameTo(out))
            completed=true
            return out
        } finally {
            if(!completed) tmp.delete()
            clear()
        }
    }
    companion object {
        fun header(rate:Int,payload:Int):ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(payload+36)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(1); putShort(1); putInt(rate); putInt(rate*2)
            putShort(2); putShort(16); put("data".toByteArray(Charsets.US_ASCII)); putInt(payload)
        }.array()
    }
}
