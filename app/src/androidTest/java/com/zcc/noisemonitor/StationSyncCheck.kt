package com.zcc.noisemonitor

import android.app.Activity
import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.util.Base64
import java.nio.ByteBuffer
import java.util.UUID

/** Runs against a temporary, intentionally unmodified production-v2 schema on Android. */
class StationSyncCheck:Instrumentation() {
    override fun onCreate(arguments:Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result=Bundle()
        try {
            checkMigration()
            check(StationSync.normalizeUrl(" https://example.test/noise/ ")=="https://example.test/noise")
            for(url in listOf("http://example.test","https://user@example.test","https://example.test/a/../b","https://example.test/#secret")) {
                check(runCatching { StationSync.normalizeUrl(url) }.isFailure)
            }
            check(sha256("abc".toByteArray())=="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
            result.putString("stream","\nPASS: v2 migration, v1 wire rows, cursor resume, null/non-finite, fingerprint, HTTPS guards\n")
            finish(Activity.RESULT_OK,result)
        } catch(t:Throwable) {
            result.putString("stream","\nFAIL: "+t.stackTraceToString()+"\n")
            finish(Activity.RESULT_CANCELED,result)
        }
    }

    private fun checkMigration() {
        val c=targetContext
        val dbName="station-test-"+UUID.randomUUID()+".sqlite"
        try {
            val path=c.getDatabasePath(dbName)
            path.parentFile!!.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(path,null).use { db ->
                db.execSQL("CREATE TABLE sessions(id INTEGER PRIMARY KEY, started INTEGER NOT NULL, status TEXT NOT NULL, end INTEGER)")
                db.execSQL("CREATE TABLE samples(sid INTEGER NOT NULL REFERENCES sessions(id), sec INTEGER NOT NULL, time INTEGER NOT NULL, status TEXT NOT NULL, "+names.joinToString(",") { "$it REAL" }+", flags TEXT, sustained INTEGER, rate INTEGER, n INTEGER, first INTEGER, spectrum BLOB, PRIMARY KEY(sid,sec)) WITHOUT ROWID")
                db.execSQL("CREATE TABLE events(sid INTEGER NOT NULL REFERENCES sessions(id), sec INTEGER NOT NULL, time INTEGER NOT NULL, event TEXT NOT NULL, detail TEXT NOT NULL)")
                db.execSQL("CREATE TABLE case_rows(rid INTEGER PRIMARY KEY, sid INTEGER NOT NULL REFERENCES sessions(id), sec INTEGER NOT NULL, ms INTEGER NOT NULL, ts INTEGER NOT NULL, kind TEXT NOT NULL, event_no INTEGER NOT NULL, payload TEXT NOT NULL)")
                db.execSQL("CREATE INDEX samples_trend ON samples(sid,sec,target_filtered_dbfs)")
                db.execSQL("CREATE INDEX events_session ON events(sid,sec,event)")
                db.execSQL("CREATE INDEX case_lookup ON case_rows(sid,kind,rid)")
                db.execSQL("CREATE INDEX case_events ON case_rows(sid,kind,event_no,rid)")
                db.execSQL("INSERT INTO sessions VALUES(2,1700000000000,'running',NULL)")
                db.execSQL("INSERT INTO samples(sid,sec,time,status,spectrum,peak_frequency_hz) VALUES(2,1,1700000001000,'ok',?,1e999)",
                    arrayOf(ByteBuffer.allocate(4).putFloat(-80.0f).array()))
                db.execSQL("INSERT INTO samples(sid,sec,time,status) VALUES(2,2,1700000002000,'microphone_silenced')")
                db.execSQL("INSERT INTO events VALUES(2,2,1700000002000,'audio_gap','microphone_silenced')")
                db.execSQL("INSERT INTO case_rows VALUES(8,2,2,2000,1700000002000,'gaps',0,?)", arrayOf("\"value,quoted\""))
                db.version=2
            }
            Store.openIsolated(c,dbName).use { store ->
                val db=store.writableDatabase
                check(db.version==3)
                val sessions=StationStream.SESSIONS.read(db,StationCursor(),10)
                check(sessions.single().json.getJSONObject("data").getString("status")=="running")
                check(sessions.single().json.getLong("revision")==1L)
                check(StationStream.CHANGES.count(db,StationCursor())==0L)
                val first=StationStream.SAMPLES.read(db,StationCursor(),1).single()
                check(first.json.getString("id")=="2:1" && first.json.getLong("timestamp_ms")==1700000001000L)
                val data=first.json.getJSONObject("data")
                check(data.isNull("peak_frequency_hz") && data.has("peak_frequency_hz"))
                check(ByteBuffer.wrap(Base64.decode(data.getString("spectrum"),Base64.DEFAULT)).float==-80f)
                val next=StationStream.SAMPLES.read(db,first.cursor,1).single()
                check(next.json.getString("id")=="2:2" && next.json.getJSONObject("data").isNull("spectrum"))
                check(StationStream.SAMPLES.count(db,next.cursor)==0L)
                check(StationStream.EVENTS.read(db,StationCursor(),10).single().json.getString("id")=="1")
                check(StationStream.CASE_ROWS.read(db,StationCursor(),10).single().json.getJSONObject("data")
                    .getString("payload")=="\"value,quoted\"")
                store.finish(2,2,"stopped",1700000002000L)
                val change=StationStream.CHANGES.read(db,StationCursor(),10).single()
                check(change.json.getLong("revision")==2L && change.json.getString("id")=="2")
                check(change.json.getJSONObject("data").getString("status")=="stopped")
                check(StationStream.CHANGES.count(db,change.cursor)==0L)
                check(store.counts(2).first==2)
            }
        } finally { c.deleteDatabase(dbName) }
    }
}
