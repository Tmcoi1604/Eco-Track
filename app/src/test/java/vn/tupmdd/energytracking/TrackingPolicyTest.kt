package vn.tupmdd.energytracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kiểm tra bảng tham số của TrackingPolicy: chế độ, ngưỡng pin, chọn nguồn, chế độ demo. */
class TrackingPolicyTest {
    private val gps = "gps"
    private val network = "network"
    private val both = setOf(gps, network)

    @Test
    fun ecoUsesNetworkWithBatchAndFiveMinuteLatency() {
        val p = TrackingPolicy.resolve(TrackingPolicy.MODE_ECO, 80, both)
        assertEquals(network, p.provider)
        assertEquals(30L, p.intervalSeconds)
        assertEquals(50f, p.minDistanceMeters)
        assertEquals(25, p.batchSize)
        assertEquals(5 * 60_000L, p.maxLatencyMs)
        assertEquals(TrackingPolicy.Priority.LOW_POWER, p.priority)
    }

    @Test
    fun balancedAndPrecisionUseGps() {
        val balanced = TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 80, both)
        assertEquals(gps, balanced.provider)
        assertEquals(10, balanced.batchSize)
        assertEquals(2 * 60_000L, balanced.maxLatencyMs)

        val precision = TrackingPolicy.resolve(TrackingPolicy.MODE_PRECISION, 80, both)
        assertEquals(gps, precision.provider)
        assertEquals(1, precision.batchSize)
        assertEquals(0L, precision.maxLatencyMs)
        assertEquals(TrackingPolicy.Priority.HIGH_ACCURACY, precision.priority)
    }

    @Test
    fun fallsBackToOtherProviderWhenPreferredIsDisabled() {
        assertEquals(gps, TrackingPolicy.resolve(TrackingPolicy.MODE_ECO, 80, setOf(gps)).provider)
        assertEquals(network, TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 80, setOf(network)).provider)
        assertNull(TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 80, emptySet()).provider)
    }

    @Test
    fun batteryBandsHaveInclusiveThresholds() {
        assertEquals(TrackingPolicy.BatteryBand.NORMAL, TrackingPolicy.bandOf(21))
        assertEquals(TrackingPolicy.BatteryBand.LOW, TrackingPolicy.bandOf(20))
        assertEquals(TrackingPolicy.BatteryBand.LOW, TrackingPolicy.bandOf(16))
        assertEquals(TrackingPolicy.BatteryBand.CRITICAL, TrackingPolicy.bandOf(15))
        assertEquals(TrackingPolicy.BatteryBand.CRITICAL, TrackingPolicy.bandOf(0))
    }

    @Test
    fun lowBatteryGrowsBatchAndDoublesLatency() {
        val p = TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 18, both)
        assertEquals(50, p.batchSize)
        // 2 phút × 2 = 4 phút, nhưng không dưới 5 phút.
        assertEquals(5 * 60_000L, p.maxLatencyMs)
        assertEquals(gps, p.provider) // ngưỡng LOW chưa đổi nguồn

        val eco = TrackingPolicy.resolve(TrackingPolicy.MODE_ECO, 18, both)
        assertEquals(10 * 60_000L, eco.maxLatencyMs)
    }

    @Test
    fun criticalBatteryForcesCheapSourceInEveryMode() {
        for (mode in listOf(TrackingPolicy.MODE_ECO, TrackingPolicy.MODE_BALANCED, TrackingPolicy.MODE_PRECISION)) {
            val p = TrackingPolicy.resolve(mode, 14, both)
            assertEquals(mode, network, p.provider)
            assertEquals(60L, p.intervalSeconds)
            assertEquals(150f, p.minDistanceMeters)
            assertEquals(50, p.batchSize)
            assertEquals(10 * 60_000L, p.maxLatencyMs)
        }
    }

    @Test
    fun stationaryVariantSamplesRarelyWithoutDistanceFilter() {
        val p = TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 80, both).stationaryVariant(both)
        assertTrue(p.stationary)
        assertEquals(network, p.provider)
        assertEquals(300L, p.intervalSeconds)
        assertEquals(0f, p.minDistanceMeters)
        assertEquals(TrackingPolicy.Priority.LOW_POWER, p.priority)
    }

    @Test
    fun demoModeShortensTimingsButKeepsSourceAndBatch() {
        val real = TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 80, both)
        val demo = TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 80, both, demo = true)
        assertEquals(20_000L, demo.maxLatencyMs)
        assertEquals(real.provider, demo.provider)
        assertEquals(real.batchSize, demo.batchSize)
        assertEquals(real.priority, demo.priority)
        assertEquals(5L, demo.intervalSeconds)
        assertEquals(0f, demo.minDistanceMeters)
        assertEquals(30L, demo.stationaryVariant(both).intervalSeconds)
        assertEquals(20_000L, demo.timings.stationaryAfterMs)
        assertEquals(3 * 60_000L, real.timings.stationaryAfterMs)
    }

    @Test
    fun keyChangesOnlyWhenLocationRequestMustRestart() {
        val a = TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 80, both)
        val b = TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 60, both)
        assertEquals("cùng ngưỡng pin thì không đăng ký lại vị trí", a.key, b.key)
        assertNotEquals(a.key, TrackingPolicy.resolve(TrackingPolicy.MODE_BALANCED, 18, both).key)
        assertNotEquals(a.key, a.stationaryVariant(both).key)
        assertFalse(a.key == TrackingPolicy.resolve(TrackingPolicy.MODE_ECO, 80, both).key)
    }
}
