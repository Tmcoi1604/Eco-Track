package vn.tupmdd.energytracking

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.location.LocationManager
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ghi số liệu đo cho từng phiên theo dõi. Mỗi phiên ứng với MỘT chế độ: đổi chế độ
 * giữa chừng sẽ kết thúc phiên cũ và mở phiên mới, để số liệu so sánh được.
 */
object SessionRecorder {

    data class BatteryReading(val percent: Int?, val chargeUah: Long?, val charging: Boolean)

    /** Phiên ngắn hơn mức này không đủ để tính %/giờ, mAh/giờ (pin chỉ đổi theo từng 1%). */
    const val MIN_ENERGY_MINUTES = 10.0

    data class SessionStats(
        val id: Long,
        val mode: String,
        val startedAt: Long,
        val endedAt: Long?,
        val batteryStart: Int?,
        val batteryEnd: Int?,
        val chargeStartUah: Long?,
        val chargeEndUah: Long?,
        val fixes: Int,
        val gpsFixes: Int,
        val networkFixes: Int,
        val accuracySum: Double,
        val gpsActiveMs: Long,
        val networkActiveMs: Long,
        val httpOk: Int,
        val httpFail: Int,
        val bytesSent: Long,
        val samplesSent: Int,
        val latencySumMs: Long,
        val engine: String,
        val adaptive: Boolean,
        val fusedFixes: Int,
        val fusedActiveMs: Long,
        val stationaryMs: Long,
        val motionWakeups: Int,
        val rawBytes: Long,
        val batteryBand: String,
        val demo: Boolean,
        /** Có lúc cắm sạc trong phiên: số liệu pin không dùng được. */
        val wasCharging: Boolean = false,
        val uploadsWifi: Int = 0,
        val uploadsCellular: Int = 0
    ) {
        /** Nhãn cấu hình thí nghiệm, dùng để gộp nhóm khi so sánh. */
        val configLabel: String
            get() = modeLabel(mode) +
                when (engine) {
                    LocationEngine.FUSED -> " · Fused"
                    LocationEngine.REPLAY -> " · mô phỏng"
                    else -> " · Platform"
                } +
                (if (adaptive) " · thích ứng" else "") +
                when (batteryBand) {
                    TrackingPolicy.BatteryBand.LOW.name -> " · pin ≤${TrackingPolicy.LOW_BATTERY_PERCENT}%"
                    TrackingPolicy.BatteryBand.CRITICAL.name -> " · pin ≤${TrackingPolicy.CRITICAL_BATTERY_PERCENT}%"
                    else -> ""
                } +
                (if (demo) " · demo" else "") +
                (if (wasCharging) " · có sạc" else "")

        /** Phiên dùng được để so sánh cấu hình: không phải demo, không cắm sạc. */
        val comparable: Boolean get() = !demo && !wasCharging && engine != LocationEngine.REPLAY

        /**
         * Có đủ điều kiện để tính số liệu năng lượng không: không cắm sạc và đủ dài.
         * Trả về lý do khi không đủ, để giao diện hiện "không đo được" thay vì số 0 gây hiểu lầm.
         */
        val energyUnavailableReason: String?
            get() = when {
                wasCharging -> "có cắm sạc"
                durationMs() < MIN_ENERGY_MINUTES * 60_000 -> "phiên dưới ${MIN_ENERGY_MINUTES.toInt()} phút"
                else -> null
            }

        // Phiên ghi trước khi có gzip không có raw_bytes (= 0): không tính tỉ lệ nén.
        val compressionRatio: Double? get() = if (bytesSent > 0 && rawBytes > 0) rawBytes.toDouble() / bytesSent else null
        val stationaryRatio: Double?
            get() = durationMs().takeIf { it > 0 }?.let { stationaryMs.toDouble() / it }

        fun durationMs(now: Long = System.currentTimeMillis()): Long = (endedAt ?: now) - startedAt
        val hours: Double get() = durationMs() / 3_600_000.0

        /**
         * Điện lượng tiêu thụ (mAh) theo bộ đếm của pin. null khi không đo được: máy không hỗ
         * trợ, có cắm sạc, hoặc bộ đếm không giảm (ví dụ máy ảo luôn trả cùng một giá trị).
         */
        val consumedMah: Double?
            get() {
                if (wasCharging || chargeStartUah == null || chargeEndUah == null) return null
                val mah = (chargeStartUah - chargeEndUah) / 1000.0
                return mah.takeIf { it > 0 }
            }

        val mahPerHour: Double?
            get() = consumedMah?.let { if (energyUnavailableReason == null && hours > 0) it / hours else null }

        val batteryDrop: Int?
            get() = if (batteryStart != null && batteryEnd != null) batteryStart - batteryEnd else null

        val percentPerHour: Double?
            get() = batteryDrop?.let { if (energyUnavailableReason == null && hours > 0) it / hours else null }
        val avgAccuracy: Double? get() = if (fixes > 0) accuracySum / fixes else null
        val avgLatencySec: Double? get() = if (samplesSent > 0) latencySumMs / samplesSent / 1000.0 else null
        val requests: Int get() = httpOk + httpFail
        val samplesPerRequest: Double? get() = if (httpOk > 0) samplesSent.toDouble() / httpOk else null
        val requestsPerHour: Double? get() = if (hours > 0) requests / hours else null
        val gpsActiveRatio: Double?
            get() = durationMs().takeIf { it > 0 }?.let { gpsActiveMs.toDouble() / it }
    }

