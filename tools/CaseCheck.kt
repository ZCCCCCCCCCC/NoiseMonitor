package com.zcc.noisemonitor
import kotlin.math.*
fun main() {
    val d=Detector()
    val durations=mutableListOf<Long>()
    var t=0L
    fun add(n:Int,db:Float,prom:Float,noise:Boolean=false) {
        repeat(n) {
            t+=1000
            val e=d.step(Probe(t,t,db,prom,100f,noise))
            e.closed?.let { r->durations.add((r.end!!.ms-r.start.ms)/1000L) }
            if(db==-88f) check(e.state!="external_interference")
        }
    }
    add(40,-88f,5f)
    add(5,-60f,21f,true)
    add(20,-88f,5f)
    add(15,-74f,17f)
    add(27,-88f,5f)
    add(87,-72f,17f)
    add(31,-88f,5f)
    check(durations==listOf(15L,87L)) { durations.toString() }
    add(20,-74f,17f)
    val gap=d.interrupt("gap")
    check(gap.closed?.end==null && gap.closed?.status=="gap")
    val rate=48000
    val a=Analyzer(rate,extended=true)
    val secs=3
    val buf=ShortArray(rate*secs) { i->
        (1500*sin(2*PI*100*i/rate)+1300*sin(2*PI*96.5*i/rate)+800*sin(2*PI*1430*i/rate)+400*sin(2*PI*32*i/rate)).roundToInt().toShort()
    }
    val frames=ArrayList<Frame>()
    a.feed(buf,buf.size,frames::add)
    val f=checkNotNull(frames.last().features)
    val peak=f.peaks.map{it.first}
    check(a.hop==4800 && frames.size==24)
    check(peak.any{abs(it-100)<.5}&&peak.any{abs(it-96.5)<.5}&&peak.any{abs(it-1430)<.3}&&peak.any{abs(it-32)<.3}){peak.toString()}
    check(f.high.size==90 && f.high.indices.maxBy{f.high[it]}==18 && f.lowPrefix.isNotEmpty())
    check(f.bands.size==7)
    val ring=PcmWindow(8000,42)
    val packet=ShortArray(8000) { 314 }
    repeat(15){ring.add(packet,packet.size)}
    val trigger=ring.end
    repeat(20){ring.add(packet,packet.size)}
    val wav=checkNotNull(ring.bytes(trigger-80000,trigger+160000))
    check(wav.size==30*8000*2 && wav[0]==58.toByte() && wav[1]==1.toByte())
    check(ring.bytes(-1,10)==null)
    repeat(13){ring.add(packet,packet.size)}
    check(ring.bytes(0,10)==null)
    ring.clear()
    check(ring.bytes(0,10)==null)
    fun accel(n:Int)=List(n){i->VibPoint((i*1e9/n).toLong(),sin(2*PI*100*i/n),0.0,9.81)}
    check(Vibrations.measure(accel(100)).f100==null)
    check(Vibrations.measure(accel(200)).f100==null)
    check(abs(checkNotNull(Vibrations.measure(accel(400)).f100)-1.0)<.02)
    println("PASS: independent 15 s/87 s events, interference/gaps, 100 ms/32768 FFT, dual peaks, extra bands, exact 30 s PCM ring, accelerometer Nyquist guard")
}
