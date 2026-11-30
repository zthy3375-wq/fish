package org.handancampus.app.life

import android.content.Context
import org.handancampus.app.academic.SchoolSessionVault
import org.json.JSONArray
import org.json.JSONObject

/** Encrypted device-local imports. A grant to an online account owns a separate vault. */
internal class ParcelLocalStore(context: Context) {
    private val vault = SchoolSessionVault(context.applicationContext, "parcel_import_v1", "handan.parcel.import.v1", 2_000_000)
    fun read(): List<JSONObject> = synchronized(lock) {
        val records = JSONArray(vault.restore() ?: "[]")
        (0 until records.length()).map(records::getJSONObject)
    }
    fun add(rows: List<JSONObject>): List<JSONObject> = synchronized(lock) {
        val merged = ParcelImport.merge(read(), rows)
        require(merged.size <= 1500)
        val document = JSONArray(merged).toString()
        require(document.length <= 2_000_000)
        vault.save(document)
        merged
    }
    fun mark(id: String, taken: Boolean) = synchronized(lock) {
        val records = read()
        val record = records.single { it.optString("id") == id }
        record.put("locallyTaken", taken)
        val raw = JSONArray(records).toString()
        require(raw.length <= 2_000_000)
        vault.save(raw)
    }
    fun clear() = synchronized(lock) { vault.clear() }
    companion object { private val lock = Any() }
}