    fun readBattery(context: Context): BatteryReading {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        val manager = context.getSystemService(BatteryManager::class.java)
        val charge = manager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        // Máy không hỗ trợ trả về Long.MIN_VALUE hoặc 0.
        val chargeUah = charge?.takeIf { it != Long.MIN_VALUE && it > 0 }
        val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return BatteryReading(percent, chargeUah, plugged)
    }

    private fun db(context: Context) = LocationDatabase.getInstance(context).writableDatabase

    fun start(
        context: Context,
        mode: String,
        engine: String,
        adaptive: Boolean,
        batteryBand: TrackingPolicy.BatteryBand,
        demo: Boolean
    ): Long {
        val battery = readBattery(context)
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("mode", mode)
            put("engine", engine)
            put("adaptive", if (adaptive) 1 else 0)
            put("battery_band", batteryBand.name)
            put("demo", if (demo) 1 else 0)
            put("started_at", now)
            put("last_active_at", now)
            put("battery_start", battery.percent)
            put("charge_start_uah", battery.chargeUah)
            put("was_charging", if (battery.charging) 1 else 0)
        }
        return db(context).insert("sessions", null, values)
    }

    fun end(context: Context, sessionId: Long) {
        val battery = readBattery(context)
        val values = ContentValues().apply {
            put("ended_at", System.currentTimeMillis())
            put("battery_end", battery.percent)
            put("charge_end_uah", battery.chargeUah)
        }
        db(context).update("sessions", values, "id = ? AND ended_at IS NULL", arrayOf(sessionId.toString()))
        if (battery.charging) markCharging(context, sessionId)
    }

    /**
     * Ghi mốc "phiên còn hoạt động" kèm mức pin lúc đó. Nếu hệ thống tắt app giữa chừng,
     * [closeDangling] dùng mốc này làm thời điểm kết thúc thay vì lúc mở lại app.
     */
    fun checkpoint(context: Context, sessionId: Long) {
        val battery = readBattery(context)
        val values = ContentValues().apply {
            put("last_active_at", System.currentTimeMillis())
            put("battery_end", battery.percent)
            put("charge_end_uah", battery.chargeUah)
        }
        db(context).update("sessions", values, "id = ? AND ended_at IS NULL", arrayOf(sessionId.toString()))
        if (battery.charging) markCharging(context, sessionId)
    }

    /** Đánh dấu phiên có lúc cắm sạc: số liệu pin của phiên không còn dùng được. */
    fun markCharging(context: Context, sessionId: Long) {
        db(context).execSQL("UPDATE sessions SET was_charging = 1 WHERE id = ?", arrayOf<Any>(sessionId))
    }

    /**
     * Đóng các phiên bị bỏ dở (ví dụ app bị hệ thống tắt) để số liệu không treo mãi.
     * Thời điểm kết thúc và mức pin cuối lấy theo checkpoint gần nhất, KHÔNG lấy thời điểm
     * hiện tại: nếu không, phiên bị kéo dài tới lúc mở lại app và %/giờ, request/giờ sai.
     * Phiên chưa từng checkpoint thì để trống pin cuối (không đo được) thay vì ghi sai.
     */
    fun closeDangling(context: Context) {
        db(context).execSQL(
            "UPDATE sessions SET ended_at = MAX(started_at, COALESCE(last_active_at, started_at)) " +
                "WHERE ended_at IS NULL"
        )
    }

    fun recordFix(context: Context, sessionId: Long, provider: String?, accuracy: Float) {
        val providerColumn = when (provider) {
            LocationManager.GPS_PROVIDER -> ", gps_fixes = gps_fixes + 1"
            LocationManager.NETWORK_PROVIDER -> ", network_fixes = network_fixes + 1"
            LocationEngine.FUSED -> ", fused_fixes = fused_fixes + 1"
            else -> ""
        }
        db(context).execSQL(
            "UPDATE sessions SET fixes = fixes + 1, accuracy_sum = accuracy_sum + ?$providerColumn WHERE id = ?",
            arrayOf<Any>(accuracy.toDouble(), sessionId)
        )
    }

    fun addProviderTime(context: Context, sessionId: Long, provider: String?, ms: Long) {
        val column = when (provider) {
            LocationManager.GPS_PROVIDER -> "gps_active_ms"
            LocationManager.NETWORK_PROVIDER -> "network_active_ms"
            LocationEngine.FUSED -> "fused_active_ms"
            else -> return
        }
        if (ms <= 0) return
        db(context).execSQL(
            "UPDATE sessions SET $column = $column + ? WHERE id = ?",
            arrayOf<Any>(ms, sessionId)
        )
    }

    fun addStationaryTime(context: Context, sessionId: Long, ms: Long) {
        if (ms <= 0) return
        db(context).execSQL(
            "UPDATE sessions SET stationary_ms = stationary_ms + ? WHERE id = ?",
            arrayOf<Any>(ms, sessionId)
        )
    }

    fun recordMotionWakeup(context: Context, sessionId: Long) {
        db(context).execSQL(
            "UPDATE sessions SET motion_wakeups = motion_wakeups + 1 WHERE id = ?",
            arrayOf<Any>(sessionId)
        )
    }

    /**
     * Ghi một lần gọi HTTP. Request và số byte tính cho phiên của mẫu đầu tiên trong
     * batch; số mẫu đã gửi và độ trễ tính cho đúng phiên của từng mẫu.
     */
    fun recordUpload(
        context: Context,
        batch: LocationDatabase.Batch,
        bytes: Long,
        rawBytes: Long,
        ok: Boolean,
        sentAt: Long,
        /** Loại mạng lúc gửi: [NETWORK_WIFI], [NETWORK_CELLULAR] hoặc null nếu không rõ. */
        network: String? = null
    ) {
        val database = db(context)
        val owner = batch.sessionIds.firstOrNull { it != null } ?: return
        database.beginTransaction()
        try {
            if (ok) {
                val networkColumn = when (network) {
                    NETWORK_WIFI -> ", uploads_wifi = uploads_wifi + 1"
                    NETWORK_CELLULAR -> ", uploads_cellular = uploads_cellular + 1"
                    else -> ""
                }
                database.execSQL(
                    "UPDATE sessions SET http_ok = http_ok + 1, bytes_sent = bytes_sent + ?, " +
                        "raw_bytes = raw_bytes + ?$networkColumn WHERE id = ?",
                    arrayOf<Any>(bytes, rawBytes, owner)
                )
                batch.sessionIds.indices
                    .filter { batch.sessionIds[it] != null }
                    .groupBy { batch.sessionIds[it]!! }
                    .forEach { (sessionId, indexes) ->
                        val latency = indexes.sumOf { sentAt - batch.capturedAt[it] }
                        database.execSQL(
                            "UPDATE sessions SET samples_sent = samples_sent + ?, " +
                                "latency_sum_ms = latency_sum_ms + ? WHERE id = ?",
                            arrayOf<Any>(indexes.size, latency, sessionId)
                        )
                    }
            } else {
                database.execSQL(
                    "UPDATE sessions SET http_fail = http_fail + 1 WHERE id = ?",
                    arrayOf<Any>(owner)
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun get(context: Context, sessionId: Long): SessionStats? =
        query(context, "WHERE id = ?", arrayOf(sessionId.toString())).firstOrNull()

    fun list(context: Context): List<SessionStats> =
        query(context, "WHERE fixes > 0 OR ended_at IS NULL", null)

    fun clear(context: Context) {
        val database = db(context)
        database.delete("sessions", "ended_at IS NOT NULL", null)
        database.delete("track_points", "session_id NOT IN (SELECT id FROM sessions)", null)
    }

    const val NETWORK_WIFI = "wifi"
    const val NETWORK_CELLULAR = "cellular"

    private fun query(context: Context, where: String, args: Array<String>?): List<SessionStats> {
        val result = mutableListOf<SessionStats>()
        LocationDatabase.getInstance(context).readableDatabase.rawQuery(
            "SELECT id, mode, started_at, ended_at, battery_start, battery_end, " +
                "charge_start_uah, charge_end_uah, fixes, gps_fixes, network_fixes, accuracy_sum, " +
                "gps_active_ms, network_active_ms, http_ok, http_fail, bytes_sent, samples_sent, " +
                "latency_sum_ms, engine, adaptive, fused_fixes, fused_active_ms, stationary_ms, " +
                "motion_wakeups, raw_bytes, battery_band, demo, was_charging, uploads_wifi, uploads_cellular FROM sessions $where ORDER BY id DESC",
            args
        ).use { c ->
            while (c.moveToNext()) {
                result += SessionStats(
                    id = c.getLong(0),
                    mode = c.getString(1),
                    startedAt = c.getLong(2),
                    endedAt = c.longOrNull(3),
                    batteryStart = c.intOrNull(4),
                    batteryEnd = c.intOrNull(5),
                    chargeStartUah = c.longOrNull(6),
                    chargeEndUah = c.longOrNull(7),
                    fixes = c.getInt(8),
                    gpsFixes = c.getInt(9),
                    networkFixes = c.getInt(10),
                    accuracySum = c.getDouble(11),
                    gpsActiveMs = c.getLong(12),
                    networkActiveMs = c.getLong(13),
                    httpOk = c.getInt(14),
                    httpFail = c.getInt(15),
                    bytesSent = c.getLong(16),
                    samplesSent = c.getInt(17),
                    latencySumMs = c.getLong(18),
                    engine = c.getString(19),
                    adaptive = c.getInt(20) != 0,
                    fusedFixes = c.getInt(21),
                    fusedActiveMs = c.getLong(22),
                    stationaryMs = c.getLong(23),
                    motionWakeups = c.getInt(24),
                    rawBytes = c.getLong(25),
                    batteryBand = c.getString(26),
                    demo = c.getInt(27) != 0,
                    wasCharging = c.getInt(28) != 0,
                    uploadsWifi = c.getInt(29),
                    uploadsCellular = c.getInt(30)
                )
            }
        }
        return result
    }

    private fun Cursor.longOrNull(i: Int): Long? = if (isNull(i)) null else getLong(i)
    private fun Cursor.intOrNull(i: Int): Int? = if (isNull(i)) null else getInt(i)

    fun modeLabel(mode: String): String = when (mode) {
        TrackingPolicy.MODE_PRECISION -> "Chi tiết"
        TrackingPolicy.MODE_BALANCED -> "Cân bằng"
        else -> "Tiết kiệm"
    }

    fun toCsv(sessions: List<SessionStats>): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        fun num(value: Double?) = value?.let { String.format(Locale.US, "%.3f", it) } ?: ""
        val header = listOf(
            "session_id", "mode", "engine", "adaptive", "battery_band", "demo", "was_charging", "started_at", "ended_at", "duration_min",
            "battery_start_pct", "battery_end_pct", "battery_drop_pct", "battery_pct_per_hour",
            "charge_start_uah", "charge_end_uah", "consumed_mah", "mah_per_hour",
            "fixes", "gps_fixes", "network_fixes", "fused_fixes", "avg_accuracy_m",
            "gps_active_min", "network_active_min", "fused_active_min", "gps_active_ratio",
            "stationary_min", "stationary_ratio", "motion_wakeups",
            "http_ok", "http_fail", "uploads_wifi", "uploads_cellular", "requests_per_hour", "raw_bytes", "bytes_sent", "compression_ratio",
            "samples_sent", "samples_per_request", "avg_latency_s"
        )
        val lines = sessions.sortedBy { it.id }.map { s ->
            listOf(
                s.id.toString(), s.mode, s.engine, if (s.adaptive) "1" else "0", s.batteryBand, if (s.demo) "1" else "0", if (s.wasCharging) "1" else "0", time.format(Date(s.startedAt)),
                s.endedAt?.let { time.format(Date(it)) } ?: "",
                num(s.durationMs() / 60_000.0),
                s.batteryStart?.toString() ?: "", s.batteryEnd?.toString() ?: "",
                s.batteryDrop?.toString() ?: "", num(s.percentPerHour),
                s.chargeStartUah?.toString() ?: "", s.chargeEndUah?.toString() ?: "",
                num(s.consumedMah), num(s.mahPerHour),
                s.fixes.toString(), s.gpsFixes.toString(), s.networkFixes.toString(), s.fusedFixes.toString(),
                num(s.avgAccuracy),
                num(s.gpsActiveMs / 60_000.0), num(s.networkActiveMs / 60_000.0),
                num(s.fusedActiveMs / 60_000.0), num(s.gpsActiveRatio),
                num(s.stationaryMs / 60_000.0), num(s.stationaryRatio), s.motionWakeups.toString(),
                s.httpOk.toString(), s.httpFail.toString(), s.uploadsWifi.toString(), s.uploadsCellular.toString(), num(s.requestsPerHour),
                s.rawBytes.toString(), s.bytesSent.toString(), num(s.compressionRatio),
                s.samplesSent.toString(), num(s.samplesPerRequest), num(s.avgLatencySec)
            ).joinToString(",")
        }
        return (listOf(header.joinToString(",")) + lines).joinToString("\n") + "\n"
    }
}
