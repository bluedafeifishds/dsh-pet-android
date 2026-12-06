package com.bigfish.dshpet.lifecycle

/**
 * 屏幕电源策略（P4 阶段 4）。
 *
 * ## 用户定案（2026-10-31）
 * ①`SCREEN_OFF` **不停帧**，降到 **1fps**：
 *   「纯停帧会导致 Choreographer 链断开，解锁时重新建链的耗时和风险极高。
 *     降频到 1fps 既能把耗电降到几乎为 0，又能保持链路存活。」
 * ②**降频时必须同步冻结物理积分**：
 *   「防止桌宠在锁屏期间因为时间戳跳跃而飞出去。」
 *
 * 第②条是关键——它不是"顺便优化"，是正确性：`advance(dt)` 的 dt 来自真实时间差，
 * 锁屏 20 分钟再解锁，第一帧的 dt 可能是 1200000ms。项目里 `advance` 已经用
 * `min(seconds, .05)` 夹住了，但**物理冻结**仍然需要在锁屏期间整段跳过，
 * 否则 1fps 下每帧 dt 都是 1 秒（被夹到 0.05 = 实际慢了 20 倍），
 * 宠物会以 1/20 速度诡异地飘。
 *
 * 纯逻辑，零 Android 依赖，可直接单测。
 */
object ScreenPowerPolicy {

    /** 锁屏期间的帧率。 */
    const val LOCKED_FPS = 1

    /** 正常态回退值（真实值由 `display.refreshRate` 提供，这里只做兜底）。 */
    const val DEFAULT_FPS = 60

    /** 电源态。 */
    enum class PowerState {
        /** 屏幕亮着、已解锁：正常帧率 + 正常物理。 */
        INTERACTIVE,

        /** 屏幕灭或锁屏中：1fps + **冻结物理**。 */
        THROTTLED,
    }

    /**
     * 帧间隔（毫秒）。1fps 时是 1000ms。
     *
     * 注意不能返回 `Long.MAX_VALUE`（"永不调度"）：那等于停帧，会把
     * Choreographer 链断开——这正是用户否决的方案。
     */
    fun frameIntervalMs(state: PowerState, normalFps: Int): Long {
        val fps = when (state) {
            PowerState.INTERACTIVE -> normalFps.takeIf { it in 1..500 } ?: DEFAULT_FPS
            PowerState.THROTTLED -> LOCKED_FPS
        }
        return (1000L / fps).coerceAtLeast(1L)
    }

    /**
     * 本帧是否应该推进物理积分。
     *
     * 锁屏期间恒 false —— 这就是"冻结物理"的落点。动画时间可以继续走
     * （用户看到的是"它在墙上静止呼吸"），但**坐标绝不能动**。
     */
    fun shouldStepPhysics(state: PowerState): Boolean = state == PowerState.INTERACTIVE

    /**
     * 传入 `advance()` 的 dt 秒数。
     *
     * 锁屏态返回 0：既冻物理，又避免时间戳跳跃把宠物甩飞。
     * 交互态原样返回（`PetEngine.advance` 内部还有 `min(seconds, .05)` 兜底）。
     */
    fun physicsDelta(state: PowerState, rawSeconds: Double): Double =
        if (shouldStepPhysics(state) && rawSeconds.isFinite() && rawSeconds > 0) rawSeconds else 0.0

    /**
     * 解锁后 `engine.paused` 应该是什么。
     *
     * 只取决于用户是否**显式**暂停过 —— 锁屏期间的临时暂停绝不能带回解锁后。
     * 这是真机 bug 的语义落点：解锁瞬间 `KeyguardManager.isKeyguardLocked` 可能
     * 还滞后为 true，若照 `!interactive()` 算就会把 paused 卡死在 true，
     * 而之后再没有广播来纠正（用户只能手动点「暂停/继续」救活）。
     */
    fun enginePausedAfterUnlock(userPaused: Boolean): Boolean = userPaused

    /**
     * 当前是否必须冻结桌宠（dsh113 补刀规则）。
     *
     * 用户 2026-11-07 原话：「熄屏后确实不会再出现扰民现象，但是在**锁屏状态下**会出现碎碎念现象，
     * 而桌宠目前是没有在锁屏状态下显示的，这个需要你修改一下，让他在锁屏状态下也是保持冻结的，
     * 在锁屏状态解锁后才会同步解冻桌宠，不然感觉很诡异。」
     *
     * 判据只有两条，**与"多久没交互"无关**（空闲计时会误杀待机动作）：
     * - 屏幕不亮 → 冻（`interactive == false`）；
     * - 屏幕亮着但还在锁屏界面 → 也冻（`keyguardLocked == true`）。
     */
    fun shouldFreeze(interactive: Boolean, keyguardLocked: Boolean): Boolean =
        !interactive || keyguardLocked

    /**
     * dump 用的冻结原因：按优先级给"最具体"的那个。
     */
    fun freezeReason(interactive: Boolean, keyguardLocked: Boolean): String = when {
        !interactive -> "screenOff"
        keyguardLocked -> "keyguard"
        else -> "none"
    }

    /** dump 用的短标签。 */
    fun label(state: PowerState): String = when (state) {
        PowerState.INTERACTIVE -> "on"
        PowerState.THROTTLED -> "1fps"
    }
}