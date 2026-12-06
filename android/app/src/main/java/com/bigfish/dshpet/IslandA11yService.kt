package com.bigfish.dshpet

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.bigfish.dshpet.lifecycle.WatchDecision
import com.bigfish.dshpet.lifecycle.WatchOutcome
import com.bigfish.dshpet.lifecycle.WatchSignal

/**
 * 灵动岛专用的常驻无障碍服务。
 *
 * ## 它为什么存在（唯一职责）
 *
 * **提供一个能创建"状态栏之上"窗口的 `WindowManager`。** 就这一件事。
 *
 * 2026-11-20 三组对照实测（`dumpsys window windows`，同一段代码只改"用谁的 WindowManager 创建"）：
 *
 * | 创建者 | `mAttrs` 的 `ty=` | 实际窗口令牌 | z 序 | 结果 |
 * |---|---|---|---|---|
 * | **本服务** | `APPLICATION_OVERLAY`(2038) | **`WindowToken{type=2032}`** | StatusBar **之上** | 盖住状态栏 + 触摸可用 |
 * | 应用自身 | `APPLICATION_OVERLAY`(2038) | `WindowToken{type=2038}` | StatusBar 之下 | 被压住 + 点不到 |
 *
 * 也就是说：**`LayoutParams.type` 写什么都不重要，窗口挂在哪个令牌上才重要**，
 * 而令牌由"创建它的 `WindowManager` 来自谁"决定。所以这个服务不需要任何自动化能力，
 * 只需要**被用户开启**，好让我们能借到它那份 `WindowManager`。
 *
 * ## 最小权限（别再加）
 *
 * `accessibility_service_config.xml` 里只有四项，且 `canRetrieveWindowContent="false"`：
 *
 * - **不加** `typeAllMask` —— 我们不监听任何全局事件；
 * - **不加** `canPerformGestures` —— 我们不代用户点击/滑动；
 * - **不加** `flagRequestFilterKeyEvents` —— 我们不读按键；
 * - **不加** `canTakeScreenshot` / `canRetrieveWindowContent` —— 我们不读屏幕内容。
 *
 * **多要一项，用户在系统设置里看到权限说明就会不敢开**，而这个服务一旦被用户怀疑，
 * 整个"嵌入状态栏"的方案就没人愿意用了。这条是刻意的，不是漏配。
 *
 * ## 没有它也能用
 *
 * 用户没开无障碍时，[PetOverlayService.islandWindows] 退回应用自己的 `WindowManager`，
 * 岛变成"贴在状态栏下沿露 8dp"的旧形态，**位置/尺寸/点击行为与历史版本逐位一致**
 * （契约钉在 `IslandGeometryTest` 里）。所以「不开」是一个**正常可用的降级态**，不是故障。
 */
class IslandA11yService : AccessibilityService() {

    /**
     * 200：「第一次看到中性包（非被监视、非瞬态、非输入法）」的时刻（`elapsedRealtime()`）。
     *
     * 为什么不是"上一次翻转的时刻"（第一版的错）：那样迟滞只在"距上次翻转不足 250ms"时
     * 才生效，用户在被监视应用里待 5 分钟再回桌面会**立刻**恢复 —— 要的"晚 0.25s"根本没发生。
     * 时间闸门必须是"中性状态自己累积满 250ms"，见 `WatchDecision` 的类注释。
     */
    private var neutralSinceMs: Long? = null

    /**
     * 200：中性状态满 250ms 的**复核定时器**（只有一个，别排多个）。
     *
     * 为什么必须有它（第一版缺的就是这个）：迟滞靠"再来一个事件"跨过的话，
     * 闪进被监视应用 → 250ms 内返回桌面 → 桌面事件被判 UNCHANGED → **再也不会有事件来复核**
     * ⇒ 宠物永久卡在隐藏态，用户停在桌面不动就一直看不见它，且没有任何提示。
     *
     * 判据原话：「这个事件没到达时会发生什么？」——第一版答案是"什么都没发生"，
     * 那就必须配一条延时复核。
     */
    private val recheckRunnable = Runnable { onNeutralRecheck() }

