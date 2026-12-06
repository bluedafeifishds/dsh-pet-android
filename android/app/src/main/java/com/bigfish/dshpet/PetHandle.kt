package com.bigfish.dshpet

/**
 * Pure per-pet state: the behavior model plus identity. Everything Android
 * (window params, views, decoder cursors) belongs to the service, so modules can
 * be exercised without a device.
 *
 * [skinId] 是**这只宠物用的形象**（`null` = 内置）。多形象同屏（`dsh269`）之前它
 * 恒等于"全局当前形象"，现在由创建点决定：
 * - 母宠（id = 0）：跟随 `SkinStore.activeId`，切形象时必换；
 * - 分身：生出/恢复时取当时的母宠形象（M2 继承），换形象时只有"源自正在离开的那个形象"
 *   的才跟着换（判据见 [SkinScope.follows]）。
 *
 * 可变：换形象要把"跟随的那批"从旧 id 改成新 id，就地改比重建 handle 安全
 * （引擎、窗口、游标都挂在 handle 上）。
 */
class PetHandle(val id: Int, val engine: PetEngine, var skinId: String? = null) {
    val isCompanion get() = id != 0
}
