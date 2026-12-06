package com.bigfish.dshpet

/**
 * 灵动岛的状态决策机（P4 模块 3；dsh177 改为**三槽位 + 单点决策**）。
 *
 * 纯逻辑、零 Android 依赖：什么时候从胶囊展开成岛、什么时候自己缩回去，
 * 全部在这层决定，宿主只管照着画。这样「点一下展开 → 三秒后自动缩回」
 * 这种时序才可能在 JVM 单测里钉死，而不是靠真机上肉眼看。
 *
 * **只管状态，不管尺寸和位置**：横竖屏重算是 Host 的事，状态机不知道屏幕长什么样。
 *
 * ## 为什么要从 2 态改成三槽位（dsh177）
 *
 * 旧实现只有一个 `phase` 加一个 `enteredAt`。这在**只有"宠物入岛"一个来源**时没问题，
 * 但一旦加入「临时播报」和「电量」两个来源，单 `dwellMs` 就会互相打架：
 * 播报还在说话，宠物那 3 秒到期把它缩回去了 —— 用户看到的就是"说到一半岛没了"。
 *
 * 改法是（照搬参考件 `IslandService` 的骨架，但只取 3 槽，不要它那 7 个）：
 * **所有入口只写槽位状态，phase 由一个 `desiredMode()` 按固定优先级算出。**
 *
 * ## 优先级（**改这里之前先看下面对应的单测**）
 *
 * ```
 * SAY（临时播报） > PET（宠物入岛） > CHARGE（充电/电量）
 * ```
 *
 * - **SAY 高于 PET**：播报是"现在就要说这句话"，宠物入岛是背景状态。
 *   若 PET 优先，只要宠物在岛里，SAY 就永远显示不出来。
 * - **PET 高于 CHARGE**：宠物是主体，电量是附属信息。
 *
 * ⚠️ 这个顺序是**产品语义**，不是性能取舍。将来有人想"顺手调一下"时，
 * 先看 [IslandMachineTest] 里 `priority` 那几条 —— 它们就是为拦住这种改动而写的。
 */
