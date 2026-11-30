package org.handancampus.app.life

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebStorageCompat
import org.handancampus.app.academic.SchoolSessionVault
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal class OfficialPickupRecords(context: Context, val provider: String) {
    init { require(provider in setOf("taobao","pinduoduo")) }
    private val vault = SchoolSessionVault(context.applicationContext, "parcel_page_$provider", "handan.parcel.page.$provider", 1_000_000)
    private fun load() = vault.restore()?.let(::JSONObject)
    fun rows(): List<JSONObject> = synchronized(lock) {
        val values = load()?.optJSONArray("records") ?: return@synchronized emptyList()
        (0 until values.length()).map(values::getJSONObject).filter { System.currentTimeMillis() - it.optLong("updatedAt") in 0..604_800_000L }
    }
    fun clear() = synchronized(lock) { vault.clear(); check(vault.restore() == null) }
    fun checkAccount(scope: String) = synchronized(lock) { if (load()?.optString("account")?.let { it != scope } == true) clear() }
    fun store(scope: String, batch: JSONArray) = synchronized(lock) {
        check(scope.matches(Regex("[a-f0-9]{64}")) && batch.length() in 1..100)
        checkAccount(scope)
        val now = System.currentTimeMillis()
        val rows = (0 until batch.length()).map { index ->
            val entry = batch.getJSONObject(index)
            val station = entry.getString("station")
            val code = entry.getString("code")
            require(station.length <= 120 && station.none(Char::isISOControl) && code.length in 2..24 &&
                code.matches(Regex("[A-Za-z0-9]+(?:[-—–－ ][A-Za-z0-9]+)*")) && code.any(Char::isDigit) && !code.matches(Regex("[0-9]{10,}")))
            JSONObject().put("id", "$provider/" + ParcelImport.digest("$scope/$station/$code")).put("source",provider)
                .put("sources",JSONArray().put(provider)).put("account",scope).put("trackingNumber","")
                .put("carrier","").put("station",station).put("pickupCode",code).put("state","ready").put("updatedAt",now)
        }
        val merged = ParcelImport.merge(rows().filter { now - it.optLong("updatedAt") in 0..604_800_000L }, rows)
        val raw = JSONObject().put("account",scope).put("records", JSONArray(merged)).toString()
        require(merged.size <= 300 && raw.length <= 1_000_000)
        vault.save(raw)
    }
    fun mark(row: JSONObject, taken: Boolean) = synchronized(lock) {
        val account = load() ?: error("账号已清除")
        require(account.getString("account") == row.getString("account"))
        val items = account.getJSONArray("records")
        (0 until items.length()).map(items::getJSONObject).single { it.getString("id") == row.getString("id") }.put("locallyTaken", taken)
        val raw = account.toString(); require(raw.length <= 1_000_000); vault.save(raw)
    }
    companion object { private val lock = Any() }
}

