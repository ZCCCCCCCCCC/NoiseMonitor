package com.zcc.noisemonitor

import android.content.Context
import android.hardware.*
import android.os.Handler
import android.os.HandlerThread
import kotlin.math.*

internal class Vibration(c:Context, private val baseNs:Long) : SensorEventListener {
    private val manager=c.getSystemService(SensorManager::class.java)
    private val sensor=manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val thread=HandlerThread("NoiseMonitor vibration").apply{start()}
    private val q=ArrayDeque<VibPoint>()
    private val enabled=runCatching { sensor!=null && manager.registerListener(this,sensor,2000,0,Handler(thread.looper)) }.getOrDefault(false)
    override fun onAccuracyChanged(s:Sensor?,accuracy:Int) {}
    override fun onSensorChanged(e:SensorEvent) {
        synchronized(q) {
            q.addLast(VibPoint(e.timestamp-baseNs,e.values[0].toDouble(),e.values[1].toDouble(),e.values[2].toDouble()))
            while(q.size>2400) q.removeFirst()
        }
    }
    fun second(sec:Int):VibReading {
        if(!enabled) return VibReading(status="unsupported")
        val start=(sec-1)*1000000000L; val end=sec*1000000000L
        val samples=synchronized(q) {
            while(q.isNotEmpty() && q.first().t<start) q.removeFirst()
            buildList { while(q.isNotEmpty() && q.first().t<end) add(q.removeFirst()) }
        }
        return Vibrations.measure(samples)
    }
    fun close() { manager.unregisterListener(this); thread.quitSafely() }
}
