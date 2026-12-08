package com.zcc.noisemonitor

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class StationSyncSettings(val enabled:Boolean,val baseUrl:String,val audio:Boolean,
    val intervalMinutes:Int,val hasToken:Boolean)
internal data class StationSyncStatus(val lastSuccessMs:Long,val pendingRows:Long,val pendingAudio:Long,val error:String)
private data class SyncConfig(val settings:StationSyncSettings,val target:String,val device:String,val generation:String)

internal object StationSync {
    private const val PERIODIC=17030
    private const val MANUAL=17031
    private const val CONTINUE_A=17032
    private const val CONTINUE_B=17033
    private const val KEY="NoiseMonitor.StationSync.v1"
    private val lock=Any()
    private val active=AtomicBoolean(false)

    private fun prefs(context:Context)=context.getSharedPreferences("station_sync_v1",Context.MODE_PRIVATE)
    private fun settings(p:SharedPreferences)=StationSyncSettings(
        p.getBoolean("enabled",false),p.getString("url","").orEmpty(),p.getBoolean("audio",false),
        p.getInt("interval",15),p.contains("credential"))
    fun settings(context:Context)=settings(prefs(context))

    internal fun normalizeUrl(value:String):String {
        val input=value.trim().trimEnd('/')
        val uri=runCatching { URI(input) }.getOrNull()
        require(uri!=null && uri.scheme=="https" && !uri.host.isNullOrEmpty() &&
            uri.userInfo==null && uri.rawQuery==null && uri.rawFragment==null &&
            uri.port in -1..65535 && uri.port!=0 && uri.normalize()==uri) { "请输入有效的 HTTPS 服务器地址，不含用户名、查询或片段。" }
        return input
    }

    fun save(context:Context,enabled:Boolean,baseUrl:String,tokenOrNull:String?,audio:Boolean,intervalMinutes:Int) {
        require(intervalMinutes in 15..1440) { "同步间隔须为 15～1440 分钟。" }
        val url=if(baseUrl.isBlank()&&!enabled) "" else normalizeUrl(baseUrl)
        val p=prefs(context)
        synchronized(lock) {
            val current=settings(p)
            val token=tokenOrNull?.trim()?.takeUnless { it.isEmpty() }
            require(token==null||token.length in 1..4096&&token.all { it.code in 33..126 }) { "访问令牌无效。" }
            val sameServer=current.baseUrl==url
            require(!enabled || token!=null || sameServer && current.hasToken) { "启用或更换服务器时请填写访问令牌。" }
            val e=p.edit().putBoolean("enabled",enabled).putString("url",url).putBoolean("audio",audio)
                .putInt("interval",intervalMinutes).putString("generation",UUID.randomUUID().toString())
                .putString("device",p.getString("device",null)?:UUID.randomUUID().toString())
            if(token!=null) e.putString("credential",encrypt(token)) else if(!sameServer) e.remove("credential")
            check(e.commit()) { "无法保存同步设置，可能是存储空间不足。" }
        }
        val js=context.getSystemService(JobScheduler::class.java)
        js.cancel(PERIODIC)
        js.cancel(MANUAL)
        js.cancel(CONTINUE_A)
        js.cancel(CONTINUE_B)
        if(enabled) { ensureScheduled(context); request(context) }
    }

    fun ensureScheduled(context:Context) {
        val s=settings(context)
        val js=context.getSystemService(JobScheduler::class.java)
        if(s.enabled && js.getPendingJob(PERIODIC)==null) {
            val period=s.intervalMinutes*60_000L
            if(js.schedule(builder(context,PERIODIC).setPeriodic(period).build())!=JobScheduler.RESULT_SUCCESS) {
                recordScheduleError(context)
            }
        }
    }

    fun request(context:Context) {
        if(!settings(context).enabled) return
        val js=context.getSystemService(JobScheduler::class.java)
        if(js.getPendingJob(MANUAL)==null && js.schedule(builder(context,MANUAL).build())!=JobScheduler.RESULT_SUCCESS) {
            recordScheduleError(context)
        }
    }

    fun continueAfter(context:Context,previous:Int) {
        if(!settings(context).enabled) return
        val next=if(previous==CONTINUE_A) CONTINUE_B else CONTINUE_A
        val js=context.getSystemService(JobScheduler::class.java)
        if(js.getPendingJob(next)==null &&
            js.schedule(builder(context,next).setMinimumLatency(15_000).build())!=JobScheduler.RESULT_SUCCESS) {
            recordScheduleError(context)
        }
    }

