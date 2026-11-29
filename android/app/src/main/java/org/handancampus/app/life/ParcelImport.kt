package org.handancampus.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Only labelled receipt fields are candidates. Every candidate requires a human confirmation. */
internal object ParcelImport {
    const val maxText = 48_000
    private val trackingValue = "[A-Z0-9*•]{8,32}"
    private val pickupValue = "[A-Z0-9]{1,12}(?:[-－][A-Z0-9]{1,10}){0,3}"
    private val tracking = Regex("""(?:快递单号|运单号码?|物流单号|邮单号|包裹单号)\s*[:：]?\s*($trackingValue)(?![A-Z0-9*•-])""", RegexOption.IGNORE_CASE)
    private val pickup = Regex("""(?:取件码|取货码|提货码|货架码|凭码)\s*[:：为]?\s*($pickupValue)(?![A-Z0-9*-])""", RegexOption.IGNORE_CASE)
    private val carrier = Regex("中通(?:快递)?|圆通(?:速递|快递)?|申通(?:快递)?|韵达(?:快递)?|顺丰(?:速运|快递)?|极兔(?:速递|快递)?|京东(?:物流|快递)?|中国邮政|邮政(?:快递|EMS)|德邦(?:快递|物流)?|EMS", RegexOption.IGNORE_CASE)
    private val station = Regex("""(?:驿站名称|取件地点|取件地址|自提点|站点名称|驿站)\s*[:：]\s*([^,，。;；\n]{2,70})""")
    private val arrival = Regex("""(?:入库时间|到站时间|入站时间)\s*[:：]?\s*((?:(?:\d{4}[-/.年])?\d{1,2}[-/.月]\d{1,2}日?|今天|昨天)(?:\s+\d{1,2}:\d{2})?|\d{1,2}:\d{2})""")
    private val forbidden = Regex("验证码|校验码|出库身份码|出库码|身份码|付款码|订单编?号")
    private val field = Regex("快递单号|运单号|物流单号|取件码|入库时间|包裹状态|物流轨迹")
    private val shelf = Regex("""[A-Z0-9]{1,5}(?:-[A-Z0-9]{1,6}){1,3}""", RegexOption.IGNORE_CASE)

    fun parse(text: String, source: String, now: Long, document: String = digest(text)): List<JSONObject> {
        require(text.length <= maxText)
        val input = Normalizer.normalize(text, Normalizer.Form.NFKC)
            .replace(Regex("[‐‑–—－]"), "-").replace("\r\n", "\n")
        val output = mutableListOf<JSONObject>()
        // A blank paragraph, a new carrier card, or a repeated row of the same type starts a group.
        for (paragraph in input.split(Regex("""\n\s*\n"""))) {
            val lines = paragraph.lineSequence().map { it.trim() }.filter(String::isNotBlank).toList()
            val cards = mutableListOf<MutableList<String>>()
            for (line in lines) {
                val heading = carrier.matchAt(line, 0) != null
                if (cards.isEmpty() || heading && cards.last().any { carrier.matchAt(it, 0) != null }) cards.add(mutableListOf())
                cards.last().add(line)
            }
            for (linesInCard in cards) {
                val block = linesInCard.joinToString("\n")
                val waybills = tracking.findAll(block).toList()
                val codes = pickup.findAll(block).toList()
                val repeated = waybills.size > 1 || codes.size > 1
                if (repeated) {
                    // Only pair repeated records when labels repeat in the same alternating order.
                    val marks = (waybills.map { it.range.first to 'W' } + codes.map { it.range.first to 'C' }).sortedBy { it.first }
                    if (waybills.size == codes.size && marks.chunked(2).all { it.map { m -> m.second } == marks.take(2).map { m -> m.second } } && marks.first().second != marks[1].second) {
                        for ((index, pair) in marks.chunked(2).withIndex()) {
                            val start = if (index == 0) 0 else pair.first().first
                            val end = marks.getOrNull(index * 2 + 2)?.first ?: block.length
                            extract(block.substring(start, end), source, now, document, output)
                        }
                    } else {
                        // Ambiguous ordering: never attach a number from a different row.
                        marks.forEach { mark ->
                            val match = if (mark.second == 'W') waybills.first { it.range.first == mark.first } else codes.first { it.range.first == mark.first }
                            extract(match.value, source, now, document, output)
                        }
                    }
                } else extract(block, source, now, document, output)
            }
        }
        require(output.size <= 100)
        return output
    }

