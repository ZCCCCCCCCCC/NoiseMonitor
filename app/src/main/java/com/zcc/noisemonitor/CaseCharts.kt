package com.zcc.noisemonitor

import android.database.sqlite.SQLiteDatabase
import android.graphics.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.*

internal object CaseCharts {
    private val c1=0xff138b82.toInt()
    private val c2=0xffd66e26.toInt()
    private val palette=intArrayOf(c1,c2,0xff4d68bd.toInt(),0xffaa4a87.toInt(),0xff657735.toInt())
    private val dt=DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"))
    private data class Run(val start:Long,val stop:Long,val duration:Float,val off:Float)
    private data class Snapshot(val sec:Int,val point:String,val state:String,val first:Float,val step:Float,val data:FloatArray)
    private fun String.values()=split(';').mapNotNull{it.toFloatOrNull()}.toFloatArray()
    fun write(db:SQLiteDatabase,sid:Long,last:Int,cut:Long,z:ZipOutputStream,started:Long) {
        val sampleStep=max(1,last/650)
        var runs=emptyList<Run>()
        var trend=emptyList<Pair<Float,Float>>()
        var spectra=emptyList<Snapshot>()
        val empty=ArrayList<String>()
        fun collect(query:String,args:Array<String>,reader:(android.database.Cursor)->Unit) {
            db.rawQuery(query,args).use{ q-> while(q.moveToNext()) reader(q) }
        }
        fun chart(title:String,tag:String,sub:String,block:(Board)->Boolean) {
            val b=Board(title,sub)
            try {
                if(!runCatching{block(b)}.getOrDefault(false)) { empty+=tag; return }
                z.putNextEntry(ZipEntry("charts/$tag.png"))
                check(b.image.compress(Bitmap.CompressFormat.PNG,100,z))
                z.closeEntry()
            } finally { b.image.recycle() }
        }
        val ticks=listOf(0,last/4,last/2,last*3/4,last).map{dt.format(Instant.ofEpochMilli(started+it*1000L))}
        val matched=HashMap<Int,String>()
        runCatching {
            trend=buildList {
                collect("SELECT sec,target_filtered_dbfs FROM samples WHERE sid=? AND sec<=? AND (sec=1 OR sec%?=0) AND target_filtered_dbfs IS NOT NULL ORDER BY sec",arrayOf("$sid","$last","$sampleStep")) {
                    add(it.getFloat(0) to it.getFloat(1))
                }
            }
            runs=buildList {
                collect("""SELECT payload FROM case_rows WHERE sid=? AND kind='noise_events' AND rid IN (
                         SELECT max(rid) FROM case_rows WHERE sid=? AND kind='noise_events' AND rid<=? GROUP BY event_no)""",
                    arrayOf("$sid","$sid","$cut")) {
                    val v=it.getString(0).split(',')
                    if(v.getOrNull(11)=="complete") add(Run(Instant.parse(v[1]).toEpochMilli(),Instant.parse(v[2]).toEpochMilli(),v[3].toFloat(),v[4].toFloatOrNull()?:Float.NaN))
                }
            }.sortedBy{it.start}
            collect("SELECT sec,payload FROM case_rows WHERE sid=? AND kind='sample_context' AND rid<=? AND (sec=1 OR sec%?=0)",arrayOf("$sid","$cut","$sampleStep")) {
                matched[it.getInt(0)]=it.getString(1).split(',').getOrElse(1){""}
            }
            spectra=buildList {
                collect("SELECT sec,payload FROM case_rows WHERE sid=? AND kind='spectrum_extended' AND rid<=? AND (sec=1 OR sec%?=0) ORDER BY sec",arrayOf("$sid","$cut","$sampleStep")) {
                    val v=it.getString(1).split(',')
                    val s=it.getInt(0)
                    if(v.size==8) add(Snapshot(s,v[0],matched[s].orEmpty(),v[3].toFloat(),v[4].toFloat(),v[5].values()+v[7].values()))
                }
            }
        }
        chart("100 Hz 范围内峰值趋势","01_timeline","北京时间    ·    dBFS（相对手机数字满量程）") { b->
            b.xy(listOf(trend),0f,last.coerceAtLeast(1).toFloat(),ticks,step=sampleStep*2.1f)
        }
        chart("启动与停止时间","02_start_stop","北京时间    ·    自动识别的完整事件") { b->
            b.xy(listOf(runs.flatMap{listOf((it.start-started)/1000f to 1f,(it.stop-started)/1000f to 0f)}),
                0f,last.coerceAtLeast(1).toFloat(),ticks,scatter=true,levels="下：停止  /  上：启动")
        }
        chart("单次运行持续时长","03_duration","事件数    ·    横轴：秒") { it.hist(runs.map{r->r.duration}) }
        chart("停机间隔分布","04_off_interval","事件数    ·    横轴：秒") { it.hist(runs.map{r->r.off}.filter{it.isFinite()}) }
        chart("前一次间隔与本次运行时长","05_correlation","横轴：前一次停机秒数    ·    纵轴：本次运行秒数") { b->
            val s=runs.filter{it.off.isFinite()}.map{it.off to it.duration}
            b.xy(listOf(s),0f,max(1f,s.maxOfOrNull{it.first}?:1f),emptyList(),scatter=true)
        }
        chart("宽频瀑布图","06_waterfall","抽样展示   ·   下部：20–500 Hz 原生频点   ·   上部：500–5000 Hz（50 Hz 频桶）") {
            it.waterfall(spectra.map{p->p.sec.toFloat() to p.data},0f,last.coerceAtLeast(1).toFloat(),ticks)
        }
        for(edge in listOf("on","off")) {
            chart(if(edge=="on") "一次启动瞬态" else "一次停止瞬态","07_transient_$edge","横轴：相对确认边界的秒数    ·    热图：低频＋宽频") { b->
                val selected=runs.lastOrNull() ?: return@chart false
                val target=if(edge=="on") selected.start else selected.stop
                val sections=ArrayList<Pair<Float,FloatArray>>()
                collect("SELECT payload FROM case_rows WHERE sid=? AND kind='transient_spectrum' AND ts BETWEEN ? AND ? AND rid<=? ORDER BY ms",
                    arrayOf("$sid","${target-8000}","${target+10000}","$cut")) { q->
                    val v=q.getString(0).split(',')
                    if(v.size>=12 && v[1]==edge) sections+=v[2].toFloat()/1000 to (v[8].values()+v[10].values())
                }
                b.waterfall(sections,-8f,10f,listOf("-8","-3.5","1","5.5","10"))
            }
        }
        fun average(rows:List<Snapshot>):List<Pair<Float,Float>> {
            val first=rows.firstOrNull()?:return emptyList()
            val set=rows.filter{it.first==first.first&&it.step==first.step&&it.data.size==first.data.size}
            return first.data.indices.map { i->
                val mean=set.sumOf{10.0.pow(it.data[i]/10.0)}/set.size
                val low=first.data.size-90
                (if(i<low) first.first+i*first.step else 525f+(i-low)*50f) to db(mean)
            }
        }
        chart("强弱状态平均频谱","08_state_spectrum","青：目标存在    橙：目标不存在    ·    抽样功率均值，横轴 Hz") { b->
            val p=average(spectra.filter{it.state=="target_present"})
            val q=average(spectra.filter{it.state=="target_absent"})
            if(p.isEmpty()||q.isEmpty()) false
            else b.xy(listOf(p,q),20f,5000f,listOf("20","1265","2510","3755","5000"))
        }
        val groups=spectra.groupBy{it.point}.entries.filter{it.value.size>=3}.take(palette.size)
        chart("点位频谱对比","09_locations","以下按点位编号着色：${groups.joinToString(" / "){it.key}}   ·   横轴 Hz，非距离") { b->
            if(groups.size<2) false else b.xy(groups.map{average(it.value)},20f,5000f,listOf("20","1265","2510","3755","5000"))
        }
        chart("声音与振动同步变化","10_sound_vibration","青：100 Hz 范围内峰值    橙：振动 RMS    ·    各自归一化；北京时间") { b->
            val vibrations=ArrayList<Pair<Float,Float>>()
            collect("SELECT sec,payload FROM case_rows WHERE sid=? AND kind='vibration' AND rid<=? AND sec%?=0 ORDER BY sec",
                arrayOf("$sid","$cut","$sampleStep")) { q->
                q.getString(1).split(',').getOrNull(6)?.toFloatOrNull()?.let{vibrations+=q.getFloat(0) to it}
            }
            fun norm(p:List<Pair<Float,Float>>):List<Pair<Float,Float>> {
                val lo=p.minOfOrNull{it.second}?:0f;val hi=p.maxOfOrNull{it.second}?:1f
                return p.map{it.first to ((it.second-lo)/(hi-lo).coerceAtLeast(.0001f))}
            }
            if(vibrations.isEmpty()||trend.isEmpty()) false else b.xy(listOf(norm(trend),norm(vibrations)),0f,last.toFloat(),ticks,step=sampleStep*2.1f)
        }
        if(empty.isNotEmpty()) {
            z.putNextEntry(ZipEntry("charts/缺少数据的图表.txt"))
            z.write(("以下图表缺少有效数据，未用模拟值填补：\n"+empty.joinToString("\n")).toByteArray())
            z.closeEntry()
        }
    }

