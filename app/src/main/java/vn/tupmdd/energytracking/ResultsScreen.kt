package vn.tupmdd.energytracking

import android.app.Activity
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Màn "Kết quả": chọn một cấu hình và so với mốc Chi tiết. Điểm nhấn là mức hao pin trước/sau
 * (hai cục pin), bên dưới là các chỉ số giảm được và cái giá phải trả; cuối là danh sách phiên.
 * Ít chữ, ít số: mỗi chỉ số chỉ có tên, một con số thay đổi lớn và hai thanh trước/sau.
 */
class ResultsScreen(private val activity: Activity, private val root: View) {

    /** Số liệu gộp của các phiên cùng cấu hình (chế độ + nguồn vị trí + thích ứng + ngưỡng pin). */
    private data class ConfigStats(
        val key: String,
        val name: String,
        val sessions: Int,
        val minutes: Double,
        val requestsPerHour: Double?,
        val mahPerHour: Double?,
        val percentPerHour: Double?,
        val latencySec: Double?,
        val accuracy: Double?,
        val gpsPct: Double?,
        /** Cấu hình chế độ Chi tiết: dùng làm mốc so sánh. */
        val precision: Boolean,
        val platform: Boolean
    )

    /** Một chỉ số đem so; mọi chỉ số ở đây đều "càng nhỏ càng tốt". */
    private class Metric(
        val label: String,
        val base: Double,
        val value: Double,
        val unit: String,
        val digits: Int,
        /** true: hiện thay đổi theo %, false: theo giá trị tuyệt đối (m, giây). */
        val relative: Boolean
    ) {
        val improved: Boolean get() = value < base
        val delta: Double get() = if (relative) (value - base) / base * 100 else value - base
        val meaningful: Boolean get() = base > 0 && abs(delta) >= 1
    }

    private val inflater = LayoutInflater.from(activity)
    private val vi = Locale("vi", "VN")
    private val density = activity.resources.displayMetrics.density
    private var showAll = false
    private var selectedKey: String? = null

    private val subtitle: TextView = root.findViewById(R.id.resultsSubtitle)
    private val emptyText: TextView = root.findViewById(R.id.resultsEmptyText)
    private val content: View = root.findViewById(R.id.resultsContent)
    private val chips: ChipGroup = root.findViewById(R.id.configChips)
    private val baselineHint: TextView = root.findViewById(R.id.baselineHint)
    private val comparison = ComparisonPart(root.findViewById(R.id.comparison))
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
        // Phiên demo, mô phỏng và có cắm sạc không đưa vào so sánh.
        val measured = sessions.filter { it.comparable }
        val excluded = sessions.size - measured.size
        subtitle.text = when {
            measured.isEmpty() && sessions.isEmpty() -> "Chưa có phiên đo"
            measured.isEmpty() -> "Chưa có phiên đo thật"
            else -> "${measured.size} phiên đo thật"
        } + (if (excluded > 0) ", bỏ qua $excluded phiên demo hoặc có sạc" else "")

        emptyText.visibility = if (sessions.isEmpty()) View.VISIBLE else View.GONE
        content.visibility = if (sessions.isEmpty()) View.GONE else View.VISIBLE
        if (sessions.isEmpty()) return

