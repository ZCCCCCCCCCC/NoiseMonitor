package com.zcc.noisemonitor

import java.io.File
import kotlin.math.*

fun main(args:Array<String>) {
    val folder=File(args.single()).apply { mkdirs() }
    for (rate in listOf(48000,44100)) {
        val wav=WavClip(rate,0)
        val chunk=ShortArray(2048)
        var sent=0
        while(!wav.isComplete) {
            for(i in chunk.indices) chunk[i]=(1200*sin(2*PI*100*(sent+i)/rate)).roundToInt().toShort()
            wav.feed(chunk,chunk.size)
            sent+=chunk.size
        }
        check(wav.remaining==0 && wav.samples==rate*20)
        val target=wav.save(folder,"NoiseMonitor-WAV-1-$rate.wav")
        check(target.length()==44+rate*40L && wav.samples==0)
    }
    val cancelled=WavClip(48000,0)
    cancelled.feed(shortArrayOf(32766,-32768,350),3)
    cancelled.clear()
    check(cancelled.samples==0 && !cancelled.hasSignal)
    check(runCatching { cancelled.save(folder,"NoiseMonitor-WAV-1-3.wav") }.isFailure)
    val muted=WavClip(48000,0)
    val silent=ShortArray(muted.goal)
    muted.feed(silent,silent.size)
    check(runCatching { muted.save(folder,"NoiseMonitor-WAV-1-4.wav") }.isFailure)
    muted.clear()
    check(folder.listFiles()?.size==2)
    println("WAV PASS: exact duration, incomplete/muted path not published, no staging files.")
}
