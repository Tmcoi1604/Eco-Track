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
    val stationary: Boolean = false
) {
    enum class BatteryBand { NORMAL, LOW, CRITICAL }
    enum class Priority { HIGH_ACCURACY, BALANCED, LOW_POWER }

    /** Hai policy có cùng key thì không cần đăng ký lại cập nhật vị trí. */
    val key: String get() = "$mode|$batteryBand|$provider|$priority|$stationary"

    /** Thời gian Fused Location được phép gom vị trí ở phần cứng trước khi giao cho app. */
    val maxUpdateDelayMs: Long get() = maxLatencyMs / 2

    /**
     * Biến thể khi đứng yên: nguồn rẻ nhất, mỗi 5 phút một lần để kiểm tra đã di chuyển chưa.
     * Không lọc theo khoảng cách để vẫn nhận được "nhịp tim" vị trí.
     */
    fun stationaryVariant(enabledProviders: Set<String>): TrackingPolicy = copy(
        provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { it in enabledProviders } ?: provider,
        intervalSeconds = STATIONARY_INTERVAL_SECONDS,
        minDistanceMeters = 0f,
        priority = Priority.LOW_POWER,
        stationary = true
    )

    companion object {
        const val MODE_ECO = "eco"
        const val MODE_BALANCED = "balanced"
        const val MODE_PRECISION = "precision"

        const val STATIONARY_INTERVAL_SECONDS = 300L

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
            enabledProviders: Set<String>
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
            val latency = if (band == BatteryBand.LOW) maxOf(base.latencyMs * 2, 5 * 60_000L) else base.latencyMs

            return TrackingPolicy(
                mode = mode,
                batteryBand = band,
                provider = base.preferred.firstOrNull { it in enabledProviders },
                intervalSeconds = base.interval,
                minDistanceMeters = base.distance,
                batchSize = batch,
                maxLatencyMs = latency,
                priority = base.priority
            )
        }
    }
}
