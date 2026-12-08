package com.zcc.noisemonitor

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Isolated Android storage/export test. Does not access user sessions. */
class PersistenceCheck: Instrumentation() {
    override fun onCreate(args: Bundle?) { super.onCreate(args); start() }
    override fun onStart() {
        val result=Bundle()
        try {
            val testContext=targetContext.createDeviceProtectedStorageContext()
            testContext.deleteDatabase("monitor.sqlite")
            val store=Store.get(testContext)
            val a=Analyzer(48000)
            val bins=FloatArray(a.last-a.first+1) { -80f }
            val r=Reading(100.02f,-39.9f,-39.9f,-40f,-84f,44.1f,-96f,-94f,-92f,-39f,
                "broadband_jump",true,bins)
            val now=System.currentTimeMillis()
            val id=store.start(now)
            for(i in 1..121) {
                val valid=i!=16 && i!=17
                store.append(id,i,now+i*1000L,if(valid) "ok" else "microphone_silenced",
                    if(valid) r else null,if(valid) a else null)
            }
            store.event(id,12,now+11554,"noise_on")
            store.event(id,12,now+11824,"noise_off")
            store.event(id,14,now+13854,"audio_clip_start","file=NoiseMonitor-WAV-1-999.wav")
            store.event(id,34,now+33854,"audio_clip_saved","file=NoiseMonitor-WAV-1-999.wav")
            store.event(id,60,now+59572,"audio_gap","not available")
            val session=checkNotNull(store.latest())
            check(store.counts(id)==(121 to 119))
            val out=ByteArrayOutputStream()
            store.export(session,out)
            val files=ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { z ->
                buildMap {
                    while(true) {
                        val e=z.nextEntry ?: break
                        put(e.name,z.readBytes().toString(Charsets.UTF_8).trimEnd().lines())
                        z.closeEntry()
                    }
                }
            }
            val summary=files.getValue("monitor.csv")
            val spec=files.getValue("spectrum_50_500hz.csv")
            check(summary.size==122 && spec.size==120)
            val header=summary[0].split(',')
            val idx=header.indexOf("manual_marker")
            // The legacy summary joins marker types without an ORDER BY; events.csv holds the insertion order.
            val sameSecond=summary[12].split(',')[idx].split('|')
            check(sameSecond.size==2 && sameSecond.toSet()==setOf("noise_on","noise_off")) {
                "Expected both same-second markers, got $sameSecond"
            }
            val eventNames=files.getValue("events.csv").drop(1).map { it.split(',',limit=4)[2] }
            check(eventNames.indexOf("noise_on") in 0 until eventNames.indexOf("noise_off"))
            check(summary[14].split(',')[idx]=="audio_clip_start" && summary[34].split(',')[idx]=="audio_clip_saved")
            check(files.keys.none { it.endsWith(".wav") })
            check(files.getValue("events.csv").count { it.contains("NoiseMonitor-WAV-1-999.wav") }==2)
            check(summary[16].split(',')[2].isEmpty() && summary[16].contains("microphone_silenced"))
            check(summary[20].split(',')[header.indexOf("interference_flag")]=="1")
            check(spec[1].substringAfterLast(',').split(';').size==bins.size)
            check(files.getValue("events.csv").any { "not available" in it })
            check(store.trend(id,121).size==119)
            store.finish(id,121,"stopped")
            check(store.latest()?.status=="stopped")
            StationSyncCheck.run(targetContext)
            result.putString("stream","\nSTATION SYNC PASS: v2 migration, all streams, cursor resume and HTTPS validation.\nPERSISTENCE PASS: 121 SQLite rows (119 valid); 119 spectrum rows; two same-second markers and explicit gaps preserved.\n")
            finish(Activity.RESULT_OK,result)
        } catch(t:Throwable) {
            result.putString("stream","\nPERSISTENCE FAIL: ${t.stackTraceToString()}\n")
            finish(Activity.RESULT_CANCELED,result)
        }
    }
}
