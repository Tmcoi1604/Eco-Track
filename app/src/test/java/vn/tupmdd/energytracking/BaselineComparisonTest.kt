package vn.tupmdd.energytracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineComparisonTest {
    private val precision = BaselineComparison.Metrics(
        mahPerHour = 200.0, requestsPerHour = 720.0, gpsPct = 100.0, accuracyM = 5.0, latencySec = 1.0
    )

    @Test
    fun percentChangeIsNegativeForReduction() {
        assertEquals(-50.0, BaselineComparison.percentChange(200.0, 100.0)!!, 1e-9)
        assertEquals(25.0, BaselineComparison.percentChange(4.0, 5.0)!!, 1e-9)
        assertNull(BaselineComparison.percentChange(null, 1.0))
        assertNull(BaselineComparison.percentChange(0.0, 1.0))
    }

    @Test
    fun describesGainsThenTradeOffs() {
        val eco = BaselineComparison.Metrics(
            mahPerHour = 116.0, requestsPerHour = 12.0, gpsPct = 0.0, accuracyM = 50.0, latencySec = 141.0
        )
        assertEquals(
            "So với Chi tiết: điện năng −42%, request −98%, GPS bật 100% → 0% · đổi lại sai số +45 m, trễ +140 giây",
            BaselineComparison.describe(precision, eco)
        )
    }

    @Test
    fun saysWhenEnergyIsMissing() {
        val noEnergy = BaselineComparison.Metrics(null, null, null, 30.0, 60.0)
        val text = BaselineComparison.describe(precision.copy(mahPerHour = null, requestsPerHour = null), noEnergy)!!
        assertTrue(text, text.startsWith("So với Chi tiết: chưa đủ số liệu năng lượng · đổi lại"))
    }

    @Test
    fun improvementsAreNotListedAsTradeOffs() {
        val better = precision.copy(requestsPerHour = 144.0, accuracyM = 3.0)
        assertEquals("So với Chi tiết: request −80%, sai số −2 m", BaselineComparison.describe(precision, better))
    }

    @Test
    fun nothingToCompare() {
        assertNull(BaselineComparison.describe(precision, precision))
    }
}
