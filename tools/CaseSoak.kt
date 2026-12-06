package com.zcc.noisemonitor

import kotlin.math.*
fun main() {
    val fs=48000
    val a=Analyzer(fs,extended=true)
    val held=ArrayDeque<Frame>()
    val detector=Detector()
    val input=ShortArray(fs) { i->(1250*sin(2*PI*100*i/fs)).roundToInt().toShort() }
    var frames=0
    val now=System.nanoTime()
    repeat(1800) { i->
        a.feed(input,input.size) { f->
            frames++; held.addLast(f)
            if(held.size>305) held.removeFirst()
        }
        val stop=held.last()
        val ft=checkNotNull(stop.features)
        detector.step(Probe(i*1000L,i*1000L,ft.tracked,ft.tracked-stop.adjacent,ft.trackHz))
    }
    check(frames in 17990..18000 && held.size==305)
    println("PASS extended DSP 1800 PCM-seconds, frames=$frames, held=${held.size}, wall_s=${(System.nanoTime()-now)/1e9}; JVM Xmx48m; not device runtime")
}
