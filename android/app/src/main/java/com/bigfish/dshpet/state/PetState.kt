package com.bigfish.dshpet.state

/**
 * 行为状态（P4 阶段 D）。
 *
 * 与既有 [com.bigfish.dshpet.PetMode] 的分工：
 * - `PetMode` 是**引擎内部的动画相位**（IDLE/TURN/MOVE/CLICK/DRAG/THROWN），只管播哪个 clip；
 * - `PetState` 是**行为状态**（用户视角的"它在干什么"），由状态机独占持有。
 *
 * 为什么拆成「主状态 + 叠加位」而不是一个大枚举：
 * 「生气着吃东西」「菜单开着又贴边」这些组合真实存在，用单一枚举会组合爆炸
 * （5×6=30 个常量），用位集合就是 5+6。审查文档也明确要求"叠加态不能新增常驻主状态"。
 *
 * 构造器私有：外部只能读，只有本包内的状态机与投影器能造。这是"禁止物理层直接改状态"
 * 的第一道防线（第二道是静态扫描单测）。
 */
data class PetState private constructor(
    val base: Base,
    val overlays: Set<Overlay>,
) {

    /** 互斥主状态：同一时刻只能有一个。 */
    enum class Base { IDLE, MOVE, DRAG, THROWN, ASLEEP }

    /** 可并存叠加态。 */
    enum class Overlay { CLICK, EAT, ANGRY, MENU, ISLAND, ATTACHED }

    fun has(overlay: Overlay): Boolean = overlay in overlays

    fun with(overlay: Overlay): PetState =
        if (overlay in overlays) this else copy(overlays = overlays + overlay)

    fun without(overlay: Overlay): PetState =
        if (overlay !in overlays) this else copy(overlays = overlays - overlay)

    /** dump 友好：`idle+angry+attached`。 */
    override fun toString(): String {
        val head = base.name.lowercase()
        if (overlays.isEmpty()) return head
        return overlays.sortedBy { it.ordinal }
            .joinToString(separator = "+", prefix = "$head+") { it.name.lowercase() }
    }

    companion object {
        val INITIAL: PetState = PetState(Base.IDLE, emptySet())

        fun of(base: Base, overlays: Set<Overlay> = emptySet()): PetState = PetState(base, overlays)

        fun of(base: Base, vararg overlays: Overlay): PetState = PetState(base, overlays.toSet())
    }
}