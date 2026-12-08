package com.zcc.noisemonitor

import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal class StationTransport(private val baseUrl:String,private val token:String,private val guard:()->Unit) {
    private fun connection(path:String,method:String,length:Long,type:String):HttpsURLConnection =
        (URL(baseUrl+path).openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects=false
            connectTimeout=12_000
            readTimeout=20_000
            useCaches=false
            doOutput=true
            requestMethod=method
            setRequestProperty("Authorization","Bearer $token")
            setRequestProperty("Content-Type",type)
            setRequestProperty("Accept","application/json")
            setFixedLengthStreamingMode(length)
        }

    private fun verify(c:HttpsURLConnection) {
        guard()
        val code=c.responseCode
        if(code !in 200..299) throw StationFailure(when (code) {
            401,403 -> "服务器拒绝访问（HTTP $code），请检查令牌及录音权限。"
            in 300..399 -> "出于隐私保护不跟随服务器重定向（HTTP $code）。"
            413 -> "服务器拒绝接收：数据超过服务端大小限制（HTTP 413）。"
            else -> "服务器未确认上传（HTTP $code）。"
        })
    }

    fun post(path:String,body:JSONObject):JSONObject {
        guard()
        val bytes=body.toString().toByteArray(Charsets.UTF_8)
        val c=connection(path,"POST",bytes.size.toLong(),"application/json")
        try {
            c.outputStream.use { it.write(bytes) }
            verify(c)
            if(path!="/v1/batch") return JSONObject()
            val input=c.inputStream.use { stream ->
                val buffer=ByteArray(1025)
                var n=0
                while(n<buffer.size) {
                    val r=stream.read(buffer,n,buffer.size-n)
                    if(r<0) break
                    n+=r
                }
                buffer.copyOf(n)
            }
            if(input.size>1024) throw StationFailure("服务器确认响应过大。")
            return runCatching { JSONObject(input.toString(Charsets.UTF_8)) }
                .getOrElse { throw StationFailure("服务器确认响应格式错误。") }
        } finally { c.disconnect() }
    }

    fun audio(device:String,asset:StationAudio) {
        guard()
        val size=asset.file.length()
        val digest=MessageDigest.getInstance("SHA-256")
        val hashed=asset.file.inputStream().buffered().use { stream ->
            consume(stream,null) { bytes, n -> digest.update(bytes,0,n) }
        }
        if(hashed!=size || size<44L) throw StationFailure("录音文件不完整，暂不能同步。")
        val c=connection("/v1/audio/$device/"+asset.sid+"/"+asset.file.name,"PUT",size,"audio/wav")
        try {
            c.setRequestProperty("X-Content-SHA256",digest.digest().stationHex())
            val uploaded=asset.file.inputStream().buffered().use { stream ->
                c.outputStream.use { consume(stream,it) { _,_ -> } }
            }
            if(uploaded!=size) throw StationFailure("录音文件在上传期间发生变化。")
            verify(c)
        } finally { c.disconnect() }
    }

    private fun consume(input:InputStream,output:OutputStream?,process:(ByteArray,Int)->Unit):Long {
        val bytes=ByteArray(64*1024)
        var count=0L
        while(true) {
            guard()
            val n=input.read(bytes)
            if(n<0) return count
            process(bytes,n)
            output?.write(bytes,0,n)
            count+=n
        }
    }
}
