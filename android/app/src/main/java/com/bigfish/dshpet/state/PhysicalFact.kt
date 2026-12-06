package com.bigfish.dshpet.state

/**
 * 物理事实：物理层**唯一**被允许对外说的话（P4 阶段 D）。
 *
 * 关键设计：每条事实只描述"发生了什么"，**绝不包含"该怎么办"**。
 * 例如 [HitWall] 带 `impactSpeed` 而不是 `shouldBeAngry`——"撞得重就该生气"
 * 属于状态机的判断，物理层没有资格替它决定。
 *
 * 这条边界是整个单向流成立的前提：一旦物理层开始输出结论，
 * 它就又变回了"既能改状态、又靠状态决定自己怎么动"的双向耦合。
 */
sealed interface PhysicalFact {

    val petId: Int

    /** 撞到了墙/边界。 */
    data class HitWall(
        override val petId: Int,
        val side: Side,
        val impactSpeed: Float,
    ) : PhysicalFact

    /** 贴到了屏幕边缘，`depth` 是压进去的像素。 */
    data class TouchedEdge(
        override val petId: Int,
        val side: Side,
        val depth: Float,
    ) : PhysicalFact

    /** 离开边缘，`depth` 是离开时的压入量（用于滞后判定）。 */
    data class LeftEdge(
        override val petId: Int,
        val depth: Float,
    ) : PhysicalFact

    /** 落地。 */
    data class Landed(
        override val petId: Int,
        val impactSpeed: Float,
    ) : PhysicalFact

    /** 离地（被甩起来）。 */
    data class WentAirborne(override val petId: Int) : PhysicalFact

    /** 长时间无操作的节拍，`idleMs` 由物理层累计。 */
    data class SleepTick(
        override val petId: Int,
        val idleMs: Long,
    ) : PhysicalFact

    /** 用户按下并开始拖动。 */
    data class DragBegan(override val petId: Int) : PhysicalFact

    /** 用户松手，`flingSpeed` 是抛出速度。 */
    data class Released(
        override val petId: Int,
        val flingSpeed: Float,
    ) : PhysicalFact

    /** 用户点了一下（轻触，不是拖动）。 */
    data class Tapped(override val petId: Int) : PhysicalFact

    enum class Side { LEFT, RIGHT, TOP, BOTTOM }
}