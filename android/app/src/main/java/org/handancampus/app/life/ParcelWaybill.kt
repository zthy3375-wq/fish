package org.handancampus.app.life

import android.content.Context
import org.handancampus.app.academic.SchoolSessionVault
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** The operator enters their own provider credentials on this device. No shared app secret. */
internal class ParcelWaybill(context: Context) {
    private val vault = SchoolSessionVault(context.applicationContext, "parcel_waybill", "handan.parcel.waybill", 1_000_000)
    private fun read() = vault.restore()?.let(::JSONObject)
    private fun save(value: JSONObject) {
        val raw = value.toString()
        if (raw.length > 1_000_000) throw Problem("本机查询记录已满，请在设置中清除后重试。")
        vault.save(raw)
    }
    fun configured() = synchronized(lock) { read() != null }
    fun rows(): List<JSONObject> = synchronized(lock) {
        val records = read()?.optJSONObject("records") ?: return@synchronized emptyList()
        records.keys().asSequence().map { records.getJSONObject(it) }.toList()
    }
    fun configure(customer: String, key: String, secret: String) = synchronized(lock) {
        if (listOf(customer, key).any { !validCredential(it) } || secret.isNotEmpty() && !validCredential(secret))
            throw Problem("请核对 Customer、Key 及可选的取件码 Secret。")
        val previous = read()
        val sameAccount = previous?.optString("customer") == customer && previous.optString("key") == key
        val grant = UUID.randomUUID().toString()
        val records = if (sameAccount) previous?.optJSONObject("records") ?: JSONObject() else JSONObject()
        records.keys().forEach { records.getJSONObject(it).put("account", grant) }
        save(JSONObject().put("customer", customer).put("key", key).put("secret", secret)
            .put("grant", grant)
            .put("records", records))
    }
    fun clear() = synchronized(lock) {
        vault.clear()
        if (vault.restore() != null) throw Problem("清除失败，请重试。")
    }

    fun query(carrier: String, number: String, phone: String, pickup: Boolean): JSONObject {
        val num = number.trim().uppercase(Locale.ROOT)
        if (!num.matches(Regex("[A-Z0-9][A-Z0-9-]{3,31}")) || num.none { it in '0'..'9' } ||
            !carrier.matches(Regex("[a-z0-9]{1,50}"))) throw Problem("请填写完整运单号并选择承运商。")
        if (pickup && !phone.matches(Regex("1[3-9][0-9]{9}")) ||
            !pickup && phone.isNotEmpty() && !phone.matches(Regex("(?:[0-9]{4}|1[3-9][0-9]{9})")))
            throw Problem(if (pickup) "查询取件码需填本人收件手机号。" else "请核对手机号或后四位。")
        val session = synchronized(lock) { read() } ?: throw Problem("请先配置本人的快递100账号。")
        val key = session.getString("key")
        val customer = session.getString("customer")
        val id = "$carrier/$num"
        val previous = session.optJSONObject("records")?.optJSONObject(id)
        if (!pickup && previous != null && System.currentTimeMillis() - previous.optLong("traceAt") in 0 until 1_800_000L)
            throw Problem("本单半小时内已查询，请查看上次查询记录。")
        val fields: Map<String, String>
        val endpoint: String
        if (pickup) {
            val secret = session.optString("secret")
            if (secret.isBlank()) throw Problem("请先配置已开通取件码服务的 Secret。")
            val param = JSONObject().put("kuaidicom", carrier).put("kuaidinum", num).put("receiverPhone", phone).toString()
            val time = System.currentTimeMillis().toString()
            fields = mapOf("method" to "pickupCodeQuery", "key" to key, "t" to time, "param" to param,
                "sign" to md5(param + time + key + secret))
            endpoint = "https://api.kuaidi100.com/pickupCode/query"
        } else {
            val param = JSONObject().put("com", carrier).put("num", num).apply { if (phone.isNotEmpty()) put("phone", phone) }
                .put("show", "0").put("order", "desc").toString()
            fields = mapOf("customer" to customer, "param" to param, "sign" to md5(param + key + customer))
            endpoint = "https://poll.kuaidi100.com/poll/query.do"
        }
        val response = post(endpoint, fields)
        val patch = normalize(response, carrier, num, pickup, System.currentTimeMillis())
        return synchronized(lock) {
            val current = read()
            if (current == null || current.optString("grant") != session.getString("grant")) throw Problem("账号已变更，请重新查询。")
            val records = current.getJSONObject("records")
            val row = records.optJSONObject(id) ?: JSONObject().put("id", "kd100/$id").put("source", "kuaidi100")
                .put("sources", JSONArray().put("kuaidi100")).put("account", current.getString("grant"))
                .put("carrier", carrier).put("trackingNumber", num)
            patch.keys().forEach { row.put(it, patch.get(it)) }
            // A carrier delivery scan and a station pickup are different events.
            row.put("state", if (row.optBoolean("locallyTaken")) "picked_up" else if (row.has("pickupCode")) "ready" else row.optString("trackingState", "unknown"))
            row.put("updatedAt", maxOf(row.optLong("traceAt"), row.optLong("codeAt")))
            records.put(id, row)
            save(current)
            row
        }
    }
    fun mark(row: JSONObject, taken: Boolean) = synchronized(lock) {
        val current = read() ?: throw Problem("账号已清除。")
        if (current.optString("grant") != row.optString("account")) throw Problem("账号已变更。")
        val record = current.getJSONObject("records").getJSONObject(row.getString("carrier") + "/" + row.getString("trackingNumber"))
        record.put("locallyTaken", taken)
        record.put("state", if (taken) "picked_up" else if (record.has("pickupCode")) "ready" else record.optString("trackingState", "unknown"))
        save(current)
    }

