package vn.tupmdd.energytracking

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Hiển thị số liệu đo từng phiên, so sánh theo chế độ và xuất CSV. */
class ResultsActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_results)
        findViewById<MaterialButton>(R.id.exportButton).setOnClickListener { exportCsv() }
        findViewById<MaterialButton>(R.id.clearButton).setOnClickListener { confirmClear() }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
    }

    private fun render() {
        val sessions = SessionRecorder.list(this)
        findViewById<TextView>(R.id.comparisonText).text = comparisonText(sessions)

        val container = findViewById<LinearLayout>(R.id.sessionsContainer)
        container.removeAllViews()
        if (sessions.isEmpty()) {
            container.addView(textView("Chưa có phiên nào. Hãy bắt đầu theo dõi ở màn hình chính."))
            return
        }
        for (session in sessions) container.addView(sessionCard(session))
    }

    private fun comparisonText(sessions: List<SessionRecorder.SessionStats>): String {
        if (sessions.isEmpty()) return "Chưa có dữ liệu."
        val order = listOf(TrackingPolicy.MODE_ECO, TrackingPolicy.MODE_BALANCED, TrackingPolicy.MODE_PRECISION)
        // Gộp theo cấu hình thí nghiệm: chế độ + engine + thích ứng chuyển động.
        return sessions.groupBy { it.configLabel }
            .entries
            .sortedWith(compareBy({ order.indexOf(it.value.first().mode) }, { it.key }))
            .map { (label, group) ->
                val hours = group.sumOf { it.hours }
                val withCharge = group.filter { it.consumedMah != null }
                val chargeHours = withCharge.sumOf { it.hours }
                val mahPerHour = if (chargeHours > 0) withCharge.sumOf { it.consumedMah!! } / chargeHours else null
                val withBattery = group.filter { it.batteryDrop != null }
                val batteryHours = withBattery.sumOf { it.hours }
                val pctPerHour = if (batteryHours > 0) withBattery.sumOf { it.batteryDrop!! } / batteryHours else null
                val fixes = group.sumOf { it.fixes }
                val requests = group.sumOf { it.requests }
                val ok = group.sumOf { it.httpOk }
                val samples = group.sumOf { it.samplesSent }
                val gpsMs = group.sumOf { it.gpsActiveMs }
                val totalMs = group.sumOf { it.durationMs() }
                buildString {
                    append("$label · ${group.size} phiên · ${fmt(hours * 60, 0)} phút\n")
                    append("  Năng lượng: ${fmt(mahPerHour, 1)} mAh/h · Pin: ${fmt(pctPerHour, 1)} %/h\n")
                    append("  Request: ${fmt(if (hours > 0) requests / hours else null, 1)}/h")
                    append(" · ${fmt(if (ok > 0) samples.toDouble() / ok else null, 1)} mẫu/request\n")
                    append("  Vị trí: ${fmt(if (hours > 0) fixes / hours else null, 0)}/h")
                    append(" · sai số TB ${fmt(if (fixes > 0) group.sumOf { it.accuracySum } / fixes else null, 1)} m\n")
                    append("  Độ trễ TB: ${fmt(if (samples > 0) group.sumOf { it.latencySumMs } / samples / 1000.0 else null, 0)} s")
                    append(" · GPS bật ${fmt(if (totalMs > 0) gpsMs * 100.0 / totalMs else null, 0)}% thời gian\n")
                    val compressed = group.filter { it.rawBytes > 0 }
                    val raw = compressed.sumOf { it.rawBytes }
                    val sent = compressed.sumOf { it.bytesSent }
                    append("  Đứng yên ${fmt(if (totalMs > 0) group.sumOf { it.stationaryMs } * 100.0 / totalMs else null, 0)}%")
                    append(" · nén gzip ${ratio(if (sent > 0) raw.toDouble() / sent else null)}")
                }
            }
            .joinToString("\n\n")
    }

    private fun sessionCard(s: SessionRecorder.SessionStats): MaterialCardView {
        val time = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        val status = if (s.endedAt == null) "đang chạy" else "kết thúc ${time.format(Date(s.endedAt))}"
        val text = buildString {
            append("Phiên #${s.id} · ${s.configLabel}\n")
            append("${time.format(Date(s.startedAt))} · ${fmt(s.durationMs() / 60_000.0, 1)} phút · $status\n")
            append("Pin: ${s.batteryStart ?: "--"}% → ${s.batteryEnd ?: "--"}%")
            append(" · Điện lượng: ${fmt(s.consumedMah, 1)} mAh (${fmt(s.mahPerHour, 1)} mAh/h)\n")
            append("Vị trí: ${s.fixes} (GPS ${s.gpsFixes}, mạng ${s.networkFixes}, fused ${s.fusedFixes})")
            append(" · sai số TB ${fmt(s.avgAccuracy, 1)} m\n")
            append("Bật nguồn: GPS ${fmt(s.gpsActiveMs / 60_000.0, 1)} · mạng ${fmt(s.networkActiveMs / 60_000.0, 1)}")
            append(" · fused ${fmt(s.fusedActiveMs / 60_000.0, 1)} phút\n")
            append("Đứng yên ${fmt(s.stationaryMs / 60_000.0, 1)} phút · đánh thức ${s.motionWakeups} lần\n")
            val bytes = if (s.rawBytes > 0) "${s.rawBytes} → ${s.bytesSent}" else "${s.bytesSent}"
            append("HTTP: ${s.httpOk} thành công, ${s.httpFail} lỗi · $bytes byte")
            append(" (nén ${ratio(s.compressionRatio)})\n")
            append("Đã gửi ${s.samplesSent} mẫu · ${fmt(s.samplesPerRequest, 1)} mẫu/request")
            append(" · độ trễ TB ${fmt(s.avgLatencySec, 0)} s")
        }
        return MaterialCardView(this).apply {
            radius = 16 * resources.displayMetrics.density
            cardElevation = 0f
            strokeWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * resources.displayMetrics.density).toInt() }
            addView(textView(text).apply {
                val pad = (14 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
            })
        }
    }

    private fun textView(value: String) = TextView(this).apply {
        text = value
        textSize = 13f
        setTextColor(0xFF2C423B.toInt())
        setLineSpacing(0f, 1.15f)
    }

    private fun exportCsv() {
        val sessions = SessionRecorder.list(this)
        if (sessions.isEmpty()) {
            Toast.makeText(this, "Chưa có dữ liệu để xuất", Toast.LENGTH_SHORT).show()
            return
        }
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "eco_track_sessions_$stamp.csv")
        file.writeText(SessionRecorder.toCsv(sessions))
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Eco Track - kết quả đo")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(share, "Xuất kết quả đo"))
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Xoá kết quả đo?")
            .setMessage("Các phiên đã kết thúc sẽ bị xoá vĩnh viễn. Phiên đang chạy được giữ lại.")
            .setNegativeButton("Huỷ", null)
            .setPositiveButton("Xoá") { _, _ ->
                SessionRecorder.clear(this)
                render()
            }
            .show()
    }

    private fun ratio(value: Double?): String = value?.let { fmt(it, 1) + "×" } ?: "--"

    private fun fmt(value: Double?, digits: Int): String =
        value?.let { String.format(Locale.US, "%.${digits}f", it) } ?: "--"

    companion object {
        private const val REFRESH_MS = 5_000L
    }
}
