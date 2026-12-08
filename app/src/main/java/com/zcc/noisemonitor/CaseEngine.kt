package com.zcc.noisemonitor

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.*

internal val autoClipName=Regex("""case-[0-9]+-[0-9]+-(on|off|continuous)-[0-9]+\.wav""")
internal data class CaseOptions(val limit:Int=LIMIT,val hunt:Boolean=false,val autoAudio:Boolean=false,
    val continuous:Boolean=false,val vibration:Boolean=false)
internal val fixedPoints=listOf("卧室","客厅","天花板附近","地板附近","墙体附近")+(1..6).map{"${it} 楼楼道"}+listOf("地下室","楼外")
internal class CaseEngine(c:Context,private val db:Store,private val session:Long,
    private val anchor:Long, private val options:CaseOptions) {
    private val evidence=File(c.noBackupFilesDir,"evidence")
    private val detector=Detector()
    private data class Slice(val ms:Long,val wall:Long,val a:Analyzer,val f:Frame)
    private data class Clip(val no:Int,val edge:String,val at:Long,val startWall:Long,val from:Long,val until:Long,val name:String)
    private val slices=ArrayDeque<Slice>()
    private val transitions=ArrayDeque<Edge>()
    private val pending=ArrayDeque<Clip>()
    private val writer=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue(2))
    private var pcm:PcmWindow?=null
    private var rate=0
    private var source=""
    private var lastInputMs=0L
    private var lastInputWall=0L
    private var joined=false
    private var continuousFrom=0L
    private var lastValid:Pair<Long,Long>?=null
    private var gap:Triple<Long,Long,String>?=null
    private var location="P01"
    private var hiFrom=-1L
    private var hiUntil=-1L
    private val points=LinkedHashMap<String,String>()
    var status="uncertain"; private set
    var count=0; private set
    var target100:Float?=null; private set
    var target96:Float?=null; private set
    private val otherLabel=mapOf("audio_start" to "听到启动机械声","audio_stop" to "听到停止机械声","power_off" to "自家断电","power_on" to "自家恢复供电")
    init {
        select("卧室",0,anchor)
        val meta=org.json.JSONObject().put("algorithm",DETECTOR_VERSION)
            .put("device",android.os.Build.MODEL).put("manufacturer",android.os.Build.MANUFACTURER)
            .put("android_api",android.os.Build.VERSION.SDK_INT).put("wall_start",iso(anchor))
            .put("mode",if(options.hunt) "survey" else "overnight")
            .put("duration_limit_s",if(options.limit==STATION_UNTIMED) org.json.JSONObject.NULL else options.limit).put("station_untimed",options.limit==STATION_UNTIMED).put("fft_size",32768).put("fft_update_ms",100)
            .put("low_min_hz",20).put("high_max_hz",5000).put("high_bucket_hz",50)
            .put("auto_audio_enabled",options.autoAudio).put("continuous_audio_enabled",options.continuous)
            .put("vibration_enabled",options.vibration).put("audio_cap_bytes",512L*1024*1024)
        db.caseRow(session,0,anchor,"meta",meta.toString())
    }
    fun select(name:String,ms:Long,wall:Long) {
        val clean=name.trim().take(48).ifEmpty{"未命名"}
        location=points.getOrPut(clean){"P"+(points.size+1).toString().padStart(2,'0')}
        db.caseRow(session,ms,wall,"locations",csv(location,clean))
    }
    fun mark(name:String,note:String,ms:Long,wall:Long) {
        val detail=note.trim().take(160)
        if(name=="hires" && options.hunt) {
            hiFrom=ms; hiUntil=ms+120000
        }
        if(name=="sync") db.caseRow(session,ms,wall,"sync",csv(location,"colocated_reference",detail))
        db.caseRow(session,ms,wall,"markers",csv(location,name,detail.ifEmpty{otherLabel[name].orEmpty()}))
    }
    fun point()=location
    fun pointName()=points.entries.firstOrNull{it.value==location}?.key.orEmpty()
    fun route(rate:Int,source:String) {
        this.rate=rate; this.source=source
        pcm=if(options.autoAudio || options.continuous) PcmWindow(rate,if(options.continuous) 66 else 42) else null
        continuousFrom=0; joined=false
    }
    fun input(data:ShortArray,n:Int,ms:Long,wall:Long) {
        val ring=pcm ?: return
        if(joined && ms-lastInputMs>350) { endAudio("read_gap") }
        ring.add(data,n)
        joined=true
        lastInputMs=ms; lastInputWall=wall
        while(pending.isNotEmpty() && pending.first().until<=ring.end) {
            val p=pending.removeFirst()
            val bytes=ring.bytes(p.from,p.until)
            if(bytes==null) index(p,"prehistory_unavailable") else schedule(p,bytes)
        }
        if(options.continuous&&ring.end-continuousFrom>=rate*60L) continuous(ring,rate*60L)
    }
    private fun continuous(r:PcmWindow,amount:Long) {
        val wall=lastInputWall-((r.end-continuousFrom)*1000/rate)
        val p=Clip(0,"continuous",lastInputMs-(r.end-continuousFrom)*1000/rate,wall,continuousFrom,continuousFrom+amount,
            "case-$session-0-continuous-$wall.wav")
        val b=r.bytes(p.from,p.until)
        if(b==null) index(p,"continuous_gap") else schedule(p,b)
        continuousFrom+=amount
    }
    fun frame(f:Frame,a:Analyzer,ms:Long,wall:Long) {
        slices.addLast(Slice(ms,wall,a,f))
        while(slices.isNotEmpty() && (ms-slices.first().ms>30000 || slices.size>305)) slices.removeFirst()
    }
    private fun completeTransitions(ms:Long,force:Boolean=false) {
        while(transitions.isNotEmpty() && (force || transitions.first().sample.ms+10000<=ms)) {
            val e=transitions.removeFirst()
            val t=e.sample.ms
            val label=if(e.on) "on" else "off"
            slices.filter{it.ms in (t-8000)..(t+10000)}.forEach { s ->
                val x=s.f.features ?: return@forEach
                db.caseRow(session,s.ms,s.wall,"transient_spectrum",csv(e.id,label,s.ms-t,s.a.rate,s.a.n,100,
                    ceil(20/s.a.step)*s.a.step,s.a.step,(x.lowPrefix+s.f.bins).levels(),50,x.high.levels(),
                    x.tracked.shortDb(),x.secondary.shortDb(),x.trackHz.shortDb(),x.impulse.shortDb(),x.peaks.peakList()),e.id)
            }
        }
    }
    fun second(ms:Long,wall:Long,frames:List<Frame>,r:Reading?,a:Analyzer?,acquisition:String) {
        if(r==null || a==null || frames.none{it.features!=null}) {
            anomaly(ms,wall,acquisition)
            db.caseRow(session,ms,wall,"sample_context",csv(location,"sampling_anomaly",*Array<Any?>(11){null}))
            return
        }
        gap?.let { (m,t,why)->
            val from=lastValid?.second ?: t
            db.caseRow(session,m,t,"gaps",csv(iso(from),iso(wall),why))
        }
        gap=null; lastValid=ms to wall
        val f=frames.mapNotNull{it.features}
        fun med(block:(Features)->Float)=median(f.map(block))
        val power=med{it.tracked}
        target100=power; target96=med{it.secondary}
        val main=med{it.trackHz}
        val best=f.sortedBy{it.tracked}[f.size/2].peaks
        val noisy=r.flags.contains("broadband_jump") || r.flags.contains("clipping")
        val st=detector.step(Probe(ms,wall,power,power-r.adjacent,main,noisy,best.map{it.first}))
        status=st.state
        st.edge?.let { e->
            count=max(count,e.id)
            transitions.addLast(e)
            if(e.on) detector.open()?.let(::saveEvent)
            if(options.autoAudio) request(e)
        }
        st.closed?.let(::saveEvent)
        completeTransitions(ms)
        if(hiFrom>=0) {
            val end=min(ms,hiUntil)
            slices.filter{it.ms>=hiFrom&&it.ms<end}.forEach { s->
                val x=s.f.features?:return@forEach
                db.caseRow(session,s.ms,s.wall,"transient_spectrum",csv(0,"survey",null,s.a.rate,s.a.n,100,
                    ceil(20/s.a.step)*s.a.step,s.a.step,(x.lowPrefix+s.f.bins).levels(),50,x.high.levels(),
                    x.tracked.shortDb(),x.secondary.shortDb(),x.trackHz.shortDb(),x.impulse.shortDb(),x.peaks.peakList()))
            }
            hiFrom=if(ms>=hiUntil) -1 else end
        }
        db.caseRow(session,ms,wall,"sample_context",csv(location,status,st.background?.shortDb(),power.shortDb(),
            target96?.shortDb(),*Array(7){i->med{it.bands[i]}.shortDb()},best.peakList()))
        val prefix=FloatArray(f[0].lowPrefix.size){i->med{it.lowPrefix[i]}}
        val highs=FloatArray(f[0].high.size){i->med{it.high[i]}}
        db.caseRow(session,ms,wall,"spectrum_extended",csv(location,a.rate,a.n,ceil(20/a.step)*a.step,a.step,
            (prefix+r.bins).levels(),50,highs.levels()))
    }
    private fun saveEvent(e:EventRun) {
        val start=if(options.autoAudio) "audio/case-$session-${e.id}-on-${e.start.wall-10000}.wav" else ""
        val end=if(options.autoAudio&&e.end!=null) "audio/case-$session-${e.id}-off-${e.end.wall-10000}.wav" else ""
        db.caseRow(session,e.start.ms,e.start.wall,"noise_events",csv(e.id,iso(e.start.wall),e.end?.let{iso(it.wall)},
            e.end?.let{(it.ms-e.start.ms)/1000.0},e.gapMs?.div(1000.0),e.avg,e.top,e.hz,e.spread,e.companions,e.confidence,e.status,start,end),e.id)
    }
    private fun request(e:Edge) {
        val label=if(e.on) "on" else "off"
        val start=e.sample.wall-10000
        val ring=pcm
        val edgeSample=(ring?.end ?: 0)-(lastInputMs-e.sample.ms)*rate/1000
        val p=Clip(e.id,label,e.sample.ms,start,edgeSample-10L*rate,edgeSample+20L*rate,
            "case-$session-${e.id}-$label-$start.wav")
        if(ring==null || !joined || p.from<0 || pending.size>=6) index(p,"prehistory_unavailable")
        else {
            pending.addLast(p)
            index(p,"pending")
        }
    }
    private fun index(p:Clip,status:String,sr:Int=rate,input:String=source) {
        val len=if(sr>0) ((p.until-p.from)*1000/sr) else 30000L
        db.caseRow(session,p.at.coerceAtLeast(0),p.startWall,"audio_index",csv(p.no,p.edge,"audio/${p.name}",
            iso(p.startWall),iso(p.startWall+len),sr,input,status),p.no)
    }
    private fun schedule(p:Clip,bytes:ByteArray) {
        val sr=rate; val input=source
        try {
            writer.execute {
                val status=runCatching {
                    if(!evidence.mkdirs()) check(evidence.isDirectory)
                    val stored=evidence.listFiles().orEmpty().sumOf{it.length()}
                    if(stored+bytes.size>512L*1024*1024 || evidence.usableSpace<256L*1024*1024+bytes.size) "storage_limit"
                    else {
                        val f=File(evidence,p.name)
                        val tmp=File(evidence,p.name+".part")
                        try {
                            FileOutputStream(tmp).use{it.write(WavClip.header(sr,bytes.size));it.write(bytes);it.fd.sync()}
                            check(tmp.renameTo(f))
                            "saved"
                        } finally{ if(tmp.exists()) tmp.delete() }
                    }
                }.getOrDefault("write_failed")
                bytes.fill(0)
                runCatching { index(p,status,sr,input) }
            }
        } catch(_:java.util.concurrent.RejectedExecutionException) { bytes.fill(0); index(p,"writer_busy") }
    }
    private fun endAudio(reason:String) {
        val r=pcm
        while(pending.isNotEmpty()) index(pending.removeFirst(),reason)
        if(r!=null && options.continuous && r.end-continuousFrom>=rate) continuous(r,r.end-continuousFrom)
        r?.clear(); continuousFrom=0; joined=false
    }
    fun anomaly(ms:Long,wall:Long,reason:String) {
        if(gap==null) {
            gap=Triple(ms,wall,reason)
            detector.interrupt("interrupted:$reason").closed?.let(::saveEvent)
            completeTransitions(ms,true); slices.clear()
            endAudio(reason)
        }
        status="sampling_anomaly"
        target100=null; target96=null
    }
    fun finish(ms:Long,wall:Long,reason:String) {
        detector.interrupt(reason).closed?.let(::saveEvent)
        completeTransitions(ms,true)
        endAudio(reason)
        writer.shutdown()
        gap?.let{(m,t,why)->db.caseRow(session,m,t,"gaps",csv(iso(lastValid?.second?:t),null,"$why; end_unknown"))}
    }
}
