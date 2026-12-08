package com.zcc.noisemonitor

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

internal const val STATION_UNTIMED = 0
internal const val STATION_DEFAULT_RESERVE_MIB = 96
internal object StationAudioRetention {
    private fun prefs(c:Context)=c.getSharedPreferences("station_local",Context.MODE_PRIVATE)
    fun days(c:Context)=prefs(c).getInt("wav_days",0).coerceIn(0,365)
    fun reserveMiB(c:Context)=prefs(c).getInt("reserve_mib",STATION_DEFAULT_RESERVE_MIB).coerceIn(96,4096)
    fun reserveBytes(c:Context)=reserveMiB(c).toLong()*1024*1024
    fun save(c:Context,d:Int,reserveMiB:Int){
        require(d in 0..365 && reserveMiB in 96..4096)
        prefs(c).edit().putInt("wav_days",d).putInt("reserve_mib",reserveMiB).apply()
    }
    fun trim(c:Context,now:Long=System.currentTimeMillis()) {
        val d=days(c); if(d==0)return
        val cut=now-d*86400000L
        for((sub,allowed) in listOf("wav" to clipName,"evidence" to autoClipName)){
            val dir=File(c.noBackupFilesDir,sub)
            if(!dir.isDirectory)continue
            Files.newDirectoryStream(dir.toPath()).use { stream ->
                for(p in stream){
                    if(!allowed.matches(p.fileName.toString())||!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))continue
                    runCatching { val t=Files.getLastModifiedTime(p,LinkOption.NOFOLLOW_LINKS).toMillis()
                        if(t in 1 until cut) Files.deleteIfExists(p)
                    }
                }
            }
        }
    }
}