    private fun builder(context:Context,id:Int)=JobInfo.Builder(id,ComponentName(context,StationSyncJobService::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
        .setBackoffCriteria(30_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL)

    private fun recordScheduleError(context:Context) {
        val p=prefs(context)
        val conf=config(p)?:return
        setError(p,conf,"Android 未能调度同步作业。")
    }

    private fun config(p:SharedPreferences):SyncConfig?=synchronized(lock) {
        val s=settings(p)
        if(s.baseUrl.isBlank()) return null
        val id=p.getString("device",null)?:return null
        val g=p.getString("generation",null)?:return null
        SyncConfig(s,sha256(s.baseUrl.toByteArray()),id,g)
    }

    private fun cursor(p:SharedPreferences,c:SyncConfig,stream:StationStream):StationCursor {
        val stem=c.target+":"+stream.name
        return StationCursor(p.getLong(stem+":a",0),p.getLong(stem+":b",0))
    }

    private fun checkpoint(p:SharedPreferences,c:SyncConfig,stream:StationStream,cursor:StationCursor) {
        synchronized(lock) {
            if (c.generation!=p.getString("generation",null)) throw InterruptedException()
            val stem=c.target+":"+stream.name
            if(!p.edit().putLong(stem+":a",cursor.a).putLong(stem+":b",cursor.b).commit()) {
                throw StationFailure("无法写入同步进度。")
            }
        }
    }

    fun status(context:Context):StationSyncStatus {
        val p=prefs(context)
        val c=config(p)?:return StationSyncStatus(0,0,0,"")
        val db=Store.get(context).readableDatabase
        val rows=StationStream.entries.sumOf { it.count(db,cursor(p,c,it)) }
        val audio=if(c.settings.audio) {
            val ack=loadAcks(db,c.target)
            stationAudioFiles(context.noBackupFilesDir).count { it.file.name !in ack }.toLong()
        } else 0L
        return StationSyncStatus(p.getLong(c.target+":success",0),rows,audio,p.getString(c.target+":error","").orEmpty())
    }

    private fun loadAcks(db:android.database.sqlite.SQLiteDatabase,target:String):Set<String> =
        db.rawQuery("SELECT filename FROM sync_audio_ack WHERE target=?",arrayOf(target)).use { c ->
            buildSet { while(c.moveToNext()) add(c.getString(0)) }
        }

    private fun setError(p:SharedPreferences,c:SyncConfig,message:String) {
        synchronized(lock) {
            if(c.generation==p.getString("generation",null)) p.edit().putString(c.target+":error",message).commit()
        }
    }

    enum class Next { DONE,CONTINUE,RETRY }

    /** No calls into the recorder or DSP. */
    fun perform(context:Context,cancelled:()->Boolean):Next {
        if(!active.compareAndSet(false,true)) return Next.CONTINUE
        try {
            val p=prefs(context)
            val c=config(p)?:return Next.DONE
            if(!c.settings.enabled) return Next.DONE
            fun guard() {
                if(cancelled()||Thread.currentThread().isInterrupted||c.generation!=p.getString("generation",null))
                    throw InterruptedException()
            }
            try {
                val token=try { decrypt(p.getString("credential",null)?:throw IOException()) }
                    catch(_:Exception) { throw StationFailure("无法读取访问令牌，请重新保存令牌。") }
                val api=StationTransport(c.settings.baseUrl,token,::guard)
                val db=Store.get(context).writableDatabase
                guard()
                val current=MonitorState.live
                val lastSample=db.rawQuery("SELECT time FROM samples WHERE spectrum IS NOT NULL ORDER BY sid DESC,sec DESC LIMIT 1",null).use {
                    if(it.moveToFirst()) it.getLong(0) else null
                }
                val battery=context.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)?:-1
                val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,-1)?:-1
                val temp=battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Int.MIN_VALUE)?:Int.MIN_VALUE
                api.post("/v1/heartbeat",JSONObject().put("device_id",c.device).put("timestamp_ms",System.currentTimeMillis())
                    .put("battery_pct",if(level>=0&&scale>0) (100.0*level/scale).coerceIn(0.0,100.0) else JSONObject.NULL)
                    .put("temperature_c",if(temp==Int.MIN_VALUE) JSONObject.NULL else temp/10.0)
                    .put("free_bytes",context.noBackupFilesDir.usableSpace).put("monitoring",current.active)
                    .put("last_sample_ms",lastSample?:JSONObject.NULL))
                var more=false
                for (stream in StationStream.entries) {
                    var cursor=cursor(p,c,stream)
                    val batch=if(stream==StationStream.CASE_ROWS) 96 else 128
                    for (step in 0 until 12) {
                        guard()
                        val records=stream.read(db,cursor,batch)
                        if(records.isEmpty()) break
                        val payload=JSONObject().put("device_id",c.device)
                            .put("records",JSONArray().apply { records.forEach { put(it.json) } })
                        val response=api.post("/v1/batch",payload)
                        if(response.optInt("accepted",-1)!=records.size) throw StationFailure("服务端未完整确认本批记录。")
                        cursor=records.last().cursor
                        checkpoint(p,c,stream,cursor)
                        if(records.size<batch) break
                        if(step==11) more=true
                    }
                }
                if(c.settings.audio) {
                    val ack=loadAcks(db,c.target)
                    val wav=stationAudioFiles(context.noBackupFilesDir).filter { it.file.name !in ack }.take(5).toList()
                    more=more||wav.size>4
                    for(a in wav.take(4)) {
                        guard()
                        try { api.audio(c.device,a) }
                        catch(e:java.io.FileNotFoundException) { if(!a.file.exists()) continue else throw e }
                        db.execSQL("INSERT OR IGNORE INTO sync_audio_ack(target,filename) VALUES (?,?)",arrayOf(c.target,a.file.name))
                    }
                }
                synchronized(lock) {
                    guard()
                    p.edit().putLong(c.target+":success",System.currentTimeMillis()).remove(c.target+":error").commit()
                }
                return if(more) Next.CONTINUE else Next.DONE
            } catch(_:InterruptedException) {
                return Next.DONE
            } catch(e:Exception) {
                setError(p,c,(e as? StationFailure)?.message?:"同步未完成，请检查网络、证书或本机存储。")
                return Next.RETRY
            }
        } finally {
            active.set(false)
        }
    }

    private fun secret(create:Boolean):SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY,null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun encrypt(value:String):String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,secret(true)) }
        return Base64.encodeToString(cipher.iv+cipher.doFinal(value.toByteArray()),Base64.NO_WRAP)
    }
    private fun decrypt(value:String):String {
        val data=Base64.decode(value,Base64.NO_WRAP)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE,secret(false),GCMParameterSpec(128,data.copyOfRange(0,12)))
        }
        return cipher.doFinal(data.copyOfRange(12,data.size)).toString(Charsets.UTF_8)
    }
}