        renderComparison(aggregate(measured))
        renderSessions(sessions)
    }

    private fun aggregate(sessions: List<SessionRecorder.SessionStats>): List<ConfigStats> =
        sessions.groupBy { it.configLabel }.map { (label, group) ->
            val first = group.first()
            val hours = group.sumOf { it.hours }
            // Chỉ các phiên đo được năng lượng (đủ dài, không sạc, bộ đếm có giảm).
            val withCharge = group.filter { it.mahPerHour != null }
            val withPercent = group.filter { it.percentPerHour != null }
            val samples = group.sumOf { it.samplesSent }
            val fixes = group.sumOf { it.fixes }
            val totalMs = group.sumOf { it.durationMs() }
            ConfigStats(
                key = label,
                name = shortName(first),
                sessions = group.size,
                minutes = hours * 60,
                requestsPerHour = if (hours > 0) group.sumOf { it.requests } / hours else null,
                mahPerHour = withCharge.sumOf { it.hours }.takeIf { it > 0 }
                    ?.let { withCharge.sumOf { s -> s.consumedMah!! } / it },
                percentPerHour = withPercent.sumOf { it.hours }.takeIf { it > 0 }
                    ?.let { withPercent.sumOf { s -> s.batteryDrop!!.toDouble() } / it },
                latencySec = if (samples > 0) group.sumOf { it.latencySumMs } / samples / 1000.0 else null,
                accuracy = if (fixes > 0) group.sumOf { it.accuracySum } / fixes else null,
                gpsPct = if (totalMs > 0) group.sumOf { it.gpsActiveMs } * 100.0 / totalMs else null,
                precision = first.mode == TrackingPolicy.MODE_PRECISION,
                platform = first.engine == LocationEngine.PLATFORM
            )
        }

    /** Tên ngắn, dễ đọc cho chip và nhãn cục pin, ví dụ "Tiết kiệm Fused + thích ứng". */
    private fun shortName(s: SessionRecorder.SessionStats): String = buildString {
        append(SessionRecorder.modeLabel(s.mode))
        if (s.engine == LocationEngine.FUSED) append(" Fused")
        if (s.adaptive) append(" + thích ứng")
        when (s.batteryBand) {
            TrackingPolicy.BatteryBand.LOW.name, TrackingPolicy.BatteryBand.CRITICAL.name -> append(" (pin yếu)")
        }
    }

    /** Mốc so sánh: cấu hình Chi tiết, ưu tiên Platform (GPS thuần) nếu có. */
    private fun baselineOf(configs: List<ConfigStats>): ConfigStats? =
        configs.filter { it.precision }.let { list -> list.firstOrNull { it.platform } ?: list.firstOrNull() }

    private fun renderComparison(configs: List<ConfigStats>) {
        val base = baselineOf(configs)
        val candidates = configs.filter { it !== base }

        // Không đủ để so: hướng dẫn cách đo thay vì hiện bảng rỗng.
        val hint = when {
            configs.isEmpty() -> "Chưa có phiên đo thật. Tắt chế độ demo, rút sạc, rồi chạy mỗi chế độ ít nhất 10 phút."
            base == null -> "Chạy thêm một phiên Chi tiết trên cùng tuyến để có mốc so sánh."
            candidates.isEmpty() -> "Đã có mốc Chi tiết. Chạy thêm Tiết kiệm hoặc Cân bằng để thấy giảm được bao nhiêu."
            else -> null
        }
        baselineHint.text = hint
        baselineHint.visibility = if (hint != null) View.VISIBLE else View.GONE
        chips.visibility = if (candidates.isNotEmpty()) View.VISIBLE else View.GONE
        val comparable = base != null && candidates.isNotEmpty()
        comparison.root.visibility = if (comparable) View.VISIBLE else View.GONE

        // Mặc định chọn cấu hình tiết kiệm nhất (theo mAh nếu có, không thì theo số lần gửi).
        if (candidates.none { it.key == selectedKey }) {
            selectedKey = (candidates.filter { it.mahPerHour != null }.minByOrNull { it.mahPerHour!! }
                ?: candidates.filter { it.requestsPerHour != null }.minByOrNull { it.requestsPerHour!! }
                ?: candidates.firstOrNull())?.key
        }
        renderChips(candidates)
        if (!comparable) return
        val selected = candidates.first { it.key == selectedKey }
        comparison.showCompare(
            base!!, selected,
            "Trung bình ${selected.sessions} phiên, tổng ${fmt(selected.minutes, 0)} phút. " +
                "Mốc Chi tiết: ${base.sessions} phiên, ${fmt(base.minutes, 0)} phút."
        )
    }

    private fun renderChips(candidates: List<ConfigStats>) {
        chips.setOnCheckedStateChangeListener(null)
        chips.removeAllViews()
        candidates.forEach { c ->
            chips.addView(Chip(activity).apply {
                id = View.generateViewId()
                text = c.name
                isCheckable = true
                isChecked = c.key == selectedKey
                isCheckedIconVisible = false
                // Màu theo bảng màu của app thay cho màu tím mặc định của Material.
                chipBackgroundColor = activity.getColorStateList(R.color.chip_config_bg)
                chipStrokeColor = activity.getColorStateList(R.color.chip_config_stroke)
                chipStrokeWidth = 1 * density
                setTextColor(activity.getColorStateList(R.color.chip_config_text))
                tag = c.key
            })
        }
        chips.setOnCheckedStateChangeListener { group, ids ->
            val key = ids.firstOrNull()?.let { group.findViewById<View>(it)?.tag as? String }
                ?: return@setOnCheckedStateChangeListener
            if (key != selectedKey) {
                selectedKey = key
                render()
            }
        }
    }

    /**
     * Khối so sánh (part_comparison.xml), dùng cho cả tab Kết quả lẫn chi tiết một phiên.
     * showCompare: so với mốc Chi tiết. showPlain: chỉ hiện số liệu của chính nó (khi không so được).
     */
    private inner class ComparisonPart(val root: View) {
        private val heroDelta: TextView = root.findViewById(R.id.heroDelta)
        private val heroCaption: TextView = root.findViewById(R.id.heroCaption)
        private val heroBars: FrameLayout = root.findViewById(R.id.heroBars)
        private val heroBasis: TextView = root.findViewById(R.id.heroBasis)
        private val heroNote: TextView = root.findViewById(R.id.heroNote)
        private val gainsTitle: TextView = root.findViewById(R.id.gainsTitle)
        private val gainsContainer: LinearLayout = root.findViewById(R.id.gainsContainer)
        private val costsTitle: View = root.findViewById(R.id.costsTitle)
        private val costsContainer: LinearLayout = root.findViewById(R.id.costsContainer)

        fun showCompare(base: ConfigStats, c: ConfigStats, basis: String) {
            // Điểm nhấn là điện năng; chưa đo được thì tạm dùng số lần gửi dữ liệu.
            val energy = base.mahPerHour != null && c.mahPerHour != null
            val (b, v, caption) = if (energy) {
                Triple(base.mahPerHour!!, c.mahPerHour!!, "pin hao mỗi giờ so với Chi tiết")
            } else {
                Triple(base.requestsPerHour ?: 0.0, c.requestsPerHour ?: 0.0, "số lần gửi dữ liệu so với Chi tiết")
            }
            val delta = if (b > 0) (v - b) / b * 100 else 0.0
            heroDelta.text = signed(delta) + "%"
            heroDelta.setTextColor(activity.getColor(if (delta <= 0) R.color.eco_accent else R.color.eco_amber))
            heroCaption.text = caption
            heroNote.text = "Điện năng chưa đo được: cần phiên từ 10 phút trở lên và không cắm sạc."
            heroNote.visibility = if (energy) View.GONE else View.VISIBLE
            heroBasis.text = basis
            heroBasis.visibility = View.VISIBLE
            val unit = if (energy) "mAh/giờ" else "lần/giờ"
            heroBars.removeAllViews()
            heroBars.addView(
                BatteryPairView(
                    activity, "Chi tiết", b, c.name, v, { "${fmt(it, 0)} $unit" },
                    activity.getColor(if (v <= b) R.color.eco_accent else R.color.eco_amber)
                )
            )

            val metrics = listOfNotNull(
                pair(base.percentPerHour, c.percentPerHour)?.let { (x, y) -> Metric("Pin tụt mỗi giờ", x, y, "%/giờ", 1, true) },
                if (energy) pair(base.requestsPerHour, c.requestsPerHour)
                    ?.let { (x, y) -> Metric("Số lần gửi dữ liệu", x, y, "lần/giờ", 0, true) } else null,
                pair(base.gpsPct, c.gpsPct)?.let { (x, y) -> Metric("Thời gian bật GPS", x, y, "%", 0, true) },
                pair(base.accuracy, c.accuracy)?.let { (x, y) -> Metric("Sai số vị trí", x, y, "m", 0, false) },
                pair(base.latencySec, c.latencySec)?.let { (x, y) -> Metric("Độ trễ gửi", x, y, "giây", 0, false) }
            ).filter { it.meaningful }
            val gains = metrics.filter { it.improved }
            val costs = metrics.filterNot { it.improved }
            gainsTitle.text = "Giảm thêm"
            fillCompare(gainsContainer, gains)
            fillCompare(costsContainer, costs)
            setVisible(gainsTitle, gainsContainer, gains.isNotEmpty())
            setVisible(costsTitle, costsContainer, costs.isNotEmpty())
        }

        /** Không có mốc để so (phiên mốc, phiên demo, chưa có Chi tiết): chỉ hiện số liệu của chính nó. */
        fun showPlain(c: ConfigStats, basis: String?) {
            val energy = c.mahPerHour != null
            heroDelta.text = fmt(if (energy) c.mahPerHour else c.requestsPerHour, 0)
            heroDelta.setTextColor(activity.getColor(R.color.eco_text))
            heroCaption.text = if (energy) "mAh pin hao mỗi giờ" else "lần gửi dữ liệu mỗi giờ"
            heroBars.removeAllViews()
            heroNote.text = "Điện năng chưa đo được: cần phiên từ 10 phút trở lên và không cắm sạc."
            heroNote.visibility = if (energy) View.GONE else View.VISIBLE
            heroBasis.text = basis.orEmpty()
            heroBasis.visibility = if (basis != null) View.VISIBLE else View.GONE

            val rows = listOfNotNull(
                c.percentPerHour?.let { "Pin tụt mỗi giờ" to "${fmt(it, 1)}%" },
                if (energy) c.requestsPerHour?.let { "Số lần gửi dữ liệu" to "${fmt(it, 0)} lần/giờ" } else null,
                c.gpsPct?.let { "Thời gian bật GPS" to "${fmt(it, 0)}%" },
                c.accuracy?.let { "Sai số vị trí" to "${fmt(it, 0)} m" },
                c.latencySec?.let { "Độ trễ gửi" to "${fmt(it, 0)} giây" }
            )
            gainsTitle.text = "Số liệu"
            gainsContainer.removeAllViews()
            rows.forEach { (label, value) ->
                val row = inflater.inflate(R.layout.item_metric_row, gainsContainer, false)
                row.findViewById<TextView>(R.id.metricLabel).text = label
                row.findViewById<TextView>(R.id.metricValues).visibility = View.GONE
                row.findViewById<TextView>(R.id.metricDelta).apply {
                    text = value
                    textSize = 22f
                    setTextColor(activity.getColor(R.color.eco_text))
                }
                gainsContainer.addView(row)
            }
            setVisible(gainsTitle, gainsContainer, rows.isNotEmpty())
            setVisible(costsTitle, costsContainer, false)
        }

        private fun setVisible(title: View, container: View, visible: Boolean) {
            title.visibility = if (visible) View.VISIBLE else View.GONE
            container.visibility = title.visibility
        }

        private fun fillCompare(container: LinearLayout, metrics: List<Metric>) {
            container.removeAllViews()
            metrics.forEach { m ->
                val row = inflater.inflate(R.layout.item_metric_row, container, false)
                val color = activity.getColor(if (m.improved) R.color.eco_accent else R.color.eco_amber)
                row.findViewById<TextView>(R.id.metricLabel).text = m.label
                row.findViewById<TextView>(R.id.metricValues).text =
                    "${fmt(m.base, m.digits)} → ${fmt(m.value, m.digits)} ${m.unit}"
                row.findViewById<TextView>(R.id.metricDelta).apply {
                    text = signed(m.delta) + if (m.relative) "%" else " ${m.unit}"
                    setTextColor(color)
                }
                row.findViewById<FrameLayout>(R.id.metricBars).addView(ThinPairView(activity, m.base, m.value, color))
                container.addView(row)
            }
        }
    }

    private fun pair(base: Double?, value: Double?): Pair<Double, Double>? =
        if (base != null && value != null) base to value else null

    /** Dấu trừ thật (−) cho dễ đọc, làm tròn số nguyên. */
    private fun signed(value: Double): String {
        val r = value.roundToInt()
        return when {
            r > 0 -> "+$r"
            r < 0 -> "−${-r}"
            else -> "0"
        }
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

    /** Chi tiết một phiên: bản đồ, so với mốc Chi tiết như tab Kết quả, số liệu kỹ thuật thu gọn. */
    private fun showDetail(s: SessionRecorder.SessionStats) {
        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(activity)
        val view = inflater.inflate(R.layout.sheet_session, null, false)
        sheet.setContentView(view)
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        val minutes = s.durationMs() / 60_000.0
        val day = SimpleDateFormat("dd/MM 'lúc' HH:mm", Locale.getDefault()).format(Date(s.startedAt))
        view.findViewById<TextView>(R.id.sheetTitle).text = shortName(s)
        view.findViewById<TextView>(R.id.sheetMeta).text =
            "Phiên #${s.id}, $day, dài ${fmt(minutes, if (minutes < 10) 1 else 0)} phút" +
                (if (s.endedAt == null) ", đang chạy" else "")
        // Bản đồ chỉ hiện khi có ít nhất 2 điểm (1 điểm thì không có đường đi để xem).
        val track = LocationDatabase.getInstance(activity).trackOf(s.id)
        view.findViewById<FrameLayout>(R.id.sheetTrack).apply {
            if (track.size >= 2) addView(TrackView(activity, track)) else visibility = View.GONE
        }

        val stats = aggregate(listOf(s)).first()
        val base = baselineOf(aggregate(SessionRecorder.list(activity).filter { it.comparable }))
        val note = when {
            s.engine == LocationEngine.REPLAY -> "Phiên chạy tuyến mô phỏng: chỉ để xem, không đem so sánh."
            s.demo -> "Phiên demo (thời gian rút ngắn): chỉ để xem, không đem so sánh."
            s.wasCharging -> "Phiên có lúc cắm sạc: số liệu pin không dùng được, không đem so sánh."
            s.mode == TrackingPolicy.MODE_PRECISION -> null
            base == null -> "Chưa có phiên Chi tiết làm mốc nên chưa so sánh được."
            else -> null
        }
        view.findViewById<TextView>(R.id.sheetNote).apply {
            text = note
            visibility = if (note != null) View.VISIBLE else View.GONE
        }
        val part = ComparisonPart(view.findViewById(R.id.sheetComparison))
        when {
            note == null && s.mode != TrackingPolicy.MODE_PRECISION && base != null ->
                part.showCompare(base, stats, "So với trung bình ${base.sessions} phiên Chi tiết, ${fmt(base.minutes, 0)} phút.")
            s.mode == TrackingPolicy.MODE_PRECISION && note == null ->
                part.showPlain(stats, "Đây là phiên mốc: các chế độ khác được so với Chi tiết.")
            else -> part.showPlain(stats, null)
        }

        // Số liệu kỹ thuật đầy đủ, thu gọn mặc định (dùng khi cần trả lời câu hỏi chi tiết).
        val tech = view.findViewById<TextView>(R.id.sheetTech)
        tech.text = technicalText(s)
        view.findViewById<TextView>(R.id.sheetTechToggle).setOnClickListener { toggle ->
            val open = tech.visibility != View.VISIBLE
            tech.visibility = if (open) View.VISIBLE else View.GONE
            (toggle as TextView).text = if (open) "Ẩn số liệu kỹ thuật" else "Xem số liệu kỹ thuật"
        }
        sheet.show()
    }

    private fun technicalText(s: SessionRecorder.SessionStats): String = buildString {
        val bytes = if (s.rawBytes > 0) "${s.rawBytes} → ${s.bytesSent} byte" else "${s.bytesSent} byte"
        append("Pin: ${s.batteryStart ?: "--"}% → ${s.batteryEnd ?: "--"}%\n")
        val reason = s.energyUnavailableReason
        append(if (reason != null) "Điện năng: không đo được ($reason)\n" else "Điện lượng: ${fmt(s.consumedMah, 1)} mAh\n")
        append("Số vị trí: ${s.fixes} (GPS ${s.gpsFixes}, mạng ${s.networkFixes}, Fused ${s.fusedFixes})\n")
        append("Thời gian bật: GPS ${fmt(s.gpsActiveMs / 60_000.0, 1)}, mạng ${fmt(s.networkActiveMs / 60_000.0, 1)}, ")
        append("Fused ${fmt(s.fusedActiveMs / 60_000.0, 1)} phút\n")
        append("Đứng yên ${fmt(s.stationaryMs / 60_000.0, 1)} phút, được đánh thức ${s.motionWakeups} lần\n")
        append("Gửi: ${s.httpOk} thành công, ${s.httpFail} lỗi (Wi-Fi ${s.uploadsWifi}, di động ${s.uploadsCellular})\n")
        append("Dữ liệu: $bytes, nén ${ratio(s.compressionRatio)}\n")
        append("Đã gửi ${s.samplesSent} mẫu, ${fmt(s.samplesPerRequest, 1)} mẫu mỗi lần gửi")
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