    private fun extract(raw: String, source: String, now: Long, document: String, result: MutableList<JSONObject>) {
        val safe = raw.lineSequence().map { line ->
            // Ignore unlabelled secrets even when an unrelated receipt field appears on the same line.
            line.replace(Regex("""(?:短信验证码|验证码|校验码|出库身份码|出库码|身份码|付款码|订单编?号)\s*[:：]?\s*[A-Za-z0-9-]+"""), " ")
        }.joinToString("\n")
        val waybill = tracking.find(safe)?.groupValues?.get(1)?.uppercase(Locale.ROOT)?.takeIf { it.count(Char::isDigit) >= 3 }
        val explicit = pickup.find(safe)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
        val standalone = safe.lines().map { it.trim() }.singleOrNull { shelf.matches(it) && it.any(Char::isDigit) && !Regex("""\d{4}-\d{1,2}-\d{1,2}""").matches(it) }
        val code = (explicit ?: standalone?.takeIf { carrier.containsMatchIn(safe) && !forbidden.containsMatchIn(raw) })
            ?.takeIf { it.length in 3..28 && it.any(Char::isDigit) }
        if (code == null && waybill == null) return
        val status = when {
            Regex("已取件|已出库|本人已签收|已领取").containsMatchIn(safe) -> "picked_up"
            code != null || Regex("待取件|待领取|待取货|已入库").containsMatchIn(safe) -> "ready"
            Regex("运输中|在途中|派送中|已揽收").containsMatchIn(safe) -> "in_transit"
            else -> "unknown"
        }
        val brand = carrier.find(safe)?.value ?: ""
        val place = station.find(safe)?.groupValues?.get(1)?.split(field)?.first()?.trim()
            ?: safe.lines().firstOrNull { it.endsWith("菜鸟驿站") && it.length in 4..60 }.orEmpty()
        val trace = safe.lines().map { it.trim() }.filter { it.startsWith("轨迹:") || it.startsWith("物流轨迹:") ||
            Regex("""^(?:\d{4}[-/.年])?\d{1,2}[-/.月]\d{1,2}日?\s+\d{1,2}:\d{2}.+""").containsMatchIn(it) }
            .filterNot { forbidden.containsMatchIn(it) }.take(60).map { it.substringAfter("轨迹:", it).trim().take(160) }
        result += JSONObject().put("id", digest("$source/$document/${result.size}"))
            .put("source", source).put("sources", JSONArray(listOf(source))).put("account", "local")
            .put("trackingNumber", waybill.orEmpty()).put("pickupCode", code.orEmpty()).put("carrier", brand)
            .put("station", place).put("arrivalText", arrival.find(safe)?.groupValues?.get(1).orEmpty())
            .put("state", status).put("trace", JSONArray(trace)).put("updatedAt", now)
            .put("confidence", if (waybill != null && explicit != null && !waybill.contains('*') && !waybill.contains('•')) "labelled" else "review")
    }

    fun digest(input: String): String = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        .joinToString("") { "%02x".format(it) }

    fun merge(previous: List<JSONObject>, added: List<JSONObject>): List<JSONObject> {
        val rows = previous.map { JSONObject(it.toString()) }.toMutableList()
        for (input in added) {
            val item = JSONObject(input.toString())
            val num = item.optString("trackingNumber")
            val complete = num.matches(Regex("[A-Z0-9]{8,32}"))
            val match = rows.indexOfFirst { old ->
                old.optString("id").isNotBlank() && old.optString("id") == item.optString("id") && old.optString("account") == item.optString("account") ||
                    complete && old.optString("trackingNumber") == num && old.optString("account") == item.optString("account") &&
                    (old.optString("carrier").isBlank() || item.optString("carrier").isBlank() || old.optString("carrier").take(2) == item.optString("carrier").take(2))
            }
            if (match < 0) { rows.add(item); continue }
            val old = rows[match]
            for (key in listOf("trackingNumber", "pickupCode", "carrier", "station", "arrivalText", "arrivedAt")) {
                if (item.optString(key).isNotBlank() && (old.optString(key).isBlank() || item.optLong("updatedAt") >= old.optLong("updatedAt"))) {
                    old.put(key, item.get(key))
                }
            }
            val rank = listOf("unknown", "in_transit", "ready", "picked_up")
            if (rank.indexOf(item.optString("state")) > rank.indexOf(old.optString("state"))) old.put("state", item.optString("state"))
            for (key in listOf("sources", "trace")) {
                fun values(row: JSONObject): List<String> = row.optJSONArray(key)?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
                old.put(key, JSONArray((values(old) + values(item)).distinct().takeLast(100)))
            }
            old.put("updatedAt", maxOf(old.optLong("updatedAt"), item.optLong("updatedAt")))
        }
        return rows.sortedByDescending { it.optLong("updatedAt") }
    }
}
