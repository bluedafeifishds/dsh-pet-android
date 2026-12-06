package com.bigfish.dshpet

/**
 * 一个**落脚面**：宠物可以站在它上面、从上面滑下去、砸在它上面。
 *
 * Android 版的「static member」——桌面版在 `pet/sprite_collision.py` 里用
 * `add_static_member(id, left, top, w, h)` 注册这种矩形（无限质量，宠物踩得住），
 * 且**落在它上面就等于落地**（`_settle_supported`：连续 6 个 tick 贴住且慢下来，
 * 就把 thrown 收尾回 normal）。灵动岛就是桌面版最主要的落脚面
 * （`pet/island_bridge.py` 把岛本身登记进去）。
 *
 * 坐标 = **世界坐标**（源像素、本体尺度，与 `worldBody()` 同一口径）：
 * [left]/[right] 是水平范围，[top] 是**脚底**能站上去的那条线
 * （和 `worldBody(pet).feetY` 同一口径）。
 *
 * Android 上「站在别的 App 窗口上」做不到（拿不到别人的窗口边界，没有公开 API），
 * 所以落脚面只能自绘：状态栏下沿那条、以及以后的灵动岛、白饭碗边。
 */
data class Support(
    val id: String,
    val left: Double,
    val right: Double,
    val top: Double,
)

/**
 * 落脚面的几何（纯函数，单测钉住）。
 *
 * 「这一帧该踩在哪条线上」＝ **脚底以下、水平有重叠的最高那个面**；
 * 一个都没有就退回世界底边。这样：
 *  - 站在面上（脚底 == top）继续踩着，不会被底边吸走；
 *  - 走到面的边缘外，重叠没了 → 自然掉下去（不需要额外的「掉出边缘」逻辑）；
 *  - **已经在面下方**的宠物不会被吸上去（只有 top 不低于脚底的面才算数）；
 *  - 被扔到面以上，回来时落在面上＝落地（配合 [PetEngine] 的 THROWN 收尾）。
 */
object Supports {
    /** 脚底与面之间允许的浮点余量（源像素）。 */
    const val EPSILON = 1.0

    /**
     * @param feetY 宠物脚底的世界 y
     * @param left 宠物身体左边界的世界 x
     * @param right 宠物身体右边界的世界 x
     * @param floorFeetY 兜底的世界地面（脚底口径）
     */
    fun effectiveFloor(feetY: Double, left: Double, right: Double,
                       supports: List<Support>, floorFeetY: Double): Double {
        if (supports.isEmpty()) return floorFeetY
        if (!feetY.isFinite() || !left.isFinite() || !right.isFinite()) return floorFeetY
        if (!floorFeetY.isFinite()) return floorFeetY
        var best: Double? = null
        for (support in supports) {
            if (!support.top.isFinite()) continue
            // 水平要真的压在这个面上（脚底横跨的范围与面相交）。
            if (right <= support.left || left >= support.right) continue
            // 面必须在脚底之下或正贴着脚底；已经在面下方的宠物不该被吸上去。
            if (support.top < feetY - EPSILON) continue
            if (best == null || support.top < best) best = support.top
        }
        return best ?: floorFeetY
    }
}