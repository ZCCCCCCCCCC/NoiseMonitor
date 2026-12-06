package com.zcc.noisemonitor

import kotlin.math.*

internal const val DETECTOR_VERSION="adaptive-100-v1"
internal data class Probe(val ms:Long,val wall:Long,val level:Float,val prominence:Float,val hz:Float,val noise:Boolean=false,val peaks:List<Float> = emptyList())
internal data class Edge(val id:Int,val on:Boolean,val sample:Probe,val incomplete:String="")
internal data class EventRun(val id:Int,val start:Probe,val end:Probe?,val gapMs:Long?,val avg:Float,val top:Float,
    val hz:Float,val spread:Float,val companions:String,val confidence:Float,val status:String)
internal data class Estimate(val state:String,val background:Float?,val edge:Edge?=null,val closed:EventRun?=null)

internal class Detector(private val rise:Float=8f,private val fall:Float=5f) {
    private val quiet=ArrayDeque<Float>()
    private var seed:Float?=null
    private var id=0
    private var previousOff:Long?=null
    private var active:Probe?=null
    private val buffered=ArrayDeque<Pair<Probe,Boolean>>()
    private var last:Probe?=null
    private var total=0
    private var accepted=0
    private var sum=0.0
    private var hi=-140f
    private var fsum=0.0
    private var f2=0.0
    private var fcount=0
    private val votes=HashMap<Int,Int>()
    private var uncertain=0

    fun step(p:Probe):Estimate {
        last=p
        if(seed==null) seed=(p.level-(if(p.prominence>=11) rise+1f else 0f)).coerceAtLeast(-135f)
        if(quiet.size>=8 && active==null && buffered.none{it.second}) seed=null
        val sorted=quiet.sorted()
        val base=if(sorted.size>=8) sorted[(sorted.lastIndex*.35).toInt()] else seed?:p.level
        val elevated=p.level>=base+rise && p.prominence>=9f
        val low=p.level<base+fall || p.prominence<6f && p.level<base+rise
        val isOn=active!=null
        val votesOk=if(isOn) low && !p.noise else elevated && !p.noise
        buffered.addLast(p to votesOk)
        while(buffered.size>9) buffered.removeFirst()
        if(isOn) uncertain=if(p.noise) uncertain+1 else 0
        val need=if(isOn) 7 else 6
        val sufficient=buffered.size>=need && votesOk && buffered.count{it.second}>=need
        if(sufficient) {
            val first=buffered.first{it.second}.first
            if(!isOn) {
                id++; active=first
                resetStats()
                buffered.filter{it.first.ms>=first.ms}.forEach{ tally(it.first) }
                buffered.clear()
                return Estimate("target_present",base,Edge(id,true,first))
            } else {
                val out=report(first,"complete")
                previousOff=first.ms; active=null
                buffered.clear()
                repeat(6){ addQuiet(p.level) }
                return Estimate("target_absent",base,Edge(id,false,first),out)
            }
        }
        if(isOn && uncertain>=20) return interrupt("masked").copy(background=base)
        if(isOn && !low) tally(p)
        else if(!isOn && !p.noise && (!elevated || p.prominence<8f)) addQuiet(p.level)
        return Estimate(when {
            p.noise -> "external_interference"
            isOn && !low -> "target_present"
            !isOn && !elevated -> "target_absent"
            else -> "uncertain"
        },base)
    }
    fun interrupt(reason:String):Estimate {
        val out=if(active!=null) report(null,reason) else null
        active=null; buffered.clear(); quiet.clear(); seed=null; previousOff=null; uncertain=0
        return Estimate("sampling_anomaly",null,closed=out)
    }
    fun open():EventRun?=if(active!=null) report(null,"open") else null
    private fun addQuiet(v:Float) { quiet.addLast(v); if(quiet.size>180) quiet.removeFirst() }
    private fun resetStats() {
        total=0; accepted=0; sum=0.0; hi=-140f; fsum=0.0; f2=0.0; fcount=0; votes.clear(); uncertain=0
    }
    private fun tally(p:Probe) {
        total++
        if(p.noise) return
        if(p.prominence>=7f) {
            accepted++; sum+=10.0.pow(p.level/10.0); hi=max(hi,p.level)
            if(p.hz in 97f..103f) {fcount++; fsum+=p.hz; f2+=p.hz.toDouble()*p.hz}
            p.peaks.filter{abs(it-100f)>2}.map{(it/2).roundToInt()*2}.distinct().forEach{votes[it]=(votes[it]?:0)+1}
        }
    }
    private fun report(end:Probe?,status:String):EventRun {
        val start=checkNotNull(active)
        val mean=if(fcount>0) fsum/fcount else start.hz.toDouble()
        val spread=if(fcount>1) sqrt((f2/fcount-mean*mean).coerceAtLeast(0.0)).toFloat() else 0f
        val others=votes.entries.sortedByDescending{it.value}.filter{it.value>=max(2,accepted/8)}.take(6).joinToString(";"){it.key.toString()}
        return EventRun(id,start,end,previousOff?.let{start.ms-it},db(sum/max(accepted,1)),hi,mean.toFloat(),spread,others,
            ((accepted.toFloat()/max(1,total))*(1f/(1f+spread/2))).coerceIn(0f,1f),status)
    }
}
