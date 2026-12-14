package vn.tupmdd.energytracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kiểm tra cách tính chỉ số của một phiên đo, nhất là khi số liệu năng lượng không dùng được. */
class SessionStatsTest {
    private val hour = 3_600_000L

    private fun session(
        minutes: Double = 60.0,
        chargeStart: Long? = 4_000_000L,
        chargeEnd: Long? = 3_900_000L,
        batteryStart: Int? = 90,
        batteryEnd: Int? = 86,
        wasCharging: Boolean = false,
        demo: Boolean = false,
        httpOk: Int = 6,
        samplesSent: Int = 60,
        latencySumMs: Long = 60 * 30_000L
    ) = SessionRecorder.SessionStats(
        id = 1, mode = TrackingPolicy.MODE_BALANCED, startedAt = 0L, endedAt = (minutes * 60_000).toLong(),
        batteryStart = batteryStart, batteryEnd = batteryEnd,
        chargeStartUah = chargeStart, chargeEndUah = chargeEnd,
        fixes = 60, gpsFixes = 60, networkFixes = 0, accuracySum = 600.0,
        gpsActiveMs = (minutes * 60_000).toLong(), networkActiveMs = 0,
        httpOk = httpOk, httpFail = 0, bytesSent = 1000, samplesSent = samplesSent, latencySumMs = latencySumMs,
        engine = LocationEngine.PLATFORM, adaptive = true, fusedFixes = 0, fusedActiveMs = 0,
        stationaryMs = 0, motionWakeups = 0, rawBytes = 3000, batteryBand = "NORMAL",
        demo = demo, wasCharging = wasCharging
    )

    @Test
    fun computesEnergyAndRates() {
        val s = session()
        assertEquals(100.0, s.consumedMah!!, 1e-9)
        assertEquals(100.0, s.mahPerHour!!, 1e-9)
        assertEquals(4.0, s.percentPerHour!!, 1e-9)
        assertEquals(10.0, s.avgAccuracy!!, 1e-9)
        assertEquals(30.0, s.avgLatencySec!!, 1e-9)
        assertEquals(10.0, s.samplesPerRequest!!, 1e-9)
        assertEquals(6.0, s.requestsPerHour!!, 1e-9)
        assertEquals(3.0, s.compressionRatio!!, 1e-9)
        assertTrue(s.comparable)
        assertNull(s.energyUnavailableReason)
    }

    @Test
    fun chargingInvalidatesEnergyAndComparison() {
        val s = session(wasCharging = true)
        assertNull(s.consumedMah)
        assertNull(s.mahPerHour)
        assertNull(s.percentPerHour)
        assertFalse(s.comparable)
        assertEquals("có cắm sạc", s.energyUnavailableReason)
        assertTrue(s.configLabel.contains("có sạc"))
    }

    @Test
    fun frozenCounterIsNotReportedAsZero() {
        // Máy ảo: bộ đếm điện lượng đứng yên → "không đo được", không phải 0 mAh.
        val s = session(chargeStart = 10_000, chargeEnd = 10_000)
        assertNull(s.consumedMah)
        assertNull(s.mahPerHour)
    }

    @Test
    fun shortSessionHasNoHourlyEnergyRate() {
        // Phiên 0,7 phút tụt 1% từng bị tính thành 86 %/giờ.
        val s = session(minutes = 0.7, batteryStart = 90, batteryEnd = 89)
        assertNull(s.percentPerHour)
        assertNull(s.mahPerHour)
        assertNotNull(s.energyUnavailableReason)
        assertNotNull(s.requestsPerHour)
    }

    @Test
    fun demoSessionsAreLabelledAndExcluded() {
        val s = session(demo = true)
        assertFalse(s.comparable)
        assertTrue(s.configLabel.endsWith("demo"))
    }

    @Test
    fun missingCounterGivesNull() {
        assertNull(session(chargeStart = null).consumedMah)
        assertEquals(hour.toDouble() / 3_600_000.0, session().hours, 1e-9)
    }
}
