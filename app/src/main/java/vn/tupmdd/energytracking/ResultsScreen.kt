package vn.tupmdd.energytracking

import android.app.Activity
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Màn "Kết quả đo": biểu đồ số lần gửi mỗi giờ theo cấu hình, cấu hình gửi ít nhất,
 * danh sách phiên gần đây (bấm để xem chi tiết), xuất CSV và xoá kết quả.
 */
class ResultsScreen(private val activity: Activity, private val root: View) {

    /** Số liệu gộp của các phiên cùng cấu hình (chế độ + nguồn vị trí + thích ứng). */
    private data class ConfigStats(
        val label: String,
        val sessions: Int,
        val minutes: Double,
        val requestsPerHour: Double?,
        val samplesPerRequest: Double?,
        val mahPerHour: Double?,
        val latencySec: Double?,
        val accuracy: Double?,
        val stationaryPct: Double?,
        val compression: Double?,
        val gpsPct: Double?
    )

    private val inflater = LayoutInflater.from(activity)
    private val vi = Locale("vi", "VN")
    private var showAll = false

    private val subtitle: TextView = root.findViewById(R.id.resultsSubtitle)
    private val emptyText: View = root.findViewById(R.id.resultsEmptyText)
    private val content: View = root.findViewById(R.id.resultsContent)
    private val bars: LinearLayout = root.findViewById(R.id.barsContainer)
    private val bestCard: View = root.findViewById(R.id.bestCard)
    private val sessionsContainer: LinearLayout = root.findViewById(R.id.sessionsContainer)
    private val showAllText: TextView = root.findViewById(R.id.showAllText)

    init {
        root.findViewById<View>(R.id.exportIconButton).setOnClickListener { exportCsv() }
        showAllText.setOnClickListener {
            showAll = !showAll
            render()
        }
    }

    fun render() {
        val sessions = SessionRecorder.list(activity)
        val configs = aggregate(sessions)
        subtitle.text = "${sessions.size} phiên · ${configs.size} cấu hình"
        emptyText.visibility = if (sessions.isEmpty()) View.VISIBLE else View.GONE
        content.visibility = if (sessions.isEmpty()) View.GONE else View.VISIBLE
        if (sessions.isEmpty()) return

        renderBars(configs)
        renderBest(configs)
        renderSessions(sessions)
    }

    private fun aggregate(sessions: List<SessionRecorder.SessionStats>): List<ConfigStats> =
        sessions.groupBy { it.configLabel }.map { (label, group) ->
            val hours = group.sumOf { it.hours }
            val withCharge = group.filter { it.consumedMah != null }
            val chargeHours = withCharge.sumOf { it.hours }
            val requests = group.sumOf { it.requests }
            val ok = group.sumOf { it.httpOk }
            val samples = group.sumOf { it.samplesSent }
            val fixes = group.sumOf { it.fixes }
            val totalMs = group.sumOf { it.durationMs() }
            val compressed = group.filter { it.rawBytes > 0 }
            val sent = compressed.sumOf { it.bytesSent }
            ConfigStats(
                label = label,
                sessions = group.size,
                minutes = hours * 60,
                requestsPerHour = if (hours > 0) requests / hours else null,
                samplesPerRequest = if (ok > 0) samples.toDouble() / ok else null,
                mahPerHour = if (chargeHours > 0) withCharge.sumOf { it.consumedMah!! } / chargeHours else null,
                latencySec = if (samples > 0) group.sumOf { it.latencySumMs } / samples / 1000.0 else null,
                accuracy = if (fixes > 0) group.sumOf { it.accuracySum } / fixes else null,
                stationaryPct = if (totalMs > 0) group.sumOf { it.stationaryMs } * 100.0 / totalMs else null,
                compression = if (sent > 0) compressed.sumOf { it.rawBytes }.toDouble() / sent else null,
                gpsPct = if (totalMs > 0) group.sumOf { it.gpsActiveMs } * 100.0 / totalMs else null
            )
        }

    private fun renderBars(configs: List<ConfigStats>) {
        bars.removeAllViews()
        val withRate = configs.filter { it.requestsPerHour != null }.sortedByDescending { it.requestsPerHour }
        val max = withRate.maxOfOrNull { it.requestsPerHour!! }?.takeIf { it > 0 } ?: 1.0
        val minWidth = (8 * activity.resources.displayMetrics.density).toInt()
        for (config in withRate) {
            val row = inflater.inflate(R.layout.item_result_bar, bars, false)
            val value = config.requestsPerHour!!
            val ratio = (value / max).coerceIn(0.0, 1.0)
            row.findViewById<TextView>(R.id.barLabel).text = config.label
            row.findViewById<TextView>(R.id.barValue).text = fmt(value, 1)
            val fill = row.findViewById<View>(R.id.barFill)
            // Cấu hình gửi ít (≤ một nửa mức cao nhất) tô màu nhấn, còn lại màu trung tính.
            fill.setBackgroundResource(
                if (ratio <= 0.5) R.drawable.bg_bar_fill_accent else R.drawable.bg_bar_fill_neutral
            )
            val track = fill.parent as View
            track.post {
                fill.layoutParams = fill.layoutParams.apply {
                    width = maxOf(minWidth, (track.width * ratio).toInt())
                }
            }
            bars.addView(row)
        }
    }