internal class IslandMachine(
    /**
     * PET 槽的驻留时长。
     *
     * ⚠️ **这是用户 2026-11-07 拍板的 3 秒**（P5 裁决，旧 5 秒作废），**不要动它**。
     * 语义是"宠物被收进岛后展开显示 3 秒，然后缩回"，不是"宠物常驻显示"。
     */
    private val dwellMs: Long = DEFAULT_DWELL_MS,
    /** SAY 槽的默认时长（说一句话大概要占多久）。到期自动消失，回到低优先级槽。 */
    private val sayMs: Long = DEFAULT_SAY_MS,
) {

    enum class Phase {
        /** 缩回：顶部一条小胶囊，几乎不占地方。 */
        RETRACTED,

        /** 展开：显示当前优先级最高的槽位内容。 */
        DWELLING,
    }

    // ── 三个槽位（唯一真源）──────────────────────────────────────────────

    /** PET 槽：宠物是否在岛里。到期时刻由 [petUntil] 管。 */
    private var petPresent: Boolean = false

    /** PET 槽的到期时刻。 */
    private var petUntil: Long = 0L

    /** SAY 槽：临时播报的到期时刻。`0` 表示没有播报。 */
    private var sayUntil: Long = 0L

    /** CHARGE 槽：是否在显示充电/电量。**不自动到期**，由电量状态显式开关。 */
    private var chargePresent: Boolean = false

    /**
     * 当前形态。**每次都从 [desiredMode] 重算**，不单独存一份状态 ——
     * 存两份就会出现"槽位说该显示、phase 说缩回"这种自相矛盾。
     */
    var phase: Phase = Phase.RETRACTED
        private set

    /** 进入当前状态的时刻；[Phase.RETRACTED] 时无意义。宿主据此算动画进度。 */
    var enteredAt: Long = 0L
        private set

    // ── 单点决策 ──────────────────────────────────────────────────────

    /** 三个内容槽位。优先级见 [activeSlot]。 */
    enum class Slot {
        /** 临时播报：说一句话，[sayMs] 后自动消失。 */
        SAY,

        /**
         * 宠物入岛：宠物被收进岛，展开显示 [dwellMs] 后缩回。
         *
         * ⚠️ **它会自动到期**（[petUntil] = 进入时刻 + [dwellMs]），这是用户 2026-11-07
         * 拍板的 3 秒驻留，语义是"收进岛后展开 3 秒然后缩回"，**不是宠物常驻显示**。
         * 三个槽里**只有 CHARGE 不自动到期**。
         */
        PET,

        /** 充电/电量：**不自动到期**，由电量状态显式开关。 */
        CHARGE,
    }

    /**
     * 现在该显示哪个槽的内容；`null` = 三个槽都空，应当缩回。
     *
     * **为什么需要它**：`desiredMode()` 只回答"展开还是缩回"，但宿主画内容时还得知道
     * "画播报、画宠物、还是画电量"。若让宿主再写一遍 if 链，优先级就有两处定义，
     * 迟早漂移 —— 漂移那一帧的表现就是「槽位说该显示、相位说缩回」，画面停在上一帧。
     *
     * 优先级（**改这里要先看 [IslandMachineTest] 里 `priority` 那几条**）：
     * ```
     * SAY（临时播报） > PET（宠物入岛） > CHARGE（充电/电量）
     * ```
     * - **SAY 高于 PET**：播报是"现在就要说这句话"，宠物入岛是背景状态。
     *   若 PET 优先，只要宠物在岛里，SAY 就永远显示不出来。
     * - **PET 高于 CHARGE**：宠物是主体，电量是附属信息。
     *
     * ⚠️ 这个顺序是**产品语义**，不是性能取舍。
     */
    fun activeSlot(nowMs: Long): Slot? = when {
        // ① SAY 最高：播报要能打断一切，否则宠物在岛里时永远播不出来
        sayUntil > nowMs -> Slot.SAY
        // ② PET 次之：宠物入岛是主场景
        petPresent && petUntil > nowMs -> Slot.PET
        // ③ CHARGE 最低：电量是附属信息，前面都没有时才轮到它
        chargePresent -> Slot.CHARGE
        else -> null
    }

    /**
     * 按固定优先级算出"展开还是缩回"。
     *
     * **这是唯一决定形态的函数。** 任何其它地方都不要再写 `if (xxx) Phase.YYY`。
     *
     * 实现**直接复用 [activeSlot]**：优先级只允许有一处定义，两处各写一个 `when` 迟早漂移。
     */
    fun desiredMode(nowMs: Long): Phase =
        if (activeSlot(nowMs) != null) Phase.DWELLING else Phase.RETRACTED

    // ── 入口：只写槽位，不直接改 phase ─────────────────────────────────

    /**
     * 点一下：缩回 ↔ 展开 互相切换。
     *
     * 语义映射到槽位：缩回态点一下 = 宠物入岛（PET 槽置位并开始 3 秒计时）；
     * 展开态点一下 = 收掉全部槽位（用户主动关闭，优先级再高也得让）。
     */
    fun tap(nowMs: Long) {
        if (phase == Phase.RETRACTED) {
            petPresent = true
            petUntil = nowMs + dwellMs
        } else {
            // 用户主动关闭：三个槽一起清，否则"点了没反应"（SAY/CHARGE 还在撑着呢）
            petPresent = false
            sayUntil = 0L
            chargePresent = false
        }
        sync(nowMs)
    }

    /** 强制缩回（服务暂停、横竖屏重排等场合）。清空全部槽位。 */
    fun retract(nowMs: Long = 0L) {
        petPresent = false
        sayUntil = 0L
        chargePresent = false
        sync(nowMs)
    }

    /**
     * 强制展开并重新开始驻留计时（宠物被拖到顶部、收进岛时用）。
     *
     * 与 [tap] 的区别：不管当前是不是已经在展开态，都重置计时 —— 「宠物刚进去」
     * 这件事本身就该重新算 3 秒，不能因为岛恰好开着就提前缩回。
     */
    fun expand(nowMs: Long) {
        petPresent = true
        petUntil = nowMs + dwellMs
        sync(nowMs)
    }

    /**
     * SAY 槽：说一句话，占用 [durationMs]（默认 [sayMs]）。
     *
     * **⚠️ 当前零调用方（2026-11-20 用户拍板）**：
     * 用户原话「**其实可以不显示台词的，岛内宠物不说话**」。
     * dsh185 曾在 `PetOverlayService.showPhrase` 里按"宠物已被收进岛"报一次，
     * 那处调用已撤销。
     *
     * **为什么函数和三槽位结构都留着**：三槽位是 dsh177 为「播报打断驻留」设计的
     * （单 `dwellMs` 会让"说到一半岛没了"），删掉要改 [activeSlot] 优先级 + 一批单测，
     * 收益为零、风险不小。它保留是为了**将来岛内真的需要临时消息时**有现成的槽。
     *
     * **⇒ 若长期没有触发源，下次重构时删掉 `SAY` 槽并简化 [activeSlot]**，
     * 不要让它以"永远为空的槽"的形态一直待着（那会让优先级表看起来比实际复杂）。
     *
     * **为什么允许调用方传时长**：真实气泡的存活时长是
     * `max(字数估算, 音频真实时长)`（见服务侧 `showPhrase`），写死 3 秒会让
     * "长句在岛上先消失"或"短句岛还亮着"。默认值只是兜底。
     *
     * **不打断 PET 的计时** —— PET 的 `petUntil` 原样保留。这正是旧实现做不到的：
     * 旧版只有一个 `enteredAt`，播报一进来就把宠物的计时覆盖了。
     */
    fun say(nowMs: Long, durationMs: Long = sayMs) {
        sayUntil = nowMs + durationMs.coerceAtLeast(1L)
        sync(nowMs)
    }

    /**
     * CHARGE 槽开关。由电量状态显式驱动，**不自动到期**。
     *
     * ⚠️ **目前零调用方，是有意的**（2026-11-19）：项目里还没有 `ACTION_BATTERY_CHANGED`
     * 接收器，「不自动到期」这个语义必须和电量策略一起设计 —— 比如"充电中一直显示"还是
     * "充满后自动隐藏"、"低电量是否要抢占 PET"都没定。
     *
     * ⇒ **这不是死代码，别删**。第 1 批只接 SAY 槽，CHARGE 等电量策略定了一起接。
     */
    fun setCharging(nowMs: Long, on: Boolean) {
        chargePresent = on
        sync(nowMs)
    }

    // ── 推进 ─────────────────────────────────────────────────────────

    /**
     * 每 tick 推进。返回 true 表示**有可见变化**，宿主需要重绘。
     *
     * ⚠️ 「可见变化」不止是 phase 变：**任一槽位到期也算**。
     * 反例（本机单测抓到的）：PET 和 SAY 同时在，SAY 到期后 phase 仍是 DWELLING，
     * 但屏幕上从"播报内容"变回"宠物内容" —— **不重绘就是画面停在上一帧**。
     *
     * 用「进入时刻 + 时长」判断而不是累加 delta：即使主线程被拖慢几百毫秒，
     * 缩回时刻也不会漂。
     */
    fun tick(nowMs: Long): Boolean {
        var changed = false
        // 清掉过期的 SAY/PET；CHARGE 不自动到期
        if (sayUntil != 0L && nowMs >= sayUntil) {
            sayUntil = 0L
            changed = true
        }
        if (petPresent && nowMs >= petUntil) {
            petPresent = false
            changed = true
        }
        if (sync(nowMs)) changed = true
        return changed
    }

    /** 按当前槽位重算 phase，变了就更新 [enteredAt] 并返回 true。 */
    private fun sync(nowMs: Long): Boolean {
        val next = desiredMode(nowMs)
        if (next == phase) return false
        phase = next
        // 只在"进入展开"时重置动画起点；缩回时 enteredAt 无意义
        if (next == Phase.DWELLING) enteredAt = nowMs
        return true
    }

    // ── 调试 ─────────────────────────────────────────────────────────

    /** 三槽位的可读快照（dump 用；单测断言失败时也好排查）。 */
    fun snapshot(nowMs: Long): String =
        "phase=$phase pet=$petPresent/${(petUntil - nowMs).coerceAtLeast(0)}ms " +
            "say=${(sayUntil - nowMs).coerceAtLeast(0)}ms charge=$chargePresent"

    companion object {
        /** P5 裁决（用户 2026-11-07）：默认驻留 **3 秒**（旧的 5 秒作废）。 */
        const val DEFAULT_DWELL_MS = 3_000L

        /**
         * SAY 槽的默认占用时长。
         *
         * 取 3 秒与 PET 一致：一句话播报通常 2–3 秒（实测 16 字 ≈ 2.7 秒）。
         * 真正的"播完"信号以后可以由播放器回调来收，这里是兜底时限。
         */
        const val DEFAULT_SAY_MS = 3_000L
    }
}
