package vn.tupmdd.energytracking

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Thanh điều hướng "giọt nước" (liquid tab bar), dựng đúng theo thiết kế trên Claude Design:
 * - thanh trắng có chỗ lõm dưới tab đang chọn, giọt nước màu nhấn nằm trong chỗ lõm;
 * - khi chuyển tab, giọt nước bay theo vòng cung sang tab mới, chỗ lõm cũ thu phẳng lên
 *   và chỗ lõm mới trũng xuống đón giọt nước (nảy nhẹ).
 *
 * Hình học (dp): mép trên thanh ở [TOP] dưới vùng trống [HEADROOM] dành cho vòng cung,
 * thanh cao [BAR]; chỗ lõm rộng 2×[HALF], sâu [DEPTH]; giọt nước bán kính [RADIUS].
 * Vùng trống phía trên trong suốt và không nhận chạm, nên nội dung bên dưới vẫn bấm được.
 */
class LiquidBottomBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    /** Gọi ngay khi người dùng chọn tab (trước khi hoạt ảnh kết thúc) để đổi màn hình kịp thời. */
    var onTabSelected: ((Int) -> Unit)? = null

    /** Chiều cao thanh điều hướng hệ thống (gesture/3 nút) để thanh trắng kéo dài xuống dưới. */
    var bottomInset: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var currentTab: Int = 0
        private set

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val headroom = dp(HEADROOM)
    private val top = dp(TOP)
    private val bar = dp(BAR)
    private val half = dp(HALF)
    private val depth = dp(DEPTH)
    private val radius = dp(RADIUS)
    private val arc = dp(ARC)
    private val iconSize = dp(24f).toInt()

    private val labels = listOf("Theo dõi", "Kết quả", "Cài đặt")
    private val icons: List<Drawable> = listOf(
        R.drawable.ic_nav_track,
        R.drawable.ic_nav_results,
        R.drawable.ic_nav_settings
    ).map { AppCompatResources.getDrawable(context, it)!!.mutate() }

    private val accent = ContextCompat.getColor(context, R.color.eco_accent)
    private val inactive = ContextCompat.getColor(context, R.color.eco_muted)

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        setShadowLayer(dp(14f), 0f, -dp(4f), Color.argb(20, 14, 26, 22))
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        setShadowLayer(dp(18f), 0f, dp(8f), Color.argb(56, 14, 26, 22))
    }
    private val path = Path()

    private var from = -1
    private var to = -1
    private var progress = 1f
    private var animator: ValueAnimator? = null

    private val tabViews: List<View>

    init {
        setWillNotDraw(false)
        clipChildren = false
        // Bóng đổ của Paint cần phần mềm trên Android < 9.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) setLayerType(LAYER_TYPE_SOFTWARE, null)

        tabViews = labels.mapIndexed { index, label ->
            View(context).apply {
                contentDescription = label
                isClickable = true
                isFocusable = true
                setOnClickListener { select(index) }
                addView(this, LayoutParams(dp(80f).toInt(), bar.toInt()))
            }
        }
        updateTabState()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = (headroom + top + bar).toInt() + bottomInset
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, t: Int, right: Int, bottom: Int) {
        val barTop = (headroom + top).toInt()
        tabViews.forEachIndexed { i, view ->
            val cx = centerX(i).toInt()
            val halfW = view.measuredWidth / 2
            view.layout(cx - halfW, barTop, cx + halfW, barTop + bar.toInt())
        }
    }

    /** Chiều cao phần thanh trắng (không tính vùng trống phía trên), để nội dung chừa chỗ. */
    fun contentInset(): Int = (top + bar).toInt() + bottomInset

    /** Đặt tab không có hoạt ảnh (khôi phục trạng thái). */
    fun setTab(index: Int) {
        animator?.cancel()
        from = -1
        to = -1
        progress = 1f
        currentTab = index.coerceIn(0, 2)
        updateTabState()
        invalidate()
    }

    fun select(index: Int) {
        if (index == currentTab || animator?.isRunning == true) return
        from = currentTab
        to = index
        progress = 0f
        currentTab = index
        updateTabState()
        onTabSelected?.invoke(index)

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            // Tôn trọng cài đặt "tỉ lệ hoạt ảnh" của hệ thống (0 = tắt hoạt ảnh).
            duration = DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    from = -1
                    to = -1
                    progress = 1f
                    invalidate()
                }
            })
            start()
        }
    }

    private fun updateTabState() {
        tabViews.forEachIndexed { i, view -> view.isSelected = i == currentTab }
    }

    private fun centerX(i: Int): Float = width * (2 * i + 1) / 6f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val barTop = headroom + top
        val moving = from >= 0 && to >= 0
        val t = if (moving) progress else 1f

        // Chỗ lõm cũ thu lên trong nửa đầu, chỗ lõm mới trũng xuống (nảy nhẹ) ở nửa sau.
        val notches = if (moving) {
            listOf(
                centerX(from) to 1f - easeInOut(clamp01(t / 0.55f)),
                centerX(to) to easeOutBack(clamp01((t - 0.4f) / 0.6f))
            )
        } else {
            listOf(centerX(currentTab) to 1f)
        }
        buildBarPath(barTop, notches)
        canvas.drawPath(path, barPaint)

        // Icon trên thanh; icon của tab đang chọn nằm trong giọt nước nên ẩn đi.
        val iconY = barTop + bar / 2f
        for (i in 0..2) {
            val alpha = when {
                !moving -> if (i == currentTab) 0f else 1f
                i == from -> clamp01((t - 0.35f) / 0.4f)
                i == to -> 1f - clamp01((t - 0.45f) / 0.3f)
                else -> 1f
            }
            if (alpha <= 0.01f) continue
            drawIcon(canvas, icons[i], centerX(i), iconY, inactive, alpha)
        }

        // Giọt nước bay theo vòng cung, kéo dài theo chiều dọc khi đang bay.
        val fromX = centerX(if (moving) from else currentTab)
        val toX = centerX(if (moving) to else currentTab)
        val eased = easeInOut(t)
        val bx = fromX + (toX - fromX) * eased
        val lift = sin(PI * eased).toFloat()
        val by = barTop + dp(2f) - arc * lift
        val stretch = 0.1f * lift
        val bubbleTab = if (moving) (if (t < 0.5f) from else to) else currentTab

        canvas.save()
        canvas.translate(bx, by)
        canvas.scale(1f - stretch, 1f + stretch)
        canvas.drawCircle(0f, 0f, radius, bubblePaint)
        drawIcon(canvas, icons[bubbleTab], 0f, 0f, Color.WHITE, 1f)
        canvas.restore()
    }

    private fun buildBarPath(barTop: Float, notches: List<Pair<Float, Float>>) {
        path.reset()
        path.moveTo(0f, barTop)
        for ((x, d) in notches.sortedBy { it.first }) {
            if (d <= 0.001f) continue
            val y = barTop + depth * d
            path.lineTo(x - half, barTop)
            path.cubicTo(x - half * 0.5f, barTop, x - half * 0.62f, y, x, y)
            path.cubicTo(x + half * 0.62f, y, x + half * 0.5f, barTop, x + half, barTop)
        }
        path.lineTo(width.toFloat(), barTop)
        path.lineTo(width.toFloat(), height.toFloat())
        path.lineTo(0f, height.toFloat())
        path.close()
    }

    private fun drawIcon(canvas: Canvas, icon: Drawable, cx: Float, cy: Float, color: Int, alpha: Float) {
        val halfSize = iconSize / 2
        icon.setTint(color)
        icon.alpha = (alpha * 255).toInt()
        icon.setBounds(
            (cx - halfSize).toInt(), (cy - halfSize).toInt(),
            (cx + halfSize).toInt(), (cy + halfSize).toInt()
        )
        icon.draw(canvas)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        const val HEADROOM = 56f
        const val TOP = 28f
        const val BAR = 72f
        const val HALF = 46f
        const val DEPTH = 34f
        const val RADIUS = 27f
        const val ARC = 52f
        const val DURATION_MS = 1100L

        private fun clamp01(v: Float) = v.coerceIn(0f, 1f)

        /** Sine: tăng tốc và giảm tốc êm (giống bản thiết kế). */
        private fun easeInOut(t: Float) = (-(cos(PI * t) - 1) / 2).toFloat()

        private fun easeOutBack(t: Float): Float {
            val c1 = 1.1f
            val c3 = c1 + 1
            return 1 + c3 * (t - 1).pow(3) + c1 * (t - 1).pow(2)
        }
    }
}
