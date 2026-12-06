package com.zcc.noisemonitor

import kotlin.math.*
internal data class VibPoint(val t:Long,val x:Double,val y:Double,val z:Double)
internal data class VibReading(val rate:Double?=null,val n:Int=0,val x:Double?=null,val y:Double?=null,val z:Double?=null,
    val total:Double?=null,val status:String,val spectrum:String="",val f100:Double?=null) {
    fun csvRow(point:String)=csv(point,rate,n,x,y,z,total,status,2,2,spectrum,f100)
}
internal object Vibrations {
    fun measure(a:List<VibPoint>):VibReading {
        if(a.size<12) return VibReading(status="too_few_samples",n=a.size)
        val duration=(a.last().t-a.first().t)/1e9
        if(duration<.65) return VibReading(status="partial_window",n=a.size)
        val hz=(a.size-1)/duration
        val dt=duration/(a.size-1)
        val jitter=a.zipWithNext().maxOf{(p,q)->abs((q.t-p.t)/1e9-dt)}/dt
        val x=a.map{it.x}.average(); val y=a.map{it.y}.average(); val z=a.map{it.z}.average()
        val xs=DoubleArray(a.size){a[it].x-x}; val ys=DoubleArray(a.size){a[it].y-y}; val zs=DoubleArray(a.size){a[it].z-z}
        fun rms(v:DoubleArray)=sqrt(v.sumOf{it*it}/v.size)
        val xr=rms(xs);val yr=rms(ys);val zr=rms(zs)
        val t=DoubleArray(a.size){(a[it].t-a.first().t)/1e9}
        val w=DoubleArray(a.size){.5-.5*cos(2*PI*it/(a.size-1))}
        val norm=2/w.sum()
        fun amp(f:Int):Double {
            var xc=0.0;var yc=0.0;var zc=0.0;var xs0=0.0;var ys0=0.0;var zs0=0.0
            for(i in a.indices) {
                val c=cos(2*PI*f*t[i])*w[i]; val s=sin(2*PI*f*t[i])*w[i]
                xc+=xs[i]*c; yc+=ys[i]*c; zc+=zs[i]*c; xs0+=xs[i]*s; ys0+=ys[i]*s; zs0+=zs[i]*s
            }
            return norm*sqrt(xc*xc+yc*yc+zc*zc+xs0*xs0+ys0*ys0+zs0*zs0)
        }
        val status=if(jitter>.8) "irregular_sampling" else if(hz<225 || a.size<190) "insufficient_for_100hz" else "ok"
        val frequencies=if(jitter>.8) "" else (2..min((hz*.45).toInt(),200) step 2).joinToString(";"){
            (round(amp(it)*100000)/100000).toString()
        }
        return VibReading(hz,a.size,xr,yr,zr,sqrt(xr*xr+yr*yr+zr*zr),status,frequencies,if(status=="ok") amp(100) else null)
    }
}
