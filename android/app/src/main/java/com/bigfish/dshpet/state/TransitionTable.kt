package com.bigfish.dshpet.state

import com.bigfish.dshpet.state.PetState.Base
import com.bigfish.dshpet.state.PetState.Overlay

/**
 * 状态转换表（P4 阶段 D）。
 *
 * **纯函数**：同输入必得同输出，不读时钟、不碰 Android、不碰任何单例。
 * 所以整张表可以被单测穷举——"宠物偶尔发呆"这类 bug 才可能被钉死。
 *
 * 一条铁律：**未命中任何规则时返回 null，绝不兜底跳到 IDLE**。
 * 静默兜底会把状态机的 bug 变成"看起来只是发呆一下"，永远查不出来。
 */
object TransitionTable {

    /** 抛出速度达到这个值才算「被甩出去」，沿用现有 SNAP_MAX_SPEED。 */
    const val FLING_THROWN_SPEED = 700f

    /** 撞墙速度达到这个值才算「撞疼了」，初值 180px/s（待真机 angerHits 数据校准）。 */
    const val ANGRY_IMPACT_SPEED = 180f

    /**
     * 计算下一个状态。
     *
     * @return null 表示"这条事实与当前状态无关，忽略"
     */
    fun reduce(state: PetState, fact: PhysicalFact): PetState? = when (fact) {

        // 拖动优先于一切：任何时候按下开始拖，都进 DRAG 并摘掉贴边。
        is PhysicalFact.DragBegan ->
            if (state.base == Base.DRAG) null
            else state.copy(base = Base.DRAG, overlays = state.overlays - Overlay.ATTACHED - Overlay.CLICK)

        is PhysicalFact.Released ->
            when {
                state.base != Base.DRAG -> null
                // 松手即彻底离边：被甩出去当然不再贴着墙，
                // 慢放落地也要重新走一次 TouchedEdge 才算贴边（避免"落地瞬间仍挂着贴边"）
                fact.flingSpeed >= FLING_THROWN_SPEED ->
                    state.copy(
                        base = Base.THROWN,
                        overlays = state.overlays - Overlay.CLICK - Overlay.ATTACHED,
                    )
                else ->
                    state.copy(
                        base = Base.IDLE,
                        overlays = state.overlays - Overlay.CLICK - Overlay.ATTACHED,
                    )
            }

        is PhysicalFact.Landed ->
            if (state.base != Base.THROWN) null else state.copy(base = Base.IDLE)

        is PhysicalFact.WentAirborne ->
            if (state.base == Base.THROWN) null else null    // 空中不改变行为状态

        is PhysicalFact.HitWall -> {
            // 撞墙本身不改变主状态（继续飞或继续走），只在撞得够重时叠一个生气。
            if (fact.impactSpeed < ANGRY_IMPACT_SPEED) null
            else if (state.has(Overlay.ANGRY)) null
            else state.with(Overlay.ANGRY)
        }

        is PhysicalFact.TouchedEdge ->
            when {
                // 拖动中不可能贴边（按下即解除吸附），飞行中撞到边也不是"贴上去"
                state.base == Base.DRAG || state.base == Base.THROWN -> null
                state.has(Overlay.ATTACHED) -> null
                else -> state.with(Overlay.ATTACHED)
            }

        is PhysicalFact.LeftEdge ->
            if (!state.has(Overlay.ATTACHED)) null
            else state.without(Overlay.ATTACHED)

        is PhysicalFact.SleepTick ->
            when {
                state.base != Base.IDLE -> null
                fact.idleMs < SLEEP_AFTER_IDLE_MS -> null
                // 入睡要把瞬时叠加一起摘掉：睡着了还挂着"点击反馈"是不自洽的
                else -> state.copy(base = Base.ASLEEP, overlays = state.overlays - Overlay.CLICK)
            }

        is PhysicalFact.Tapped ->
            when (state.base) {
                Base.ASLEEP -> state.copy(base = Base.IDLE)
                Base.DRAG, Base.THROWN -> null          // 拖动/飞行中点击不算"点了一下"
                else -> state.with(Overlay.CLICK)
            }
    }

    /** 无操作多久算睡着。 */
    const val SLEEP_AFTER_IDLE_MS = 90_000L

    /** CLICK 叠层的自动摘除时长（毫秒）。 */
    const val CLICK_OVERLAY_MS = 800L

    /** 生气冷却：这段时间内再撞也不重复叠（避免连续撞墙刷状态）。 */
    const val ANGRY_COOLDOWN_MS = 5_000L
}