/** The official page handles authentication, challenges and dynamic codes itself. */
class ParcelOfficialPage : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var note: TextView
    private lateinit var host: LinearLayout
    private lateinit var provider: String
    private val records by lazy { OfficialPickupRecords(this,provider) }
    private var generation = 0
    private var active = false
    private var clearing = false
    private var awaitingAccount = false
    private val isTB get() = provider == "taobao"
    private val isSF get() = provider == "shunfeng"
    private val pending get() = if (isSF) "https://mcs-mimp-web.sf-express.com/origin/a/mimp-member-right/campusZoneId" else if (isTB) "https://pages-fast.m.taobao.com/wow/z/uniapp/1100333/last-mile-fe/m-end-school-tab/home" else "https://m.pinduoduo.net/mdkd/package?tab=ID_CODE"
    private val identity get() = if (isTB) "https://pages-fast.m.taobao.com/wow/z/uniapp/1011717/last-mile-fe/end-collect-platform/identity-code" else pending
    private val hosts get() = if (isSF) setOf("mcs-mimp-web.sf-express.com") else if (isTB) setOf("pages-fast.m.taobao.com","login.m.taobao.com","login.taobao.com","passport.taobao.com","m.taobao.com","h5.m.taobao.com") else setOf("m.pinduoduo.net","mobile.yangkeduo.com")
    private fun allowed(u: Uri) = u.scheme == "https" && u.host in hosts && u.userInfo == null && u.port in setOf(-1,443)
    private fun atPending() = web.url?.let { Uri.parse(it) }?.let { allowed(it) && it.host == Uri.parse(pending).host && it.encodedPath == Uri.parse(pending).encodedPath } == true
    private fun scope(): String? {
        val manager = WebViewCompat.getProfile(web).cookieManager
        val header = manager.getCookie(if (isTB) "https://m.taobao.com/" else "https://m.pinduoduo.net/") ?: return null
        val name = if (isTB) "unb" else "pdd_user_id"
        val ids = header.split(';').map(String::trim).filter { it.substringBefore('=') == name }.map { it.substringAfter('=') }.distinct()
        val id = ids.singleOrNull()?.takeIf { it.matches(Regex("[0-9]{1,30}")) } ?: return null
        return ParcelImport.digest("$provider:$id")
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        provider = intent.getStringExtra("provider").orEmpty()
        if (provider !in setOf("taobao","pinduoduo","shunfeng")) { finish(); return }
        host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        setContentView(host)
        val tools = LinearLayout(this)
        fun action(row: LinearLayout, title: String, click: () -> Unit) {
            row.addView(Button(this).apply { text = title; setOnClickListener { if (!clearing) click() } }, LinearLayout.LayoutParams(0,-2,1f))
        }
        action(tools,"返回") { finish() }
        note = TextView(this)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) || !WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            host.addView(tools); host.addView(note); note.text = "系统 WebView 不支持账号隔离，请在官方页面查看。"
            action(tools,"打开官方页") { runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(identity))) } }
            return
        }
        web = WebView(this)
        WebViewCompat.setProfile(web, "parcel_official_" + provider)
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW; setSupportMultipleWindows(false)
            setSupportZoom(true); builtInZoomControls = true; displayZoomControls = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            @Suppress("DEPRECATION")
            saveFormData = false
        }
        if (Build.VERSION.SDK_INT >= 26) web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        web.setDownloadListener { _, _, _, _, _ -> note.text = "请在平台官方 App 中下载。" }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return request.url.scheme !in setOf("https","about")
                return (!allowed(request.url)).also { if (it) note.text = "此跳转需在平台官方 App 完成。" }
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                generation++
                val uri = url?.let(Uri::parse)
                if (uri == null || !allowed(uri)) { view.stopLoading(); return }
                if (!isSF && (uri.host?.contains("login") == true || uri.path.orEmpty().contains("login",true))) {
                    awaitingAccount = true
                    runCatching { records.clear() }
                }
            }
            override fun onPageFinished(view: WebView, url: String?) {
                if (!active || clearing) return
                if (!isSF && atPending()) {
                    val account = scope()
                    runCatching {
                        if (account != null) { records.checkAccount(account); awaitingAccount = false }
                        else if (awaitingAccount) records.clear()
                    }.onFailure { note.text = "账号记录读取失败，请重新登录。" }
                }
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) note.text = "官方页面加载失败，请重试。"
            }
        }
        if (!isSF) action(tools,"待取页") { web.loadUrl(pending) }
        action(tools,"身份码") { web.loadUrl(identity) }
        action(tools,"刷新") { web.reload() }
        host.addView(tools); host.addView(note)
        host.addView(web, LinearLayout.LayoutParams(-1,0,1f))
        val actions = LinearLayout(this)
        if (!isSF) action(actions,"读取当前待取页") { readVisible() }
        action(actions,"退出并清除") { confirmClear() }
        host.addView(actions)
        note.text = if (isSF) "身份码由顺丰官方页面签发。若提示在微信打开，请使用顺丰官方入口。" else "请在平台官方页登录，打开待取列表后读取。"
        web.loadUrl(pending)
    }
    private fun readVisible() {
        if (!atPending()) { note.text = "请先打开官方待取页。"; return }
        val account = scope()
        if (account == null) { note.text = "当前账号尚未确认，请在官方页完成登录。"; return }
        records.checkAccount(account)
        val version = generation
        val reader = assets.open("parcel-visible.js").bufferedReader().use { it.readText() }
        web.evaluateJavascript("(function(requestedProvider){\n" + reader + "\n})(" + JSONObject.quote(provider) + ")") { raw ->
            if (!active || clearing || version != generation || !atPending() || account != scope()) return@evaluateJavascript
            runCatching {
                require(raw.length <= 64000)
                val batch = JSONObject(JSONTokener(raw).nextValue() as String)
                require(batch.optString("provider") == provider && batch.optInt("version") == 1)
                when (batch.optString("phase")) {
                    "partial" -> {
                        val items = batch.getJSONArray("items")
                        val box = AlertDialog.Builder(this).setTitle("保存当前页的 ${items.length()} 条取件码？")
                            .setMessage("仅保存页面已显示的码和驿站。本页未提供完整运单号，记录按驿站及取件码区分。")
                            .setNegativeButton("取消",null).setPositiveButton("保存到本机") { _, _ ->
                                if (active && !clearing && version == generation && atPending() && account == scope()) {
                                    runCatching { records.store(account, items) }.onSuccess { note.text = "已保存本页取件码。" }.onFailure { note.text = "保存失败，请重试。" }
                                }
                            }.create()
                        box.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); box.show()
                    }
                    "empty" -> note.text = "官方当前页显示暂无待取。历史记录保留。"
                    "login" -> { records.clear(); note.text = "请在官方页完成登录。" }
                    "verify" -> note.text = "请自行完成平台验证，再读取当前页。"
                    else -> note.text = "当前页未识别到取件码，请查看官方页面。"
                }
            }.onFailure { note.text = "官方页面数据格式已变化，请在原页面查看。" }
        }
    }
    private fun confirmClear() {
        AlertDialog.Builder(this).setTitle("退出并清除本平台的本机账号和取件记录？").setNegativeButton("取消",null)
            .setPositiveButton("清除") { _, _ ->
                clearing = true; generation++; web.stopLoading()
                web.visibility = View.INVISIBLE; note.text = "正在清除本平台数据…"
                runCatching {
                    if (!isSF) records.clear()
                    val profile = WebViewCompat.getProfile(web)
                    host.removeView(web); web.destroy()
                    WebStorageCompat.deleteBrowsingData(profile.webStorage) { finish() }
                }.onFailure { note.text = "清除失败，请关闭页面后重试。"; clearing = false }
            }.show()
    }
    override fun onResume() { super.onResume(); active = true }
    override fun onPause() { active = false; generation++; super.onPause() }
    override fun onDestroy() {
        if (::web.isInitialized && web.parent === host) { host.removeView(web); web.destroy() }
        super.onDestroy()
    }
}