    /** 主线程 handler（无障碍事件本来就投递到主线程；此 handler 只用于延时复核）。 */
    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // 证据卫生：进入即打，不依赖任何回调顺序。排查"没嵌入"时先看这一行在不在。
        Log.w(TAG, "island-a11y enter pkg=$packageName svcId=${serviceInfo?.id}")
        // 诊断：把"服务连上了"落进可导出的日志（系统关掉无障碍时，连这一行也会中断）。
        com.bigfish.dshpet.diag.Diag.start(this)
        com.bigfish.dshpet.diag.Diag.log("a11y.life", "connected svcId=${serviceInfo?.id}")
    }

    /**
     * 200 起：**这里确实要消费事件了** —— 前台应用感知（用户筛的应用在前台时隐藏桌宠）。
     *
     * 之前的「别在这里加逻辑」那条边界没有作废，只是范围变了：**允许**做的只有
     * 「拿包名 → 判是否命中 → 翻转时发一条命令」，**不允许**做的还是原来那些
     * （读窗口内容、PackageManager 查询、文件/SharedPreferences 读写、长字符串拼接）。
     *
     * 为什么必须守住这条线：`notificationTimeout=100` 意味着回调频率跟"窗口变化"同量级，
     * 一次 `PackageManager` 调用就是一次 IPC，放在这里等于给系统装了个热路径上的慢调用；
     * 而权限说明里写着「不读取屏幕内容」，一旦开始查应用信息，用户侧就从"给个开关"
     * 变成"授权一个监视器"（`island_a11y_config.xml` 顶部那段的最小权限口径）。
     *
     * 事件进来只做四件事：取包名 → 纯函数判定（`WatchDecision`）→ 原子写 → 翻转时发命令。
     * 真正的窗口变更**不在这里**：这里绝不碰 `setSurfaceHidden`/`applyInAppHidden`，
     * 只发 `WATCHED_FOREGROUND` 让服务去合成唯一最终态。
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        // 诊断期留下的观察（Diag.ENABLED=false 时是空调用；参数拼接仍在，别在这条热路径上
        // 再加字符串工作 —— 要计数就用 Diag.count）。
        com.bigfish.dshpet.diag.Diag.count("a11y.event")
        com.bigfish.dshpet.diag.Diag.log(
            "a11y.event",
            "type=${AccessibilityEvent.eventTypeToString(e.eventType)} pkg=${e.packageName} cls=${e.className}",
        )
        consumeForWatchApps(e)
    }

    /**
     * 200：把事件喂给「前台应用感知」的唯一入口（纯判断，无 IO、无 PackageManager）。
     *
     * 只在**状态真的翻转**时才发命令：多数窗口变化都发生在同一个应用内部
     * （每次弹窗、每次页面切换都会来一条），每条都发一次 `startService` 就是给系统
     * 做无意义的 binder 往返。
     */
    private fun consumeForWatchApps(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        // 任何新事件都先撤掉旧的复核：下面会按本次判定结果决定要不要重排。
        // 不撤就会排多个定时器，最后一个到点时才生效（延迟会被越拖越长）。
        handler.removeCallbacks(recheckRunnable)
        val watched = PetRuntime.watchedApps.get()
        if (watched.isEmpty()) {
            neutralSinceMs = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        val previous = PetRuntime.watchedForeground.get()
        val outcome = WatchDecision.decide(
            pkg = e.packageName?.toString(),
            watched = watched,
            previous = previous,
            nowMs = now,
            neutralSinceMs = neutralSinceMs,
        )
        applyOutcome(outcome, now)
    }

    /**
     * 200：把一次判定落地 —— 存起点、排/撤复核、翻转时发命令。
     *
     * 事件路径与定时器路径**共用这一个出口**，否则两条路各写一半，必然漂移
     * （第一版就是"只有事件路径"，定时器那条根本没写过）。
     */
    private fun applyOutcome(outcome: WatchOutcome, now: Long) {
        neutralSinceMs = outcome.neutralSinceMs
        // 复核只排一个：先撤后排（同一个 Runnable 实例，撤掉即最新）。
        handler.removeCallbacks(recheckRunnable)
        val at = outcome.recheckAtMs
        if (at != null) handler.postDelayed(recheckRunnable, (at - now).coerceAtLeast(0L))
        if (outcome.signal == WatchSignal.UNCHANGED) return
        val next = outcome.signal == WatchSignal.HIT
        if (next == PetRuntime.watchedForeground.get()) return
        PetRuntime.watchedForeground.set(next)
        // 状态真源已在进程内；命令只是叫醒服务重算（服务没跑时它自己会 stopSelf）。
        PetOverlayService.command(
            this,
            PetOverlayService.WATCHED_FOREGROUND,
            watchedForeground = next,
        )
    }

    /**
     * 200：中性状态满 250ms 的复核（定时器到点，**此刻可能一个事件都没来**）。
     *
     * 只重跑纯判定 + 发命令：仍然不碰窗口、不读设置、不查系统。
     */
    private fun onNeutralRecheck() {
        val watched = PetRuntime.watchedApps.get()
        if (watched.isEmpty()) {
            neutralSinceMs = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        val outcome = WatchDecision.recheck(
            previous = PetRuntime.watchedForeground.get(),
            nowMs = now,
            neutralSinceMs = neutralSinceMs,
        )
        applyOutcome(outcome, now)
    }

    override fun onInterrupt() {
        com.bigfish.dshpet.diag.Diag.log("a11y.life", "interrupt")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // 用户关掉开关时走到这里。必须清掉，否则 UI 会一直显示"已开启"，
        // 而 `islandWindows()` 拿着一份已经失效的 WindowManager 去 addView（会抛异常）。
        if (instance === this) instance = null
        // 200：无障碍没了 ⇒ 立刻放弃"第三方在前台"这个状态。
        // 宁可多显示宠物，也不可让它永久藏在屏幕外（用户看不到任何提示，只会以为坏了）。
        clearWatchedForeground("unbind")
        Log.w(TAG, "island-a11y unbind")
        com.bigfish.dshpet.diag.Diag.log("a11y.life", "unbind")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        clearWatchedForeground("destroy")
        Log.w(TAG, "island-a11y destroy")
        com.bigfish.dshpet.diag.Diag.log("a11y.life", "destroy")
        super.onDestroy()
    }

    /**
     * 200：把「第三方在前台」清零（无障碍被关/被杀/服务销毁）。
     *
     * 为什么还要**发命令**而不是只改进程内状态：服务侧的 `applyInAppHidden()` 是幂等的
     * 状态合成器，它不会自己轮询这个字段；只改字段等于让宠物一直藏着，直到下一条命令。
     */
    private fun clearWatchedForeground(why: String) {
        // 200：定时器必须先撤 —— 服务没了/开关关了，它到点还会跑一次并改状态。
        handler.removeCallbacks(recheckRunnable)
        neutralSinceMs = null
        if (!PetRuntime.watchedForeground.getAndSet(false)) return
        Log.w(TAG, "watch-apps cleared ($why)")
        runCatching {
            PetOverlayService.command(this, PetOverlayService.WATCHED_FOREGROUND,
                watchedForeground = false)
        }
    }

    /**
     * 给同进程的岛用。这份 `WindowManager` 创建的窗口会挂到无障碍令牌（`type=2032`）上，
     * 因而能排在状态栏之上、并且收得到那条区域里的触摸。
     */
    val a11yWindowManager: WindowManager
        get() = getSystemService(WINDOW_SERVICE) as WindowManager

    companion object {
        const val TAG = "ISLAND-A11Y"

        /**
         * 已连上的实例。**`null` 不等于"用户没开"** —— 也可能是"开了但系统还没绑上"。
         * UI 要三种状态分开显示，判据见 [AccessibilityStatus]。
         */
        @Volatile
        var instance: IslandA11yService? = null
            private set
    }
}
