package vn.tupmdd.energytracking

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/**
 * Hai cục pin xếp chồng: mốc Chi tiết (xám) và cấu hình đã tối ưu (màu), phần tô thể hiện mức
 * hao mỗi giờ. Nhìn độ dài phần tô là thấy giảm được bao nhiêu, không cần đọc số.
 */
class BatteryPairView(
    context: Context,
    private val baseLabel: String,
    private val baseValue: Double,
    private val newLabel: String,
    private val newValue: Double,
    private val format: (Double) -> String,
    private val newColor: Int
) : View(context) {

    private val d = resources.displayMetrics.density
    private val s = resources.displayMetrics.scaledDensity
    private val baseColor = context.getColor(R.color.eco_neutral_bar)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * d
        color = context.getColor(R.color.eco_input_stroke)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14 * s
        color = context.getColor(R.color.eco_text_secondary)
    }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15 * s
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        color = context.getColor(R.color.eco_text)
        textAlign = Paint.Align.RIGHT
    }

    private val rowText = 20 * d
    private val bodyHeight = 30 * d
    private val rowGap = 16 * d

    init {
        contentDescription = "$baseLabel ${format(baseValue)}, $newLabel ${format(newValue)}"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = 2 * (rowText + bodyHeight) + rowGap
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val max = maxOf(baseValue, newValue).takeIf { it > 0 } ?: 1.0
        drawRow(canvas, 0f, baseLabel, baseValue, max, baseColor)
        drawRow(canvas, rowText + bodyHeight + rowGap, newLabel, newValue, max, newColor)
    }

    private fun drawRow(canvas: Canvas, top: Float, name: String, v: Double, max: Double, color: Int) {
        val nub = 5 * d
        val right = width - nub - outline.strokeWidth
        canvas.drawText(name, 0f, top + 14 * s, label)
        canvas.drawText(format(v), width.toFloat(), top + 14 * s, value)

        val bodyTop = top + rowText
        val body = RectF(outline.strokeWidth, bodyTop, right, bodyTop + bodyHeight)
        val radius = 7 * d
        canvas.drawRoundRect(body, radius, radius, outline)
        // Núm pin bên phải.
        fill.color = outline.color
        canvas.drawRoundRect(
            RectF(right + 1.5f * d, bodyTop + bodyHeight * 0.3f, right + nub, bodyTop + bodyHeight * 0.7f),
            2 * d, 2 * d, fill
        )
        val inset = 3.5f * d
        val inner = RectF(body.left + inset, body.top + inset, body.right - inset, body.bottom - inset)
        val ratio = (v / max).coerceIn(0.0, 1.0).toFloat()
        if (ratio > 0f) {
            fill.color = color
            val w = maxOf(inner.width() * ratio, 6 * d)
            canvas.drawRoundRect(RectF(inner.left, inner.top, inner.left + w, inner.bottom), 4 * d, 4 * d, fill)
        }
    }
}

/** Hai thanh mảnh: trước (xám) và sau (màu), cùng thang đo. */
class ThinPairView(
    context: Context,
    private val baseValue: Double,
    private val newValue: Double,
    private val newColor: Int
) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val baseColor = context.getColor(R.color.eco_neutral_bar)
    private val bar = 5 * d
    private val gap = 4 * d

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (2 * bar + gap).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val max = maxOf(baseValue, newValue).takeIf { it > 0 } ?: 1.0
        drawBar(canvas, 0f, baseValue / max, baseColor)
        drawBar(canvas, bar + gap, newValue / max, newColor)
    }

    private fun drawBar(canvas: Canvas, top: Float, ratio: Double, color: Int) {
        paint.color = color
        val w = maxOf(width * ratio.coerceIn(0.0, 1.0).toFloat(), bar)
        canvas.drawRoundRect(RectF(0f, top, w, top + bar), bar / 2, bar / 2, paint)
    }
}
