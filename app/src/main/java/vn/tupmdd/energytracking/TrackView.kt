package vn.tupmdd.energytracking

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Vẽ quỹ đạo một phiên đo, không cần bản đồ nền hay API key: chiếu toạ độ lên mặt phẳng
 * (đủ chính xác trong phạm vi vài km), vẽ vòng sai số mờ, đường đi, điểm đầu/cuối và
 * thước tỉ lệ. Đủ để so sánh trực quan "Chi tiết" với "Tiết kiệm" trên cùng một tuyến.
 */
class TrackView(context: Context, private val points: List<LocationDatabase.TrackPoint>) : View(context) {

    private val density = resources.displayMetrics.density
    private val accent = context.getColor(R.color.eco_accent)
    private val dark = context.getColor(R.color.eco_text)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 3 * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val accuracyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(28, Color.red(accent), Color.green(accent), Color.blue(accent))
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.eco_text_secondary)
        textSize = 11 * density
    }
    private val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = dark
        strokeWidth = 2 * density
    }
    private val background = Paint().apply { color = context.getColor(R.color.eco_divider) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (220 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 12 * density, 12 * density, background)
        if (points.size < 2) {
            canvas.drawText(
                if (points.isEmpty()) "Phiên chưa có điểm quỹ đạo" else "Chỉ có 1 điểm, chưa vẽ được đường đi",
                16 * density, height / 2f, textPaint
            )
            return
        }

        // Chiếu equirectangular quanh vĩ độ trung bình, đơn vị mét.
        val lat0 = Math.toRadians(points.map { it.latitude }.average())
        val mPerDegLat = 111_320.0
        val mPerDegLon = 111_320.0 * cos(lat0)
        val xs = points.map { it.longitude * mPerDegLon }
        val ys = points.map { it.latitude * mPerDegLat }
        val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
        val pad = 24 * density
        val spanM = max(max(maxX - minX, maxY - minY), 50.0) // tối thiểu 50 m để không phóng quá to
        val scale = min((width - 2 * pad) / spanM, (height - 2 * pad) / spanM) // px / m
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        fun px(i: Int) = (width / 2f + (xs[i] - cx) * scale).toFloat()
        fun py(i: Int) = (height / 2f - (ys[i] - cy) * scale).toFloat()

        // Vòng sai số mờ; vòng lớn hơn 1/3 khung (sai số rất lớn) thì bỏ, tránh phủ kín bản đồ.
        val maxRadius = min(width, height) / 3f
        points.forEachIndexed { i, p ->
            val r = (p.accuracy * scale).toFloat()
            if (r <= maxRadius) canvas.drawCircle(px(i), py(i), r, accuracyPaint)
        }
        val path = Path().apply {
            moveTo(px(0), py(0))
            for (i in 1 until points.size) lineTo(px(i), py(i))
        }
        canvas.drawPath(path, linePaint)
        dotPaint.color = accent
        canvas.drawCircle(px(0), py(0), 5 * density, dotPaint)
        dotPaint.color = dark
        canvas.drawCircle(px(points.lastIndex), py(points.lastIndex), 5 * density, dotPaint)

        // Thước tỉ lệ: độ dài "tròn" (1, 2, 5 × 10^n m) gần 1/4 chiều rộng.
        val target = (width / 4.0) / scale
        val pow10 = 10.0.pow(kotlin.math.floor(log10(target)))
        val nice = listOf(1.0, 2.0, 5.0, 10.0).map { it * pow10 }.last { it <= target }
        val barPx = (nice * scale).toFloat()
        val bx = 12 * density; val by = height - 12 * density
        canvas.drawLine(bx, by, bx + barPx, by, scalePaint)
        val label = if (nice >= 1000) "${(nice / 1000).toInt()} km" else "${nice.toInt()} m"
        canvas.drawText(label, bx, by - 6 * density, textPaint)
        val legend = "xanh: đầu · đen: cuối · ${points.size} điểm"
        canvas.drawText(legend, width - 12 * density - textPaint.measureText(legend), by, textPaint)
    }
}
