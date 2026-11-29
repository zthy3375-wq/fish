package org.handancampus.app.life

import org.junit.Assert.*
import org.junit.Test

class ParcelImportTest {
    private fun parse(value: String) = ParcelImport.parse(value, "text", 100)
    @Test fun pairsTwoParcelsWithTheSameCode() {
        val rows = parse("中通快递\n快递单号: TEST00001234\n取件码: 00-A3\n圆通快递\n运单号: TEST00001235\n取件码: 00-A3")
        assertEquals(listOf("TEST00001234", "TEST00001235"), rows.map { it.getString("trackingNumber") })
        assertEquals(listOf("00-A3","00-A3"), rows.map { it.getString("pickupCode") })
        assertEquals(2, ParcelImport.merge(rows,rows).size)
    }
    @Test fun neitherPrivateCodesNorOrdersAreIdentifiers() {
        assertTrue(parse("出库身份码: 12345678\n验证码: 123456\n订单编号: 001234567890").isEmpty())
        assertTrue(parse("订单号: TEST0000001\n请勿泄露验证码 1-2-003").isEmpty())
    }
    @Test fun maskedNumbersAreNeverUsedToJoinSources() {
        val rows = parse("运单号: 001***999\n取件码: 0-1-001")
        val other = ParcelImport.parse("运单号: 001***999\n取件码: 0-1-001", "image", 150, "other input")
        assertEquals(2, ParcelImport.merge(rows, other).size)
        assertEquals(1, ParcelImport.merge(rows, rows).size)
    }
    @Test fun mergePreservesCodeAndCompletion() {
        val rows = parse("运单号: 0000123456789\n取件码: 0-1-003\n入库时间: 11月28日 16:02\n驿站: 学院站")
        val done = ParcelImport.parse("运单号: 0000123456789\n已取件\n轨迹: 已领取", "image", 200)
        val merged = ParcelImport.merge(ParcelImport.merge(rows, done), rows).single()
        assertEquals("picked_up", merged.getString("state"))
        assertEquals("0-1-003", merged.getString("pickupCode"))
        assertEquals("11月28日 16:02", merged.getString("arrivalText"))
        assertEquals("学院站", merged.getString("station"))
        assertEquals(2, merged.getJSONArray("sources").length())
        assertEquals("已领取", merged.getJSONArray("trace").getString(0))
    }
    @Test fun ambiguousColumnsDoNotPairUnrelatedValues() {
        val rows = parse("运单号: TEST00001\n运单号: TEST00002\n取件码: A-001\n取件码: B-002")
        assertEquals(4, rows.size)
        assertTrue(rows.none { it.getString("pickupCode").isNotEmpty() && it.getString("trackingNumber").isNotEmpty() })
    }
}
