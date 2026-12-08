package com.zcc.noisemonitor

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.view.*
import android.widget.*
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

private val BG=Color.rgb(10,18,26)
private val CARD=Color.rgb(17,30,42)
private val FG=Color.rgb(228,242,248)
private val DIM=Color.rgb(155,179,197)
private val MINT=Color.rgb(102,231,208)
private val AMBER=Color.rgb(255,195,112)
class MainActivity : Activity() {
    private val handler=Handler(Looper.getMainLooper())
    private val work=Executors.newSingleThreadExecutor()
    private val exports=Executors.newSingleThreadExecutor()
    private var session:Session?=null
    private var exportSession:Session?=null
    private var pendingWav:String?=null
    private var pendingAudio=false
    private var caseCfg=CaseOptions()
    private lateinit var syncInfo:TextView
    private var syncNext=0L
    private var syncReading=false
    private lateinit var caseSettings:Button
    private lateinit var markPoint:Button
    private lateinit var markMore:Button
    private lateinit var caseStatus:TextView
    private var loadAt=0L
    private var busy=false
    private var launching=false
    private var micDenied=false
    private var idleRows=0
    private var idleValid=0
    private var idleSeconds=0
    private var dataError=false
    private var lastId=-1L
    @Volatile private var dead=false
    private lateinit var state:TextView
    private lateinit var source:TextView
    private lateinit var raw:TextView
    private lateinit var filtered:TextView
    private lateinit var peak:TextView
    private lateinit var elapsed:TextView
    private lateinit var quantity:TextView
    private lateinit var progress:ProgressBar
    private lateinit var spect:Plot
    private lateinit var trend:Plot
    private lateinit var start:Button
    private lateinit var stop:Button
    private lateinit var markOn:Button
    private lateinit var markOff:Button
    private lateinit var output:Button
    private lateinit var recordWav:Button
    private lateinit var wavStatus:TextView
    private val tick=object:Runnable { override fun run() { render(); handler.postDelayed(this,500) } }
    private fun dp(x:Int)=(x*resources.displayMetrics.density+.5f).toInt()
    private fun round(color:Int,r:Int=16,stroke:Int?=null)=GradientDrawable().apply {
        setColor(color); cornerRadius=dp(r).toFloat(); stroke?.let { setStroke(dp(1),it) }
    }
    private fun text(s:String,sz:Int,col:Int=FG,bold:Boolean=false)=TextView(this).apply {
        text=s; textSize=sz.toFloat(); setTextColor(col)
        if(bold) typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun row()=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    private fun addGap(p:LinearLayout,n:Int) { p.addView(View(this),LinearLayout.LayoutParams(1,dp(n))) }
    private fun addBlock(p:LinearLayout,v:View,margin:Int=12) {
        p.addView(v,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(margin) })
    }
    private fun block():LinearLayout=column().apply { background=round(CARD); setPadding(dp(14),dp(13),dp(14),dp(13)) }
    private fun cell(label:String):Pair<LinearLayout,TextView> {
        val parent=column()
        parent.addView(text(label,12,DIM))
        val value=text("—",22,FG,true).apply { typeface=Typeface.create("sans-serif-condensed-medium",Typeface.NORMAL) }
        parent.addView(value)
        return parent to value
    }
    private fun button(label:String,primary:Boolean=false,action:()->Unit)=Button(this).apply {
        text=label; isAllCaps=false; textSize=14f; minHeight=dp(48); minimumHeight=dp(48)
        setPadding(dp(7),0,dp(7),0)
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),
            intArrayOf(0xff72818b.toInt(),if(primary) BG else FG)))
        backgroundTintList=ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),
            intArrayOf(0xff202d37.toInt(),if(primary) MINT else 0xff243c50.toInt()))
        background=round(0xffffffff.toInt(),12)
        setOnClickListener { action() }
    }
    private fun equal(r:LinearLayout,v:View,margin:Int=0) =
        r.addView(v,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(margin) })
    private fun section(p:LinearLayout,title:String,subtitle:String,height:Int):Plot {
        val c=block(); c.addView(text(title,16,FG,true)); c.addView(text(subtitle,11,DIM))
        addGap(c,8)
        val plot=Plot(this,title.startsWith("实时"))
        c.addView(plot,LinearLayout.LayoutParams(-1,dp(height)))
        addBlock(p,c)
        return plot
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawableResource(android.R.color.black)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor=Color.TRANSPARENT
        window.navigationBarColor=Color.TRANSPARENT
        window.isNavigationBarContrastEnforced=false
        val root=ScrollView(this).apply { setBackgroundColor(BG); isFillViewport=true }
        root.setOnApplyWindowInsetsListener { v,i ->
            val a=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(a.left,a.top,a.right,a.bottom); i
        }
        val p=column().apply { setPadding(dp(16),dp(14),dp(16),dp(20)) }
        root.addView(p); setContentView(root)
        val title=row()
        val titleCol=column()
        titleCol.addView(text("NoiseMonitor",29,FG,true))
        titleCol.addView(text("低频声学监测  /  90–110 Hz",12,DIM))
        title.addView(titleCol,LinearLayout.LayoutParams(0,-2,1f))
        title.addView(text("● 本地记录",13,MINT,true))
        addBlock(p,title,16)

        val overview=block()
        state=text("○  未开始",17,MINT,true); overview.addView(state)
        source=text("仅保存统计和低频频谱，不保存录音",12,DIM); overview.addView(source)
        addGap(overview,12)
        val metrics=row().apply { gravity=Gravity.TOP }
        val cells=listOf(cell("原始强度 · dBFS"),cell("滤波强度 · dBFS"),cell("峰值 · Hz"))
        raw=cells[0].second; filtered=cells[1].second; peak=cells[2].second
        filtered.setTextColor(MINT)
        cells.forEach { equal(metrics,it.first) }; overview.addView(metrics)
        addGap(overview,14)
        val timeline=row()
        elapsed=text("00:00:00 / 24h",14,FG,true)
        quantity=text("0 条有效",12,DIM).apply { gravity=Gravity.END }
        timeline.addView(elapsed,LinearLayout.LayoutParams(0,-2,1f)); timeline.addView(quantity)
        overview.addView(timeline); addGap(overview,5)
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            max=LIMIT; progressTintList=ColorStateList.valueOf(MINT)
        }
        overview.addView(progress,LinearLayout.LayoutParams(-1,dp(8)))
        addBlock(p,overview)
        val actions=block()
        val monitor=row()
        start=button("开始监测",true,::requestStart)
        stop=button("停止监测"){command(MonitorService.STOP)}
        equal(monitor,start,8); equal(monitor,stop); actions.addView(monitor); addGap(actions,7)
        val labels=row()
        markOn=button("标记出现"){command(MonitorService.ON); toast("已请求标记：出现")}
        markOff=button("标记消失"){command(MonitorService.OFF); toast("已请求标记：消失")}
        equal(labels,markOn,8); equal(labels,markOff); actions.addView(labels)
        addGap(actions,7)
        output=button("导出数据",action=::chooseExport)
        actions.addView(output,LinearLayout.LayoutParams(-1,-2))
        addGap(actions,7)
        val waveActions=row()
        recordWav=button("录取样 20 秒") {
            if(MonitorState.clip.running) command(MonitorService.CANCEL_CLIP)
            else confirmWav()
        }
        val saveWav=button("导出 WAV",action=::chooseWav)
        equal(waveActions,recordWav,8); equal(waveActions,saveWav)
        actions.addView(waveActions)
        addGap(actions,4)
        wavStatus=text("只在手动取样时保存声音",11,DIM); actions.addView(wavStatus)
        addGap(actions,7)
        caseSettings=button("监测模式 / 录音设置",action=::configureCase)
        actions.addView(caseSettings,LinearLayout.LayoutParams(-1,-2))
        addGap(actions,7)
        val extra=row()
        markPoint=button("切换点位",action=::pointMenu)
        markMore=button("排查标记",action=::markerMenu)
        equal(extra,markPoint,8); equal(extra,markMore); actions.addView(extra)
        caseStatus=text("长期监测 · 24 小时 · 自动录音关",11,DIM)
        actions.addView(caseStatus)
        addBlock(p,actions)
        val sync=block()
        sync.addView(text("私人服务器同步",16,FG,true))
        syncInfo=text("同步关闭 · 仅保存到本机",12,DIM);sync.addView(syncInfo)
        val ops=row()
        equal(ops,button("同步设置",action=::configureStationSync),8)
        equal(ops,button("立即同步"){
            if(!StationSync.settings(applicationContext).enabled) toast("请先启用同步")
            else runCatching { StationSync.request(applicationContext) }
                .onSuccess { toast("已请求同步，等待系统调度");syncNext=0L }
                .onFailure { toast("无法安排同步") }
        })
        sync.addView(ops)
        sync.addView(button("本地存储 / WAV 保留",action=::configureStationRetention))
        addBlock(p,sync)
        spect=section(p,"实时低频频谱","50–500 Hz   ·   高亮区：90–110 Hz",128)
        trend=section(p,"历史强度趋势","90–110 Hz 峰值 · 滤波后 · 分段保留最小/最大值",128)
        addBlock(p,text("dBFS 是对本机输入满幅的相对值，不是环境声压级。\n缺测与疑似干扰会分别标记。",12,DIM),0)
        session=decodeSession(savedInstanceState,"visible")
        exportSession=decodeSession(savedInstanceState,"pending")
        pendingWav=savedInstanceState?.getString("pending_wav")
        pendingAudio=savedInstanceState?.getBoolean("pending_audio") ?: false
        caseCfg=caseCfg.copy(limit=getPreferences(MODE_PRIVATE).getInt("station_duration",LIMIT))
        savedInstanceState?.let {
            caseCfg=CaseOptions(it.getInt("case_limit",LIMIT),it.getBoolean("case_hunt"),it.getBoolean("case_auto"),
                it.getBoolean("case_continuous"),it.getBoolean("case_vibration"))
        }
        render()
    }
    private fun decodeSession(b:Bundle?,key:String):Session? {
        val id=b?.getLong(key+"_id") ?: 0
        return if(id>0) Session(id,b!!.getLong(key+"_start"),b.getString(key+"_status").orEmpty(),b.getLong(key+"_end")) else null
    }
    override fun onSaveInstanceState(b:Bundle) {
        fun put(key:String,s:Session?) { if(s!=null) {
            b.putLong(key+"_id",s.id); b.putLong(key+"_start",s.started)
            b.putString(key+"_status",s.status); b.putLong(key+"_end",s.end)
        } }
        put("visible",session); put("pending",exportSession)
        b.putString("pending_wav",pendingWav)
        b.putBoolean("pending_audio",pendingAudio)
        b.putInt("case_limit",caseCfg.limit); b.putBoolean("case_hunt",caseCfg.hunt)
        b.putBoolean("case_auto",caseCfg.autoAudio); b.putBoolean("case_continuous",caseCfg.continuous)
        b.putBoolean("case_vibration",caseCfg.vibration)
        super.onSaveInstanceState(b)
    }
    override fun onStart() { super.onStart(); loadAt=0L;syncNext=0L;handler.post(tick);runCatching { StationSync.ensureScheduled(applicationContext) } }
    override fun onStop() { handler.removeCallbacks(tick); super.onStop() }
    override fun onDestroy() { dead=true; work.shutdown(); exports.shutdown(); super.onDestroy() }
    private fun requestStart() {
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),3)
        } else startCapture()
    }
    private fun startCapture() {
        if(launching || MonitorState.live.active) return
        micDenied=false
        launching=true
        try {
            startForegroundService(Intent(this,MonitorService::class.java).setAction(MonitorService.START).apply {
                putExtra("limit",caseCfg.limit); putExtra("hunt",caseCfg.hunt); putExtra("auto_audio",caseCfg.autoAudio)
                putExtra("continuous",caseCfg.continuous); putExtra("vibration",caseCfg.vibration)
            })
            handler.postDelayed({
                launching=false; render()
                // Optional: monitoring still works without permission for the notification drawer.
                if(!dead && hasWindowFocus() && MonitorState.live.active && Build.VERSION.SDK_INT>=33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
                    val prefs=getPreferences(MODE_PRIVATE)
                    if(!prefs.getBoolean("asked_notifications",false)) {
                        prefs.edit().putBoolean("asked_notifications",true).apply()
                        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),4)
                    }
                }
            },600)
            render()
        } catch(e:Exception) { launching=false; toast("无法启动麦克风监测：${e.javaClass.simpleName}") }
    }
    override fun onRequestPermissionsResult(requestCode:Int,p:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(requestCode,p,results)
        if(requestCode==3) {
            if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED) { micDenied=false; startCapture() }
            else { micDenied=true; render(); toast("请授权麦克风后重新开始") }
        }
    }
    private fun command(action:String,note:String="",marker:String="") {
        runCatching { startService(Intent(this,MonitorService::class.java).setAction(action).putExtra("note",note).putExtra("marker",marker)) }
            .onFailure { toast("监测服务不可用") }
    }
    private fun configureCase() {
        val content=column().apply { setPadding(dp(22),dp(12),dp(22),dp(12)) }
        var hunt=caseCfg.hunt
        val modes=RadioGroup(this)
        val ids=IntArray(2){ View.generateViewId() }
        listOf("长期监测","声源排查").forEachIndexed { n,t -> modes.addView(RadioButton(this).apply{id=ids[n];text=t}) }
        modes.check(ids[if(hunt) 1 else 0]); content.addView(modes)
        val duration=Spinner(this)
        duration.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,listOf("24 小时","48 小时","72 小时","驻守 · 手动停止"))
        duration.setSelection(if(caseCfg.limit==STATION_UNTIMED) 3 else (caseCfg.limit/LIMIT-1).coerceIn(0,2)); content.addView(duration)
        fun choice(title:String,checked:Boolean)=CheckBox(this).apply{text=title;isChecked=checked;content.addView(this)}
        val auto=choice("启停自动录音（前 10 秒、后 20 秒）",caseCfg.autoAudio)
        val continuously=choice("连续原始录音（按分钟保存）",caseCfg.continuous)
        val vib=choice("同步采集三轴振动",caseCfg.vibration)
        continuously.isEnabled=hunt; vib.isEnabled=hunt
        modes.setOnCheckedChangeListener { _,id -> hunt=id==ids[1];continuously.isEnabled=hunt;vib.isEnabled=hunt }
        content.addView(text("录音默认留在本机，WAV 上传独立授权。驻守模式需要打开 App 手动开始，不承诺重启后自动录音。",12,DIM))
        AlertDialog.Builder(this).setTitle("监测模式").setView(content)
            .setPositiveButton("应用到下一轮") { _,_->
                caseCfg=CaseOptions(if(duration.selectedItemPosition==3) STATION_UNTIMED else (duration.selectedItemPosition+1)*LIMIT,hunt,auto.isChecked,
                    hunt&&continuously.isChecked,hunt&&vib.isChecked)
                getPreferences(MODE_PRIVATE).edit().putInt("station_duration",caseCfg.limit).apply()
                render()
            }.setNegativeButton("取消",null).show()
    }

    private fun refreshStationSync() {
        if(syncReading || SystemClock.elapsedRealtime()<syncNext) return
        syncNext=SystemClock.elapsedRealtime()+5000
        val ctx=applicationContext
        if(!StationSync.settings(ctx).enabled) { syncInfo.text="同步关闭 · 仅保存到本机";return }
        syncReading=true
        work.execute {
            val result=runCatching { StationSync.status(ctx) }
            runOnUiThread {
                syncReading=false
                if(dead)return@runOnUiThread
                if(!StationSync.settings(ctx).enabled){syncInfo.text="同步关闭 · 仅保存到本机";return@runOnUiThread}
                syncInfo.text=result.fold({ status ->
                    val stamp=status.lastSuccessMs.takeIf { it>0 }?.let { android.text.format.DateFormat.format("MM-dd HH:mm",it) } ?: "暂无"
                    "最近成功：$stamp · 待上传 "+status.pendingRows+" 条"+
                        (if(StationSync.settings(ctx).audio) " · WAV "+status.pendingAudio+" 个" else " · WAV 不上传")+
                        (status.error?.takeIf { it.isNotBlank() }?.let { "\n最近失败："+it } ?: "")
                },{"同步状态暂不可读；不影响监测"})
            }
        }
    }
    private fun configureStationSync(){
        val ctx=applicationContext
        val old=StationSync.settings(ctx)
        val c=column().apply { setPadding(dp(20),dp(8),dp(20),dp(10)) }
        val enable=CheckBox(this).apply { text="启用私人服务器同步";isChecked=old.enabled;c.addView(this) }
        val url=EditText(this).apply { hint="https://your-server.example";setSingleLine()
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setText(old.baseUrl);c.addView(this) }
        val key=EditText(this).apply { hint=if(old.hasToken)"访问令牌（留空保留）" else "访问令牌";setSingleLine()
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled=false;importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO;c.addView(this) }
        c.addView(text("同步间隔（分钟，至少 15）",12,DIM))
        val period=EditText(this).apply { setSingleLine();inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText(old.intervalMinutes.toString());c.addView(this) }
        val audio=CheckBox(this).apply { text="另行允许上传 WAV（含历史录音）";isChecked=old.audio;isEnabled=old.enabled;c.addView(this) }
        enable.setOnCheckedChangeListener { _,on -> audio.isEnabled=on }
        c.addView(text("断网仍采集。开启后会补传历史监测数据；上传成功不删除本地文件。",12,DIM))
        val dlg=AlertDialog.Builder(this).setTitle("私人服务器同步").setView(ScrollView(this).apply { addView(c) })
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val minutes=period.text.toString().toIntOrNull()
                if(minutes==null||minutes !in 15..1440){period.error="填写 15–1440 分钟";return@setOnClickListener}
                val wantAudio=audio.isChecked&&enable.isChecked
                fun save(){
                    runCatching { StationSync.save(ctx,enable.isChecked,url.text.toString().trim(),
                        key.text.toString().trim().ifBlank { null },wantAudio,minutes) }.fold({
                        key.text.clear();dlg.dismiss();syncNext=0L;refreshStationSync()
                    },{
                        toast("保存失败：请检查 HTTPS 地址、令牌和间隔")
                    })
                }
                if(wantAudio&&!old.audio) AlertDialog.Builder(this).setTitle("允许上传原始 WAV？")
                    .setMessage("原始 WAV 可能包含谈话。开启后会上传本机已有和之后保存的录音。")
                    .setNegativeButton("取消",null).setPositiveButton("允许"){_,_->save()}.show()
                else save()
            }
        }
        dlg.show()
    }
    private fun configureStationRetention(){
        val ctx=applicationContext
        val c=column().apply{setPadding(dp(20),dp(8),dp(20),dp(10))}
        c.addView(text("0 表示不清理。启用后，本机过期 WAV 会被清理，包括尚未上传的录音；不清理 SQLite 数据。",13,DIM))
        val days=EditText(this).apply { inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText(StationAudioRetention.days(ctx).toString());c.addView(this) }
        c.addView(text("采集停止预留空间（MiB，96–4096）",13,DIM))
        val reserve=EditText(this).apply {
            inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText(StationAudioRetention.reserveMiB(ctx).toString());c.addView(this)
        }
        val dlg=AlertDialog.Builder(this).setTitle("本地容量与 WAV 保留").setView(c).setNegativeButton("取消",null).setPositiveButton("保存",null).create()
        dlg.setOnShowListener{
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val d=days.text.toString().toIntOrNull()
                if(d==null||d !in 0..365){days.error="填写 0–365 天";return@setOnClickListener}
                val mib=reserve.text.toString().toIntOrNull()
                if(mib==null||mib !in 96..4096){reserve.error="填写 96–4096 MiB";return@setOnClickListener}
                StationAudioRetention.save(ctx,d,mib);dlg.dismiss()
            }
        }
        dlg.show()
    }


    private fun pointMenu() {
        val opts=(fixedPoints+"自定义点位").toTypedArray()
        AlertDialog.Builder(this).setTitle("切换检测点位").setItems(opts) { _,n->
            if(n==opts.lastIndex) askNote("自定义点位") { s->command(MonitorService.POINT,s) }
            else { command(MonitorService.POINT,opts[n]); toast("已切换到 ${opts[n]}") }
        }.show()
    }
    private fun askNote(title:String,action:(String)->Unit) {
        val edit=EditText(this).apply{isSingleLine=true;hint="输入名称或备注"}
        AlertDialog.Builder(this).setTitle(title).setView(edit)
            .setPositiveButton("保存") { _,_-> action(edit.text.toString().trim().take(160)) }.setNegativeButton("取消",null).show()
    }
    private fun markerMenu() {
        val labels=arrayOf("听到噪声","噪声消失","听到启动机械声","听到停止机械声","自家断电","自家恢复供电","同点同步参考标记","其他备注","高时间分辨率记录（排查模式 · 2 分钟）")
        val keys=arrayOf("noise_on","noise_off","audio_start","audio_stop","power_off","power_on","sync","note","hires")
        AlertDialog.Builder(this).setTitle("记录排查事件").setItems(labels) { _,n->
            when(n) {
                0 -> command(MonitorService.ON)
                1 -> command(MonitorService.OFF)
                7 -> askNote("排查备注"){command(MonitorService.MARK,it,keys[n])}
                else -> command(MonitorService.MARK,"",keys[n])
            }
        }.show()
    }
    private fun toast(s:String) { Toast.makeText(this,s,Toast.LENGTH_SHORT).show() }
    private fun format(f:Float?)= f?.let { String.format(Locale.US,"%.1f",it) } ?: "—"
    private fun label(s:String):String=when(s) {
        "idle" -> "未开始"
        "ok" -> "正在监测"
        "starting","running" -> "正在启动"
        "stopped" -> "已停止"
        "completed" -> "已完成设定监测时长"
        "interrupted" -> "上次异常中断 · 已保存数据可导出"
        "microphone_unavailable","microphone_silenced" -> "麦克风不可用或被系统静音 · 重试中"
        "mic_denied" -> "麦克风权限未授权"
        "permission_revoked","permission_error","foreground_denied" -> "麦克风权限或启动受限"
        "capture_error" -> "监测异常停止"
        else -> "本秒缺测 · 正在尝试恢复"
    }
    private fun render() {
        if(dead) return
        val live=MonitorState.live
        val current=live.id
        val active=live.active||launching
        val s=session
        val sec=if(live.active||current>0) live.seconds else idleSeconds
        val valid=if(live.active||current>0) live.valid else idleValid
        val count=if(live.active||current>0) live.rows else idleRows
        val now=SystemClock.elapsedRealtime()
        if((lastId!=current || now>=loadAt) && !busy) {
            lastId=current
            loadAt=now+if(live.active && live.seconds<90) 1000 else if(live.active) 15000 else 3000
            busy=true
            work.execute {
                val result=runCatching {
                    val db=Store.get(applicationContext)
                    val ss=db.latest()
                    val end=ss?.let { db.lastSecond(it.id) }?:0
                    val stat=if(ss!=null && !live.active) db.counts(ss.id) else 0 to 0
                    val tr=ss?.let { db.trend(it.id,end) }.orEmpty()
                    Triple(ss,end,stat) to tr
                }
                handler.post {
                    busy=false
                    dataError=result.isFailure
                    result.onSuccess { (meta,tr) ->
                        val (ss,end,stat)=meta
                        session=ss; idleSeconds=end; idleRows=stat.first; idleValid=stat.second
                        if(!MonitorState.live.active || MonitorState.live.id==ss?.id) trend.setTrend(tr,end)
                    }
                }
            }
        }
        val message=if(micDenied) "mic_denied" else if(live.status!="idle") live.status else s?.status ?: "idle"
        val r=if(live.active) live.r else null
        state.text=(if(active) "●  " else "○  ")+if(dataError) "本地数据无法读取" else label(message)
        state.setTextColor(if(message in listOf("idle","starting","ok","stopped","completed")) MINT else AMBER)
        source.text=if(live.active && live.source.isNotEmpty()) {
            val quality=when {
                r==null -> "等待有效采样"
                r.sustained -> "持续窄带峰"
                r.flags.split('|').any { it.isNotEmpty() && it!="not_distinct" } -> "疑似干扰"
                r.flags.contains("not_distinct") -> "未见明显窄带峰"
                else -> "窄带峰待确认"
            }
            "${live.source} · ${live.rate} Hz · $quality"
        } else "默认仅保存统计和低频频谱"
        raw.text=format(r?.raw); filtered.text=format(r?.filtered); peak.text=format(r?.hz)
        val goal=if(live.active||live.id>0) live.limit else caseCfg.limit
        elapsed.text=if(goal==STATION_UNTIMED) String.format(Locale.US,"%02d:%02d:%02d · 驻守",sec/3600,sec%3600/60,sec%60) else String.format(Locale.US,"%02d:%02d:%02d / %dh",sec/3600,sec%3600/60,sec%60,goal/3600)
        progress.visibility=if(goal==STATION_UNTIMED) View.GONE else View.VISIBLE
        progress.max=goal.coerceAtLeast(1)
        val statusZh=when(live.target) {
            "target_present"->"目标存在"
            "target_absent"->"目标不存在"
            "external_interference"->"外部音声疑似干扰"
            "sampling_anomaly"->"采样异常"
            else->"状态不确定"
        }
        caseStatus.text=if(live.active) "自动判读：$statusZh · 已检出 ${live.detections} 次启动 · ${live.point}\n100 Hz ${format(live.target100)} / 96 Hz ${format(live.target96)} dBFS\n${live.vibration}".trimEnd()
        else "${if(caseCfg.hunt) "声源排查" else "长期监测"} · ${if(caseCfg.limit==STATION_UNTIMED) "不限时驻守" else (caseCfg.limit/3600).toString()+" 小时"} · 自动录音${if(caseCfg.autoAudio) "开" else "关"}"
        caseSettings.isEnabled=!active
        refreshStationSync()
        markPoint.isEnabled=live.active&&current>0
        markMore.isEnabled=markPoint.isEnabled
        quantity.text="$valid / $count 条有效"
        progress.progress=sec
        start.isEnabled=!active; stop.isEnabled=live.active
        markOn.isEnabled=live.active&&current>0; markOff.isEnabled=markOn.isEnabled
        output.isEnabled=s!=null
        val clip=MonitorState.clip
        recordWav.isEnabled=live.active && (clip.running || live.status=="ok" && sec<goal-CLIP_SECONDS)
        recordWav.text=if(clip.running) "取消取样 · ${clip.remaining} 秒" else "录取样 20 秒"
        wavStatus.text=clip.message.ifEmpty { "只在手动取样时保存声音" }
        wavStatus.setTextColor(if(clip.running) AMBER else DIM)
        spect.setSpectrum(r?.bins,live.binStart,live.binStep)
    }
    private fun confirmWav() {
        val prefs=getPreferences(MODE_PRIVATE)
        if(prefs.getBoolean("wav_ack",false)) {
            command(MonitorService.CLIP)
            return
        }
        AlertDialog.Builder(this).setTitle("手动录取样 20 秒")
            .setMessage("用正在监测的麦克风记录一段 WAV，可能包含附近谈话。只保存到本机，不会附在数据 ZIP 或自动分享。")
            .setPositiveButton("开始取样") { _,_ ->
                prefs.edit().putBoolean("wav_ack",true).apply()
                command(MonitorService.CLIP)
            }.setNegativeButton("取消",null).show()
    }
    private fun chooseWav() {
        work.execute {
            val names=File(noBackupFilesDir,"wav").listFiles().orEmpty().filter { it.isFile && clipName.matches(it.name) }
                .map { it.name }.sortedByDescending { it.substringAfterLast('-').substringBefore('.').toLongOrNull() }
            handler.post {
                if(dead || !hasWindowFocus()) return@post
                if(names.isEmpty()) toast("还没有完成的 WAV 取样")
                else {
                    val df=java.text.SimpleDateFormat("MM-dd HH:mm:ss",Locale.getDefault())
                    val titles=names.map { name ->
                        val pieces=name.removeSuffix(".wav").split('-')
                        val whenText=df.format(java.util.Date(pieces.last().toLongOrNull() ?: 0L))
                        "$whenText · 监测 ${pieces[2]}"
                    }.toTypedArray()
                    AlertDialog.Builder(this).setTitle("保存单个 WAV 到文件").setItems(titles) { _,which ->
                        pendingWav=names[which]
                        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("audio/wav").putExtra(Intent.EXTRA_TITLE,names[which]),6)
                    }.setNegativeButton("取消",null).show()
                }
            }
        }
    }
    private fun saveWavFile(name:String, dest:Uri) {
        if(!clipName.matches(name)) return
        exports.execute {
            val result=runCatching {
                File(File(noBackupFilesDir,"wav"),name).inputStream().use { src ->
                    requireNotNull(contentResolver.openOutputStream(dest,"wt")).use { out -> src.copyTo(out) }
                }
            }
            handler.post { if(!dead) toast(if(result.isSuccess) "WAV 已保存" else "WAV 导出失败，请检查可用空间") }
        }
    }
    private fun chooseExport() {
        val s=session?:return
        fun save(include:Boolean) {
            exportSession=s
            pendingAudio=include
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_TITLE,"NoiseMonitor-${s.id}-${System.currentTimeMillis()}.zip"),5)
        }
        AlertDialog.Builder(this).setTitle("导出监测数据")
            .setItems(arrayOf("保存数据 ZIP（不含录音）","保存完整 ZIP（包含已完成的本轮录音）","分享数据 ZIP（不含录音）")){_,n->
                if(n==0) save(false) else if(n==2) export(s,null)
                else AlertDialog.Builder(this).setTitle("完整 ZIP 可能包含谈话")
                    .setMessage("仅在确实需要声音原件时选择，可在文件选择器中保存到本机。不自动分享。")
                    .setPositiveButton("选择保存位置"){_,_->save(true)}.setNegativeButton("取消",null).show()
            }.setNegativeButton("取消",null).show()
    }
    override fun onActivityResult(code:Int,result:Int,data:Intent?) {
        super.onActivityResult(code,result,data)
        if(code==5) {
            val s=exportSession
            exportSession=null
            val withAudio=pendingAudio
            pendingAudio=false
            if(result==RESULT_OK && s!=null) data?.data?.let { export(s,it,withAudio) }
        } else if(code==6) {
            val name=pendingWav
            pendingWav=null
            if(result==RESULT_OK && name!=null) data?.data?.let { saveWavFile(name,it) }
        }
    }
    private fun export(s:Session,dst:Uri?,includeAudio:Boolean=false) {
        toast("正在导出…")
        exports.execute {
            var staging:File?=null
            val result=runCatching {
                val db=Store.get(applicationContext)
                if(dst!=null) {
                    val stream=requireNotNull(contentResolver.openOutputStream(dst,"wt"))
                    stream.use { db.export(s,it,includeAudio) }
                    null
                } else {
                    val dir=File(cacheDir,"share").apply { mkdirs() }
                    val cutoff=System.currentTimeMillis()-7*86400000L
                    dir.listFiles()?.filter { it.isFile && it.lastModified()<cutoff }?.forEach { it.delete() }
                    val f=File(dir,"NoiseMonitor-${s.id}-${System.currentTimeMillis()}.zip"); staging=f
                    f.outputStream().use { db.export(s,it) }
                    Uri.parse("content://$packageName.exports/${f.name}")
                }
            }.onFailure { staging?.delete() }
            handler.post {
                if(dead) return@post
                result.onSuccess { u ->
                    if(u==null) toast("已保存导出包")
                    else {
                        val send=Intent(Intent.ACTION_SEND).setType("application/zip").apply {
                            putExtra(Intent.EXTRA_STREAM,u)
                            clipData=ClipData.newRawUri("NoiseMonitor",u)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(send,"分享监测数据"))
                    }
                }.onFailure { toast("导出失败，请检查文件位置和可用空间") }
            }
        }
    }
}
private class Plot(c:Context,private val spectrum:Boolean):View(c) {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
    private var bins:FloatArray?=null
    private var first=50.0
    private var step=1.0
    private var points=emptyList<Point>()
    private var end=0
    private val density=resources.displayMetrics.density
    private val line=Path()
    init { contentDescription=if(spectrum) "低频频谱图" else "滤波后目标强度趋势曲线" }
    fun setSpectrum(b:FloatArray?,f:Double,s:Double) {
        if(bins===b && first==f && step==s) return
        bins=b; first=f; step=s; invalidate()
    }
    fun setTrend(p:List<Point>,n:Int) { points=p; end=n; invalidate() }
    override fun onDraw(c:Canvas) {
        super.onDraw(c)
        val left=37*density; val right=width-5*density
        val top=7*density; val bottom=height-20*density
        if(right<=left || top>=bottom) return
        val floor=-140f
        fun y(v:Float)=bottom-(v.coerceIn(floor,0f)-floor)/(0f-floor)*(bottom-top)
        fun x(f:Double)=left+((f-50)/450*(right-left)).toFloat()
        pen.style=Paint.Style.FILL; pen.color=0xff132d36.toInt()
        if(spectrum) c.drawRect(x(90.0),top,x(110.0),bottom,pen)
        pen.textSize=10*density
        for(v in listOf(0f,-35f,-70f,-105f,-140f)) {
            pen.color=0xff274052.toInt(); pen.strokeWidth=density
            c.drawLine(left,y(v),right,y(v),pen)
            pen.color=DIM; c.drawText(v.toInt().toString(),0f,y(v)+4*density,pen)
        }
        if(spectrum) {
            for(freq in listOf(50,100,200,300,400,500)) {
                pen.color=DIM
                val t=freq.toString()
                c.drawText(t,(x(freq.toDouble())-pen.measureText(t)/2).coerceIn(left,right-pen.measureText(t)),height-3*density,pen)
            }
            val arr=bins
            if(arr!=null) {
                line.reset()
                for(i in arr.indices) {
                    val px=x(first+i*step); val py=y(arr[i])
                    if(i==0) line.moveTo(px,py) else line.lineTo(px,py)
                }
                pen.style=Paint.Style.STROKE; pen.strokeWidth=1.4f*density; pen.color=MINT; c.drawPath(line,pen)
            }
        } else {
            pen.color=DIM
            c.drawText("0:00",left,height-3*density,pen)
            val label=String.format(Locale.US,"%d:%02d:%02d",end/3600,end%3600/60,end%60)
            c.drawText(label,right-pen.measureText(label),height-3*density,pen)
            pen.color=MINT; pen.strokeWidth=1.5f*density
            var px=left; var py=bottom; var previous:Point?=null
            for(point in points) {
                val xx=left+(point.first+point.last)/2f/end.coerceAtLeast(1)*(right-left)
                val yy=y((point.lo+point.hi)/2)
                val prev=previous
                if(prev!=null && !prev.gap && !point.gap && point.first-prev.last<=1) c.drawLine(px,py,xx,yy,pen)
                if(point.lo==point.hi) c.drawCircle(xx,yy,1.4f*density,pen)
                else c.drawLine(xx,y(point.lo),xx,y(point.hi),pen)
                previous=point; px=xx; py=yy
            }
        }
        pen.style=Paint.Style.FILL
        if((spectrum&&bins==null)||(!spectrum&&points.isEmpty())) {
            pen.color=DIM; pen.textSize=12*density
            c.drawText("暂无有效采样",left+12*density,top+22*density,pen)
        }
    }
}
