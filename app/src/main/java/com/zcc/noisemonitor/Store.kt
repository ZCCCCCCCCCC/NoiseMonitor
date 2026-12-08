package com.zcc.noisemonitor

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.database.Cursor
import android.database.MatrixCursor
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.content.ContentProvider
import java.io.*
import java.nio.ByteBuffer
import java.time.Instant
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal const val LIMIT = 86400
internal const val MAX_LIMIT = 3*LIMIT
internal val names = listOf("peak_frequency_hz","target_raw_dbfs","target_filtered_dbfs","band_90_110_dbfs",
    "adjacent_noise_dbfs","prominence_db","band_50hz_dbfs","band_150hz_dbfs","band_200hz_dbfs","broadband_dbfs")
internal data class Session(val id: Long, val started: Long, val status: String, val end: Long)
internal data class Point(val first: Int,val last: Int,val lo: Float,val hi: Float,val gap:Boolean)
private val isoMillis=java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter()
internal fun iso(t: Long) = isoMillis.format(Instant.ofEpochMilli(t))
internal class Store private constructor(private val c: Context, databaseName:String="monitor.sqlite", cleanupWav:Boolean=true) : SQLiteOpenHelper(c,databaseName,null,3) {
    init {
        setWriteAheadLoggingEnabled(true)
        // Only incomplete files from a previously interrupted save; never delete a finished WAV.
        if(cleanupWav) for((dir,pattern) in listOf("wav" to clipName,"evidence" to autoClipName)) {
            File(c.noBackupFilesDir,dir).listFiles()?.forEach {
                if(it.name.endsWith(".part") && pattern.matches(it.name.removeSuffix(".part"))) it.delete()
            }
        }
    }
    companion object {
        internal fun openIsolated(context:Context,databaseName:String):Store {
            require(databaseName.startsWith("station-test-"))
            return Store(context,databaseName,false)
        }
        @Volatile private var instance: Store? = null
        fun get(c:Context): Store = instance ?: synchronized(this) {
            instance ?: Store(if(c.isDeviceProtectedStorage) c.applicationContext.createDeviceProtectedStorageContext() else c.applicationContext).also { it.recover(); instance = it }
        }
    }
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.execSQL("PRAGMA synchronous=FULL")
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sessions(id INTEGER PRIMARY KEY, started INTEGER NOT NULL, status TEXT NOT NULL, end INTEGER)")
        db.execSQL("CREATE TABLE samples(sid INTEGER NOT NULL REFERENCES sessions(id), sec INTEGER NOT NULL, time INTEGER NOT NULL, status TEXT NOT NULL, ${names.joinToString(",") { "$it REAL" }}, flags TEXT, sustained INTEGER, rate INTEGER, n INTEGER, first INTEGER, spectrum BLOB, PRIMARY KEY(sid,sec)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE events(sid INTEGER NOT NULL REFERENCES sessions(id), sec INTEGER NOT NULL, time INTEGER NOT NULL, event TEXT NOT NULL, detail TEXT NOT NULL)")
        db.execSQL("CREATE INDEX samples_trend ON samples(sid,sec,target_filtered_dbfs)")
        db.execSQL("CREATE INDEX events_session ON events(sid,sec,event)")
        addCaseSchema(db)
        addStationSyncSchema(db)
    }
    private fun addCaseSchema(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE case_rows(rid INTEGER PRIMARY KEY, sid INTEGER NOT NULL REFERENCES sessions(id), sec INTEGER NOT NULL, ms INTEGER NOT NULL, ts INTEGER NOT NULL, kind TEXT NOT NULL, event_no INTEGER NOT NULL, payload TEXT NOT NULL)")
        db.execSQL("CREATE INDEX case_lookup ON case_rows(sid,kind,rid)")
        db.execSQL("CREATE INDEX case_events ON case_rows(sid,kind,event_no,rid)")
    }
    override fun onUpgrade(db:SQLiteDatabase,o:Int,n:Int) {
        require(o in 1..2 && n==3) { "No migration $o to $n" }
        if(o<2) addCaseSchema(db)
        addStationSyncSchema(db)
    }
    fun caseRow(id:Long,ms:Long,time:Long,kind:String,payload:String,eventNo:Int=0) {
        writableDatabase.insertOrThrow("case_rows",null,ContentValues().apply {
            put("sid",id); put("sec",(ms+999)/1000); put("ms",ms); put("ts",time)
            put("kind",kind); put("payload",payload); put("event_no",eventNo)
        })
    }
    fun <T> batch(block:()->T):T {
        val d=writableDatabase
        d.beginTransactionNonExclusive()
        try { val result=block(); d.setTransactionSuccessful(); return result } finally { d.endTransaction() }
    }
    private fun recover() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val ids = db.rawQuery("SELECT id FROM sessions WHERE status='running'",null).use { c ->
                buildList { while(c.moveToNext()) add(c.getLong(0)) }
            }
            for (id in ids) {
                val second=lastSecond(id)
                val timestamp = db.rawQuery("SELECT time FROM samples WHERE sid=? ORDER BY sec DESC LIMIT 1",arrayOf(id.toString())).use { if(it.moveToFirst()) it.getLong(0) else
                    db.rawQuery("SELECT started FROM sessions WHERE id=?",arrayOf(id.toString())).use { s -> s.moveToFirst(); s.getLong(0) } }
                finish(id,second,"interrupted",timestamp)
                val now=System.currentTimeMillis()
                event(id,second,now,"recovery","last_committed_second=$second; downtime_unknown")
                caseRow(id,second*1000L,now,"gaps",csv(iso(timestamp),iso(now),"process_exit; resume_time_unknown"))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun start(time:Long): Long = writableDatabase.insertOrThrow("sessions",null,ContentValues().apply {
        put("started",time); put("status","running")
    })
    fun latest():Session? = readableDatabase.rawQuery("SELECT id,started,status,end FROM sessions ORDER BY id DESC LIMIT 1",null).use {
        if(it.moveToFirst()) Session(it.getLong(0),it.getLong(1),it.getString(2),it.getLong(3)) else null
    }
    fun event(id:Long,sec:Int,time:Long,type:String,detail:String="") {
        writableDatabase.insertOrThrow("events",null,ContentValues().apply {
            put("sid",id); put("sec",sec); put("time",time); put("event",type); put("detail",detail)
        })
    }
    fun finish(id:Long,sec:Int,reason:String,time:Long=System.currentTimeMillis()) {
        val db=writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE sessions SET status=?, end=? WHERE id=?",arrayOf<Any>(reason,time,id))
            event(id,sec,time,"session_end",reason)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun append(id:Long,sec:Int,time:Long,status:String,r:Reading?,a:Analyzer?) {
        writableDatabase.insertOrThrow("samples",null,ContentValues().apply {
            put("sid",id); put("sec",sec); put("time",time); put("status",status)
            if(r!=null && a!=null) {
                listOf(r.hz,r.raw,r.filtered,r.band,r.adjacent,r.prominence,r.p50,r.p150,r.p200,r.wide)
                    .forEachIndexed { i,v -> put(names[i],v) }
                put("flags",r.flags); put("sustained",if(r.sustained) 1 else 0)
                put("rate",a.rate); put("n",a.n); put("first",a.first)
                put("spectrum",ByteBuffer.allocate(r.bins.size * 4).apply { r.bins.forEach { putFloat(it) } }.array())
            }
        })
    }
    fun lastSecond(id:Long): Int = readableDatabase.rawQuery("SELECT coalesce(max(sec),0) FROM samples WHERE sid=?",arrayOf(id.toString())).use { it.moveToFirst(); it.getInt(0) }
    fun counts(id:Long): Pair<Int,Int> = readableDatabase.rawQuery("SELECT count(*),coalesce(sum(target_raw_dbfs IS NOT NULL),0) FROM samples WHERE sid=?",arrayOf(id.toString())).use { it.moveToFirst(); it.getInt(0) to it.getInt(1) }
    fun trend(id:Long,end:Int): List<Point> {
        val width = ((end+359)/360).coerceAtLeast(1)
        return readableDatabase.rawQuery("""SELECT min(sec),max(sec),min(target_filtered_dbfs),max(target_filtered_dbfs),count(target_filtered_dbfs)
            FROM samples INDEXED BY samples_trend WHERE sid=? AND sec<=? GROUP BY (sec-1)/? ORDER BY min(sec)""",
            arrayOf("$id","$end","$width")).use { c ->
            buildList { while(c.moveToNext()) if(!c.isNull(2)) add(Point(c.getInt(0),c.getInt(1),c.getFloat(2),c.getFloat(3),c.getInt(4)!=c.getInt(1)-c.getInt(0)+1)) }
        }
    }
    private fun number(v:Float):String=String.format(Locale.US,"%.2f",v)
    private fun escaped(s:String):String="\""+s.replace("\"","\"\"")+"\""
    fun export(session:Session,out:OutputStream,includeAudio:Boolean=false) {
        val id=session.id
        val db = readableDatabase
        // Snapshot upper bounds once; later appends need not wait for CSV generation.
        val (snapshot,cuts)=db.rawQuery("""SELECT s.started,s.status,s.end,
            coalesce((SELECT max(sec) FROM samples WHERE sid=s.id),0),
            coalesce((SELECT max(rowid) FROM events WHERE sid=s.id),0),
            coalesce((SELECT max(rid) FROM case_rows WHERE sid=s.id),0)
            FROM sessions s WHERE s.id=?""",arrayOf("$id")).use {
            check(it.moveToFirst())
            Session(id,it.getLong(0),it.getString(1),it.getLong(2)) to Triple(it.getInt(3),it.getLong(4),it.getLong(5))
        }
        val (last,eventCut,caseCut)=cuts
        ZipOutputStream(BufferedOutputStream(out)).use { z ->
            val w=BufferedWriter(OutputStreamWriter(z,Charsets.UTF_8),32768)
            fun entry(name:String, block:()->Unit) { z.putNextEntry(ZipEntry(name)); block(); w.flush(); z.closeEntry() }
            entry("monitor.csv") {
                w.write("timestamp,elapsed_seconds,${names.joinToString(",")},interference_flag,interference_reasons,manual_marker,sampling_status,sustained_target\n")
                db.rawQuery("""SELECT s.time,s.sec,${names.joinToString(",")},s.flags,s.status,s.sustained,
                    (SELECT group_concat(e.event,'|') FROM events e WHERE e.sid=s.sid AND e.sec=s.sec AND e.event IN ('noise_on','noise_off','audio_clip_start','audio_clip_saved') AND e.rowid<=?)
                    FROM samples s WHERE sid=? AND sec<=? ORDER BY sec""",arrayOf("$eventCut","$id","$last")).use { c ->
                    while(c.moveToNext()) {
                        val f = c.getString(12)
                        val v = (2..11).joinToString(",") { if(c.isNull(it)) "" else number(c.getFloat(it)) }
                        val interfering = if(f==null) "" else if(f.split('|').any { it.isNotEmpty() && it!="not_distinct" }) "1" else "0"
                        w.write("${iso(c.getLong(0))},${c.getInt(1)},$v,$interfering,${f.orEmpty()},${c.getString(15).orEmpty()},${c.getString(13)},${if(c.isNull(14)) "" else c.getInt(14)}\n")
                    }
                }
            }
            entry("spectrum_50_500hz.csv") {
                w.write("timestamp,elapsed_seconds,sample_rate_hz,fft_size,first_bin_hz,bin_spacing_hz,levels_dbfs_ascending\n")
                db.rawQuery("SELECT time,sec,rate,n,first,spectrum FROM samples WHERE sid=? AND sec<=? AND spectrum IS NOT NULL ORDER BY sec",arrayOf("$id","$last")).use { c ->
                    while(c.moveToNext()) {
                        val step=c.getInt(2).toDouble()/c.getInt(3)
                        val levels=ByteBuffer.wrap(c.getBlob(5))
                        w.write("${iso(c.getLong(0))},${c.getInt(1)},${c.getInt(2)},${c.getInt(3)},${step*c.getInt(4)},$step,\"")
                        var first=true
                        while(levels.hasRemaining()) {
                            if(!first) w.write(";") else first=false
                            // Round to deci-dB for compact, faster streaming CSV.
                            val v=kotlin.math.round(levels.float*10).toInt()
                            if(v<0) w.write("-")
                            val a=kotlin.math.abs(v)
                            w.write("${a/10}.${a%10}")
                        }
                        w.write("\"\n")
                    }
                }
            }
            val manualClips=linkedSetOf<String>()
            entry("events.csv") {
                w.write("timestamp,elapsed_seconds,event,detail\n")
                db.rawQuery("SELECT time,sec,event,detail FROM events WHERE sid=? AND rowid<=? ORDER BY rowid",arrayOf("$id","$eventCut")).use { c ->
                    while(c.moveToNext()) {
                        val kind=c.getString(2)
                        val detail=c.getString(3)
                        if(kind=="audio_clip_saved") {
                            val name=detail.substringBefore(';').removePrefix("file=")
                            if(clipName.matches(name)) manualClips+=name
                        }
                        w.write("${iso(c.getLong(0))},${c.getInt(1)},$kind,${escaped(detail)}\n")
                    }
                }
            }
            val clips=linkedSetOf<String>()
            for((kind,header) in csvs) {
                entry("$kind.csv") {
                    w.write("timestamp,elapsed_ms,$header\n")
                    val unique=if(kind=="noise_events") " AND rid IN (SELECT max(rid) FROM case_rows WHERE sid=? AND kind=? AND rid<=? GROUP BY event_no)" else ""
                    val args=arrayOf("$id",kind,"$caseCut")
                    db.rawQuery("SELECT ts,ms,payload FROM case_rows WHERE sid=? AND kind=? AND rid<=?$unique ORDER BY ms,rid",
                        if(unique.isEmpty()) args else args+args).use { cur ->
                        while(cur.moveToNext()) {
                            val payload=cur.getString(2)
                            if(kind=="audio_index" && payload.endsWith(",saved")) {
                                val name=payload.split(',').getOrNull(2)?.removePrefix("audio/").orEmpty()
                                if(autoClipName.matches(name)) clips+=name
                            }
                            w.write("${iso(cur.getLong(0))},${cur.getLong(1)},$payload\n")
                        }
                    }
                }
            }
            entry("metadata.json") {
                val meta=db.rawQuery("SELECT payload FROM case_rows WHERE sid=? AND kind='meta' AND rid<=? ORDER BY rid LIMIT 1",arrayOf("$id","$caseCut")).use {
                    if(it.moveToFirst()) org.json.JSONObject(it.getString(0)) else org.json.JSONObject()
                }
                meta.put("schema_version",2).put("start_utc",iso(snapshot.started)).put("session_status",snapshot.status)
                    .put("last_second",last).put("display_time_zone","Asia/Shanghai").put("audio_in_zip",includeAudio)
                    .put("timestamp_clock","UTC wall; elapsed fields use Android elapsed realtime")
                    .put("level_unit","dBFS; not calibrated SPL or dB(A)")
                val profiles=org.json.JSONArray()
                db.rawQuery("SELECT time,event,detail FROM events WHERE sid=? AND rowid<=? AND event IN ('audio_source','audio_route') ORDER BY time",arrayOf("$id","$eventCut")).use {
                    while(it.moveToNext()) profiles.put(org.json.JSONObject().put("timestamp",iso(it.getLong(0)))
                        .put("event",it.getString(1)).put("detail",it.getString(2)))
                }
                meta.put("actual_audio_profiles",profiles)
                w.write(meta.toString(2))
            }
            entry("README.md") {
                w.write("# NoiseMonitor export\nLegacy CSV columns unchanged. sample_context.csv joins monitor.csv using elapsed_ms/1000; acquisition status is independent of sound classification.\n"+
                    "Band powers use dBFS. Low spectrum values are native FFT bins; extended high bands are powers summed in 50 Hz buckets. Peak lists are Hz:dBFS.\n"+
                    "Transient rows are overlapping FFT snapshots ~100 ms apart, window size FFT size / sample rate; hop_peak is the peak PCM over the latest hop. No synthesized gap data.\n"+
                    "Event confidence is heuristic, not a probability. Blank stop time means the event is open or censored. A recorded WAV path only exists for audio_index status saved and an export that includes audio.\n"+
                    "Vibration rows use elapsed time and RMS after removing per-window DC. Blank 100 Hz means unsupported, insufficient or irregular sampling.\n"+
                    "Timestamps UTC, precise to milliseconds. In China add 8 hours. Do not infer source identity, distance, or statutory noise levels from uncalibrated data.\n")
            }
            CaseCharts.write(db,id,last,caseCut,z,snapshot.started)
            if(includeAudio) for(name in clips) {
                val file=File(File(c.noBackupFilesDir,"evidence"),name)
                if(!file.isFile) continue
                z.putNextEntry(ZipEntry("audio/$name")); file.inputStream().use{it.copyTo(z)}; z.closeEntry()
            }
            if(includeAudio) for(name in manualClips) {
                val file=File(File(c.noBackupFilesDir,"wav"),name)
                if(!file.isFile) continue
                z.putNextEntry(ZipEntry("audio/manual/$name")); file.inputStream().use{it.copyTo(z)}; z.closeEntry()
            }
            entry("session.txt") {
                w.write("study=NoiseMonitor\nstarted_utc=${iso(snapshot.started)}\nstatus=${snapshot.status}\nlast_committed_elapsed_second=$last\n")
                if(snapshot.end!=0L) w.write("end_or_last_committed_utc=${iso(snapshot.end)}\n")
                w.write("units=dBFS (full-scale sine reference), not dB SPL\ncontinuous_pcm_saved=false\nwav_in_export=$includeAudio\n")
            }
        }
    }
}
class ShareProvider : ContentProvider() {
    private fun file(uri:Uri):File {
        val n=uri.lastPathSegment ?: throw FileNotFoundException()
        if(uri.pathSegments.size!=1 || !Regex("NoiseMonitor-[0-9]+-[0-9]+\\.zip").matches(n)) throw FileNotFoundException()
        return File(File(requireNotNull(context).cacheDir,"share"),n).also { if(!it.isFile) throw FileNotFoundException() }
    }
    override fun onCreate()=true
    override fun getType(uri:Uri)="application/zip"
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
        if(mode!="r") throw FileNotFoundException()
        return ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor {
        val f=file(uri); val cols=(projection ?: arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE))
            .filter { it==OpenableColumns.DISPLAY_NAME || it==OpenableColumns.SIZE }.toTypedArray()
        return MatrixCursor(cols).apply { addRow(cols.map { if(it==OpenableColumns.DISPLAY_NAME) f.name else f.length() }.toTypedArray()) }
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
