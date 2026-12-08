package com.zcc.noisemonitor

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

internal data class Live(val active:Boolean=false,val id:Long=0,val seconds:Int=0,val rows:Int=0,val valid:Int=0,
    val status:String="idle",val r:Reading?=null,val source:String="",val rate:Int=0,val binStart:Double=50.0,val binStep:Double=1.0,val limit:Int=LIMIT,val target:String="uncertain",val detections:Int=0,val vibration:String="",val point:String="",val target100:Float?=null,val target96:Float?=null)
internal data class ClipState(val running:Boolean=false,val remaining:Int=0,val message:String="")
internal object MonitorState {
    @Volatile var live=Live()
    @Volatile var clip=ClipState()
}
class MonitorService : Service() {
    companion object {
        const val START="start"
        const val STOP="stop"
        const val ON="noise_on"
        const val OFF="noise_off"
        const val CLIP="clip_start"
        const val CANCEL_CLIP="clip_cancel"
        const val MARK="case_mark"
        const val POINT="case_point"
        private const val CH="monitoring"
    }
    private data class Mark(val event:String,val elapsed:Long,val wall:Long,val note:String="",val marker:String="")
    private data class Mic(val record:AudioRecord,val label:String)
    private val marks=ConcurrentLinkedQueue<Mark>()
    @Volatile private var stopping=false
    private var worker:Thread?=null
    private val main=Handler(Looper.getMainLooper())
    override fun onBind(i:Intent?):IBinder?=null
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int {
        when(i?.action) {
            STOP -> if(worker==null) stopSelf() else stopping=true
            ON, OFF, CLIP, CANCEL_CLIP, MARK, POINT -> if(worker==null) stopSelf() else if(!stopping) marks.add(Mark(i.action!!,SystemClock.elapsedRealtime(),System.currentTimeMillis(),
                i.getStringExtra("note").orEmpty(),i.getStringExtra("marker").orEmpty()))
            START -> if(worker==null) {
                getSystemService(NotificationManager::class.java)
                    .createNotificationChannel(NotificationChannel(CH,"低频监测",NotificationManager.IMPORTANCE_LOW))
                try {
                    val hunt=i.getBooleanExtra("hunt",false)
                    val cfg=CaseOptions(i.getIntExtra("limit",LIMIT).let { if(it==STATION_UNTIMED) it else it.coerceIn(LIMIT,MAX_LIMIT) },hunt,
                        i.getBooleanExtra("auto_audio",false),hunt && i.getBooleanExtra("continuous",false),
                        hunt && i.getBooleanExtra("vibration",false))
                    automaticAudio=cfg.autoAudio||cfg.continuous
                    startForeground(7,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                    MonitorState.clip=ClipState()
                    MonitorState.live=Live(active=true,status="starting",limit=cfg.limit)
                    worker=Thread({capture(cfg)},"NoiseMonitor Capture").also { it.start() }
                } catch(e:Exception) {
                    MonitorState.live=Live(status="foreground_denied")
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }
    @Volatile private var automaticAudio=false
    private fun notification(clip:Boolean=false):Notification {
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,1,Intent(this,MonitorService::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this,CH).setSmallIcon(R.drawable.wave).setContentTitle("NoiseMonitor 正在监测")
            .setOnlyAlertOnce(true).setContentText(if(clip) "正在手动录取样 · 最长 20 秒" else if(automaticAudio) "声源排查 · 已启用本机录音" else "分析 100 Hz · 自动录音关闭").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null,"停止",stop).build()).build()
    }
    private fun mic():Mic? {
        val am=getSystemService(AudioManager::class.java)
        val raw=am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)=="true"
        val sources=buildList {
            if(raw) add(MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED")
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION")
            add(MediaRecorder.AudioSource.MIC to "MIC")
        }
        val builtIn=am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type==AudioDeviceInfo.TYPE_BUILTIN_MIC }
        for((source,label) in sources) for(rate in intArrayOf(48000,44100)) {
            val size=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
            if(size<=0) continue
            var a: AudioRecord?=null
            try {
                val device=AudioRecord.Builder().setAudioSource(source).setAudioFormat(
                    AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).setBufferSizeInBytes(maxOf(size*2,rate/2)).build()
                a=device
                if(device.state==AudioRecord.STATE_INITIALIZED) {
                    if(builtIn!=null) device.setPreferredDevice(builtIn)
                    device.startRecording()
                    if(device.recordingState==AudioRecord.RECORDSTATE_RECORDING) return Mic(device,label)
                }
            } catch(e:SecurityException) { a?.release(); throw e }
            catch(_:RuntimeException) { /* Try next advertised profile. */ }
            a?.release()
        }
        return null
    }
    private fun capture(cfg:CaseOptions) {
        val untimed=cfg.limit==STATION_UNTIMED
        val limit=if(untimed) Int.MAX_VALUE-1000 else cfg.limit
        val housekeeping=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        val startNs=SystemClock.elapsedRealtimeNanos()
        val started=SystemClock.elapsedRealtime()
        val wall=System.currentTimeMillis()
        var sid=0L
        var last=0
        var rows=0
        var valid=0
        var phase="starting"
        var reason="stopped"
        var source=""
        var input:Mic?=null
        var analyzer:Analyzer?=null
        var store:Store?=null
        var engine:CaseEngine?=null
        var vibration:Vibration?=null
        var vibText=""
        val frames=ArrayList<Frame>(8)
        val robust=Robust()
        val buf=ShortArray(2048)
        var received=0
        var audioWall=wall
        var retry=0L
        var configCheck=0L
        var nextStorageCheck=0L
        var silence=false
        var route=-1
        var invalid:String?=null
        var emptySince=started
        var clip:WavClip?=null
        val clips=File(noBackupFilesDir,"wav")
        val lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"NoiseMonitor:capture")
        fun elapsed()=SystemClock.elapsedRealtime()
        fun sec(t:Long)=((t-started+999)/1000).coerceIn(0,limit.toLong()).toInt()
        fun clipState(next:ClipState, notify:Boolean=false) {
            MonitorState.clip=next
            if(notify) runCatching { getSystemService(NotificationManager::class.java).notify(7,notification(next.running)) }
        }
        fun cancelClip(why:String, text:String) {
            val c=clip ?: return
            clip=null
            c.clear()
            clipState(ClipState(message=text),true)
            runCatching { store?.event(sid,sec(elapsed()),System.currentTimeMillis(),"audio_clip_cancelled",why) }
        }
        fun breakInput(why:String) {
            cancelClip(why,"取样中断，未保存 WAV")

            invalid=why
            runCatching { store?.batch { engine?.anomaly(elapsed()-started,System.currentTimeMillis(),why) } }
            analyzer?.reset(); robust.reset(); frames.clear(); received=0
        }
        fun releaseMic() {
            val r=input?.record
            input=null
            runCatching { r?.stop() }; runCatching { r?.release() }
        }
        try {
            if(untimed) lock.acquire() else lock.acquire((limit.toLong()+30L)*1000L)
            housekeeping.scheduleWithFixedDelay({ runCatching { StationAudioRetention.trim(this) } },0,15,java.util.concurrent.TimeUnit.MINUTES)
            val db=Store.get(this); store=db
            sid=db.start(wall)
            db.event(sid,0,wall,"session_start",if(untimed) "duration=untimed" else "duration_s=$limit")
            engine=runCatching { CaseEngine(this,db,sid,wall,cfg) }.getOrNull()
            vibration=if(cfg.vibration) runCatching { Vibration(this,startNs) }.getOrNull() else null
            var caseEnabled=engine!=null
            if(!caseEnabled) runCatching { db.event(sid,last,System.currentTimeMillis(),"extension_disabled","initialization_error") }
            fun disableCase(reason:String) {
                caseEnabled=false
                runCatching{db.batch { engine?.finish(elapsed()-started,System.currentTimeMillis(),reason) }}
                engine=null
                runCatching{vibration?.close()}; vibration=null
                runCatching{ db.event(sid,last,System.currentTimeMillis(),"extension_disabled",reason) }
            }
            fun optional(block:()->Unit) {
                if(!caseEnabled) return
                try { block() } catch(e:Exception) { disableCase(e.javaClass.simpleName) }
            }
            fun flushMarks() {
                while(true) {
                    val m=marks.poll() ?: break
                    when(m.event) {
                        CLIP -> if(clip==null && !stopping) {
                            val mic=input
                            if(mic==null || silence || phase!="ok" || elapsed()-m.elapsed>2000 ||
                                m.elapsed-started>(limit-CLIP_SECONDS-1)*1000L) {
                                clipState(ClipState(message="麦克风未就绪或剩余时间不足，请稍后再试"))
                            } else {
                                clip=WavClip(mic.record.sampleRate,m.elapsed)
                                clipState(ClipState(true,CLIP_SECONDS,"仅此手动取样会存 WAV"),true)
                            }
                        }
                        CANCEL_CLIP -> cancelClip("user_cancelled","已取消，不保存录音")
                        MARK -> optional { engine?.mark(m.marker,m.note,m.elapsed-started,m.wall) }
                        POINT -> optional { engine?.select(m.note,m.elapsed-started,m.wall) }
                        else -> {
                            db.event(sid,sec(m.elapsed),m.wall,m.event)
                            optional { engine?.mark(m.event,m.note,m.elapsed-started,m.wall) }
                        }
                    }
                }
            }
            while(!stopping) {
                val now=elapsed()
                val closed=((now-started)/1000).coerceAtMost(limit.toLong()).toInt()
                flushMarks()
                clip?.let { c ->
                    if(now-c.requestedAt>24000) cancelClip("clip_timeout","取样超时，未保存 WAV")
                }
                if(closed>last) {
                    if(closed>last+1) {
                        db.event(sid,last+1,System.currentTimeMillis(),"gap","unobserved_seconds=${last+1}..${closed-1}")
                        breakInput("scheduler_gap")
                    }
                    val a=analyzer
                    val status=invalid ?: when {
                        input==null -> "microphone_unavailable"
                        silence -> "microphone_silenced"
                        a==null || frames.isEmpty() || received < a.rate *.82 -> "missing_audio"
                        received > a.rate*1.18 -> "audio_timing_discontinuity"
                        frames.all { it.wide <= -139.9f } -> "digital_silence"
                        else -> "ok"
                    }
                    if(status!="ok") cancelClip(status,"采集不连续，未保存 WAV")
                    val r=if(status=="ok") robust.second(frames) else { robust.reset(); null }
                    if(status!=phase) db.event(sid,closed,System.currentTimeMillis(),"sampling_status",status)
                    val sampleTime=if(r!=null) audioWall else System.currentTimeMillis()
                    fun legacy()=db.append(sid,closed,sampleTime,status,r,a)
                    if(closed>=nextStorageCheck) {
                        nextStorageCheck=closed.toLong()+15L
                        if(filesDir.usableSpace<StationAudioRetention.reserveBytes(this)) {
                            reason="storage_low"
                            runCatching { db.event(sid,last,System.currentTimeMillis(),reason) }
                            break
                        }
                    }
                    if(caseEnabled && closed%60==0 && filesDir.usableSpace<256L*1024*1024) disableCase("storage_reserve")
                    if(!caseEnabled) legacy()
                    else try {
                        db.batch {
                            legacy()
                            engine?.second(closed*1000L,sampleTime,frames,r,a,status)
                            vibration?.second(closed)?.let { v->
                                vibText=if(v.rate==null) "振动：无有效采样" else "振动 %.0f Hz · %s".format(v.rate,
                                    if(v.status=="ok") "可分析 100 Hz" else "100 Hz 不可判")
                                db.caseRow(sid,closed*1000L,sampleTime,"vibration",v.csvRow(engine?.point().orEmpty()))
                            }
                        }
                    } catch(e:Exception) {
                        // The failed transaction is rolled back; retry the legacy row once without extensions.
                        disableCase(e.javaClass.simpleName)
                        legacy()
                    }
                    rows++; if(r!=null) valid++
                    last=closed; phase=status
                    MonitorState.live=Live(true,sid,last,rows,valid,phase,r,source,a?.rate?:0,(a?.first?:0)*(a?.step?:1.0),a?.step?:1.0,cfg.limit,engine?.status?:"uncertain",engine?.count?:0,vibText,engine?.pointName().orEmpty(),engine?.target100,engine?.target96)
                    frames.clear(); received=0; invalid=null
                    if(status!="ok" && status!="digital_silence") a?.reset()
                    if(last>=limit) { reason="completed"; break }
                }
                if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
                    db.event(sid,sec(now),System.currentTimeMillis(),"permission_revoked")
                    reason="permission_revoked"; break
                }
                if(input==null && now>=retry) {
                    input=mic()
                    val newly=input
                    if(newly!=null) {
                        source=newly.label
                        analyzer=Analyzer(newly.record.sampleRate,extended=caseEnabled)
                        optional { engine?.route(newly.record.sampleRate,source) }
                        configCheck=0; route=-1; silence=false
                        robust.reset(); frames.clear(); received=0
                        emptySince=now
                        db.event(sid,sec(now),System.currentTimeMillis(),"audio_source","$source; sample_rate_hz=${newly.record.sampleRate}; fft_size=32768")
                    } else retry=elapsed()+2000
                }
                val a=input?.record
                if(a!=null) {
                    if(now>=configCheck) {
                        configCheck=now+200
                        val muted=a.activeRecordingConfiguration?.isClientSilenced == true
                        val device=a.routedDevice
                        val next=device?.id ?: -1
                        if(next>=0 && next!=route) {
                            db.event(sid,sec(now),System.currentTimeMillis(),"audio_route","id=$next; type=${device?.type}")
                            if(route>=0) breakInput("audio_route_changed")
                            route=next
                        }
                        if(muted!=silence) breakInput(if(muted) "microphone_silenced" else "microphone_resumed")
                        silence=muted
                    }
                    val n=a.read(buf,0,buf.size,AudioRecord.READ_NON_BLOCKING)
                    if(n>0) {
                        val previousAudio=emptySince
                        emptySince=now
                        if(!silence) {
                            received+=n
                            audioWall=System.currentTimeMillis()
                            clip?.let { c ->
                                if(now-previousAudio>300) cancelClip("audio_stall","采样中断，未保存 WAV")
                                else {
                                    if(c.samples==0) {
                                        c.startWall=audioWall
                                        c.startElapsed=now
                                        runCatching { db.event(sid,sec(now),audioWall,"audio_clip_start",
                                            "file=NoiseMonitor-WAV-$sid-$audioWall.wav; sample_rate_hz=${c.rate}; source=$source; elapsed_ms=${now-started}") }
                                    }
                                    c.feed(buf,n)
                                    if(c.isComplete) {
                                        val name="NoiseMonitor-WAV-$sid-${c.startWall}.wav"
                                        val saved=runCatching { c.save(clips,name) }.isSuccess
                                        c.clear()
                                        clip=null
                                        clipState(ClipState(message=if(saved) "20 秒 WAV 已保存，可单独导出" else "取样无有效音频或写入失败"),true)
                                        runCatching { db.event(sid,sec(now),audioWall,
                                            if(saved) "audio_clip_saved" else "audio_clip_failed",
                                            "file=$name; start_utc=${iso(c.startWall)}; start_elapsed_ms=${c.startElapsed-started}; duration_s=$CLIP_SECONDS") }
                                    } else if(MonitorState.clip.remaining!=c.remaining) clipState(MonitorState.clip.copy(remaining=c.remaining))
                                }
                            }
                            optional { engine?.input(buf,n,now-started,audioWall) }
                            val fft=analyzer
                            fft?.feed(buf,n) {
                                if(frames.size<16) frames.add(it)
                                engine?.frame(it,fft,now-started,audioWall)
                            }
                        }
                        if(n==buf.size) continue
                    } else if(n<0 || now-emptySince>1500) {
                        val problem=if(n<0) "audio_read_error_$n" else "audio_no_samples"
                        db.event(sid,sec(now),System.currentTimeMillis(),"audio_gap",problem)
                        releaseMic()
                        breakInput(problem)
                        retry=elapsed()+1000
                    }
                }
                Thread.sleep(12)
            }
            flushMarks()
            if(reason!="completed" && sec(elapsed())>last) {
                db.event(sid,sec(elapsed()),System.currentTimeMillis(),"partial_second","not_exported_as_full_second")
            }
        } catch(e:SecurityException) {
            reason="permission_error"
            runCatching { if(sid>0) store?.event(sid,sec(elapsed()),System.currentTimeMillis(),reason) }
        } catch(e:Exception) {
            reason="capture_error"
            android.util.Log.e("NoiseMonitor","Monitoring failed",e)
            runCatching { if(sid>0) store?.event(sid,sec(elapsed()),System.currentTimeMillis(),reason,e.javaClass.simpleName) }
        } finally {
            housekeeping.shutdownNow()
            cancelClip(reason,"取样未完成，未保存 WAV")
            releaseMic()
            runCatching { vibration?.close() }
            runCatching { store?.batch { engine?.finish(elapsed()-started,System.currentTimeMillis(),reason) } }
            runCatching { if(sid>0) store?.finish(sid,last,reason) }
            if(lock.isHeld) lock.release()
            main.post {
                MonitorState.live=MonitorState.live.copy(active=false,id=sid,seconds=last,rows=rows,valid=valid,status=reason)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }
    override fun onDestroy() { stopping=true; super.onDestroy() }
}