    private class Board(title:String,sub:String) {
        val image=Bitmap.createBitmap(1000,520,Bitmap.Config.ARGB_8888)
        private val c=Canvas(image)
        private val p=Paint(Paint.ANTI_ALIAS_FLAG)
        private val left=70f; private val right=960f; private val top=104f; private val bottom=446f
        init {
            c.drawColor(0xfff5f7f7.toInt()); p.color=0xff142d34.toInt(); p.textSize=30f
            c.drawText(title,34f,45f,p); p.textSize=16f; p.color=0xff516770.toInt(); c.drawText(sub.take(78),34f,75f,p)
        }
        private fun grid() {
            p.color=0xffd3e0e2.toInt(); p.strokeWidth=1f
            for(i in 0..4) { val y=top+(bottom-top)*i/4;c.drawLine(left,y,right,y,p) }
            c.drawLine(left,top,left,bottom,p)
        }
        private fun axis(xs:List<String>) {
            p.color=0xff48606a.toInt();p.textSize=13f
            xs.forEachIndexed{i,t->val x=left+(right-left)*i/max(1,xs.lastIndex); c.drawText(t,(x-p.measureText(t)/2).coerceIn(2f,998f-p.measureText(t)),472f,p)}
        }
        fun xy(series:List<List<Pair<Float,Float>>>,a:Float,b:Float,ticks:List<String>,scatter:Boolean=false,step:Float=Float.MAX_VALUE,levels:String=""):Boolean {
            val all=series.flatten().filter{it.second.isFinite()}; if(all.isEmpty()) return false
            val lo=all.minOf{it.second}; val hi=max(lo+.001f,all.maxOf{it.second})
            grid(); axis(if(ticks.isNotEmpty()) ticks else (0..4).map{(a+(b-a)*it/4).roundToInt().toString()})
            p.color=0xff48606a.toInt();p.textSize=13f
            for(i in 0..4) c.drawText(String.format(java.util.Locale.US,"%.1f",lo+(hi-lo)*i/4),12f,bottom-(bottom-top)*i/4,p)
            if(levels.isNotEmpty()) c.drawText(levels,70f,500f,p)
            fun x(v:Float)=left+(v-a)/(b-a).coerceAtLeast(.001f)*(right-left)
            fun y(v:Float)=bottom-(v-lo)/(hi-lo)*(bottom-top)
            series.forEachIndexed { i,rows->
                var prev:Pair<Float,Float>?=null;p.color=palette[i%palette.size];p.strokeWidth=2.4f
                for(row in rows) {
                    if(row.first !in a..b || !row.second.isFinite()) { prev=null;continue }
                    val old=prev
                    if(scatter||old==null||row.first-old.first>step) c.drawCircle(x(row.first),y(row.second),if(scatter) 4f else 1.5f,p)
                    else c.drawLine(x(old.first),y(old.second),x(row.first),y(row.second),p)
                    prev=row
                }
            }
            return true
        }
        fun hist(values:List<Float>):Boolean {
            if(values.isEmpty()) return false
            grid()
            val hi=values.max().coerceAtLeast(1f)
            val counts=IntArray(12)
            values.forEach{counts[(it/hi*12).toInt().coerceIn(0,11)]++}
            p.color=c1;val w=(right-left)/12
            counts.forEachIndexed{i,n-> c.drawRect(left+i*w+1,bottom-(bottom-top)*n/counts.max(),left+(i+1)*w-2,bottom,p) }
            axis((0..4).map{(hi*it/4).roundToInt().toString()})
            return true
        }
        fun waterfall(rows:List<Pair<Float,FloatArray>>,a:Float,b:Float,ticks:List<String>):Boolean {
            if(rows.isEmpty()||rows.first().second.isEmpty()) return false
            grid();axis(ticks)
            val count=rows.first().second.size
            val low=(count-90).coerceAtLeast(1)
            val labelPositions=listOf(0 to "20 Hz",low to "500",low+45 to "2750",count to "5000")
            p.color=0xff48606a.toInt(); p.textSize=13f
            labelPositions.forEach{(bin,label)->c.drawText(label,8f,bottom-(bottom-top)*bin/count+4f,p)}
            val width=(right-left)/max(rows.size,200)
            for((t,values) in rows) {
                val x=left+(t-a)/(b-a).coerceAtLeast(.01f)*(right-left)
                val height=(bottom-top)/values.size
                for(i in values.indices) {
                    val s=((values[i]+120)/65).coerceIn(0f,1f)
                    p.color=Color.rgb((20+225*s).toInt(),(32+155*s).toInt(),(60+78*(1-s)).toInt())
                    c.drawRect(x,bottom-(i+1)*height,x+width+1,bottom-i*height,p)
                }
            }
            return true
        }
    }
}
