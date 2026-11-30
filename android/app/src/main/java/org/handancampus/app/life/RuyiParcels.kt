package org.handancampus.app.life

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.handancampus.app.academic.SchoolSessionVault
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal class RuyiParcels(context: Context) {
    private val vault = SchoolSessionVault(context.applicationContext, "parcel_ruyi", "handan.parcel.ruyi", 1_000_000)
    private fun current() = vault.restore()?.let(::JSONObject)
    private fun save(value: JSONObject) {
        val raw = value.toString()
        if (raw.length > 1_000_000) throw Failure("记录过多，保留上次缓存。")
        vault.save(raw)
    }
    fun connected() = synchronized(lock) { current() != null }
    fun rows(): List<JSONObject> = synchronized(lock) {
        val account = current() ?: return@synchronized emptyList()
        val snapshots = listOf("station", "cabinet").flatMap { channel ->
            val rows = account.optJSONArray(channel) ?: return@flatMap emptyList()
            (0 until rows.length()).map(rows::getJSONObject)
        }
        ParcelImport.merge(emptyList(), snapshots).onEach { row ->
            val detail = account.optJSONObject("details")?.optJSONObject(row.getString("trackingNumber"))
            if (detail != null) {
                for (key in listOf("trace","traceAt","providerStatus")) if (detail.has(key)) row.put(key,detail.get(key))
                if (row.optString("pickupCode").isBlank() && detail.has("pickupCode")) row.put("pickupCode", detail.getString("pickupCode"))
            }
            if (account.optJSONObject("taken")?.optBoolean(row.getString("trackingNumber")) == true) row.put("locallyTaken", true)
        }
    }
    fun mark(row: JSONObject, taken: Boolean) = synchronized(lock) {
        val account = current() ?: throw Failure("账号已断开。")
        if (account.optString("grant") != row.optString("account")) throw Failure("账号已切换。")
        val marks = account.optJSONObject("taken") ?: JSONObject()
        if (taken) marks.put(row.getString("trackingNumber"), true) else marks.remove(row.getString("trackingNumber"))
        save(account.put("taken", marks))
    }
    fun logout() = synchronized(lock) { vault.clear(); if (current() != null) throw Failure("清除失败，请重试。") }

    fun challenge(): Challenge {
        val json = request("$member/api/user/vcode")
        val obj = json.optJSONObject("data") ?: json
        val ticket = obj.optString("randValue")
        if (ticket.isBlank() || ticket.length > 1024) throw Failure("未收到图形验证码标识。")
        return Challenge(ticket, image(obj.optString("base64Img")))
    }
    fun sms(phone: String, ticket: String, answer: String) {
        if (!phone.matches(Regex("1[3-9][0-9]{9}")) || !answer.matches(Regex("[a-zA-Z0-9]{1,10}"))) throw Failure("请核对本人手机号和图形验证码。")
        val json = request("$member/api/loginsendsms?randValue=" + enc(ticket) + "&code=" + enc(answer) + "&username=" + enc(phone), body = "")
        if (!accepted(json)) throw Failure("短信请求未获平台确认，请核对图形码后重试。")
    }
    fun login(phone: String, sms: String) {
        if (!phone.matches(Regex("1[3-9][0-9]{9}")) || !sms.matches(Regex("[0-9]{4,8}"))) throw Failure("请核对短信验证码。")
        val json = request("$member/api/user/login?username=" + enc(phone) + "&flag=2&smsCode=" + enc(sms), body = "")
        val payload = json.opt("data")
        val token = (if (payload is String) payload else (payload as? JSONObject)?.opt("token") as? String)
            ?: json.opt("token") as? String ?: throw Failure("登录未成功，请核对验证码。")
        if (token.length !in 8..8192 || token.any { it.code !in 33..126 } || rejected(json)) throw Failure("平台未确认登录。")
        // Never retain snapshots, images or overrides across logins, even for the same telephone.
        synchronized(lock) { save(JSONObject().put("token", token).put("grant", UUID.randomUUID().toString())) }
    }
    private fun <T> authorized(block: (JSONObject) -> T): T {
        val account = synchronized(lock) { current() } ?: throw Failure("请先登录如意邻里。")
        try {
            val result = block(account)
            synchronized(lock) { if (current()?.optString("grant") != account.getString("grant")) throw Failure("账号已切换。") }
            return result
        } catch (e: Expired) {
            synchronized(lock) { if (current()?.optString("grant") == account.getString("grant")) logout() }
            throw Failure("登录已失效，请重新授权。")
        }
    }
    fun identity(): Bitmap = authorized { account ->
        val json = request("$member/api/user/getPinCode", account.getString("token"))
        if (rejected(json)) throw Failure("平台拒绝签发身份码。")
        image(json.opt("data") as? String ?: throw Failure("平台未返回身份条码图片。"))
    }
    fun details(row: JSONObject) = authorized { account ->
        val num = row.getString("trackingNumber")
        fun belongs() = rows().any { it.optString("account") == row.optString("account") && it.optString("trackingNumber") == num }
        if (account.getString("grant") != row.optString("account") || !belongs()) throw Failure("请从当前账号的包裹列表选择运单。")
        val data = request("$member/api/order/orderDetailByWayBillNo?wayBillNo=" + enc(num), account.getString("token"))
        val base = data.optJSONObject("baseOrderInfo")
        if (base == null || !base.optString("mailNo").equals(num,true)) throw Failure("服务商未确认同一运单详情。")
        fun field(obj: JSONObject?, key: String, limit: Int): String? =
            (obj?.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= limit && it.none(Char::isISOControl) }
        val patch = JSONObject()
        field(base,"statusName",80)?.let { patch.put("providerStatus",it) }
        val code = field(base,"pickCode",64) ?: field(base,"pickupCode",64) ?:
            field(data.optJSONObject("recieveOrderDetailResponse")?.optJSONObject("value"),"stationCode",64) ?:
            field(data.optJSONObject("ocOrderDetailResponse"),"stationCode",64)
        code?.let { patch.put("pickupCode",it) }
        val group = data.optJSONArray("waybillInfoResultResponses")?.optJSONObject(0)?.opt("waybillProcessInfo")
        val nodes = (group as? JSONArray) ?: (group as? JSONObject)?.optJSONArray("waybillProcessInfo")
        val trace = JSONArray()
        for (i in 0 until minOf(100,nodes?.length() ?: 0)) {
            val node = nodes?.optJSONObject(i)
            val description = field(node,"description",1024) ?: field(node,"orderInfo",1024) ?: field(node,"opName",120) ?: continue
            trace.put(listOfNotNull(field(node,"opTime",40),description).joinToString("  "))
        }
        if (trace.length() > 0) patch.put("trace",trace)
        if (patch.length() == 0) throw Failure("平台本次未返回详情字段。")
        patch.put("traceAt",System.currentTimeMillis())
        synchronized(lock) {
            val current = current()
            if (current == null || current.optString("grant") != account.getString("grant") || !belongs()) throw Failure("账号或包裹已变更。")
            val details = current.optJSONObject("details") ?: JSONObject()
            save(current.put("details",details.put(num,patch)))
        }
    }
    fun refresh(): String = authorized { account ->
        val errors = mutableListOf<String>()
        for (channel in listOf("station", "cabinet")) {
            val station = channel == "station"
            val label = if (station) "驿站" else "柜机"
            try {
                val response = request(stationBase + if (station) "waitAllOrderList" else "queryCabinetByPhone",
                    account.getString("token"), if (station) """{"flag":1}""" else "{}")
                if (response.opt("success") == false || response.optString("code").startsWith("E")) throw Failure("服务拒绝查询")
                val data = response.optJSONObject("data") ?: throw Failure("响应缺少包裹列表")
                val list = normalize(data, !station, account.getString("grant"), System.currentTimeMillis())
                synchronized(lock) {
                    val live = current()
                    if (live == null || live.optString("grant") != account.getString("grant")) throw Failure("账号已切换")
                    save(live.put(channel, JSONArray(list)))
                }
            } catch (e: Failure) { errors += "$label：${e.message}" }
        }
        if (errors.isEmpty()) "如意邻里列表已刷新。" else errors.joinToString("；")
    }

    data class Challenge(val ticket: String, val bitmap: Bitmap)
    class Failure(message: String) : Exception(message)
    private class Expired : Exception()
    companion object {
        private val lock = Any()
        private const val member = "https://mec.yto.net.cn"
        private const val stationBase = "https://yizhan.mamayz.com:49197/opYZAppPackage/rypackage/"
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun rejected(o: JSONObject) = o.has("status") && o.optString("status") !in setOf("0","200") ||
            o.has("code") && o.optString("code") !in setOf("0","200","0000","S0000","SUCCESS") || o.opt("success") == false
        private fun accepted(o: JSONObject) = !rejected(o) && (o.has("status") || o.has("code") || o.opt("success") == true || o.opt("data") == true)
        private fun image(encoded: String): Bitmap {
            val body = encoded.substringAfter(',')
            if (body.length !in 16..700000) throw Failure("图片数据无效。")
            val bytes = runCatching { Base64.decode(body, Base64.DEFAULT) }.getOrNull() ?: throw Failure("图片数据无效。")
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth !in 1..4096 || options.outHeight !in 1..2048) throw Failure("图片尺寸无效。")
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw Failure("图片读取失败。")
        }
        internal fun normalize(data: JSONObject, cabinet: Boolean, grant: String, now: Long): List<JSONObject> {
            val keys = if (cabinet) listOf("waitTakeOrderResponseList", "takeOrderResponseList") else listOf("waitTakeOrderResponseList")
            if (keys.none { data.optJSONArray(it) != null }) throw Failure("未识别包裹列表")
            val result = mutableListOf<JSONObject>()
            fun value(o: JSONObject, vararg names: String): String = names.firstNotNullOfOrNull { key ->
                (o.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 280 && it.none(Char::isISOControl) }
            }.orEmpty()
            for (key in keys) {
                val groups = data.optJSONArray(key) ?: continue
                for (i in 0 until groups.length()) {
                    val group = groups.optJSONObject(i) ?: throw Failure("列表格式变更")
                    val parcels = group.optJSONArray("orderList") ?: JSONArray().put(group)
                    for (j in 0 until parcels.length()) {
                        val item = parcels.optJSONObject(j) ?: throw Failure("包裹格式变更")
                        val num = value(item, "waybillNo","mailNo","wayBillCode","expressNo").uppercase()
                        if (!num.matches(Regex("[A-Z0-9-]{4,40}")) || result.size >= 1200) throw Failure("包裹数量或单号格式异常")
                        result += JSONObject().put("id","ryll/$num").put("source","ryll").put("sources",JSONArray().put("ryll"))
                            .put("account",grant).put("trackingNumber",num).put("carrier",value(item,"expressCompanyName","companyName"))
                            .put("pickupCode",value(item,"pickupCode","takeCode","pickCode")).put("state",if (key.startsWith("wait")) "ready" else "picked_up")
                            .put("station",value(item,"stationName","stationTitle").ifBlank { value(group,"stationName","stationTitle") })
                            .put("address",value(item,"stationAddress","address").ifBlank { value(group,"stationAddress","address") })
                            .put("arrivalText", value(item,"inTime","inputTime").takeUnless { it.matches(Regex("[0-9]{10,13}")) }.orEmpty())
                            .put("updatedAt",now).apply {
                                val raw = listOf("inTime","inputTime").firstNotNullOfOrNull { item.opt(it)?.toString()?.toLongOrNull() }
                                val millis = when {
                                    raw == null -> null
                                    raw in 946684800L..4102444800L -> raw * 1000L
                                    raw in 946684800000L..4102444800000L -> raw
                                    else -> null
                                }
                                if (millis != null) put("arrivedAt", millis)
                            }
                    }
                }
            }
            return result
        }
        private fun request(url: String, token: String? = null, body: String? = null): JSONObject {
            return try { send(url, token, body) } catch (e: IOException) {
                if (token == null || e is javax.net.ssl.SSLException) throw Failure("网络连接失败，请重试")
                try { send(url, token, body) } catch (_: IOException) { throw Failure("网络重试失败，保留上次缓存") }
            }
        }
        private fun send(url: String, token: String?, body: String?): JSONObject {
            val conn = URL(url).openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Cache-Control", "no-store")
                if (token != null) conn.setRequestProperty("jwt-token", token)
                if (body != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", if (body.isEmpty()) "application/x-www-form-urlencoded" else "application/json")
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                val status = conn.responseCode
                if (status == 401 && token != null) throw Expired()
                if (status !in 200..299) throw Failure("服务返回 HTTP $status")
                val out = ByteArrayOutputStream()
                val deadline = android.os.SystemClock.elapsedRealtime() + 12000
                conn.inputStream.use { stream ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        if (out.size() + n > 1_048_576 || android.os.SystemClock.elapsedRealtime() > deadline) throw Failure("响应过大或超时")
                        out.write(buf, 0, n)
                    }
                }
                val obj = runCatching { JSONObject(out.toString("UTF-8")) }.getOrNull() ?: throw Failure("服务响应格式异常")
                val message = obj.optString("message") + obj.optString("msg")
                if (token != null && (message.contains("登入已失效") || message.contains("登录已失效") || message.contains("未登录"))) throw Expired()
                return obj
            } finally { conn.disconnect() }
        }
    }
}
