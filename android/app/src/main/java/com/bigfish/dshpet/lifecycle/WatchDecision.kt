package com.bigfish.dshpet.lifecycle

/**
 * 一次观测该对"宠物可不可见"做什么。
 *
 * - [HIT]：看到的前台应用在用户勾选集合里 ⇒ **立刻藏**（不看时间）。
 * - [MISS]：已在藏、且中性状态（非被监视/非瞬态/非输入法）已持续 [WatchDecision.MISS_DELAY_MS]
 *   ⇒ 恢复显示。**只有"中性持续够久"才给**，不是"距离上次翻转多久"。
 * - [UNCHANGED]：什么都不做。注意它**可能带着** [WatchOutcome.recheckAtMs] ——
 *   那表示"现在别动，但到点必须再来判一次"（没有这条就是"宠物永久卡在隐藏态"）。
 */
enum class WatchSignal { HIT, MISS, UNCHANGED }

/**
 * 一次判定的结果。
 *
 * 200 第一版只返回 [WatchSignal]，它**丢了两个必要信息**，于是留了一条真 bug：
 * 迟滞的时间闸门只能靠"再来一个事件"跨过，而事件可能再也不来
 * （闪进被监视应用 → 250ms 内返回桌面 → 桌面事件被判 UNCHANGED 且没人复核
 *  ⇒ 宠物**永久卡在隐藏态**，用户停在桌面不动就一直看不见它）。
 *
 * 所以除了信号，还要带回两样东西：
 *
 * @property signal 该怎么办（见 [WatchSignal]）。
 * @property recheckAtMs 调用方**应该在什么时候再判一次**（`elapsedRealtime()` 语义）；
 *   `null` = 不需要复核。非 `null` 时调用方必须排一个定时器并**只排一个**
 *   （新事件/命中/解绑都要把旧的撤掉）。
 * @property neutralSinceMs "第一次看到中性包"的时刻 —— 调用方要**原样存下来**，
 *   下次判定时传回来。`null` = 当前不是中性观察（命中了、瞬态、或本来就没藏）。
 */
data class WatchOutcome(
    val signal: WatchSignal,
    val recheckAtMs: Long?,
    val neutralSinceMs: Long?,
)

/**
 * 200：前台应用感知的**纯判定**（零 Android 依赖，可直接 JVM 单测）。
 *
 * 输入只有事件包名、用户勾选的集合、当前是否已隐藏、单调时钟，以及**中性观察起点**；
 * 输出是 [WatchOutcome]（信号 + 复核时刻 + 新的中性起点）。
 *
 * ## 规则（顺序即优先级，改顺序会改行为）
 *
 * 1. 包名未知（`null`/空白）⇒ 不猜，[WatchSignal.UNCHANGED]；
 * 2. 瞬态系统界面（[TRANSIENT_PACKAGES]）⇒ [WatchSignal.UNCHANGED]；
 * 3. 命中被监视集合 ⇒ [WatchSignal.HIT]，**立即**，不看时间；
 * 4. 输入法（包名含 `inputmethod`）⇒ [WatchSignal.UNCHANGED]；
 * 5. 未命中且本来没藏 ⇒ [WatchSignal.UNCHANGED]（没有"取消"可做）；
 * 6. 未命中且正在藏 ⇒ **中性持续 250ms** 才 [WatchSignal.MISS]：
 *    - 第一次看到中性包 ⇒ `UNCHANGED` + `recheckAtMs = now + 250`（并记下起点）；
 *    - 起点 + 250 还没到 ⇒ `UNCHANGED` + `recheckAtMs = 起点 + 250`；
 *    - 到了 ⇒ `MISS`。
 *
 * ## ⚠️ 判据是"中性**已持续**多久"，不是"距上次翻转多久"
 *
 * 第一版记的是"上一次真正翻转的时刻"，于是：
 * - 在被监视应用里待 5 分钟再回桌面 ⇒ `now - lastFlip` = 300 秒 ⇒ **立刻恢复**，
 *   用户要的"回桌面晚 0.25s"根本没发生（迟滞只在距上次翻转不足 250ms 时生效，几乎永不生效）；
 * - 而闪进闪出那次翻转后又没有任何定时器 ⇒ 宠物永久留在隐藏态。
 *
 * 换成 [WatchOutcome.neutralSinceMs] 之后语义才对得上：**中性状态自己累积满 250ms**
 * 才允许恢复，与"上一次翻转是多久以前"无关。
 */
object WatchDecision {

