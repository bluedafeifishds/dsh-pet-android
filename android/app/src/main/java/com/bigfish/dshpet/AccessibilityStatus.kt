package com.bigfish.dshpet

/**
 * 无障碍服务的**三态**判定。
 *
 * ## 为什么必须分三种
 *
 * 探针那轮栽过一次：`instance == null` 就当成"用户没开"，结果**分不清两种情况** ——
 * 用户明明在系统设置里打开了开关，但系统还没把服务绑上来（重装、被系统回收、
 * `am force-stop` 之后都会这样），日志里只有一行 `svc=NULL`，谁也判断不了该让用户做什么。
 *
 * | 状态 | 用户该做什么 |
 * |---|---|
 * | [State.BOUND] | 什么都不用做，岛已经嵌进状态栏 |
 * | [State.ENABLED_NOT_BOUND] | **别让他重开开关** —— 引导他回桌面/重进应用等系统重新绑，或重启应用 |
 * | [State.OFF] | 引导他去系统无障碍页打开开关 |
 *
 * 判据是纯字符串比对，所以抽出来能直接 JVM 单测（不依赖 `Settings.Secure`）。
 */
internal object AccessibilityStatus {

    enum class State {
        /** 服务已连上，`instance != null`。 */
        BOUND,

        /** 开关是开的，但服务还没绑上 —— 系统延迟或绑定被回收。 */
        ENABLED_NOT_BOUND,

        /** 开关是关的（或从没开过）。 */
        OFF,
    }

    /**
     * @param bound 是否已拿到活的服务实例
     * @param enabledServicesCsv `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` 的原始值，
     *   形如 `com.a/com.a.Svc:com.bigfish.dshpet/com.bigfish.dshpet.IslandA11yService`，
     *   以 `:` 分隔。未开时为 `null` 或空串。
     * @param component 我们的组件名，**必须是 `包名/完整类名` 的形式**（系统就是这么存的）。
     *
     * ## ⚠️ 一条未在真机验证过的风险（dsh252）
     *
     * 判定要求 CSV 里逐项**精确等于** `包名/完整类名`。AOSP 的
     * `ComponentName.flattenToString()` 就长这样，但**若某些 ROM 存成缩写形式**
     * （如 `com.bigfish.dshpet/.IslandA11yService`），这里会永远判 [State.OFF] ——
     * 表现是「系统里明明开着、应用里一直显示未开启」。
     * **排查入口**：`adb shell settings get secure enabled_accessibility_services`，
     * 先看 CSV 的实际写法，再决定要不要放宽匹配（放宽前必须保留"前缀相同的别的服务不算"这条）。
     */
    fun of(bound: Boolean, enabledServicesCsv: String?, component: String): State {
        if (bound) return State.BOUND
        if (enabledServicesCsv.isNullOrBlank()) return State.OFF
        // 用 ':' 精确切分后逐项比对，**不要用 contains** ——
        // `.../IslandA11yServicePro` 这种前缀相同的另一个服务会把 contains 骗过去。
        val hit = enabledServicesCsv
            .split(':')
            .any { it.trim().equals(component, ignoreCase = true) }
        return if (hit) State.ENABLED_NOT_BOUND else State.OFF
    }

    /** 本应用无障碍服务的组件名（系统 `Enabled services` 里的写法）。 */
    fun component(packageName: String): String = "$packageName/$packageName.IslandA11yService"

    /**
     * 这个状态还要不要继续自动重查（dsh252）。
     *
     * **两个"没连上"的状态都要重查**，不只是 [State.ENABLED_NOT_BOUND]：
     * 从系统设置里授权完返回时，`ENABLED_ACCESSIBILITY_SERVICES` 有时还是旧值（系统写入有延迟），
     * 此时读出来是 [State.OFF] —— 如果只轮询 ENABLED_NOT_BOUND，页面会一直停在「未开启」，
     * 用户明明已经开了（用户 2026-11-28 报的就是这个）。
     *
     * [State.BOUND] 不用重查：它已经是终态。
     */
    fun shouldPoll(state: State): Boolean = state != State.BOUND
}
