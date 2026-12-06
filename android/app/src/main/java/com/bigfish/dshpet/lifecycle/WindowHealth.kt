package com.bigfish.dshpet.lifecycle

/**
 * 窗口健康快照（P4 阶段 4，`Phase4-Architecture-Design.md` §4）。
 *
 * ## 为什么要这么多种字段
 * "幽灵化"在用户眼里都是"桌宠不见了/点不动"，但**根因六种、修复级别四档**。
 * 盲目 remount 会把"偶尔幽灵化"变成"每次唤醒都闪一下"（§4.1 原话），
 * 所以必须先把症状拆成可判定的字段，再决定修到哪一档。
 *
 * ## 判定顺序就是修复优先级
 * 见 [verdict]。顺序错会做无用功：窗口都没 attach 了还去 invalidate，
 * 或 insets 没生效却先重装 insets（其实是窗口被系统拆了）。
 *
 * 本类是**纯数据 + 纯判定**，零 Android 依赖，可直接 JVM 单测。
 */
data class WindowHealth(
    /** `View.isAttachedToWindow`。false 几乎只有"系统 removeView"这一种原因。 */
    val viewAttached: Boolean = true,
    /** `view.parent != null`。与上一个分开：attach 了但 parent 被换掉（重挂载中途）也会出现。 */
    val parentPresent: Boolean = true,
    /** `params.token != null && token.isBinderAlive`。窗口令牌死了 = 系统已经把这个窗口判死。 */
    val tokenAlive: Boolean = true,
    /** `visibility == VISIBLE && alpha >= 0.01`。alpha 过低会让窗口被判"不可见"而穿透。 */
    val visible: Boolean = true,
    /** `(flags and FLAG_NOT_TOUCHABLE) == 0`。 */
    val touchable: Boolean = true,
    /** TouchInsets 是否被报告为已安装。 */
    val insetsInstalled: Boolean = true,
    /**
     * 系统回调 `OnComputeInternalInsets` 的累计次数。**恒 0 = 装了但没生效**。
     *
     * 默认值是 1 而不是 0：这个 data class 的初值代表"乐观假设健康"，
     * 真实值由 `WindowHealthProbe` 采集覆盖。若默认 0，任何只关心单个字段的
     * 构造（尤其是测试）都会被误判成 INSETS_MISSING。
     */
    val insetsCb: Long = 1L,
    /** 两次采样之间 `PetRuntime.draws` 的增量。 */
    val drawDelta: Long = 0L,
    /** 距上次观察到 draws 增长的毫秒数。 */
    val frozenMs: Long = 0L,
) {
    /** 健康结论。枚举顺序即 §4.1 的修复优先级。 */
    enum class Verdict {
        OK,
        /** 窗口被系统移除 / 令牌失效 → **必须重挂载**（L4）。 */
        DETACHED,
        /** Surface 已死 → **必须重挂载**（L4）。 */
        SURFACE_DEAD,
        /** 看不见（alpha/visibility 未复位）→ L2 复位属性。 */
        INVISIBLE,
        /** 点不动（FLAG_NOT_TOUCHABLE 未清）→ L2。 */
        UNTOUCHABLE,
        /** 点位错（contentInsets 未恢复）→ L3 重装 insets。 */
        INSETS_MISSING,
        /** 画面冻结（Choreographer 链断）→ L1 invalidate。 */
        FROZEN,
    }

    /**
     * 按 §4.1 的优先级给出结论。
     *
     * @param freezeThresholdMs 多久没有 draws 增长才算冻结。给 1500ms 是因为
     *   宠物静止时一帧的内容可能完全没变，但 `draws` 仍会随帧推进增长；
     *   真正断链时它才是完全不动。阈值太低会把"卡了一帧"误判成断链。
     * @param hiddenByDesign 这次"看不见"是不是**我们自己**造成的（唯一来源：
     *   宠物收进灵动岛时 `enterIsland()` 把 view 设成 `GONE`）。
     *
     *   **为什么必须是入参而不是字段**（UB-40 真机 bug 的教训）：原先
     *   `visible == false` 一律判 [Verdict.INVISIBLE]，于是自愈系统把
     *   「宠物在岛里（故意的）」当成「窗口坏了」，`restoreWindow()` 把
     *   `visibility` 改回 VISIBLE —— 用户看到"宠物从岛里被踢出来"。
     *   修的时候**不许**在 [WindowHealth] 里再加一个 `intentionallyHidden` 字段：
     *   那个 bug 的根因就是"同一个事实两套表达、没人负责同步"，
     *   再加一份状态就是把坑换个位置。真源只有服务里的 `islandPetId`，
     *   probe 读它、传进来即可。
     *
     *   ⚠️ 只跳过 [Verdict.INVISIBLE] 这一种判决：`DETACHED`（parent 为 null /
     *   token 死了）是**系统**造成的，哪怕宠物在岛里也必须照常修。
     *   ⚠️ 它也不许连带吞掉 `UNTOUCHABLE` / `INSETS_MISSING` / `FROZEN`。
     *
     * @param inAppHidden 「应用内隐藏」（196）此刻是否生效 —— 服务里的 `inAppHidden`
     *   原样传进来，同样是入参、同样**不在本类里存一份**（理由同上）。
     *
     *   **200 补充**：这个入参从 200 起表示「**由我们自己**把宠物藏起来了」，原因有两种 ——
     *   ①应用内隐藏（196，我们自己的应用在前台）②前台应用感知（200，用户筛的第三方应用在前台）。
     *   两种原因产生的窗口形状完全相同（`GONE` + `FLAG_NOT_TOUCHABLE`），所以**不需要**
     *   为第二条新增入参、也不要在本类里判断"是谁让我藏的"。服务侧仍然只传一个布尔。
     *
     *   这是**第二种**自造隐藏，形状与岛不同：岛只把 view 设成 `GONE`、flags 不动；
     *   应用内隐藏是「`GONE` **且** 加 `FLAG_NOT_TOUCHABLE`」（196 的设计：
     *   连"看不见但点得到"都不允许）。所以只豁免 `INVISIBLE` 是不够的：
     *   它同时产生两个症状 —— `!visible`（**先命中**，判定顺序里 `INVISIBLE` 在
     *   `UNTOUCHABLE` 之前）与 `!touchable`（就算 visibility 正常也会命中）。
     *   只传 `hiddenByDesign` 时第一命中就判 `INVISIBLE` →
     *   [SelfHealPolicy] 给 `L2_RESTORE` → `restoreWindow()` 把宠物放回应用界面
     *   **并清掉 `FLAG_NOT_TOUCHABLE`**，而 `applyInAppHidden()` 的幂等短路
     *   让这次会话不再纠正它。真机现场：「在应用里调设置 → 手机自动锁屏 →
     *   解锁回来宠物又挡在按钮上」。两项必须由**同一个**意图一起豁免。
     *
     *   ⚠️ 它只解释**同时看不见**的那一份"点不到"（`inAppHidden && !visible`）。
     *   窗口明明可见却点不到，不可能是"藏起来"造成的，仍必须判 `UNTOUCHABLE`。
     *   ⚠️ 与 `hiddenByDesign` 同一条红线：**`DETACHED` 永远不豁免**
     *   （系统把窗口拆了是真故障，不能因为"我故意藏了"就放过，否则 L4 永远不触发）；
     *   `INSETS_MISSING` / `FROZEN` 也照旧上报。
     *
     * **顺序即优先级，别调**：`DETACHED` 永远排第一，豁免排在它后面。
     */
    fun verdict(
        freezeThresholdMs: Long = DEFAULT_FREEZE_MS,
        hiddenByDesign: Boolean = false,
        inAppHidden: Boolean = false,
    ): Verdict {
        // 应用内隐藏能解释的范围 = **既看不见、又点不到**。两项是它一起设的，
        // 拆开算就会出现"只解释一半"的判决（可见却点不到 ⇒ 仍要修）。
        val hiddenForApp = inAppHidden && !visible
        return when {
            !viewAttached || !parentPresent || !tokenAlive -> Verdict.DETACHED
            !visible && !hiddenByDesign && !hiddenForApp -> Verdict.INVISIBLE
            !touchable && !hiddenForApp -> Verdict.UNTOUCHABLE
            !insetsInstalled -> Verdict.INSETS_MISSING
            // insetsCb 恒 0 说明 listener 挂着却从没被系统问过 —— 等于没装（§4.7 最容易漏的点）
            insetsCb == 0L -> Verdict.INSETS_MISSING
            frozenMs >= freezeThresholdMs -> Verdict.FROZEN
            else -> Verdict.OK
        }
    }

    val healthy: Boolean get() = verdict() == Verdict.OK

    /** 是否属于"必须重挂载"的那两类（§4.1 只有 2 种）。 */
    val needsRemount: Boolean
        get() = verdict() == Verdict.DETACHED

    companion object {
        /** 多久没 draws 增长算冻结。 */
        const val DEFAULT_FREEZE_MS = 1_500L

        /** 全健康样本，测试与初值用。 */
        val OK = WindowHealth(insetsCb = 1L)
    }
}