class StationSyncJobService:JobService() {
    private val worker=Executors.newSingleThreadExecutor()
    private class Run(val stopped:AtomicBoolean,val task:FutureTask<Unit>) {
        fun cancel() { stopped.set(true); task.cancel(true) }
    }
    private val runs=mutableMapOf<Int,Run>()
    override fun onStartJob(params:JobParameters):Boolean {
        val id=params.jobId
        val stopped=AtomicBoolean(false)
        lateinit var run:FutureTask<Unit>
        run=FutureTask<Unit> {
            val next=StationSync.perform(applicationContext,stopped::get)
            synchronized(runs) {
                if(runs[id]?.task===run) {
                    runs.remove(id)
                    jobFinished(params,next==StationSync.Next.RETRY)
                    if(next==StationSync.Next.CONTINUE) StationSync.continueAfter(applicationContext,id)
                }
                Unit
            }
        }
        synchronized(runs) {
            runs.put(id,Run(stopped,run))?.cancel()
            worker.execute(run)
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean {
        synchronized(runs) { runs.remove(params.jobId)?.cancel() }
        return StationSync.settings(applicationContext).enabled
    }
    override fun onDestroy() {
        synchronized(runs) { runs.values.forEach { it.cancel() }; runs.clear() }
        worker.shutdownNow()
        super.onDestroy()
    }
}

internal class StationFailure(message:String):IOException(message)
internal fun ByteArray.stationHex():String=joinToString("") { "%02x".format(it.toInt() and 255) }
internal fun sha256(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256").digest(bytes).stationHex()
