package com.zcc.noisemonitor
import java.io.File
import kotlin.math.*
fun main(args:Array<String>) {
    val d=Detector(args.getOrNull(1)?.toFloatOrNull()?:8f,args.getOrNull(2)?.toFloatOrNull()?:5f)
    var rows=0; var gaps=0; var starts=0
    val events=mutableListOf<EventRun>()
    var last=0
    File(args[0]).useLines { lines ->
        lines.drop(1).forEach { line ->
            val r=line.split(',')
            val sec=r[0].toInt(); if(last>0 && sec!=last+1) { gaps++; d.interrupt("missing").closed?.let(events::add) }; last=sec
            if(r[1].isEmpty()) { d.interrupt("missing").closed?.let(events::add); return@forEach }
            val x=d.step(Probe(sec*1000L,sec*1000L,r[1].toFloat(),r[2].toFloat(),r[3].toFloat(),r[4]=="1"))
            if(x.edge?.on==true) starts++
            x.closed?.let(events::add)
            rows++
        }
    }
    d.open()?.let(events::add)
    val complete=events.filter{it.end!=null}
    val ds=complete.map{(it.end!!.ms-it.start.ms)/1000}.sorted()
    println("valid=$rows gaps=$gaps starts=$starts completed=${complete.size} incomplete=${events.size-complete.size}")
    println("durations_s=$ds")
    for(e in events) println("${e.id},${e.start.ms/1000},${e.end?.ms?.div(1000)},${e.gapMs?.div(1000)},${e.confidence},${e.status}")
}