    class Problem(message: String) : Exception(message)
    companion object {
        private val lock = Any()
        private fun validCredential(value: String) = value.length in 1..512 && value.all { it.code in 33..126 }
        private fun md5(value: String) = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }
        private fun safe(value: Any?, max: Int): String? = (value as? String)?.trim()?.takeIf {
            it.isNotEmpty() && it.length <= max && it.none(Char::isISOControl)
        }
        internal fun normalize(data: JSONObject, carrier: String, num: String, pickup: Boolean, now: Long): JSONObject {
            val patch = JSONObject()
            if (pickup) {
                if (data.optString("code") != "200" || data.opt("success") != true) throw Problem(when (data.optString("code")) {
                    "10002" -> "收件信息与服务商记录不匹配。"
                    "10005" -> "此单未提前订阅取件码服务。"
                    "30002", "30003" -> "服务商拒绝签名或凭据，请核对设置。"
                    else -> reject(data.optString("code"))
                })
                val item = data.optJSONObject("data") ?: throw Problem("服务商响应缺少包裹详情。")
                if (item.optString("kuaidicom") != carrier || item.optString("kuaidinum") != num) throw Problem("服务商返回的运单不匹配。")
                val code = safe(item.opt("pickUpCode"), 64) ?: throw Problem("服务商本次未返回取件码。")
                patch.put("pickupCode", code).put("codeAt", now)
                for ((field, target) in mapOf("pickUpStation" to "station", "pickUpAddress" to "address", "statusDesc" to "providerStatus"))
                    patch.put(target, safe(item.opt(field), 280) ?: "")
            } else {
                if (data.optString("status") != "200" || data.opt("result") == false ||
                    data.has("returnCode") && data.optString("returnCode") != "200")
                    throw Problem(reject(data.optString("returnCode", data.optString("status"))))
                if (!data.optString("nu").equals(num, true) || data.optString("com") != carrier) throw Problem("服务商返回的运单不匹配。")
                val nodes = data.optJSONArray("data") ?: throw Problem("服务商响应缺少物流轨迹。")
                val trace = JSONArray()
                for (i in 0 until minOf(nodes.length(), 100)) {
                    val node = nodes.optJSONObject(i) ?: continue
                    val description = safe(node.opt("context"), 1024) ?: continue
                    val time = safe(node.opt("ftime"), 40) ?: safe(node.opt("time"), 40)
                    trace.put(listOfNotNull(time, description).joinToString("  "))
                }
                if (trace.length() == 0) throw Problem("本次未返回可显示的物流轨迹。")
                patch.put("trace", trace).put("traceAt", now).put("trackingState", when (data.optString("state")) {
                    "0", "1", "5" -> "in_transit"
                    "3" -> "picked_up"
                    else -> "unknown"
                })
            }
            return patch
        }
        private fun reject(code: String) = if (code.matches(Regex("[0-9]{1,6}"))) "服务商拒绝查询（$code）。" else "服务商未确认查询成功。"
        private fun post(endpoint: String, fields: Map<String, String>): JSONObject {
            val conn = URL(endpoint).openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 8_000
                conn.readTimeout = 10_000
                conn.useCaches = false
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.setRequestProperty("Cache-Control", "no-store")
                conn.doOutput = true
                val body = fields.entries.joinToString("&") { it.key + "=" + URLEncoder.encode(it.value, "UTF-8") }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = conn.responseCode
                if (status !in 200..299) throw Problem("快递100返回 HTTP $status。")
                val bytes = ByteArrayOutputStream()
                val deadline = android.os.SystemClock.elapsedRealtime() + 12_000
                conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        if (bytes.size() + count > 196608 || android.os.SystemClock.elapsedRealtime() > deadline) throw Problem("响应过大或超时。")
                        bytes.write(buffer, 0, count)
                    }
                }
                return JSONObject(bytes.toString("UTF-8"))
            } catch (_: IOException) { throw Problem("无法连接快递100，请检查网络后重试。") }
            finally { conn.disconnect() }
        }
    }
}
