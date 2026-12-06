package com.bigfish.dshpet

/**
 * 世界坐标（World Space）——**所有物理与碰撞唯一的坐标系**。
 *
 * 为什么要有它：每只宠物各自住在一个独立悬浮窗里，而每只的尺度未必相同
 * （本体 1.0、分身 0.6）。引擎内部用的是「源像素」；只有把每只宠物都换算到
 * **本体尺度**这一个世界里，白饭才可能既砸得到分身、又和本体在同一张桌子上。
 *
 * 单位与换算（`ratio = worldRatio(pet)`，本体的 ratio 恒为 1.0）：
 * - 世界坐标 = 该宠物的引擎坐标 × ratio；
 * - 世界尺寸 = 身体框（源像素）× ratio（分身在世界里就是小的）；
 * - 屏幕像素 = 窗口内局部像素 = 世界坐标 × 该窗口自己的 scale（再加 safe 偏移，
 *   见 `WindowGeometry.placement` / `PetOverlayService.ricePlacement`）——
 *   **换算只发生在渲染这一步**，物理一律不碰屏幕像素。
 *
 * 白饭的 [Rice] 直接以世界坐标存放，所以它天然对所有宠物都在同一个位置。
 */
data class WorldBox(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
) {
    val right get() = left + width
    val bottom get() = top + height
    val centerX get() = left + width / 2
    val centerY get() = top + height / 2

    /** 轴对齐矩形相交：碰撞即食用的就是它。 */
    fun overlaps(other: WorldBox): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top
}