    private fun renderBest(configs: List<ConfigStats>) {
        val best = configs.filter { (it.requestsPerHour ?: 0.0) > 0 }.minByOrNull { it.requestsPerHour!! }
        bestCard.visibility = if (best == null) View.GONE else View.VISIBLE
        best ?: return
        root.findViewById<TextView>(R.id.bestTitle).text = best.label
        root.findViewById<TextView>(R.id.bestMeta).text =
            "${best.sessions} phiên · ${fmt(best.minutes, 0)} phút"
        root.findViewById<TextView>(R.id.bestEnergy).text = "${fmt(best.mahPerHour, 1)} mAh/h"
        root.findViewById<TextView>(R.id.bestPerRequest).text = fmt(best.samplesPerRequest, 1)
        root.findViewById<TextView>(R.id.bestLatency).text = "${fmt(best.latencySec, 0)} giây"
        root.findViewById<TextView>(R.id.bestAccuracy).text = "${fmt(best.accuracy, 1)} m"
        root.findViewById<TextView>(R.id.bestFooter).text =
            "Đứng yên ${fmt(best.stationaryPct, 0)}% · Nén gzip ${ratio(best.compression)} · GPS bật ${fmt(best.gpsPct, 0)}%"
    }

    private fun renderSessions(sessions: List<SessionRecorder.SessionStats>) {
        sessionsContainer.removeAllViews()
        val shown = if (showAll) sessions else sessions.take(RECENT_COUNT)
        showAllText.visibility = if (sessions.size > RECENT_COUNT) View.VISIBLE else View.GONE
        showAllText.text = if (showAll) "Thu gọn" else "Xem tất cả"
        val time = SimpleDateFormat("HH:mm", Locale.getDefault())
        shown.forEachIndexed { index, s ->
            if (index > 0) {
                sessionsContainer.addView(View(activity).apply {
                    setBackgroundResource(R.color.eco_divider)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                })
            }
            val row = inflater.inflate(R.layout.item_session, sessionsContainer, false)
            val badge = row.findViewById<TextView>(R.id.sessionBadge)
            badge.text = "#${s.id}"
            if (s.engine == LocationEngine.FUSED) {
                badge.setBackgroundResource(R.drawable.bg_badge_blue)
                badge.setTextColor(activity.getColor(R.color.eco_blue))
            }
            row.findViewById<TextView>(R.id.sessionTitle).text = s.configLabel
            val running = if (s.endedAt == null) " · đang chạy" else ""
            row.findViewById<TextView>(R.id.sessionMeta).text =
                "${fmt(s.durationMs() / 60_000.0, 1)} phút · ${s.fixes} mẫu · ${time.format(Date(s.startedAt))}$running"
            row.setOnClickListener { showDetail(s) }
            sessionsContainer.addView(row)
        }
    }

    private fun showDetail(s: SessionRecorder.SessionStats) {
        val time = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        val status = if (s.endedAt == null) "đang chạy" else "kết thúc ${time.format(Date(s.endedAt))}"
        val bytes = if (s.rawBytes > 0) "${s.rawBytes} → ${s.bytesSent}" else "${s.bytesSent}"
        val message = buildString {
            append("${time.format(Date(s.startedAt))} · ${fmt(s.durationMs() / 60_000.0, 1)} phút · $status\n\n")
            append("Pin: ${s.batteryStart ?: "--"}% → ${s.batteryEnd ?: "--"}%\n")
            append("Điện lượng: ${fmt(s.consumedMah, 1)} mAh (${fmt(s.mahPerHour, 1)} mAh/h)\n\n")
            append("Vị trí: ${s.fixes} (GPS ${s.gpsFixes}, mạng ${s.networkFixes}, fused ${s.fusedFixes})\n")
            append("Sai số TB: ${fmt(s.avgAccuracy, 1)} m\n")
            append("Bật nguồn: GPS ${fmt(s.gpsActiveMs / 60_000.0, 1)} · mạng ${fmt(s.networkActiveMs / 60_000.0, 1)}")
            append(" · fused ${fmt(s.fusedActiveMs / 60_000.0, 1)} phút\n")
            append("Đứng yên ${fmt(s.stationaryMs / 60_000.0, 1)} phút · đánh thức ${s.motionWakeups} lần\n\n")
            append("HTTP: ${s.httpOk} thành công, ${s.httpFail} lỗi\n")
            append("Byte: $bytes (nén ${ratio(s.compressionRatio)})\n")
            append("Đã gửi ${s.samplesSent} mẫu · ${fmt(s.samplesPerRequest, 1)} mẫu/request\n")
            append("Độ trễ TB: ${fmt(s.avgLatencySec, 0)} giây")
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Phiên #${s.id} · ${s.configLabel}")
            .setMessage(message)
            .setPositiveButton("Đóng", null)
            .show()
    }

    fun exportCsv() {
        val sessions = SessionRecorder.list(activity)
        if (sessions.isEmpty()) {
            Toast.makeText(activity, "Chưa có dữ liệu để xuất", Toast.LENGTH_SHORT).show()
            return
        }
        val dir = File(activity.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "eco_track_sessions_$stamp.csv")
        file.writeText(SessionRecorder.toCsv(sessions))
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Eco Track - kết quả đo")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(share, "Xuất kết quả đo"))
    }

    fun confirmClear() {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Xoá kết quả đo?")
            .setMessage("Các phiên đã kết thúc sẽ bị xoá vĩnh viễn. Phiên đang chạy được giữ lại.")
            .setNegativeButton("Huỷ", null)
            .setPositiveButton("Xoá") { _, _ ->
                SessionRecorder.clear(activity)
                render()
            }
            .show()
    }

    private fun ratio(value: Double?): String = value?.let { fmt(it, 1) + "×" } ?: "--"

    private fun fmt(value: Double?, digits: Int): String =
        value?.let { String.format(vi, "%.${digits}f", it) } ?: "--"

    companion object {
        private const val RECENT_COUNT = 5
    }
}
