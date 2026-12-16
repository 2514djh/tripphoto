package com.c.tripphoto.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs

/**
 * 引导叠加层：三分法网格（淡入）、人物目标框（对齐变绿/否则琥珀，呼吸动画）、
 * 建议站位脉冲圆环、方向雪佛龙箭头。全部 ValueAnimator，不引动画库。
 */
class GuideOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    @Volatile var active: Boolean = false
        private set
    @Volatile private var personCenterX: Float = 0.5f
    @Volatile private var targetCenterX: Float = 0.5f
    @Volatile private var personDetected: Boolean = false
    @Volatile private var moveDir: Int = 0 // -1:箭头指左 1:箭头指右 0:不动

    private var gridAlpha = 0f
    private var breath = 0f
    private var phase = 0f

    // v2：点按对焦圆环
    private var focusX = 0f
    private var focusY = 0f
    private var focusT = -1f // <0 表示隐藏
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFEB3B")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private var focusAnimator: ValueAnimator? = null

    /** 在 (x,y) 处闪现一个收缩的对焦圆环（像素坐标） */
    fun flashFocusRing(x: Float, y: Float) {
        focusX = x
        focusY = y
        focusAnimator?.cancel()
        focusAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600L
            addUpdateListener {
                focusT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2f
    }
    private val boxOkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A8C3A0")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val boxWarnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B3FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val chevPath = Path()

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val t = it.animatedValue as Float
            breath = (kotlin.math.sin(t * Math.PI * 2).toFloat() * 0.5f + 0.5f)
            phase = t
            if (gridAlpha < 1f) gridAlpha = (gridAlpha + 0.04f).coerceAtMost(1f)
            invalidate()
        }
    }

    /** 主线程调用 */
    fun update(pCenterX: Float, tCenterX: Float, detected: Boolean, dir: Int) {
        personCenterX = pCenterX
        targetCenterX = tCenterX
        personDetected = detected
        moveDir = dir
        if (active) invalidate()
    }

    fun setActive(a: Boolean) {
        if (a == active) return
        active = a
        if (a) {
            gridAlpha = 0f
            if (!anim.isRunning) anim.start()
        } else {
            anim.cancel()
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        focusAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        if (!active && focusT < 0f) return

        if (active) {
            drawGuide(c, w, h)
        }

        // v2：对焦圆环（收缩淡出），引导层隐藏时也画
        if (focusT >= 0f) {
            val r = 40f + (1f - focusT) * 110f
            focusPaint.alpha = ((1f - focusT) * 255).toInt()
            c.drawCircle(focusX, focusY, r, focusPaint)
            c.drawCircle(focusX, focusY, r * 0.55f, focusPaint)
        }
    }

    private fun drawGuide(c: Canvas, w: Float, h: Float) {

        // 三分法网格
        gridPaint.alpha = (55 * gridAlpha).toInt()
        c.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
        c.drawLine(w * 2f / 3f, 0f, w * 2f / 3f, h, gridPaint)
        c.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
        c.drawLine(0f, h * 2f / 3f, w, h * 2f / 3f, gridPaint)

        // 目标站位框
        val bandW = w * 0.30f
        val cx = targetCenterX * w
        val aligned = personDetected && abs(personCenterX - targetCenterX) < 0.08f
        val boxPaint = if (aligned) boxOkPaint else boxWarnPaint
        val b = 4f + breath * 8f
        c.drawRoundRect(
            cx - bandW / 2f - b, h * 0.14f - b,
            cx + bandW / 2f + b, h * 0.90f + b, 36f, 36f, boxPaint
        )

        // 脉冲圆环（建议站位）
        val maxR = w * 0.16f
        val r = 30f + phase * maxR
        ringPaint.alpha = ((1f - phase) * 110).toInt()
        c.drawCircle(cx, h * 0.55f, r, ringPaint)

        // 方向雪佛龙
        if (moveDir != 0 && personDetected) {
            drawChevrons(c, w, h, moveDir)
        }
    }

    private fun drawChevrons(c: Canvas, w: Float, h: Float, dir: Int) {
        val cy = h * 0.55f
        val size = w * 0.045f
        val gap = w * 0.09f
        val travel = (phase * gap) % gap
        arrowPaint.alpha = 220
        for (i in 0..2) {
            // 箭头画在人物当前位置一侧，指向目标方向
            val baseX = personCenterX * w + dir * (w * 0.16f + i * gap - travel)
            chevPath.reset()
            if (dir > 0) {
                chevPath.moveTo(baseX - size / 2f, cy - size)
                chevPath.lineTo(baseX + size / 2f, cy)
                chevPath.lineTo(baseX - size / 2f, cy + size)
            } else {
                chevPath.moveTo(baseX + size / 2f, cy - size)
                chevPath.lineTo(baseX - size / 2f, cy)
                chevPath.lineTo(baseX + size / 2f, cy + size)
            }
            arrowPaint.alpha = (220 - i * 55).coerceAtLeast(60)
            c.drawPath(chevPath, arrowPaint)
        }
    }
}
