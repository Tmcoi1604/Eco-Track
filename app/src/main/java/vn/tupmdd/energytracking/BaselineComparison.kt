package vn.tupmdd.energytracking

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * So sánh một cấu hình với mốc "Chi tiết" (GPS 5 giây, gửi ngay từng mẫu) để thấy rõ tối ưu nằm ở
 * đâu và phải đánh đổi gì. Logic thuần, không phụ thuộc Android, để kiểm thử được.
 */
object BaselineComparison {

    /** Số liệu của một cấu hình cần cho phép so sánh (null = chưa đo được). */
    data class Metrics(
        val mahPerHour: Double?,
        val requestsPerHour: Double?,
        val gpsPct: Double?,
        val accuracyM: Double?,
        val latencySec: Double?
    )

    /** Phần trăm thay đổi so với mốc: âm là giảm. null nếu thiếu số hoặc mốc bằng 0. */
    fun percentChange(base: Double?, value: Double?): Double? {
        if (base == null || value == null || base <= 0.0) return null
        return (value - base) / base * 100.0
    }

    /**
     * Một dòng mô tả, ví dụ:
     * "So với Chi tiết: điện năng −42%, request −98%, GPS bật 100% → 0% · đổi lại sai số +45 m, trễ +140 giây".
     * Phần "tiết kiệm" (cần giảm) đứng trước, phần "đánh đổi" (tăng) đứng sau. null nếu không có gì để so.
     */
    fun describe(base: Metrics, config: Metrics): String? {
        val gains = mutableListOf<String>()
        val costs = mutableListOf<String>()

        percentChange(base.mahPerHour, config.mahPerHour)
            ?.takeIf { abs(it) >= 1 }?.let { gains += "điện năng ${signedPercent(it)}" }
        percentChange(base.requestsPerHour, config.requestsPerHour)
            ?.takeIf { abs(it) >= 1 }?.let { gains += "request ${signedPercent(it)}" }
        if (base.gpsPct != null && config.gpsPct != null && abs(config.gpsPct - base.gpsPct) >= 1) {
            gains += "GPS bật ${base.gpsPct.roundToInt()}% → ${config.gpsPct.roundToInt()}%"
        }
        // Sai số và độ trễ: giảm là lợi, tăng là cái giá phải trả.
        if (base.accuracyM != null && config.accuracyM != null) {
            val diff = config.accuracyM - base.accuracyM
            if (abs(diff) >= 1) (if (diff < 0) gains else costs) += "sai số ${signed(diff)} m"
        }
        if (base.latencySec != null && config.latencySec != null) {
            val diff = config.latencySec - base.latencySec
            if (abs(diff) >= 1) (if (diff < 0) gains else costs) += "trễ ${signed(diff)} giây"
        }
        if (gains.isEmpty() && costs.isEmpty()) return null
        return buildString {
            append("So với Chi tiết: ")
            append(gains.joinToString(", ").ifEmpty { "chưa đủ số liệu năng lượng" })
            if (costs.isNotEmpty()) append(" · đổi lại ").append(costs.joinToString(", "))
        }
    }

    private fun signedPercent(value: Double): String = signed(value) + "%"

    /** Dấu trừ thật (−) cho dễ đọc; làm tròn số nguyên. */
    private fun signed(value: Double): String {
        val rounded = value.roundToInt()
        return when {
            rounded > 0 -> "+$rounded"
            rounded < 0 -> "−${-rounded}"
            else -> String.format(Locale.US, "%.0f", 0.0)
        }
    }
}
