package com.c.tripphoto.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 参数气泡容器：顶部垂直排列，弹簧缩放弹出，4 秒淡出，最多 1 条，避免遮挡画面。
 */
class BubbleContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    fun showBubble(text: String) {
        if (childCount >= 1) removeViewAt(0)
        val density = resources.displayMetrics.density
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#B3121814"))
            cornerRadius = 999f * density
            setStroke((1 * density).toInt(), Color.parseColor("#40FFFFFF"))
        }
        val tv = TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 14f
            background = bg
            gravity = Gravity.CENTER
            val hp = (14 * density).toInt()
            val vp = (8 * density).toInt()
            setPadding(hp, vp, hp, vp)
        }
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        lp.topMargin = (6 * density).toInt()
        addView(tv, lp)

        tv.scaleX = 0f
        tv.scaleY = 0f
        tv.alpha = 0f
        tv.animate()
            .scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(350)
            .setInterpolator(OvershootInterpolator(1.6f))
            .start()
        tv.postDelayed({
            tv.animate().alpha(0f).setDuration(400)
                .withEndAction { removeView(tv) }
                .start()
        }, 4000)
    }

    fun clearAll() {
        removeAllViews()
    }
}