    /** 恢复显示前要求"稳定在中性状态"的时长。用户原话：「回桌面晚 0.25s＝像加载」。 */
    const val MISS_DELAY_MS = 250L

    /**
     * 一闪而过的系统界面：它们会**短暂顶到前台**，但用户并没有离开正在用的应用。
     * 把这些当成"切走了"就是那个"闪一下像 bug"的来源，所以直接当没看见。
     *
     * - `com.android.systemui`：状态栏/通知栏/最近任务/音量条，最典型的瞬态；
     * - `com.android.permissioncontroller` / `com.google.android.permissioncontroller`：
     *   运行时的权限弹窗盖在当前应用之上；
     * - `android`：框架自身的对话框（ANR、崩溃、系统级确认框）用的包名。
     *
     * **故意不放**的两个：
     * - 桌面（`com.android.launcher*` 等）：桌面是"用户真的切走了"的合法信号，
     *   忽略它等于让桌宠永远不该回来；
     * - 输入法：包名无法穷举（而且每台机器不一样），改由 [decide] 里的包名子串规则处理。
     */
    val TRANSIENT_PACKAGES: Set<String> = setOf(
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "android",
    )

    /**
     * 收到一个窗口事件时怎么判。
     *
     * @param pkg 这一次看到的前台包名（可为 `null`）
     * @param watched 用户勾选的应用包名
     * @param previous 桌宠**现在**是否已经被藏起来了
     * @param nowMs 当前单调时钟毫秒（`SystemClock.elapsedRealtime()`）
     * @param neutralSinceMs 上一次判定返回的 [WatchOutcome.neutralSinceMs]（还没有就传 `null`）
     */
    fun decide(
        pkg: String?,
        watched: Set<String>,
        previous: Boolean,
        nowMs: Long,
        neutralSinceMs: Long?,
    ): WatchOutcome {
        // 1) 包名未知：不猜。空白也算未知（trim 只为不让前后空格变成"一个陌生包名"）。
        val name = pkg?.trim()
        if (name.isNullOrEmpty()) return neutralEnd()

        // 2) 一闪而过的系统界面：用户没有离开正在用的应用。
        if (name in TRANSIENT_PACKAGES) return neutralEnd()

        // 3) 命中：立即藏。**不**受时间影响（切到被监视应用必须马上消失）。
        if (name in watched) return WatchOutcome(WatchSignal.HIT, null, null)

        // 4) 输入法：包名无法穷举，用子串判（className 不可靠，见类注释）。
        if (name.contains("inputmethod", ignoreCase = true) ||
            name.endsWith(".inputmethod.", ignoreCase = true)
        ) {
            return neutralEnd()
        }

        // 5) 本来就没藏：没有"取消"这件事可做。
        if (!previous) return neutralEnd()

        // 6) 中性持续够久才允许恢复。
        return neutralProgress(nowMs, neutralSinceMs)
    }

    /**
     * 定时器到点时怎么判（**没有任何新事件**时也要能走完这一步）。
     *
     * 这是第一版缺的那块：迟滞是一个时间闸门，就不能只靠"再来一个事件"去跨过它。
     * 到点后仍未命中 ⇒ [WatchSignal.MISS]；起点丢了 ⇒ 什么都不做（等下一个事件重新记）。
     */
    fun recheck(previous: Boolean, nowMs: Long, neutralSinceMs: Long?): WatchOutcome {
        if (!previous || neutralSinceMs == null) return neutralEnd()
        return neutralProgress(nowMs, neutralSinceMs)
    }

    /** 中性观察结束（命中了/瞬态/不知道包名/本来没藏）：信号不变，但起点与复核都清空。 */
    private fun neutralEnd(): WatchOutcome = WatchOutcome(WatchSignal.UNCHANGED, null, null)

    private fun neutralProgress(nowMs: Long, neutralSinceMs: Long?): WatchOutcome {
        if (neutralSinceMs == null) {
            // 第一次看到中性包：先不动，250ms 后再看。
            return WatchOutcome(
                signal = WatchSignal.UNCHANGED,
                recheckAtMs = nowMs + MISS_DELAY_MS,
                neutralSinceMs = nowMs,
            )
        }
        val deadline = neutralSinceMs + MISS_DELAY_MS
        return if (nowMs >= deadline) {
            WatchOutcome(WatchSignal.MISS, null, null)
        } else {
            // 还没到点：复核时刻必须**对齐同一个 deadline**，不许每次事件都往后推
            // （往后推就等于"只要一直在切窗口，宠物永远不回来"）。
            WatchOutcome(WatchSignal.UNCHANGED, deadline, neutralSinceMs)
        }
    }
}
