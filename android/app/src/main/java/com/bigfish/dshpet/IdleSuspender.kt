package com.bigfish.dshpet

/**
 * 「挂起冻结」判定（dsh112 引入，dsh113 改成锁屏驱动）。
 *
 * ## 语义演进（重要，别把两版混着看）
 *
 * **dsh112**：亮屏时静止 10 秒也挂起。
 * **dsh113（用户 2026-11-07 深夜纠偏）**：「在屏幕正常亮着且用户在使用时，**千万不要**套用
 * 触摸唤醒，正常拖拽、点击互动该怎么丝滑就怎么丝滑，因为待机状态下还有很多动作
 * （包括后续添加的），你 10 秒钟后冻结会导致无法播放后续的动作。」
 *
 * 所以现在的口径是：
 * - **只有"屏幕不亮"才冻结**（[suspendForLock]），而且是**立刻**冻结，不等任何计时；
 * - 亮屏时**永不自动挂起**，待机动画（呼吸、后续新动作）照常播；
 * - 解锁 / 触摸 / 任何外部指令 → [resumeOnUnlock]，恢复物理与绘制。
 *
 * 保留 [IDLE_MS] 只作**兜底**：某些 ROM 会吞掉 SCREEN_OFF 广播，只要"屏幕已灭 + 全场静止"
 * 满 10 秒，仍然允许补挂——这条永远不会在亮屏时生效。
 *
 * 两条纪律：
 * 1. **挂起 ≠ 停帧**。`Choreographer` 链断掉后重建代价极高（历史事故「锁屏 10 分钟解锁幽灵化」），
 *    所以挂起只把出帧降到 1fps，回调链照样活着。
 * 2. **唤醒幂等**。任何交互都调 [noteInteraction]，重复调用只是推后时间戳，不产生状态抖动。
 */
class IdleSuspender(
    /** 屏幕已灭时的补挂兜底时间。用户定的是 10 秒。 */
    val idleMs: Long = IDLE_MS,
) {
    companion object {
        const val IDLE_MS = 10_000L
    }

    /** 最近一次真实交互的时刻（墙钟毫秒）。 */
    var lastInteractionMs: Long = 0L
        private set

    /** 当前是否处于挂起态。 */
    var suspended: Boolean = false
        private set

    /** 最近一次进入挂起的原因（dump 用）：`screenOff` / `invisible` / `stale` / `none`。 */
    var reason: String = "none"
        private set

    /**
     * 立刻挂起（锁屏 / 窗口不可见）。**不等 10 秒**——用户的原话是"一旦触发，立刻强制挂起"。
     */
    fun suspendForLock(why: String = "screenOff") {
        // 先到者为准：SCREEN_OFF 广播与 updateVisibility(不可见) 往往同一瞬各来一次，
        // 保留第一条原因，dump 里才看得出"是锁屏还是仅仅不可见"。
        if (!suspended) reason = why
        suspended = true
    }

    /** 记一次交互并立刻唤醒（触摸、菜单、改设置、喂食、说话、解锁…）。 */
    fun noteInteraction(nowMs: Long) {
        if (nowMs.isFiniteMs()) lastInteractionMs = nowMs
        suspended = false
        reason = "none"
    }

    /** 解锁/回到前台：与 [noteInteraction] 同义，单独留个名字让调用点自解释。 */
    fun resumeOnUnlock(nowMs: Long) = noteInteraction(nowMs)

    /**
     * 每帧调用一次，返回**这一帧要不要挂起**。
     *
     * @param nowMs 墙钟毫秒
     * @param still 所有会动的东西都静止了（没有 MOVE/THROWN/DRAG、没有白饭在飞、菜单没开）
     * @param screenOff 屏幕是否不亮（`powerState == THROTTLED`）。**亮屏时永不自动挂起**。
     */
    fun tick(nowMs: Long, still: Boolean, screenOff: Boolean): Boolean {
        if (suspended) return true
        if (!screenOff) {
            // 亮屏：无论静止多久都不挂 —— 待机动画还得播（dsh113 用户纠偏）。
            if (still) lastInteractionMs = if (nowMs.isFiniteMs()) nowMs else lastInteractionMs
            return false
        }
        if (!nowMs.isFiniteMs()) return false
        if (!still) {
            lastInteractionMs = nowMs
            return false
        }
        // 兜底：SCREEN_OFF 广播被吞时，灭屏 + 静止满 10 秒也补挂（只在灭屏路径上）。
        if (nowMs - lastInteractionMs >= idleMs) {
            suspended = true
            reason = "stale"
            return true
        }
        return false
    }

    /** 挂起期间的出帧率：1fps 足够维持回调链 + 每秒自检一次唤醒条件。 */
    fun frameRateWhileSuspended(): Double = 1.0

    /** dump 用的短标签：挂起时给原因，否则 `none`。 */
    fun label(): String = if (suspended) "suspended:$reason" else "none"

    private fun Long.isFiniteMs(): Boolean = this > 0L
}