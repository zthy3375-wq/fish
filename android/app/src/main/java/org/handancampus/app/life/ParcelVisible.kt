package org.handancampus.app.life

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Joins only the caller's currently visible records. Joined rows never enter a provider vault. */
internal object ParcelVisible {
    private val complete = Regex("[A-Z0-9][A-Z0-9-]{7,31}")
    fun join(records: List<JSONObject>, names: Map<String, String>): List<JSONObject> {
        val numbered = records.groupBy { it.optString("trackingNumber").trim().uppercase(Locale.ROOT) }
        val result = mutableListOf<JSONObject>()
        for ((num, group) in numbered) {
            val carriers = group.map { row ->
                val code = row.optString("carrier").lowercase(Locale.ROOT)
                (names[code] ?: code).replace(Regex("(快递|速递|速运|物流)$"), "")
            }.filter(String::isNotBlank).distinct()
            if (group.size == 1 || !complete.matches(num) || num.none { it in '0'..'9' } || carriers.size > 1) {
                result += group
                continue
            }
            val byDate = group.sortedByDescending { it.optLong("updatedAt") }
            val first = byDate.first()
            val joined = JSONObject(first.toString())
            val sources = linkedSetOf<String>()
            for (record in byDate) {
                val from = record.optJSONArray("sources")
                if (from == null) sources += record.optString("source")
                else for (i in 0 until from.length()) sources += from.getString(i)
            }
            joined.put("sources", JSONArray(sources.toList()))
            for (key in listOf("carrier", "address","station","arrivalText","arrivedAt","traceAt","codeAt","providerStatus")) {
                byDate.firstOrNull { it.has(key) && it.optString(key).isNotBlank() }?.let { joined.put(key, it.get(key)) }
            }
            byDate.firstOrNull { (it.optJSONArray("trace")?.length() ?: 0) > 0 }?.let { joined.put("trace", it.getJSONArray("trace")) }
            val codes = byDate.map { it.optString("pickupCode") }.filter(String::isNotBlank).distinct()
            joined.put("pickupCode", codes.singleOrNull().orEmpty())
            if (codes.size > 1) joined.put("codeConflict", true)
            val taken = byDate.firstOrNull { it.optBoolean("locallyTaken") }
            val owner = taken ?: byDate.firstOrNull { it.optString("source") == "ryll" } ?: first
            joined.put("actionRecord", owner)
            joined.put("locallyTaken", taken != null)
            val stationState = byDate.firstOrNull { it.optString("source") == "ryll" && it.optString("state") != "unknown" }
            joined.put("state", (stationState ?: byDate.firstOrNull { it.optString("state") == "ready" } ?: first).optString("state"))
            result += joined
        }
        return result.sortedByDescending { it.optLong("updatedAt") }
    }
}
