package com.bigfish.dshpet.state

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 状态机：**唯一**持有 [PetState] 写权限的地方（P4 阶段 D）。
 *
 * 三道防线保证"物理事件只能单向流入、禁止直接改状态"：
 * 1. 编排层——物理层只拿得到 `dispatch`，拿不到这个对象；
 * 2. 类型层——[PetState] 构造器私有，只有本包能造；
 * 3. 静态扫描——单测扫源码，physics 包出现 `PetState(` 即失败。
 *
 * 阶段 D **还没有任何地方调用** [dispatch]：起作用的是 [PetStateProjector] 的并行投影。
 * 这个类先建好，等阶段 E 改物理时逐条替换投影来源。
 */
class PetStateMachine(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val table: TransitionTable = TransitionTable,
    private val debouncer: EventDebouncer = EventDebouncer(clock),
) {

    private val _state = MutableStateFlow(PetState.INITIAL)
    val state: StateFlow<PetState> = _state.asStateFlow()

    /** 跳变次数。dump 观测口：疯涨 = 抖动，恒为 0 = 根本没收到事实。 */
    val transitions = AtomicLong()

    /** 被去重/滞后挡掉的事实数（验收用：正常运行时应该远大于 transitions）。 */
    val filtered = AtomicLong()

    private var angryUntil = 0L
    private var clickUntil = 0L

    fun dispatch(fact: PhysicalFact) {
        val current = _state.value
        if (!debouncer.accept(fact, current)) {
            filtered.incrementAndGet()
            return
        }
        val now = clock()
        if (fact is PhysicalFact.HitWall && now < angryUntil) {
            filtered.incrementAndGet()
            return
        }

        val next = table.reduce(current, fact) ?: run {
            filtered.incrementAndGet()
            return
        }
        if (next == current) return

        apply(next, now)
    }

    /**
     * 时间驱动的自动摘除：CLICK 800ms 后消失、ANGRY 冷却到期。
     * 由宿主每帧（或每若干帧）调用一次。
     */
    fun tick(nowMs: Long = clock()) {
        val current = _state.value
        var next = current
        if (current.has(PetState.Overlay.CLICK) && nowMs >= clickUntil) {
            next = next.without(PetState.Overlay.CLICK)
        }
        if (current.has(PetState.Overlay.ANGRY) && nowMs >= angryUntil) {
            next = next.without(PetState.Overlay.ANGRY)
        }
        if (next != current) apply(next, nowMs)
    }

    private fun apply(next: PetState, now: Long) {
        if (next.has(PetState.Overlay.ANGRY) && !_state.value.has(PetState.Overlay.ANGRY)) {
            angryUntil = now + TransitionTable.ANGRY_COOLDOWN_MS
        }
        if (next.has(PetState.Overlay.CLICK) && !_state.value.has(PetState.Overlay.CLICK)) {
            clickUntil = now + TransitionTable.CLICK_OVERLAY_MS
        }
        _state.value = next
        transitions.incrementAndGet()
    }

    fun reset(petId: Int) {
        debouncer.reset(petId)
        _state.value = PetState.INITIAL
    }
}