package com.bigfish.dshpet

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil.load
import com.bigfish.dshpet.pool.BubbleImage
import java.io.File

/**
 * dsh244 文图共放的气泡视图：**文字在上、图片在下**，同一个窗口。
 *
 * 与旧实现的差别：旧气泡只是一个 `TextView`。现在外面包一层 `LinearLayout`，
 * 白底/圆角/描边/内边距都移到 wrapper 上；文字样式**保持原样**（色 `rgb(29,42,47)`、
 * 14sp、最大宽 220dp），图片默认 `GONE`，有配图才出现。
 *
 * ## 两条通道，别合并
 * 这里的图只属于**这一句台词**；事件图/彩蛋图仍走 [ImageHost] 那个独立悬浮层。
 * 独立层里那张图的尺寸/定位逻辑一行都不用改。
 */
internal class BubbleView(context: Context) : LinearLayout(context) {

    private val density = resources.displayMetrics.density

    val textView = TextView(context).apply {
        setTextColor(Color.rgb(29, 42, 47))
        textSize = 14f
        maxWidth = (220 * density).toInt()
    }

    private val imageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = false
        clipToOutline = true
        visibility = View.GONE
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = 8 * density
        }
    }

    init {
        orientation = VERTICAL
        // 背景/描边/圆角从旧 TextView 移到 wrapper（文字不再自带背景）。
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = 8 * density
            setStroke(1, Color.rgb(213, 224, 226))
        }
        val pad = (12 * density).toInt()
        setPadding(pad, pad / 2, pad, pad / 2)
        addView(textView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(
            imageView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (6 * density).toInt()
            },
        )
    }

    /** 换台词。图片由 [applyImage] 单独决定（每次换台词都先按"没有图"处理）。 */
    fun setPhrase(text: String) {
        textView.text = text
    }

    /** 隐藏配图（系统提示 / 没有可用图 / 关掉文图共放时走这里）。 */
    fun hideImage() {
        imageView.visibility = View.GONE
    }

    /**
     * 贴配图；`key == null` 等价于 [hideImage]。
     *
     * @return true = 真的显示了图（调用方才去通知独立图片层"这次别重复"）
     */
    fun applyImage(key: String?, local: Boolean, safeHeightPx: Int): Boolean {
        hideImage()
        if (key == null) return false
        // 文字高度按**最大文字宽度**实测：图片能用的高度 = 55% 安全区 − 文字高 − 内边距。
        val maxTextWidth = (220 * density).toInt()
        textView.measure(
            View.MeasureSpec.makeMeasureSpec(maxTextWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val box = BubbleImage.imageBoxPx(
            safeHeightPx = safeHeightPx,
            textHeightPx = textView.measuredHeight,
            verticalPaddingPx = paddingTop + paddingBottom,
            density = density,
        ) ?: return false
        val (w, h) = box
        imageView.layoutParams = LayoutParams(w, h).apply {
            topMargin = (6 * density).toInt()
        }
        val data: Any = if (local) File(context.filesDir, key) else key
        // 有界解码：解码框就是显示框，2MB 的 png 也不会全尺寸进内存。
        imageView.load(data, PetImages.loader(context)) { size(w, h) }
        imageView.visibility = View.VISIBLE
        return true
    }
}
