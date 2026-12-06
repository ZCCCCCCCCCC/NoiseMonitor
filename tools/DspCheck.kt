package com.zcc.noisemonitor

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.*
import kotlin.random.Random

private const val rate=48000
private fun amp(d:Double)=10.0.pow(d/20)
private fun pct(n:Int,t:Int)="${100*n/t}% ($n/$t)"
private fun printF(s:String,vararg a:Any)=println(String.format(Locale.US,s,*a))
private fun measure(seconds:Int, rate:Int=48000, gen:(Int)->Double):List<Reading> {
    val a=Analyzer(rate)
    val robust=Robust()
    val buffer=ShortArray(rate)
    val frames=ArrayList<Frame>()
    return (0 until seconds).map { s ->
        for(i in buffer.indices) buffer[i]=(gen(s*rate+i)*32768).roundToInt().coerceIn(-32768,32767).toShort()
        frames.clear()
        a.feed(buffer,rate,frames::add)
        robust.second(frames)
    }
}
private fun sine(i:Int,hz:Double,d:Double)=amp(d)*sin(2*PI*hz*i/rate)
private fun readPcm(arg:String):ShortArray {
    val b=ByteBuffer.wrap(File(arg).readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return ShortArray(b.remaining()).also { b.get(it) }
}
private fun err(x:Float,truth:Float)=abs(x-truth)
private fun flagged(r:Reading)=r.flags.split('|').any { it.isNotEmpty() && it!="not_distinct" }
fun main(args:Array<String>) {
    val depths=listOf(-12.0,-32.0,-52.0,-72.0)
    for(d in depths) {
        val rs=measure(10){ sine(it,100.0,d) }
        val r=rs.last()
        printF("tone: ref %+.0f dBFS, %.3f Hz, %.3f dBFS raw, %.3f dBFS 90–110, sustained=%s",d,r.hz,r.raw,r.band,r.sustained)
        check(abs(r.hz-100)<.12 && abs(r.raw-d)<.35 && abs(r.band-d)<.25 && r.sustained)
    }
    val r44=measure(8,44100) { amp(-47.0)*sin(2*PI*100*it/44100) }.last()
    printF("44.1k fallback: %.3f Hz, %.3f dBFS raw",r44.hz,r44.raw)
    check(abs(r44.hz-100)<.14 && abs(r44.raw+47)<.3)
    val off=measure(26) {
        val s=it/rate
        if(s in 0..5 || s in 12..19) sine(it,99.4,-45.0) else 0.0
    }
    printF("irregular on/off: first confirmed second=%d, final filtered=%.1f dBFS, sustained off 8–11=%d",
        off.indexOfFirst { it.sustained }+1,off.last().filtered,off.subList(8,12).count { it.sustained })
    check(off[5].sustained && off.subList(8,12).none { it.sustained } && off[18].sustained && !off.last().sustained && off.last().filtered < -120f)
    val rand=Random(23)
    fun knock(i:Int,door:Boolean):Double {
        val t=i.toDouble()/rate
        val j=if(door) t-5.21 else (t+.3)%1.41
        return if(j<0 || j>.32) 0.0 else exp(-j*(if(door) 19.0 else 33.0))*
            (.34*sin(2*PI*j*(if(door) 104 else 79))+.22*(rand.nextDouble()-.5))
    }
    for(door in listOf(false,true)) {
        val rs=measure(20) { knock(it,door) }
        println("synthetic ${if(door) "door slam" else "footsteps"}: sustained ${pct(rs.count { it.sustained },rs.size)}; flagged ${pct(rs.count(::flagged),rs.size)}")
        check(rs.none { it.sustained })
        val mix=measure(20) { knock(it,door)+sine(it,100.0,-48.0) }
        println("with tone: raw max error=${mix.maxOf { err(it.raw,-48f) }} dB; filtered max error after warmup=${mix.drop(4).maxOf { err(it.filtered,-48f) }} dB")
        check(mix.drop(4).maxOf { err(it.filtered,-48f) }<3f)
    }
    if(args.isNotEmpty()) {
        val voice=readPcm(args[0])
        check(voice.size >= 30*rate)
        for(tone in listOf(null,-36.0,-48.0,-60.0)) {
            val loudness=24.0
            val mix=measure(30) {
                val v=voice[it]/32768.0*amp(-loudness)
                if(tone==null) v else v+sine(it,100.0,tone)
            }
            val kept=mix.drop(4)
            println("recorded speech attenuation=-24 dB, tone=$tone: sustained ${pct(kept.count { it.sustained },kept.size)}, flagged ${pct(kept.count(::flagged),kept.size)}")
            if(tone!=null) {
                val r=kept.map { err(it.raw,tone.toFloat()) }
                val f=kept.map { err(it.filtered,tone.toFloat()) }
                printF("absolute errors raw/filter: median %.2f / %.2f dB, max %.2f / %.2f dB",median(r),median(f),r.max(),f.max())
                if(tone>=-48.0) check(median(f)<2f && kept.count { abs(it.hz-100)<1 }>=18)
            } else check(kept.count { it.sustained }<=2)
        }
    }
    for (k in 1 until args.size) {
        val f=File(args[k])
        val acoustic=readPcm(args[k])
        fun event(i:Int):Double {
            val j=i-4*rate
            return if(j in acoustic.indices) acoustic[j]/32768.0*.50 else 0.0
        }
        val alone=measure(20,gen=::event)
        val mix=measure(20) { event(it)+sine(it,100.0,-48.0) }
        val window=4..((4+ceil(acoustic.size/rate.toDouble()).toInt()+1).coerceAtMost(19))
        println("recorded ${f.name}: sustained=${alone.count { it.sustained }}/20; event-window flagged=${window.count { flagged(alone[it]) }}/${window.count()}")
        printF("recorded event mix max raw / filtered error: %.2f / %.2f dB",
            window.maxOf { err(mix[it].raw,-48f) },window.maxOf { err(mix[it].filtered,-48f) })
        check(alone.none { it.sustained })
    }
    // Accelerated CPU steady state, bounded PCM/FFT/filter data structures; not a device overnight run.
    val run=System.nanoTime()
    val a=Analyzer(rate)
    val robust=Robust()
    val frames=ArrayList<Frame>(8)
    val buf=ShortArray(rate) { (sine(it,100.0,-45.0)*32768).roundToInt().toShort() }
    repeat(1800) { frames.clear(); a.feed(buf,buf.size,frames::add); robust.second(frames) }
    printF("accelerated DSP 1800 sample-seconds in %.2f wall seconds", (System.nanoTime()-run)/1e9)
    println("DSP checks PASS")
}
