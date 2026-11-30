package org.handancampus.app.life

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ParcelAggregationTest {
    private fun record(source: String, carrier: String, time: Long) = JSONObject()
        .put("id",source).put("source",source).put("account",source).put("trackingNumber","UNIT00001")
        .put("carrier",carrier).put("updatedAt",time)

    @Test fun joinsOnlyCompatibleCompleteNumbersAndLeavesInputsAlone() {
        val a = record("ryll","圆通速递",1).put("pickupCode","000-A").put("state","ready")
        val b = record("kuaidi100","yuantong",2).put("trace",JSONArray().put("unit")).put("state","picked_up")
        val names = mapOf("yuantong" to "圆通快递")
        val merged = ParcelVisible.join(listOf(a,b),names).single()
        assertEquals("000-A",merged.getString("pickupCode"))
        assertEquals("ready",merged.getString("state"))
        assertEquals("unit",merged.getJSONArray("trace").getString(0))
        assertFalse(b.has("pickupCode"))
        b.put("pickupCode","different")
        assertTrue(ParcelVisible.join(listOf(a,b),names).single().getBoolean("codeConflict"))
        b.put("carrier","顺丰")
        assertEquals(2,ParcelVisible.join(listOf(a,b),names).size)
        a.put("trackingNumber","****"); b.put("trackingNumber","****").put("carrier","")
        assertEquals(2,ParcelVisible.join(listOf(a,b),names).size)
    }
    @Test fun directoryResponseNeedsAnExplicitList() {
        assertThrows(RuyiParcels.Failure::class.java) { RuyiParcels.normalize(JSONObject(),false,"owner",1) }
        assertTrue(RuyiParcels.normalize(JSONObject().put("waitTakeOrderResponseList", JSONArray()),false,"owner",1).isEmpty())
    }
    @Test fun providerRejectionNeverBecomesASuccessfulEmptyCache() {
        val rejected = JSONObject().put("success",false).put("code","10005")
        assertThrows(ParcelWaybill.Problem::class.java) { ParcelWaybill.normalize(rejected,"carrier","UNIT00001",true,1) }
    }
}
