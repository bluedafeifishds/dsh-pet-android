package com.bigfish.dshpet

/**
 * 灵动岛的**顶部中心热区**（P3 第 4 条 / C13 的防误触）。
 *
 * ## 口径（用户 2026-11-01 最终命令）
 * > 不要动系统的触摸区域，让窗口正常接收事件。在 onTouchEvent 或 Compose 的点击回调里，
 * > 在代码逻辑里判断：如果手指按下的坐标 x 没有落在中心 360px 以内，直接 return false（不消费事件）。
 * > 这样既能点开，又不会影响两侧。
 *
 * 宽度仍是 `min(屏宽/3, 240dp)`：1080px / 2.75 的机器上 = **360px**，正好是他说的 360。
 *
 * ## 必须先读的翻车记录（第一版做错了，别再走）
 * 第一版不是这样做的：我用反射挂 `OnComputeInternalInsetsListener` +
 * `TOUCHABLE_INSETS_CONTENT` 把**窗口的可触摸区收缩到热区**。后果是
 * 「**现在灵动岛在屏幕上的时候，完全点不了了！之前至少还能点。你把触摸区裁没了**」。
 *
 * 根因（可复用到任何 overlay 触摸改造）：`contentInsets` 是**窗口本地坐标**里的矩形，
 * 而且系统会在窗口未布局/尺寸为 0 的那几帧拿它当命中区 —— 一旦写进一个比窗口还小的矩形，
 * 窗口的可点面积就不再等于它看起来的样子，缩到 0 就是彻底点不动。
 * 更关键的是**需求本身不成立**：用户实测「原本正常系统下拉就毫无问题，根本没有所谓的严重误触」。
 *
 * 结论：**只在 View 层按坐标拦截，绝不改系统触摸区。** 本对象因此只保留纯算术，
 * 没有任何"缩窗口/改 insets"的入口 —— 这是刻意的，别再往里加。
 *
 * ## 能力边界（说清楚，不装作能解决）
 * 手指落在热区里往下拖：这份手势已经被我们的窗口接走了，Android 没有"把已消费的手势还给
 * 通知栏"的接口。所以这类手势只能做到**不算点击**（过 touch slop 就不 toggle），
 * 无法让它变成一次真的下拉。
 */
object IslandHotZone {

    /** 热区宽度上限（dp）。用户点名 240dp。 */
    const val MAX_WIDTH_DP = 240f

    /**
     * 热区实际宽度（px）= `min(屏宽/3, 240dp)`。
     *
     * 1080px / 2.75 的机器上：1080/3 = 360px，240dp = 660px → **360px**，
     * 与用户口述的"中心 360px"一致；也能把收起态 56dp 的胶囊整个包住。
     */
    fun widthPx(screenWidthPx: Int, density: Float): Int {
        if (screenWidthPx <= 0 || density <= 0f) return 0
        val byScreen = (screenWidthPx / 3.0).toInt()
        val byLimit = (MAX_WIDTH_DP * density).toInt()
        return minOf(byScreen, byLimit).coerceAtLeast(1)
    }

    /**
     * 按下点 [rawX]（屏幕绝对坐标）是否落在热区内。
     *
     * 量不出屏幕宽度时返回 `true`（宁可误触也不能把岛点死 —— 这正是上一版翻车的方向）。
     */
    fun containsX(rawX: Float, screenWidthPx: Int, density: Float): Boolean {
        val hot = widthPx(screenWidthPx, density)
        if (hot <= 0) return true
        val center = screenWidthPx / 2
        val half = hot / 2
        return rawX >= center - half && rawX <= center + half
    }
}
