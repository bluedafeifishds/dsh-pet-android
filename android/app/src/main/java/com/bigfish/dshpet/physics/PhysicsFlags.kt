package com.bigfish.dshpet.physics

/**
 * 物理子系统的运行时开关（P4 阶段 E）。
 *
 * 为什么用全局 object 而不是塞进 `PetOptions`：这一阶段要验的是"新吸附算法
 * 与旧 `EdgeSnap` 到底差多少"，需要在**真机上随时切换对比**，而不是改一次配置
 * 重启一次。等验收通过、默认值定死之后再迁进持久层。
 *
 * 三个开关都通过 dump 暴露（`edge=v2|legacy`），切换后立刻生效。
 */
object PhysicsFlags {

    /**
     * 是否启用新的吸附算法（`EdgeAttachController`）。
     *
     * `false` = 完全走旧的 `EdgeSnap.safeOverhang`（12% 脸保护），行为与 dsh69 一致。
     * 这条是阶段 E 的唯一回滚路径，**不许删**，直到用户真机验收通过。
     */
    @Volatile
    var edgeAttachV2: Boolean = true

    // 注意：【头部完整度保护】与【出界比例】已经从本对象迁到 PetOptions 持久化，
    // 因为它们要出现在设置页、由用户自己拖。这里只留纯开发期开关。
    /** dump 观测：`v2` / `legacy`。 */
    fun modeLabel(): String = if (edgeAttachV2) "v2" else "legacy"


    /** 仅供测试复位。 */
    internal fun reset() {
        edgeAttachV2 = true
    }
}