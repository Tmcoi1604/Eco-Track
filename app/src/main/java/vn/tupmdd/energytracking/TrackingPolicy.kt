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
    val maxLatencyMs: Long
) {
    enum class BatteryBand { NORMAL, LOW, CRITICAL }

    /** Hai policy có cùng key thì không cần đăng ký lại cập nhật vị trí. */
    val key: String get() = "$mode|$batteryBand|$provider"

    companion object {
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
                val latencyMs: Long
            )

            val base = if (band == BatteryBand.CRITICAL) {
                // Pin cực thấp: vẫn theo dõi nhưng dùng nguồn rẻ nhất, lấy mẫu rất thưa.
                Base(listOf(network, gps), 60, 150f, LOW_BATTERY_BATCH_SIZE, 10 * 60_000L)
            } else {
                when (mode) {
                    MODE_PRECISION -> Base(listOf(gps, network), 5, 5f, 1, 0L)
                    MODE_BALANCED -> Base(listOf(gps, network), 15, 25f, 10, 2 * 60_000L)
                    else -> Base(listOf(network, gps), 30, 50f, 25, 5 * 60_000L)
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
                maxLatencyMs = latency
            )
        }
    }
}
