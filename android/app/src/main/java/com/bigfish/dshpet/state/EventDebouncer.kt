package com.bigfish.dshpet.state

/**
 * 事实去重 + 边缘滞后（P4 阶段 D）。
 *
 * 解决的是**两个不同的问题**，不能用一个参数糊过去：
 *
 * 1. **去重**（[quietMs]）：贴着墙每帧都会产生 `TouchedEdge`/`HitWall`，
 *    状态机会被刷爆。同一宠物同一类型的事实，静默窗口内只放行一条。
 *
 * 2. **滞后**（进 40px / 退 60px）：单一阈值下，宠物停在 40px 附近时
 *    `TouchedEdge` 与 `LeftEdge` 会每帧交替触发，状态在 ATTACHED 与 MOVE 之间跳，
 *    渲染层看到的就是"宠物在抖"。项目里已经踩过同类坑（灵动岛的双驱动），
 *    所以这里用数据结构堵死，而不是靠调用方小心。
 */
class EventDebouncer(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val quietMs: Long = DEFAULT_QUIET_MS,
) {

    private val lastAt = HashMap<String, Long>()

    /**
     * @param state 当前行为状态（滞后判定需要知道"现在贴没贴")
     * @return true 表示这条事实应该送进状态机
     */
    fun accept(fact: PhysicalFact, state: PetState): Boolean {
        // 1) 滞后：先看当前状态，再决定这条边缘事实有没有意义
        when (fact) {
            is PhysicalFact.TouchedEdge -> {
                if (state.has(PetState.Overlay.ATTACHED)) return false   // 已经贴着了，重复
                if (fact.depth < EDGE_ENTER_DEPTH) return false          // 压得不够深
            }

            is PhysicalFact.LeftEdge -> {
                if (!state.has(PetState.Overlay.ATTACHED)) return false  // 本来没贴
                if (fact.depth >= EDGE_EXIT_DEPTH) return false          // 还没退够
            }

            else -> Unit
        }

        // 2) 同类事实去重
        val key = "${fact.petId}:${fact::class.simpleName}"
        val now = clock()
        val last = lastAt[key]
        if (last != null && now - last < quietMs) return false
        lastAt[key] = now
        return true
    }

    /** 清空记录（宠物被销毁/重挂载后调用，避免新实体继承旧时间戳）。 */
    fun reset(petId: Int) {
        lastAt.keys.removeAll { it.startsWith("$petId:") }
    }

    fun resetAll() = lastAt.clear()

    companion object {
        const val DEFAULT_QUIET_MS = 120L

        /** 进入贴边的压入深度阈值。 */
        const val EDGE_ENTER_DEPTH = 40f

        /** 退出贴边的压入深度阈值。必须 **大于** 进入阈值，滞后才有意义。 */
        const val EDGE_EXIT_DEPTH = 60f
    }
}