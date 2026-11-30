package org.handancampus.app.life

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.handancampus.app.BuildConfig
import org.handancampus.app.R
import org.handancampus.app.academic.SchoolSessionVault
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class ParcelDirectoryActivity : AppCompatActivity() {
    private lateinit var refreshLayout: SwipeRefreshLayout
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val poll = Runnable { perform { poll() } }
    private var active = false
    private var busy = false
    private var settings = false
    private var captureLocked = false
    private var latest = JSONObject()
    private var shortcutMessage: String? = null
    private var compatibilityProvider: String? = null
    private var mainScroll = 0

    private val imports by lazy { ParcelLocalStore(this) }
    private var pageRows = emptyList<JSONObject>()
    private val ruyi by lazy { RuyiParcels(this) }
    private var ruyiRows = emptyList<JSONObject>()
    private var ruyiRefreshing = false
    private var ruyiNotice: String? = null
    private val waybills by lazy { ParcelWaybill(this) }
    private var tracked = emptyList<JSONObject>()
    private var selectedStation: String? = null
    private var selectedSource: String? = null
    private var lookupBusy = false
    private var localRows = emptyList<JSONObject>()
    private var category = "ready"
    private var visibleCount = 20
    private var importRunning = false
    private var importSerial = 0
    private val imagePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readImage(uri)
    }
    private val categories = linkedMapOf("ready" to "待取件", "in_transit" to "运输中", "picked_up" to "已完成", "unknown" to "待核对")

    private fun loadImports() {
        queue.execute {
            val result = runCatching { imports.read() }
            val onlineRows = runCatching { waybills.rows() }
            val pages = listOf("taobao","pinduoduo").flatMap { runCatching { OfficialPickupRecords(this,it).rows() }.getOrDefault(emptyList()) }
            val ruyiResult = runCatching { ruyi.rows() }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                pageRows = pages
                ruyiRows = ruyiResult.getOrDefault(emptyList())
                onlineRows.onSuccess { tracked = it }.onFailure { tracked = emptyList(); shortcutMessage = "快递100记录读取失败。" }
                result.onSuccess { localRows = it }.onFailure { shortcutMessage = "本机记录读取失败，请重试。" }
                render()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShare(intent)
    }

    private fun receiveShare(input: Intent) {
        if (input.action != Intent.ACTION_SEND) return
        when {
            input.type == "text/plain" -> reviewText((input.extras?.get(Intent.EXTRA_TEXT) as? CharSequence)?.toString().orEmpty(), "text")
            input.type?.startsWith("image/") == true -> {
                @Suppress("DEPRECATION")
                val uri = input.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: input.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                if (uri == null) dialog("图片无法读取", "请从取件设置中选择原图。") else readImage(uri)
            }
        }
        setIntent(Intent())
    }

    private fun readImage(uri: Uri) {
        if (importRunning) return
        importRunning = true
        val serial = ++importSerial
        render()
        val timeout = Runnable {
            if (importRunning && importSerial == serial && !isDestroyed && !isFinishing) {
                importSerial++
                importRunning = false
                render()
                dialog("识别超时", "请裁剪到包裹区域后重试。")
            }
        }
        handler.postDelayed(timeout, 45000)
        imageQueue.execute {
            val result = runCatching { ParcelImageReader.read(applicationContext, uri) }
            runOnUiThread {
                handler.removeCallbacks(timeout)
                if (isFinishing || isDestroyed || serial != importSerial) return@runOnUiThread
                importRunning = false
                render()
                result.onSuccess { (value, fingerprint) -> reviewText(value, "image", fingerprint) }
                    .onFailure { dialog("图片无法识别", "请选取清晰的原图，图片大小须在 16 MB 以内。") }
            }
        }
    }

    private fun pasteImport() {
        val field = android.widget.EditText(this).apply {
            hint = "粘贴本人包裹的物流或取件文本"
            minLines = 3
            filters = arrayOf(android.text.InputFilter.LengthFilter(ParcelImport.maxText))
            if (android.os.Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        AlertDialog.Builder(this).setTitle("导入物流文本").setView(field)
            .setNegativeButton("取消", null).setPositiveButton("识别") { _, _ -> reviewText(field.text.toString(), "text") }.show()
    }

    private fun reviewText(value: String, source: String, fingerprint: String? = null) {
        val rows = runCatching {
            ParcelImport.parse(value, source, System.currentTimeMillis(), fingerprint ?: ParcelImport.digest(value))
        }.getOrElse { dialog("内容过多", "请分批分享，每批最多 100 个包裹。"); return }
        if (rows.isEmpty()) {
            dialog("未识别到包裹", "请选择包含取件码或快递单号的包裹详情；可放大或裁剪原图再试。")
            return
        }
        val labels = rows.map { item -> listOf(item.optString("carrier"), item.optString("station"),
            item.optString("pickupCode").ifBlank { "未提供取件码" },
            item.optString("trackingNumber").ifBlank { "未提供运单号" }).filter(String::isNotBlank).joinToString("  ·  ") }.toTypedArray()
        val checked = BooleanArray(rows.size)
        val confirm = AlertDialog.Builder(this).setTitle("核对并选择本人包裹")
            .setMultiChoiceItems(labels, checked) { _, i, on -> checked[i] = on }
            .setNegativeButton("取消", null).setPositiveButton("保存所选", null).create()
        confirm.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        confirm.setOnShowListener {
            confirm.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val selection = rows.filterIndexed { i, _ -> checked[i] }
                if (selection.isEmpty()) {
                    android.widget.Toast.makeText(this, "请先核对并勾选包裹", android.widget.Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                confirm.dismiss()
                val existingIds = localRows.map { it.optString("id") }.toSet()
                val ambiguous = selection.filter { it.optString("id") in existingIds &&
                    !it.optString("trackingNumber").matches(Regex("[A-Z0-9]{8,32}")) }
                if (ambiguous.isEmpty()) saveSelection(selection)
                else AlertDialog.Builder(this).setTitle("相同内容已导入")
                    .setMessage("其中 ${ambiguous.size} 条缺少完整运单号。请确认是重复导入，还是同码的另一件包裹。")
                    .setNeutralButton("取消", null)
                    .setNegativeButton("同一件") { _, _ -> saveSelection(selection) }
                    .setPositiveButton("另存为新件") { _, _ ->
                        ambiguous.forEach { it.put("id", java.util.UUID.randomUUID().toString()) }
                        saveSelection(selection)
                    }.show()
            }
        }
        confirm.show()
    }

    private fun saveSelection(selection: List<JSONObject>) {
        queue.execute {
            val saved = runCatching { imports.add(selection) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                saved.onSuccess {
                    localRows = it
                    category = selection.first().getString("state")
                    settings = false
                    shortcutMessage = "已保存所选记录，相同完整运单会合并。"
                    render(false)
                }.onFailure { dialog("保存失败", "请检查设备存储或减少导入条数后重试。") }
            }
        }
    }

    private val state get() = latest.optString("state")
    private val connected get() = latest.optBoolean("connected")
    private val hasPending get() = latest.has("userCode")
    private val snapshot get() = latest.optJSONArray("items")?.takeUnless { state in hiddenSnapshotStates }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = savedInstanceState?.getBoolean("settings") ?: false
        mainScroll = savedInstanceState?.getInt("mainScroll") ?: 0
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        window.statusBarColor = backgroundColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = backgroundColor
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        WindowCompat.setDecorFitsSystemWindows(window, android.os.Build.VERSION.SDK_INT < 35)

        val root = FrameLayout(this).apply { setBackgroundColor(backgroundColor) }
        content = column().apply {
            setPadding(dp(10), 0, dp(10), dp(18))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content, FrameLayout.LayoutParams(-1, -2))
        }
        refreshLayout = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(blue)
            setOnRefreshListener { refresh() }
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(refreshLayout, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            if (android.os.Build.VERSION.SDK_INT >= 35) {
                root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }
        ViewCompat.requestApplyInsets(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        category = savedInstanceState?.getString("category") ?: "ready"
        render()
        if (savedInstanceState == null) receiveShare(intent)
        if (!settings) scroll.post { scroll.scrollTo(0, mainScroll) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("category", category)
        outState.putBoolean("settings", settings)
        outState.putInt("mainScroll", if (settings) mainScroll else scroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        active = true
        loadImports()
        if (providerConfigured()) perform { if (hasPending) poll() else refresh(false) }
    }

    override fun onPause() {
        active = false
        handler.removeCallbacks(poll)
        super.onPause()
    }

    private fun back() {
        if (settings) showSettings(false) else finish()
    }

    private fun showSettings(show: Boolean) {
        if (show == settings) return
        if (show) mainScroll = scroll.scrollY
        settings = show
        render(keepScroll = false)
        if (!show) scroll.post { scroll.scrollTo(0, mainScroll) }
    }

    private fun addHeader() {
        val header = androidx.appcompat.widget.Toolbar(this).apply {
            minimumHeight = dp(58)
            contentInsetStartWithNavigation = 0
            setContentInsetsRelative(dp(2), dp(2))
            setNavigationIcon(R.drawable.parcel_arrow_back)
            navigationContentDescription = "返回"
            setNavigationOnClickListener { back() }
        }
        val heading = text(if (settings) "取件设置" else "校园取件", 25, ink)
        ViewCompat.setAccessibilityHeading(heading, true)
        header.addView(heading, androidx.appcompat.widget.Toolbar.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
        if (!settings) {
            val settingAction = header.menu.add("设置").apply {
                setIcon(R.drawable.parcel_settings)
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener { showSettings(true); true }
            }
            androidx.core.view.MenuItemCompat.setContentDescription(settingAction, "设置")
        }
        header.addTo(content)
        refreshLayout.isEnabled = !settings
    }

    private fun refresh() {
        if (settings) {
            refreshLayout.isRefreshing = false
            return
        }
        if (!ruyiRefreshing && ruyi.connected()) {
            ruyiRefreshing = true
            ruyiQueue.execute {
                val result = runCatching { ruyi.refresh() }
                runOnUiThread {
                    ruyiRefreshing = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    ruyiNotice = result.getOrElse { (it as? RuyiParcels.Failure)?.message ?: "如意邻里同步失败。" }
                    refreshLayout.isRefreshing = false
                    loadImports()
                }
            }
        }
        if (!providerConfigured()) {
            if (ruyiRefreshing) return
            loadImports()
            shortcutMessage = "已重新读取本机记录。新进度可从官方 App 分享导入。"
            refreshLayout.isRefreshing = false
            return
        }
        perform { if (hasPending) poll() else refresh(true) }
        if (!busy) refreshLayout.isRefreshing = false
    }

    private fun perform(operation: ParcelDirectory.() -> JSONObject) {
        if (!active || busy) return
        busy = true
        handler.removeCallbacks(poll)
        render()
        queue.execute {
            val result = runCatching {
                directory()?.operation() ?: JSONObject().put("state", "unconfigured")
            }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                latest = result ?: JSONObject(latest.toString()).put("state", "unavailable")
                busy = false
                refreshLayout.isRefreshing = false
                render()
                if (active && hasPending) handler.postDelayed(poll, 5000)
            }
        }
    }

    private fun directory(): ParcelDirectory? {
        engine?.let { return it }
        if (!BuildConfig.DEBUG || !BuildConfig.PARCEL_PILOT) return null
        val origin = ParcelDirectory.approvedOrigin(BuildConfig.PARCEL_DIRECTORY_ORIGIN) ?: return null
        val client = BuildConfig.PARCEL_DIRECTORY_CLIENT.takeIf(String::isNotBlank) ?: return null
        val vault = SchoolSessionVault(applicationContext, "parcel_directory_v1", "handan.parcel.directory.v1", 3_050_000)
        return ParcelDirectory(origin, client, {
            vault.restore()?.let {
                val stored = JSONObject(it)
                if (stored.optString("origin") == origin.toString() && stored.optString("client") == client) stored.getString("value")
                else { vault.clear(); null }
            }
        }, { vault.save(JSONObject().put("origin", origin.toString()).put("client", client).put("value", it).toString()) },
            vault::clear).also { engine = it }
    }

    private fun openProviderPage(uri: ParcelDirectory.() -> URI?, missing: String) {
        perform {
            val verified = uri()
            runOnUiThread {
                if (!active || isFinishing) return@runOnUiThread
                if (verified == null) dialog("暂时无法打开", missing)
                else runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(verified.toString())).addCategory(Intent.CATEGORY_BROWSABLE))
                }.onFailure { dialog("暂时无法打开", "请检查手机浏览器后重试。") }
            }
            state()
        }
    }

    private fun render(keepScroll: Boolean = true) {
        val offset = if (keepScroll) scroll.scrollY else 0
        val privateData = (!settings && (snapshot != null || localRows.isNotEmpty() || tracked.isNotEmpty() || ruyiRows.isNotEmpty() || pageRows.isNotEmpty())) || settings && hasPending
        if (privateData != captureLocked) {
            if (privateData) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            captureLocked = privateData
        }
        content.removeAllViews()
        addHeader()
        if (settings) renderSettings() else renderMain()
        scroll.post { scroll.scrollTo(0, offset) }
    }

    private fun renderMain() {
        val online = snapshot
        val base = if (online == null || online.length() == 0) localRows else {
            // Only the current grant's visible snapshot participates. Nothing from it is copied to the import vault.
            val granted = (0 until online.length()).map { index ->
                val row = JSONObject(online.getJSONObject(index).toString())
                val brand = row.optString("carrier")
                row.put("carrier", carriers[brand] ?: brand)
                row.put("id", "grant/" + brand + "/" + row.optString("trackingNumber"))
                row.put("account", "local")
                if (!row.has("state")) row.put("state", "ready")
                if (!row.has("sources")) row.put("sources", JSONArray(listOf(row.optString("source", "directory"))))
                row
            }
            ParcelImport.merge(localRows, granted)
        }
        val items = ParcelVisible.join(base + tracked + ruyiRows + pageRows, carriers)
        val stations = items.map { it.optString("station") }.filter { it.isNotBlank() }.distinct().sorted()
        fun sources(item: JSONObject): List<String> {
            val values = item.optJSONArray("sources") ?: return listOf(item.optString("source"))
            return (0 until values.length()).map(values::getString)
        }
        val availableSources = items.flatMap(::sources).filter(String::isNotBlank).distinct().sorted()
        if (stations.none { it == selectedStation }) selectedStation = null
        if (availableSources.none { it == selectedSource }) selectedSource = null
        val parcels = JSONArray(items.filter {
            visibleState(it) == category && (selectedStation == null || it.optString("station") == selectedStation) &&
                (selectedSource == null || sources(it).any { source -> source == selectedSource })
        })
        val pending = items.count { visibleState(it) == "ready" }
        val overview = column().apply {
            background = rounded(overviewColor, 18)
            setPadding(dp(18), dp(17), dp(18), dp(17))
            minimumHeight = dp(140)
        }
        text("邯郸学院菜鸟驿站", 16, muted).addTo(overview)
        val summary = if (items.isNotEmpty() || online != null) {
            row().apply {
                gravity = Gravity.BOTTOM
                addView(text(pending.toString(), 36, blue, bold = true))
                addView(text(if (items.any { visibleState(it) == "ready" && it.optString("trackingNumber").isBlank() }) "条待取记录" else "件快递待领取", 19, blue), LinearLayout.LayoutParams(-2, -2).apply {
                    marginStart = dp(9)
                    bottomMargin = dp(4)
                })
            }
        } else text(if (busy) "正在同步" else "还没有本机包裹", 25, blue, bold = true)
        summary.addTo(overview, gap = 12)
        val phone = latest.optString("maskedPhone").takeIf(String::isNotBlank)
        val status = text(listOfNotNull(phone?.let { "手机号 $it" }, if (importRunning) "正在本机识别图片" else if (providerConfigured()) syncLabel() else localRows.firstOrNull()?.let { "上次导入 " + dateLabel(it.optLong("updatedAt")) } ?: "可导入本人包裹截图或文本").joinToString(" · "), 14, overviewDetail)
        status.addTo(overview, gap = 12)
        ViewCompat.setAccessibilityLiveRegion(status, View.ACCESSIBILITY_LIVE_REGION_POLITE)
        overview.addTo(content)

        if (items.isNotEmpty()) {
            val tabs = row()
            categories.filter { (key, _) -> key != "unknown" || items.any { it.optString("state") == key } }.forEach { (key, label) ->
                tabs.addView(action(label, if (key == category) blue else muted, if (key == category) overviewColor else Color.WHITE) {
                    category = key
                    visibleCount = 20
                    render()
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            tabs.addTo(content, gap = 12)
            if (stations.isNotEmpty() || availableSources.isNotEmpty()) {
                val filters = row()
                fun choose(title: String, options: List<String>, names: List<String>, select: (String?) -> Unit) {
                    AlertDialog.Builder(this).setTitle(title).setItems((listOf("全部") + names).toTypedArray()) { _, index ->
                        select(options.getOrNull(index - 1)); visibleCount = 20; render()
                    }.show()
                }
                if (availableSources.isNotEmpty()) filters.addView(action(selectedSource?.let(::sourceName) ?: "全部来源", blue, Color.WHITE) {
                    choose("选择来源", availableSources, availableSources.map(::sourceName)) { selectedSource = it }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (stations.isNotEmpty()) filters.addView(action(selectedStation ?: "全部驿站", blue, Color.WHITE) {
                    choose("选择驿站", stations, stations) { selectedStation = it }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                filters.addTo(content, gap = 6)
            }
        }
        if (online != null && state !in setOf("ready", "empty") && !busy) text(syncLabel(), 14, muted).addTo(content, gap = 10)
        if (parcels.length() > 0) addParcels(parcels) else {
            val card = whiteCard()
            val title = when {
                state in authorizationErrors -> "授权已失效"
                state == "empty" && online != null -> "暂无待取快递"
                items.isEmpty() -> "导入你的第一个包裹"
                else -> "暂无“${categories[category]}”记录"
            }
            text(title, 17, ink, true).addTo(card)
            text(if (providerConfigured()) syncLabel() else "从官方快递详情分享截图或文本，核对后即可在本机查看。", 14, muted).addTo(card, gap = 7)
            action("导入包裹", blue, overviewColor) { showSettings(true) }.addTo(card, gap = 10)
            card.addTo(content, gap = 14)
        }
        action(if (lookupBusy) "正在查询…" else "按运单号查询", blue, Color.WHITE) { showLookup() }
            .apply { isEnabled = !lookupBusy }.addTo(content, gap = 12)
        ruyiNotice?.let { text(it, 14, muted).addTo(content, gap = 8) }
        val links = row().apply {
            addView(shortcut("淘宝出库码", "taobao", orange, paleOrange), LinearLayout.LayoutParams(0, -2, 1f))
            addView(shortcut("拼多多出库码", "pinduoduo", red, paleRed), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(9) })
        }
        links.addTo(content, gap = 14)
        val browsers = row()
        for ((platform, title) in mapOf("taobao" to "读取淘宝待取页", "pinduoduo" to "读取拼多多待取页")) {
            browsers.addView(action(title, blue, Color.WHITE) {
                startActivity(Intent(this, ParcelOfficialPage::class.java).putExtra("provider", platform))
            }, LinearLayout.LayoutParams(0,-2,1f))
        }
        browsers.addTo(content, gap = 8)
        action("如意邻里 · 账号和身份码", blue, Color.WHITE) { startActivity(Intent(this, RuyiAccountActivity::class.java)) }.addTo(content, gap = 8)
        action("顺丰 · 官方校园身份码", blue, Color.WHITE) {
            startActivity(Intent(this, ParcelOfficialPage::class.java).putExtra("provider", "shunfeng"))
        }.addTo(content, gap = 8)
        shortcutMessage?.let {
            val message = text(it, 14, muted)
            ViewCompat.setAccessibilityLiveRegion(message, View.ACCESSIBILITY_LIVE_REGION_POLITE)
            message.addTo(content, gap = 10)
        }
        compatibilityProvider?.let { provider ->
            action("使用系统兼容方式打开", blue, overviewColor) { launchShortcut(provider, system = true) }.addTo(content, gap = 8)
        }
    }

    private fun addParcels(parcels: JSONArray) {
        for (index in 0 until minOf(visibleCount, parcels.length())) {
            val item = parcels.getJSONObject(index)
            val card = whiteCard().apply { minimumHeight = dp(94) }
            val heading = row().apply { gravity = Gravity.TOP }
            val carrier = item.getString("carrier")
            heading.addView(text(carriers[carrier] ?: carrier.ifBlank { "快递公司未提供" }, 16, muted),
                LinearLayout.LayoutParams(0, -2, 1f))
            val arrival = item.optLong("arrivedAt").takeIf { it > 0 }?.let(::dateLabel) ?: item.optString("arrivalText").ifBlank { "入库时间未提供" }
            heading.addView(text(arrival, 16, muted).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            heading.addTo(card)

            val code = item.optString("pickupCode").takeIf(String::isNotBlank)
            val controls = row().apply { gravity = Gravity.CENTER_VERTICAL }
            controls.addView(text(code ?: if (item.optBoolean("codeConflict")) "来源取件码不一致，请在官方平台核对" else "取件码暂未提供", if (code == null) 15 else 34, ink, bold = code != null).apply {
                if (code != null) {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 3
                    ViewCompat.setAccessibilityHeading(this, true)
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (code != null) {
                controls.addView(action("放大", blue, Color.WHITE) {
                    privateDialog("取件码", text(code, 44, ink, true).apply { gravity = Gravity.CENTER })
                }, LinearLayout.LayoutParams(-2, -2))
                controls.addView(action("复制", muted, Color.WHITE, stroke = border) {
                    copy("取件码", code, sensitive = true)
                }, LinearLayout.LayoutParams(dp(65), -2).apply { marginStart = dp(9) })
            }
            controls.addTo(card, gap = 3)
            card.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            text("运单号  " + item.optString("trackingNumber").ifBlank { "未提供" }, 14, muted).addTo(card, gap = 8)
            card.isFocusable = true
            card.setOnClickListener {
                val trace = item.optJSONArray("trace")
                val nodes = (0 until (trace?.length() ?: 0)).map { trace!!.getString(it) }
                val detail = listOf("快递公司  " + carrier.ifBlank { "未提供" }, "状态  " + (if (item.optBoolean("locallyTaken")) "本机已取" else categories[visibleState(item)] ?: "待核对"),
                    "单号  " + item.optString("trackingNumber").ifBlank { "未提供" }, "取件码  " + (code ?: "未提供"),
                    "驿站  " + item.optString("station").ifBlank { "未提供" },
                    "地址  " + item.optString("address").ifBlank { "未提供" }, "入库  $arrival",
                    "上次更新  " + item.optLong("updatedAt").takeIf { it > 0 }?.let(::dateLabel).orEmpty(),
                    *listOfNotNull(item.optLong("traceAt").takeIf { it > 0 }?.let { "轨迹查询  " + dateLabel(it) },
                        item.optLong("codeAt").takeIf { it > 0 }?.let { "取件码查询  " + dateLabel(it) },
                        item.optString("providerStatus").takeIf(String::isNotBlank)).toTypedArray(),
                    "来源  " + (item.optJSONArray("sources") ?: JSONArray(listOf(item.optString("source")))).let { a ->
                        (0 until a.length()).map { index -> sourceName(a.optString(index)) }.distinct().joinToString("、")
                    },
                    "物流轨迹", nodes.joinToString("\n").ifBlank { "来源未提供轨迹" }).joinToString("\n")
                val details = AlertDialog.Builder(this).setTitle("包裹详情").setMessage(detail).setPositiveButton("关闭", null)
                val owner = item.optJSONObject("actionRecord") ?: item
                if (owner.optString("source") in setOf("kuaidi100","ryll","taobao","pinduoduo") || localRows.any { it.optString("id") == owner.optString("id") }) {
                    val taken = item.optBoolean("locallyTaken")
                    details.setNeutralButton(if (taken) "撤销本机已取" else "标记本机已取") { _, _ ->
                        queue.execute {
                            val result = runCatching {
                                if (owner.optString("source") == "kuaidi100") waybills.mark(owner, !taken)
                                else if (owner.optString("source") == "ryll") ruyi.mark(owner, !taken)
                                else if (owner.optString("source") in setOf("taobao","pinduoduo")) OfficialPickupRecords(this,owner.getString("source")).mark(owner, !taken)
                                else imports.mark(owner.getString("id"), !taken)
                            }
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    result.onFailure { dialog("修改失败", "请重试。") }
                                    loadImports()
                                }
                            }
                        }
                    }
                }
                val ruyiRecord = ruyiRows.firstOrNull { it.optString("trackingNumber") == item.optString("trackingNumber") &&
                    (owner.optString("source") == "ryll" || item.optJSONArray("sources")?.let { a -> (0 until a.length()).any { a.optString(it) == "ryll" } } == true) }
                if (ruyiRecord != null) details.setNegativeButton("查询如意邻里详情") { _, _ ->
                    ruyiQueue.execute {
                        val reply = runCatching { ruyi.details(ruyiRecord) }
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                ruyiNotice = reply.fold({ "详情已更新，点开包裹查看。" }, { (it as? RuyiParcels.Failure)?.message ?: "详情查询失败。" })
                                loadImports()
                            }
                        }
                    }
                }
                details.show()
            }
            card.addTo(content, gap = 14)
        }
        if (visibleCount < parcels.length()) action("显示更多包裹", blue, Color.WHITE) {
            visibleCount += 20
            render()
        }.addTo(content, gap = 12)
    }

    private fun renderSettings() {
        val local = whiteCard()
        text("导入本人包裹", 17, ink, true).addTo(local)
        text(if (importRunning) "正在本机识别图片" else "图片由手机离线识别。请在保存前核对单号与取件码。", 14, muted).addTo(local, gap = 6)
        action("选择物流截图", blue, overviewColor) { imagePicker.launch(arrayOf("image/*")) }.apply { isEnabled = !importRunning }.addTo(local, gap = 10)
        action("粘贴物流文本", blue, backgroundColor) { pasteImport() }.addTo(local, gap = 8)
        if (localRows.isNotEmpty()) action("清除本机导入记录", red, paleRed) {
            AlertDialog.Builder(this).setTitle("清除全部本机导入记录？").setNegativeButton("取消", null)
                .setPositiveButton("清除") { _, _ -> queue.execute { imports.clear(); loadImports() } }.show()
        }.addTo(local, gap = 8)
        local.addTo(content)
        action("快递100查询账号", blue, Color.WHITE) { configureLookup() }.addTo(content, gap = 12)
        if (!providerConfigured()) {
            text("如意邻里可单独授权。淘宝菜鸟、拼多多和顺丰可在官方入口查看身份码。", 14, muted).addTo(content, gap = 14)
            return
        }
        val account = whiteCard()
        text("账号授权", 17, ink, bold = true).addTo(account)
        text(when {
            state == "unconfigured" -> "未配置取件服务"
            hasPending -> "等待服务商确认授权"
            connected -> "已授权"
            state in authorizationErrors -> "授权失效"
            else -> "未授权"
        }, 14, muted).addTo(account, gap = 6)
        when {
            hasPending -> {
                text(latest.getString("userCode"), 24, ink, bold = true).addTo(account, gap = 8)
                action("打开授权网页", blue, overviewColor) {
                    openProviderPage(ParcelDirectory::verificationUri, "本次授权已过期，请重新发起。")
                }.apply { isEnabled = !busy }.addTo(account, gap = 8)
                action("取消授权", muted, backgroundColor) { perform { disconnect() } }
                    .apply { isEnabled = !busy }.addTo(account, gap = 8)
            }
            connected -> action("断开授权", red, paleRed) {
                AlertDialog.Builder(this).setTitle("断开授权？").setMessage("会清除这台手机上的授权和取件缓存。")
                    .setNegativeButton("取消", null).setPositiveButton("断开") { _, _ -> perform { disconnect() } }.show()
            }.apply { isEnabled = !busy }.addTo(account, gap = 10)
            else -> action(if (state in authorizationErrors) "重新授权" else "授权查询包裹", blue, overviewColor) {
                perform { begin() }
            }.apply { isEnabled = !busy && state.isNotEmpty() }.addTo(account, gap = 10)
        }
        account.addTo(content)

        if (latest.optBoolean("canManagePhone")) {
            val phone = whiteCard()
            text("手机号绑定", 17, ink, bold = true).addTo(phone)
            text(latest.optString("maskedPhone"), 14, muted).addTo(phone, gap = 6)
            action("管理绑定手机号", blue, overviewColor) {
                openProviderPage(ParcelDirectory::phoneManagementUri, "手机号管理入口已过期，请刷新。")
            }.apply { isEnabled = !busy }.addTo(phone, gap = 10)
            phone.addTo(content, gap = 12)
        }

        val sync = whiteCard()
        text("同步状态", 17, ink, bold = true).addTo(sync)
        text(syncLabel(), 14, muted).addTo(sync, gap = 6)
        val last = latest.optLong("updatedAt").takeIf { it > 0 }
        text(last?.let { "最近成功同步  ${dateLabel(it)}" } ?: "尚无成功同步记录", 14, muted).addTo(sync, gap = 4)
        action("检查同步", blue, overviewColor) {
            if (state == "unconfigured") dialog("同步不可用", "取件服务尚未配置。")
            else if (hasPending) perform { poll() }
            else if (!connected) dialog("同步不可用", "请先完成账号授权。")
            else perform { refresh(true) }
        }.apply { isEnabled = !busy }.addTo(sync, gap = 10)
        sync.addTo(content, gap = 12)

        val diagnostics = whiteCard()
        text("脱敏诊断", 17, ink, bold = true).addTo(diagnostics)
        text("包含版本、连接和同步状态。", 14, muted).addTo(diagnostics, gap = 6)
        action("查看诊断", blue, overviewColor) {
            val report = listOf(
                "版本  ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                "Android  ${android.os.Build.VERSION.SDK_INT}",
                "数据源  " + if (providerConfigured()) "已配置" else "未配置",
                "账号  " + if (connected) "已授权" else "未授权",
                "状态  " + state.ifBlank { "initializing" },
                "成功同步记录  " + if (latest.has("updatedAt")) "有" else "无",
            ).joinToString("\n")
            AlertDialog.Builder(this).setTitle("脱敏诊断").setMessage(report)
                .setNegativeButton("关闭", null).setPositiveButton("复制诊断") { _, _ -> copy("取件诊断", report) }.show()
        }.addTo(diagnostics, gap = 10)
        diagnostics.addTo(content, gap = 12)
    }

    private fun visibleState(item: JSONObject) = if (item.optBoolean("locallyTaken")) "picked_up" else item.optString("state", "ready")
    private fun sourceName(source: String) = when (source) {
        "image" -> "本人分享的图片"
        "text" -> "本人提供的文本"
        "kuaidi100" -> "快递100"
        "taobao", "cainiao" -> "淘宝菜鸟"
        "pdd", "pinduoduo" -> "拼多多"
        "jd" -> "京东"
        "sf" -> "顺丰"
        "ryll" -> "如意邻里"
        "directory" -> "已授权目录"
        else -> source
    }
    private fun privateDialog(title: String, view: View) {
        val box = AlertDialog.Builder(this).setTitle(title).setView(view).setPositiveButton("关闭", null).create()
        box.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        box.show()
    }
    private fun lookupForm() = column().apply { setPadding(dp(20), dp(6), dp(20), dp(6)) }
    private fun input(form: LinearLayout, label: String, secret: Boolean = false) = android.widget.EditText(this).apply {
        hint = label
        setSingleLine(true)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or (if (secret) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        filters = arrayOf(android.text.InputFilter.LengthFilter(if (secret) 512 else 64))
        isSaveEnabled = false
        if (android.os.Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        addTo(form, 6)
    }
    private fun configureLookup() {
        val form = lookupForm()
        text("使用本人持有的快递100凭据。更换账号会清除上一个账号的查询记录。", 14, muted).addTo(form)
        val customer = input(form, "Customer", true)
        val key = input(form, "Key", true)
        val secret = input(form, "取件码 Secret（可选）", true)
        val box = AlertDialog.Builder(this).setTitle("快递100查询账号").setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton("取消", null).setPositiveButton("保存", null).setNeutralButton("清除账号", null).create()
        box.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        box.show()
        box.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            runCatching { waybills.configure(customer.text.toString().trim(), key.text.toString().trim(), secret.text.toString().trim()) }
                .onSuccess { box.dismiss(); loadImports(); dialog("已保存", "凭据已保存在本机。查询结果由服务商返回。") }
                .onFailure { dialog("保存失败", (it as? ParcelWaybill.Problem)?.message ?: "无法保存本机凭据。") }
        }
        box.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            AlertDialog.Builder(this).setTitle("清除快递100账号和查询记录？").setNegativeButton("取消", null)
                .setPositiveButton("清除") { _, _ ->
                    runCatching { waybills.clear() }.onSuccess { box.dismiss(); loadImports() }
                        .onFailure { dialog("清除失败", "请重试。") }
                }.show()
        }
    }
    private fun showLookup() {
        if (lookupBusy) return
        if (!runCatching { waybills.configured() }.getOrDefault(false)) { configureLookup(); return }
        val form = lookupForm()
        text("仅查询本人包裹。单号和所填手机号将直发快递100，服务商可能扣除账号额度。", 14, muted).addTo(form)
        val number = input(form, "完整运单号")
        val codes = linkedMapOf("中通" to "zhongtong", "圆通" to "yuantong", "韵达" to "yunda", "申通" to "shentong",
            "顺丰" to "shunfeng", "极兔" to "jtexpress", "邮政 EMS" to "ems", "其他（输入编码）" to "")
        val spinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@ParcelDirectoryActivity, android.R.layout.simple_spinner_dropdown_item, codes.keys.toList())
            addTo(form, 6)
        }
        val other = input(form, "其他承运商的快递100编码")
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                other.visibility = if (pos == codes.size - 1) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        val phone = input(form, "收件手机号或后四位（查轨迹按需）")
        phone.inputType = android.text.InputType.TYPE_CLASS_PHONE
        val pickup = android.widget.CheckBox(this).apply { text = "查询已订阅运单的取件码"; addTo(form, 6) }
        val notice = text("", 14, muted).apply { addTo(form, 6) }
        val box = AlertDialog.Builder(this).setTitle("按运单号查询").setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("查询本人运单", null).setNegativeButton("关闭", null).create()
        box.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        box.show()
        box.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (lookupBusy) return@setOnClickListener
            val carrier = codes.values.elementAt(spinner.selectedItemPosition).ifBlank { other.text.toString().trim() }
            val num = number.text.toString()
            val recipient = phone.text.toString().trim()
            val wantCode = pickup.isChecked
            lookupBusy = true
            notice.text = "正在连接快递100…"
            box.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            lookupQueue.execute {
                val reply = runCatching { waybills.query(carrier, num, recipient, wantCode) }
                runOnUiThread {
                    lookupBusy = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    box.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                    reply.onSuccess {
                        if (box.isShowing) box.dismiss()
                        category = visibleState(it)
                        selectedStation = null
                        selectedSource = null
                        loadImports()
                    }.onFailure {
                        notice.text = (it as? ParcelWaybill.Problem)?.message ?: "查询或保存失败，请重试。"
                        shortcutMessage = notice.text.toString()
                        render()
                    }
                }
            }
        }
    }

    private fun syncLabel(): String = if (busy) "正在同步" else when (state) {
        "" -> "正在读取本机状态"
        "unconfigured" -> "未配置数据源"
        "disconnected" -> "未授权"
        "pending" -> "等待授权"
        "waiting" -> "等待首次同步"
        "empty", "ready" -> "已同步"
        "denied" -> "已取消授权"
        "expired", "rejected" -> "授权失效"
        "forbidden" -> "账号无查询权限"
        "rateLimited" -> "同步受限，请稍后重试"
        "incomplete" -> "同步失败 · 列表不完整"
        else -> "同步失败"
    }

    private fun launchShortcut(provider: String, system: Boolean = false) {
        val name = if (provider == "taobao") "淘宝" else "拼多多"
        val target = if (system) ParcelShortcutContract.target(provider, setOf("provider", "mode"), "system")
            else ParcelShortcutContract.target(provider, setOf("provider"))
        val launcher = ParcelAndroidLauncher(this)
        val result = ParcelShortcutContract.launch(target, object : ParcelLaunchHost {
            override fun isActive() = active && !isFinishing && !isDestroyed
            override fun open(target: ParcelShortcutTarget, route: ParcelLaunchRoute) = launcher.open(target, route)
        })
        compatibilityProvider = if (!system && result in listOf(ParcelLaunchStatus.UNAVAILABLE, ParcelLaunchStatus.APP_OPENED)) provider else null
        shortcutMessage = when (result) {
            ParcelLaunchStatus.OPENED -> "已请求打开${name}出库码。"
            ParcelLaunchStatus.APP_OPENED -> "已打开${name}，请在官方 App 内进入出库码。"
            ParcelLaunchStatus.WEB_OPENED -> "已请求打开${name}官方网页。"
            ParcelLaunchStatus.SYSTEM_OPENED -> "已交给系统打开${name}链接。"
            ParcelLaunchStatus.CANCELLED -> "已取消打开${name}。"
            ParcelLaunchStatus.UNAVAILABLE -> "暂时无法打开${name}出库码。"
        }
        render()
    }

    private fun shortcut(label: String, provider: String, color: Int, surface: Int) = column().apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(86)
        setPadding(dp(5), dp(12), dp(5), dp(12))
        background = pressable(surface, 14)
        contentDescription = label
        ViewCompat.setImportantForAccessibility(this, ViewCompat.IMPORTANT_FOR_ACCESSIBILITY_YES)
        ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        })
        addView(icon(R.drawable.parcel_qr, color), LinearLayout.LayoutParams(dp(21), dp(21)))
        text(label, 16, color, bold = true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }.addTo(this, gap = 9)
        isFocusable = true
        setOnClickListener { launchShortcut(provider) }
    }

    private fun providerConfigured() = BuildConfig.DEBUG && BuildConfig.PARCEL_PILOT &&
        ParcelDirectory.approvedOrigin(BuildConfig.PARCEL_DIRECTORY_ORIGIN) != null &&
        BuildConfig.PARCEL_DIRECTORY_CLIENT.isNotBlank()

    private fun copy(label: String, value: String, sensitive: Boolean = false) {
        val clip = ClipData.newPlainText(label, value)
        if (sensitive && android.os.Build.VERSION.SDK_INT >= 24) {
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (android.os.Build.VERSION.SDK_INT < 33) android.widget.Toast.makeText(this, "已复制$label", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun dateLabel(value: Long): String {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        val today = Calendar.getInstance(zone)
        val input = Calendar.getInstance(zone).apply { timeInMillis = value }
        fun sameDay() = today.get(Calendar.YEAR) == input.get(Calendar.YEAR) &&
            today.get(Calendar.DAY_OF_YEAR) == input.get(Calendar.DAY_OF_YEAR)
        val prefix = if (sameDay()) "今天 " else {
            today.add(Calendar.DAY_OF_YEAR, -1)
            if (sameDay()) "昨天 " else ""
        }
        val format = SimpleDateFormat(if (prefix.isEmpty()) "M月d日 HH:mm" else "HH:mm", Locale.SIMPLIFIED_CHINESE)
        format.timeZone = zone
        return prefix + format.format(value)
    }

    private fun dialog(title: String, detail: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(detail).setPositiveButton("好的", null).show()
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun whiteCard() = column().apply {
        background = rounded(Color.WHITE, 14)
        setPadding(dp(14), dp(13), dp(14), dp(13))
    }
    private fun View.addTo(group: LinearLayout, gap: Int = 0) {
        group.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(gap) })
    }
    private fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun pressable(color: Int, radius: Int, stroke: Int? = null) = RippleDrawable(
        ColorStateList.valueOf(0x17213757), rounded(color, radius, stroke), rounded(Color.WHITE, radius),
    )
    private fun text(label: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = label
        textSize = size.toFloat()
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun action(label: String, color: Int, fill: Int, stroke: Int? = null, onClick: () -> Unit) =
        androidx.appcompat.widget.AppCompatButton(this).apply {
            text = label
            textSize = 15f
            setAllCaps(false)
            setTextColor(color)
            minimumHeight = dp(44)
            minHeight = dp(44)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(6), dp(6), dp(6), dp(6))
            stateListAnimator = null
            background = pressable(fill, if (stroke == null) 11 else 22, stroke)
            setOnClickListener { onClick() }
        }
    private fun icon(resource: Int, color: Int) = ImageView(this).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(color)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    companion object {
        private val ruyiQueue = Executors.newSingleThreadExecutor()
        private val lookupQueue = Executors.newSingleThreadExecutor()
        private val imageQueue = Executors.newSingleThreadExecutor()
        private val queue = Executors.newSingleThreadExecutor()
        private var engine: ParcelDirectory? = null
        private val hiddenSnapshotStates = setOf("unconfigured", "expired", "rejected", "forbidden")
        private val authorizationErrors = setOf("expired", "rejected")
        private val backgroundColor = Color.rgb(244, 246, 250)
        private val overviewColor = Color.rgb(230, 237, 253)
        private val ink = Color.rgb(35, 56, 89)
        private val muted = Color.rgb(87, 92, 99)
        private val overviewDetail = Color.rgb(75, 107, 161)
        private val blue = Color.rgb(35, 72, 132)
        private val orange = Color.rgb(180, 59, 5)
        private val paleOrange = Color.rgb(252, 240, 228)
        private val red = Color.rgb(184, 27, 29)
        private val paleRed = Color.rgb(252, 236, 235)
        private val border = Color.rgb(211, 214, 218)
        private val carriers = mapOf(
            "zto" to "中通快递", "zhongtong" to "中通快递", "yto" to "圆通快递", "yuantong" to "圆通快递",
            "yunda" to "韵达快递", "sto" to "申通快递", "shentong" to "申通快递", "sf" to "顺丰速运", "shunfeng" to "顺丰速运",
            "jd" to "京东物流", "jdwl" to "京东物流", "ems" to "邮政 EMS", "jtexpress" to "极兔速递", "jt" to "极兔速递",
        )
    }
}
