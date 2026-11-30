package org.handancampus.app.life

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class RuyiAccountActivity : AppCompatActivity() {
    private val provider by lazy { RuyiParcels(this) }
    private val prefs by lazy { getSharedPreferences("parcel_refresh_preferences", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private var listScheduled = false
    private val listTimer = Runnable {
        listScheduled = false
        if (!busy && provider.connected()) syncList() else schedule()
    }
    private fun scheduleList() {
        listScheduled = true
        handler.postDelayed(listTimer, 300_000L)
    }
    private fun syncList() { work("列表", { provider.refresh() }) { message = it } }
    private val timer = Runnable { if (!busy && provider.connected()) fetchBarcode() }
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var layout: LinearLayout
    private lateinit var info: TextView
    private var graphic: RuyiParcels.Challenge? = null
    private var identity: Bitmap? = null
    private var enlarged: AlertDialog? = null
    private var phone = ""
    private var sentPhone: String? = null
    private var active = false
    private var busy = false
    private var message = ""
    private var stamp = 0L
    private var lastSms = 0L
    private var generation = 0
    private val events = ArrayDeque<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        title = "如意邻里"
        layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val gap = (18 * resources.displayMetrics.density).toInt()
            setPadding(gap, gap * 2, gap, gap)
        }
        setContentView(ScrollView(this).apply { addView(layout) })
    }
    override fun onResume() { super.onResume(); active = true; render(); schedule() }
    override fun onPause() {
        active = false
        generation++
        identity = null
        enlarged?.dismiss()
        enlarged = null
        handler.removeCallbacks(timer)
        handler.removeCallbacks(listTimer)
        listScheduled = false
        super.onPause()
    }
    override fun onDestroy() { executor.shutdown(); super.onDestroy() }
    private fun schedule() {
        handler.removeCallbacks(timer)
        val seconds = prefs.getInt("ruyi.identity.seconds", 0)
        if (active && seconds in setOf(60, 180) && provider.connected()) handler.postDelayed(timer, seconds * 1000L)
        if (!active || !provider.connected() || !prefs.getBoolean("ruyi.list.auto", false)) { handler.removeCallbacks(listTimer); listScheduled = false }
        else if (!listScheduled) scheduleList()
    }
    private fun button(title: String, action: () -> Unit) = Button(this).also {
        it.text = title
        it.setOnClickListener { if (!busy) action() }
        layout.addView(it)
    }
    private fun field(label: String, value: String, kind: Int) = EditText(this).also {
        it.hint = label; it.setSingleLine(true); it.inputType = kind; it.setText(value); it.isSaveEnabled = false
        if (android.os.Build.VERSION.SDK_INT >= 26) it.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        layout.addView(it)
    }
    private fun picture(bitmap: Bitmap, height: Int, zoom: Boolean = false) {
        val img = ImageView(this).apply {
            setImageBitmap(bitmap); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = if (zoom) "本人身份条码，点按放大" else "图形验证码"
        }
        layout.addView(img, -1, (height * resources.displayMetrics.density).toInt())
        if (zoom) img.setOnClickListener {
            val big = ImageView(this).apply { setImageBitmap(bitmap); adjustViewBounds = true; contentDescription = "本人身份条码" }
            enlarged = AlertDialog.Builder(this).setTitle("如意邻里身份码").setView(big).setPositiveButton("关闭", null).create()
            enlarged?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            enlarged?.show()
        }
    }
    private fun render() {
        layout.removeAllViews()
        button("返回校园取件") { finish() }
        layout.addView(TextView(this).apply { text = "如意邻里"; textSize = 26f })
        info = TextView(this).apply { text = message; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        layout.addView(info)
        if (provider.connected()) {
            identity?.let {
                picture(it, 125, true)
                layout.addView(TextView(this).apply { text = "获取于 " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(stamp)) + " · 平台未提供截止时间" })
            }
            button("刷新本人身份码") { fetchBarcode() }
            val seconds = prefs.getInt("ruyi.identity.seconds", 0)
            button("身份码自动刷新 · " + if (seconds == 0) "关闭" else "${seconds}秒") {
                AlertDialog.Builder(this).setTitle("停留在此页时刷新").setItems(arrayOf("关闭","每60秒","每180秒")) { _, index ->
                    prefs.edit().putInt("ruyi.identity.seconds", listOf(0,60,180)[index]).apply()
                    render(); schedule()
                }.show()
            }
            button("同步本人驿站及柜机包裹") { syncList() }
            val auto = prefs.getBoolean("ruyi.list.auto", false)
            button("本页每5分钟同步包裹 · " + if (auto) "开启" else "关闭") {
                prefs.edit().putBoolean("ruyi.list.auto", !auto).apply()
                render(); schedule()
            }
            button("退出并清除如意邻里数据") {
                AlertDialog.Builder(this).setTitle("清除此账号和包裹缓存？").setNegativeButton("取消", null).setPositiveButton("清除") { _, _ ->
                    work("退出", { provider.logout() }) { clearInput(); identity = null; message = "已清除本机账号。" }
                }.show()
            }
        } else {
            layout.addView(TextView(this).apply { text = "本人手机号通过如意邻里验证。身份码来自圆通账号服务，包裹由如意邻里驿站服务查询。验证码仅用于本次登录。" })
            val mobile = field("本人手机号", phone, android.text.InputType.TYPE_CLASS_PHONE)
            button(if (graphic == null) "获取图形验证码" else "更换图形验证码") {
                phone = mobile.text.toString().trim()
                work("图形码", { provider.challenge() }) { graphic = it; sentPhone = null; message = "" }
            }
            graphic?.let { challenge ->
                picture(challenge.bitmap, 64)
                val answer = field("图中字符", "", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
                button("发送短信验证码") {
                    phone = mobile.text.toString().trim()
                    val number = phone
                    val code = answer.text.toString().trim()
                    if (lastSms > 0 && android.os.SystemClock.elapsedRealtime() - lastSms < 60_000) {
                        info.text = "请稍后再发送。"
                    } else work("短信", { provider.sms(number, challenge.ticket, code) }) {
                        lastSms = android.os.SystemClock.elapsedRealtime(); sentPhone = number; message = "平台已确认短信请求。"
                    }
                }
            }
            sentPhone?.let { number ->
                val code = field("短信验证码", "", android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD)
                button("登录并查询本人包裹") {
                    if (mobile.text.toString().trim() != number) { info.text = "手机号已改，请重新获取验证码。"; return@button }
                    val value = code.text.toString().trim()
                    work("登录", { provider.login(number, value); provider.refresh() }) { clearInput(); message = it }
                }
            }
        }
        if (events.isNotEmpty()) button("导出脱敏诊断") {
            logExport.launch("parcel-diagnostics.txt")
        }
    }
    private val logExport = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) runCatching { contentResolver.openOutputStream(uri)?.use { it.write(events.joinToString("\n").toByteArray()) } }.onFailure { info.text = "导出失败。" }
    }
    private fun clearInput() { phone = ""; graphic = null; sentPhone = null }
    private fun fetchBarcode() {
        identity = null
        render()
        val started = generation
        work("身份码", { provider.identity() }) {
            if (active && started == generation) { identity = it; stamp = System.currentTimeMillis(); message = "" }
        }
    }
    private fun <T> work(label: String, run: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        info.text = "正在请求…"
        executor.execute {
            val result = runCatching(run)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                busy = false
                result.onSuccess(done).onFailure { message = (it as? RuyiParcels.Failure)?.message ?: "操作失败，请重试。" }
                if (events.size >= 50) events.removeFirst()
                events.addLast("$label " + if (result.isSuccess && !message.contains("：")) "操作完成" else "操作异常")
                if (active) { render(); schedule() }
            }
        }
    }
}
