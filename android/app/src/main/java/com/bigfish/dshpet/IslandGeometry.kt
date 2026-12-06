package com.bigfish.dshpet

/**
 * 灵动岛竖向位置的**纯算术**，与 Android 完全无关，可直接 JVM 单测。
 *
 * 这里只回答一个问题：**岛应该离屏幕顶边多少像素。** 不碰窗口、不碰 insets、不碰渲染。
 *
 * ## 两种形态
 *
 * - **嵌入态**（`embedded = true`）：恒为 **0** —— 钉在屏幕最顶边，整个岛落在状态栏那一条里面。
 *   能这么做的前提是窗口必须挂在**无障碍窗口令牌（`type=2032`）**上，才既盖得住状态栏、
 *   又收得到那条区域的触摸。2026-11-20 三组对照实测，详见 `PetOverlayService.islandWindows()`。
 * - **降级态**（`embedded = false`，即没开无障碍）：`safeTop - ISLAND_EMBED_DP`，只露一点头。
 *   **这条路径必须与历史行为逐位一致** —— 开新功能不许弄坏旧功能。
 *
 * ## 为什么单独抽出来
 *
 * `topOffset` 原来是 `IslandHost` 内的私有方法，单测根本够不着，于是"降级形态没变"这句话
 * 只能靠肉眼说。抽成纯函数之后，两条契约都能钉死：
 *
 * 1. `embedded = true` 时**无论 `safeTop` 传什么都是 0**（嵌入态不依赖状态栏高度）；
 * 2. `embedded = false` 时结果**跟着 [ISLAND_EMBED_DP] 走** —— 测试里引用这个常量，
 *    **绝不许把 `8` 抄一份到测试代码里**，否则常量一改测试照样绿、形态已经悄悄变了。
 */
internal object IslandGeometry {

    /**
     * 降级态下岛与状态栏下沿的重叠量（dp）。
     *
     * 用户 2026-10-25：「现在的灵动岛位置偏低，请继续往上提，尽量与系统状态栏/挖孔区齐平或融合」。
     * 嵌入态不需要它（嵌入态直接把岛放进状态栏里）；它只在**没开无障碍**时决定露多少头。
     */
    const val ISLAND_EMBED_DP = 8f

    /**
     * @param safeTop 状态栏下沿的世界像素坐标（状态栏隐藏时通常为 0）
     * @param density 当前屏幕密度
     * @param embedded 窗口是否建在无障碍上下文里（决定它能不能压住状态栏）
     */
    fun topOffset(safeTop: Int, density: Float, embedded: Boolean): Int {
        if (embedded) return 0
        val bar = safeTop.coerceAtLeast(0)
        val overlap = (ISLAND_EMBED_DP * density).toInt()
        return (bar - overlap).coerceAtLeast(0)
    }
}
