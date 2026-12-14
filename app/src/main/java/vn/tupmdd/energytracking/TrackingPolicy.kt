package vn.tupmdd.energytracking

import android.location.LocationManager

/**
 * Tham số theo dõi được suy ra từ chế độ người dùng chọn và mức pin hiện tại.
 *
 * Mỗi chế độ chỉ dùng MỘT nguồn vị trí (provider) để tránh bật song song GPS và
 * network provider. Dữ liệu được gửi khi đủ [batchSize] mẫu HOẶC khi mẫu cũ nhất
 * trong hàng đợi đã chờ quá [maxLatencyMs].
 */
data class TrackingPolicy(
    val mode: String,
    val batteryBand: BatteryBand,
    val provider: String?,
    val intervalSeconds: Long,
    val minDistanceMeters: Float,
    val batchSize: Int,
    val maxLatencyMs: Long,
    /** Mức ưu tiên cho Fused Location (Google Play Services). */
    val priority: Priority,
    /** true khi đang ở trạng thái đứng yên: lấy mẫu rất thưa để tiết kiệm. */
    val stationary: Boolean = false,
    /** Chế độ demo: rút ngắn các mốc thời gian để trình diễn trong vài phút. */
    val demo: Boolean = false
) {
    enum class BatteryBand { NORMAL, LOW, CRITICAL }
    enum class Priority { HIGH_ACCURACY, BALANCED, LOW_POWER }

    /** Hai policy có cùng key thì không cần đăng ký lại cập nhật vị trí. */
    val key: String get() = "$mode|$batteryBand|$provider|$priority|$stationary|$demo"

    /** Các mốc thời gian của cấu hình này (thật hoặc demo). */
    val timings: Timings get() = timingsOf(demo)

    /** Thời gian Fused Location được phép gom vị trí ở phần cứng trước khi giao cho app. */
    val maxUpdateDelayMs: Long get() = maxLatencyMs / 2

    /**
     * Biến thể khi đứng yên: nguồn rẻ nhất, mỗi 5 phút một lần để kiểm tra đã di chuyển chưa.
     * Không lọc theo khoảng cách để vẫn nhận được "nhịp tim" vị trí.
     */
    fun stationaryVariant(enabledProviders: Set<String>): TrackingPolicy = copy(
        provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { it in enabledProviders } ?: provider,
        intervalSeconds = timings.stationaryIntervalSeconds,
        minDistanceMeters = 0f,
        priority = Priority.LOW_POWER,
        stationary = true
    )

    /**
     * Các mốc thời gian của thuật toán. Chế độ demo chỉ rút ngắn thời gian để thấy được hành vi
     * trong buổi trình bày; nguồn vị trí, chu kỳ, khoảng cách và kích thước batch giữ nguyên.
     */
    data class Timings(
        /** Không ra khỏi bán kính trong khoảng này thì coi là đứng yên. */
        val stationaryAfterMs: Long,
        /** Chu kỳ "nhịp tim" khi đứng yên. */
        val stationaryIntervalSeconds: Long,
        /** Nguồn rẻ không trả vị trí trong khoảng này thì nâng lên nguồn chính xác hơn. */
        val noFixTimeoutMs: Long,
        /** Thời gian chờ sau lần gửi lỗi đầu tiên (sau đó tăng gấp đôi). */
        val minRetryBackoffMs: Long,
        /** Thời gian chờ tối đa giữa hai lần thử gửi lại. */
        val maxRetryBackoffMs: Long
    )

    companion object {
        private val REAL_TIMINGS = Timings(3 * 60_000L, 300L, 60_000L, 60_000L, 15 * 60_000L)
        private val DEMO_TIMINGS = Timings(20_000L, 30L, 15_000L, 10_000L, 20_000L)

        /** Chế độ demo chia độ trễ gửi tối đa cho hệ số này (Cân bằng 2 phút → 20 giây). */
        const val DEMO_LATENCY_DIVISOR = 6
        /** Chế độ demo lấy mẫu tối đa mỗi chừng này giây, để thấy batch đầy dần trong vài chục giây. */
        const val DEMO_MAX_INTERVAL_SECONDS = 5L

        fun timingsOf(demo: Boolean): Timings = if (demo) DEMO_TIMINGS else REAL_TIMINGS

        const val MODE_ECO = "eco"
        const val MODE_BALANCED = "balanced"
        const val MODE_PRECISION = "precision"

        const val LOW_BATTERY_PERCENT = 20
        const val CRITICAL_BATTERY_PERCENT = 15
        private const val LOW_BATTERY_BATCH_SIZE = 50

        fun bandOf(batteryPercent: Int): BatteryBand = when {
            batteryPercent <= CRITICAL_BATTERY_PERCENT -> BatteryBand.CRITICAL
            batteryPercent <= LOW_BATTERY_PERCENT -> BatteryBand.LOW
            else -> BatteryBand.NORMAL
        }

        fun resolve(
            mode: String,
            batteryPercent: Int,
            enabledProviders: Set<String>,
            demo: Boolean = false
        ): TrackingPolicy {
            val band = bandOf(batteryPercent)
            val gps = LocationManager.GPS_PROVIDER
            val network = LocationManager.NETWORK_PROVIDER

            data class Base(
                val preferred: List<String>,
                val interval: Long,
                val distance: Float,
                val batch: Int,
                val latencyMs: Long,
                val priority: Priority
            )

            val base = if (band == BatteryBand.CRITICAL) {
                // Pin cực thấp: vẫn theo dõi nhưng dùng nguồn rẻ nhất, lấy mẫu rất thưa.
                Base(listOf(network, gps), 60, 150f, LOW_BATTERY_BATCH_SIZE, 10 * 60_000L, Priority.LOW_POWER)
            } else {
                when (mode) {
                    MODE_PRECISION -> Base(listOf(gps, network), 5, 5f, 1, 0L, Priority.HIGH_ACCURACY)
                    MODE_BALANCED -> Base(listOf(gps, network), 15, 25f, 10, 2 * 60_000L, Priority.BALANCED)
                    else -> Base(listOf(network, gps), 30, 50f, 25, 5 * 60_000L, Priority.LOW_POWER)
                }
            }

            val batch = if (band == BatteryBand.LOW) maxOf(base.batch, LOW_BATTERY_BATCH_SIZE) else base.batch
            val realLatency = if (band == BatteryBand.LOW) maxOf(base.latencyMs * 2, 5 * 60_000L) else base.latencyMs
            val latency = if (demo) realLatency / DEMO_LATENCY_DIVISOR else realLatency

            return TrackingPolicy(
                mode = mode,
                batteryBand = band,
                provider = base.preferred.firstOrNull { it in enabledProviders },
                // Demo: lấy mẫu dày và bỏ lọc khoảng cách để đứng trong phòng vẫn thấy mẫu về đều.
                intervalSeconds = if (demo) minOf(base.interval, DEMO_MAX_INTERVAL_SECONDS) else base.interval,
                minDistanceMeters = if (demo) 0f else base.distance,
                batchSize = batch,
                maxLatencyMs = latency,
                priority = base.priority,
                demo = demo
            )
        }
    }
}
