package com.bigfish.dshpet.physics

import android.content.Context
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 屏幕尺寸的**唯一来源**。
 *
 * 项目红线（用户 2026-10-18 原话）：「绝对不要硬编码真我 GT2 Pro 的屏幕尺寸或分辨率（px）。
 * 所有 UI 渲染、悬浮窗尺寸、物理坐标计算，必须全部改用 dp 或者动态获取的屏幕百分比。」
 *
 * 所以这类值一律从这里取，禁止在别处写 `96px`、`1080`：
 * - 状态栏高度（历史上前前后后写死过多次，每次都因为换机/横屏出错）
 * - 安全区上下限
 * - dp ↔ px 换算
 *
 * [Snapshot] 是纯数据 + 纯函数，**不依赖 Android**，所以单测可以直接构造它而不需要 Robolectric；
 * Android 采集逻辑只在 [ScreenMetrics.read]。
 */
class ScreenMetrics(private val context: Context) {

    /**
     * 一帧屏幕快照。所有换算都在这里，调用方不再关心 px/dp。
     *
     * @param width/height 当前窗口可用的物理像素（含系统栏区域）
     * @param density px per dp（取自 `densityDpi / 160f`）
     * @param statusBar 状态栏高度（px），来自 WindowInsets 而非常量
     * @param navBar 导航栏高度（px），手势导航时可能为 0
     * @param cutoutTop 挖孔/刘海的顶部侵入高度（px），无挖孔为 0
     */
    data class Snapshot(
        val width: Int,
        val height: Int,
        val density: Float,
        val statusBar: Int,
        val navBar: Int,
        val cutoutTop: Int,
    ) {
        fun dp(value: Float): Int = (value * density).roundToInt()

        fun dp(value: Int): Int = (value * density).roundToInt()

        fun pxToDp(px: Int): Float = if (density > 0f) px / density else px.toFloat()

        fun percentX(ratio: Float): Int = (width * ratio).roundToInt()

        fun percentY(ratio: Float): Int = (height * ratio).roundToInt()

        /** 宠物活动区上沿：状态栏与挖孔取**较大者**。 */
        val topLimit: Int get() = maxOf(statusBar, cutoutTop)

        /** 宠物活动区下沿（不含导航栏）。 */
        val bottomLimit: Int get() = (height - navBar).coerceAtLeast(topLimit + 1)

        /** 可用高度：宠物能被摆开、且不会压到系统栏的那一段。 */
        val usableHeight: Int get() = (bottomLimit - topLimit).coerceAtLeast(1)

        val isPortrait: Boolean get() = height >= width

        /** 相对宽度的出界像素：`overhangPx(0.125) == 27`（216 宽素材的 12.5%）。 */
        fun overhangPx(bodyWidth: Int, ratio: Float): Int =
            (bodyWidth * ratio).roundToInt()
    }

    private val _changes = MutableStateFlow(read())

    /** 当前快照。读取成本为 0（StateFlow 缓存）。 */
    val current: Snapshot get() = _changes.value

    /** 尺寸变化流。宿主在 `onConfigurationChanged` 里调 [refresh]，这里不自己监听。 */
    val changes: StateFlow<Snapshot> = _changes.asStateFlow()

    /**
     * 重新采集并广播。返回是否真的变了（供宿主跳过无意义的整窗重排）。
     */
    fun refresh(): Boolean {
        val next = read()
        if (next == _changes.value) return false
        _changes.value = next
        return true
    }

    private fun read(): Snapshot {
        val wm = context.getSystemService(WindowManager::class.java)
        val metrics = wm.currentWindowMetrics
        val bounds = metrics.bounds
        val insets = metrics.windowInsets
        val density = context.resources.displayMetrics.density.dpOrOne()
        return Snapshot(
            width = bounds.width(),
            height = bounds.height(),
            density = density,
            statusBar = insets.getInsets(WindowInsets.Type.statusBars()).top,
            navBar = insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
            cutoutTop = insets.getInsets(WindowInsets.Type.displayCutout()).top,
        )
    }

    private fun Float.dpOrOne(): Float = if (this > 0f) this else 1f
}