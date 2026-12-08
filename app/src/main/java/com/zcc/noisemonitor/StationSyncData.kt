package com.zcc.noisemonitor

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import org.json.JSONObject
import java.io.File

internal fun addStationSyncSchema(db: SQLiteDatabase) {
    db.execSQL("CREATE TABLE sync_session_changes(seq INTEGER PRIMARY KEY AUTOINCREMENT, sid INTEGER NOT NULL)")
    for (op in listOf("INSERT","UPDATE")) {
        db.execSQL("CREATE TRIGGER sync_session_$op AFTER $op ON sessions BEGIN INSERT INTO sync_session_changes(sid) VALUES (new.id); END")
    }
    db.execSQL("CREATE TABLE sync_audio_ack(target TEXT NOT NULL, filename TEXT NOT NULL, PRIMARY KEY(target,filename)) WITHOUT ROWID")
}

/** Samples have append-only composite keys; all other records use the stable row allocation sequence. */
internal enum class StationStream(val wire: String, private val from: String, private val keys: String, private val columns: String) {
    SESSIONS("sessions","sessions","id","*"),
    CHANGES("sessions","sync_session_changes q JOIN sessions s ON s.id=q.sid","q.seq","q.seq AS change_seq,s.*"),
    EVENTS("events","events","rowid","rowid,*"),
    SAMPLES("samples","samples","sid,sec","*"),
    CASE_ROWS("case_rows","case_rows","rid","*");

    private val after get() = if (this==SAMPLES) "(sid,sec)>(?,?)" else "$keys>?"
    private fun args(cursor: StationCursor) =
        if (this==SAMPLES) arrayOf(cursor.a.toString(),cursor.b.toString()) else arrayOf(cursor.a.toString())

    fun read(db:SQLiteDatabase,cursor:StationCursor,limit:Int):List<StationRecord> =
        db.rawQuery("SELECT $columns FROM $from WHERE $after ORDER BY $keys LIMIT $limit",args(cursor)).use { c ->
            buildList { while(c.moveToNext()) add(toRecord(c)) }
        }

    fun count(db:SQLiteDatabase,cursor:StationCursor):Long =
        db.rawQuery("SELECT count(*) FROM $from WHERE $after",args(cursor)).use { c -> c.moveToFirst(); c.getLong(0) }

    private fun toRecord(c:Cursor):StationRecord {
        fun l(name:String)=c.getLong(c.getColumnIndexOrThrow(name))
        val session=this==SESSIONS||this==CHANGES
        val sid=l(if(session) "id" else "sid")
        val cursor=when(this) {
            SESSIONS -> StationCursor(sid)
            CHANGES -> StationCursor(l("change_seq"))
            EVENTS -> StationCursor(c.getLong(0))
            SAMPLES -> StationCursor(sid,l("sec"))
            CASE_ROWS -> StationCursor(l("rid"))
        }
        val id=if(this==SAMPLES) "$sid:${cursor.b}" else if(session) sid.toString() else cursor.a.toString()
        val ts=l(when(this) { SESSIONS,CHANGES -> "started"; CASE_ROWS -> "ts"; else -> "time" })
        val data=JSONObject()
        for (i in 0 until c.columnCount) {
            val key=c.getColumnName(i)
            if (key=="change_seq"||key=="rowid") continue
            val value:Any=when(c.getType(i)) {
                Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i).takeIf { it.isFinite() } ?: JSONObject.NULL
                Cursor.FIELD_TYPE_BLOB -> Base64.encodeToString(c.getBlob(i),Base64.NO_WRAP)
                Cursor.FIELD_TYPE_STRING -> c.getString(i)
                else -> JSONObject.NULL
            }
            data.put(key,value)
        }
        val json=JSONObject().put("stream",wire).put("id",id).put("session_id",sid.toString())
            .put("timestamp_ms",ts).put("revision",if(this==CHANGES) cursor.a+1 else 1L).put("data",data)
        return StationRecord(cursor,json)
    }
}

internal data class StationCursor(val a:Long=0,val b:Long=0)
internal data class StationRecord(val cursor:StationCursor,val json:JSONObject)
internal data class StationAudio(val sid:String,val file:File)
internal fun stationAudioFiles(root:File):Sequence<StationAudio> =
    sequenceOf("wav" to clipName,"evidence" to autoClipName).flatMap { (dir,pattern) ->
        File(root,dir).listFiles().orEmpty().asSequence().filter { it.isFile && pattern.matches(it.name) }
            .map { StationAudio(it.name.split('-')[if(dir=="wav") 2 else 1],it) }
    }
