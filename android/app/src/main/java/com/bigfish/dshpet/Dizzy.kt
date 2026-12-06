package com.bigfish.dshpet

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * 抛掷眩晕（用户 2026-10-18 定调：「抛掷眩晕定 1.5 秒，不加新素材，用代码做摇摆+减速」）。
 *
 * 被扔出去、砸到地面或落脚面之后，宠物**晕 1.5 秒**：身体左右摇摆、并且横向迅速减速。
 * 全部是数字，不引入任何新素材、也不做旋转（用户红牌：不许歪脖子），
 * 摇摆是**位移**——由服务把它加进窗口摆放的 x 上（物理坐标不动，所以不会和碰撞打架）。
 */
object Dizzy {

    /** 眩晕时长（秒）：用户点名的数字。 */
    const val SECONDS = 1.5

    /** 摇摆幅度（世界源像素）：约 6px，在真机上乘窗口 scale 后肉眼可见又不夸张。 */
    const val SWAY_PX = 6.0

    /** 摇摆频率（Hz）：1.5 秒里晃三四下，像晕乎乎地站不稳。 */
    const val SWAY_HZ = 2.0

    /** 摇摆包络的衰减时间常数（秒）：越晃越小，最后自己停下。 */
    const val DECAY_SECONDS = 0.55

    /** 眩晕期的横向减速（每秒衰减比例）：越晕越走不动。 */
    const val DAMP_PER_SECOND = 8.0

    /**
     * 第 [elapsed] 秒的横向摇摆位移（世界源像素，可能为负）。
     *
     * `A · sin(2πft) · e^(-t/τ)`：起点为 0（不会在落地那一帧瞬移）、
     * 幅度有界、随包络衰减；超出眩晕时长恒为 0。
     */
    fun sway(elapsed: Double): Double {
        if (!elapsed.isFinite() || elapsed <= 0.0 || elapsed >= SECONDS) return 0.0
        val phase = 2.0 * PI * SWAY_HZ * elapsed
        return SWAY_PX * sin(phase) * exp(-elapsed / DECAY_SECONDS)
    }

    /** 眩晕期的横向速度衰减系数（乘到 vx 上）。 */
    fun dampFactor(dt: Double): Double {
        if (!dt.isFinite() || dt <= 0.0) return 1.0
        return (1.0 - DAMP_PER_SECOND * dt).coerceIn(0.0, 1.0)
    }
}