package com.bigfish.dshpet.actions

/**
 * 四类自主动作权重（回合 216）。
 *
 * 默认值与桌面版一致：待机 30 / 漫游 20 / 转向 10 / 动作 40
 * （`pet/catalog.py:36-38` 的累计阈值换算：idle 0.30、turn 0.10、acts 0.40、move 0.20）。
 *
 * 存原始 0..100 整数；UI 四个滑块**各自独立**（拉一个不改其他三个），
 * 策略层按四类总和归一化后掷骰；归一化是内部换算，不在 UI 显示百分比。
 * 归全局 `PetOptions`，不进按形象的 `actions.json`。
 */
data class ActionWeights(
    val idle: Int = DEFAULT_IDLE,
    val move: Int = DEFAULT_MOVE,
    val turn: Int = DEFAULT_TURN,
    val action: Int = DEFAULT_ACTION,
) {
    fun sanitized(): ActionWeights = ActionWeights(
        idle = idle.coerceIn(0, MAX),
        move = move.coerceIn(0, MAX),
        turn = turn.coerceIn(0, MAX),
        action = action.coerceIn(0, MAX),
    )

    fun of(kind: ActionTempoKind): Int = when (kind) {
        ActionTempoKind.IDLE -> idle
        ActionTempoKind.MOVE -> move
        ActionTempoKind.TURN -> turn
        ActionTempoKind.ACTION -> action
    }

    companion object {
        const val MAX = 100
        const val DEFAULT_IDLE = 30
        const val DEFAULT_MOVE = 20
        const val DEFAULT_TURN = 10
        const val DEFAULT_ACTION = 40
    }
}

/** 自主链的四个落点；IDLE 不是“动作”，是继续待机。 */
enum class ActionTempoKind { IDLE, MOVE, TURN, ACTION }

/**
 * 权重选择纯函数（JVM 单测直接钉）。
 *
 * 规则：
 * - 只从 [available] 里、权重 > 0 的类中按归一化比例抽；
 * - 空类/权重 0 直接排除，**不重掷**、不退化成等概率；
 * - 全部为 0 或空 ⇒ 返回 [ActionTempoKind.IDLE]（能待机就待机，不冻住）；
 * - 返回 null 只会发生在 available 连 IDLE 都没有（生产上不应发生）。
 *
 * @param roll 0.0..1.0 的随机数；测试传固定值，生产传 `Random.nextDouble()`。
 */
object ActionTempoPolicy {

    fun pick(
        weights: ActionWeights,
        available: Set<ActionTempoKind>,
        roll: Double,
    ): ActionTempoKind? {
        if (available.isEmpty()) return null
        val w = weights.sanitized()
        val positive = ActionTempoKind.entries.filter {
            it in available && w.of(it) > 0
        }
        if (positive.isEmpty()) {
            return if (ActionTempoKind.IDLE in available) ActionTempoKind.IDLE else null
        }
        val total = positive.sumOf { w.of(it) }
        var target = roll.coerceIn(0.0, 0.999999999) * total
        for (kind in positive) {
            target -= w.of(kind)
            if (target < 0.0) return kind
        }
        // 浮点残差兜底：落到最后一个而不是 null（调度器不能因为舍入卡死）。
        return positive.last()
    }
}
