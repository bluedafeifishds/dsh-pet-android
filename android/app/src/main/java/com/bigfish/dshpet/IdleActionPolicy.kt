package com.bigfish.dshpet

/**
 * 「闲置自定义动作」的判定（dsh115，用户 2026-11-07）。
 *
 * 用户原话：「可以给不同状态自定义动作（比如闲置默认生气等动作，玩家比如说想要桌宠
 * 长时间闲置加个自动喂食功能，随后就在闲置那里加个长时间待机吃白饭，
 * 又或者是素材包中的其他喂食等）」。
 *
 * 这条规则只有三件事，全部是时间算术，所以抽成纯类：
 * 1. **谁来触发**：只有引擎处于 IDLE 且真的静止时才累计"闲置秒数"；
 *    一旦有 MOVE/CLICK/DRAG/治疗中的动作，计数清零（不能让一次点击后还接着播闲置动作）。
 * 2. **什么时候播**：闲置秒数达到阈值，且这个动作**这一轮闲置里只播一次**
 *    （播完如果用户还是不理它，不能每帧都重播）。
 * 3. **什么时候重置**：任何交互（触摸/菜单/喂食/改设置）都调 [noteInteraction]。
 *
 * 与"看门狗/挂起"的分工：这里**不冻结任何东西**，只是决定要不要额外播一段动画；
 * 真正的冻结仍由 `IdleSuspender`（锁屏驱动）负责。
 */
class IdleActionPolicy(
    /** 播完之后至少隔多久才允许再播（防"闲置动作刷屏"）。 */
    private val cooldownMs: Long = 5 * 60_000L,
) {
    private var idleMs = 0L
    private var lastPlayedMs: Long = Long.MIN_VALUE

    /** 这一轮闲置已经播过了（播完不重置、直到下一次交互）。 */
    private var playedThisStretch = false

    /**
     * 每帧喂一次。
     *
     * @param dtMs 这一帧的毫秒数（必须 >0；非正值会被忽略，避免负数把计数拖回去）
     * @param clipId 用户绑定的动作；空串 = 关闭
     * @param afterSeconds 阈值秒数；<=0 = 关闭
     * @param idling 引擎是否处于"闲置且静止"（IDLE 且没在播姿势/没被拖）
     * @param nowMs 墙钟毫秒（只用于冷却判断）
     * @return 该不该播这个动作
     */
    fun tick(
        dtMs: Long,
        clipId: String,
        afterSeconds: Float,
        idling: Boolean,
        nowMs: Long,
    ): Boolean {
        if (clipId.isBlank() || afterSeconds <= 0f || !afterSeconds.isFinite()) return false
        if (!idling) {
            // 不在闲置态：整轮作废（下次坐下来重新计）。
            idleMs = 0L
            playedThisStretch = false
            return false
        }
        if (dtMs > 0) idleMs += dtMs
        if (playedThisStretch) return false
        if (idleMs < (afterSeconds * 1000f).toLong()) return false
        if (lastPlayedMs != Long.MIN_VALUE && nowMs - lastPlayedMs < cooldownMs) return false
        playedThisStretch = true
        lastPlayedMs = nowMs
        return true
    }

    /** 任何真实交互：清零闲置计数与"这轮播过"的标记（冷却时间保留，防止狂点触发）。 */
    fun noteInteraction() {
        idleMs = 0L
        playedThisStretch = false
    }

    /** dump/测试用：当前已累计的闲置毫秒。 */
    fun idleMs(): Long = idleMs
}