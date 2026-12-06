package com.bigfish.dshpet.lifecycle

/**
 * 重挂载执行器（P4 阶段 4，`Phase4-Architecture-Design.md` §4.3）。
 *
 * ## 五步顺序不能换
 * ```
 * 1 QUIESCE  停帧 + 卸 insets + 冻结物理
 * 2 DETACH   仅 isAttachedToWindow 时 removeView（否则抛 IllegalArgumentException）
 * 3 ATTACH   **新建** LayoutParams（复用旧的 = 位置错乱）+ 重建 PetView
 * 4 RESTORE  alpha=1 → VISIBLE → flags &= ~NOT_TOUCHABLE → updateViewLayout
 * 5 WARMING  insets.install（必须在首帧前）→ resumeFrames → 300ms 后复查
 * ```
 *
 * ## 成功判定不是"没抛异常"
 * §4.3 原话：「系统拒绝时 `addView` 往往什么都不发生」。所以 attach 返回 true
 * 只是"没报错"，真正判定要看 300ms 后 `attached && draws 增长`。
 *
 * ## 为什么用 [Ops] 注入
 * 这里要碰 WindowManager / PetView，直接依赖就没法 JVM 单测。抽成接口后，
 * 测试可以用假实现验证"顺序对不对、失败在第几步、单飞有没有生效"。
 */
class RemountController(private val ops: Ops) {

    /** 重挂载需要服务提供的能力。真实实现见 `PetOverlayService`。 */
    interface Ops {
        /** QUIESCE：停帧、卸 insets、冻结物理。 */
        fun quiesce()

        /** DETACH：仅在 attached 时移除，实现方负责这个判断。 */
        fun detach()

        /** ATTACH：新建 LayoutParams + 重建 View 并 addView。返回"是否没报错"。 */
        fun attach(): Boolean

        /** RESTORE：alpha → visibility → 清 NOT_TOUCHABLE → updateViewLayout。 */
        fun restore()

        /** WARMING：装 insets 并恢复帧；给出当前 draws 供复查对比。 */
        fun warmup(): Long

        /** 300ms 后复查：attached && draws 增长。 */
        fun verify(baselineDraws: Long): Boolean
    }

    /** 五步中的某一步（失败时写进 dump，便于真机对账）。 */
    enum class Step { QUIESCE, DETACH, ATTACH, RESTORE, WARMING, VERIFY }

    data class Result(
        val ok: Boolean,
        val failedStep: Step?,
        val reason: String,
    ) {
        val denied: Boolean get() = !ok
    }

    private var inFlight = false

    /**
     * 执行一次重挂载。
     *
     * **单飞**：并发调用直接返回 Busy。这不是优化而是正确性——
     * 两次 addView 就是两个窗口一个实体，用户会看到"分身"。
     */
    @Synchronized
    fun remount(): Result {
        if (inFlight) return Result(false, null, "busy")
        inFlight = true
        return try {
            runStep(Step.QUIESCE, "quiesce") { ops.quiesce() }
            runStep(Step.DETACH, "detach") { ops.detach() }

            val attached = try {
                ops.attach()
            } catch (t: Throwable) {
                // 国产 ROM 拒绝时常见 IllegalArgumentException / BadTokenException
                return Result(false, Step.ATTACH, "attach-threw:${t.javaClass.simpleName}")
            }
            if (!attached) return Result(false, Step.ATTACH, "attach-refused")

            runStep(Step.RESTORE, "restore") { ops.restore() }

            val baseline = try {
                ops.warmup()
            } catch (t: Throwable) {
                return Result(false, Step.WARMING, "warmup-threw:${t.javaClass.simpleName}")
            }

            // 复查：系统可能"接受"了 addView 但窗口其实没挂上
            val verified = try {
                ops.verify(baseline)
            } catch (t: Throwable) {
                false
            }
            if (!verified) Result(false, Step.VERIFY, "not-visible-after-300ms")
            else Result(true, null, "ok")
        } finally {
            inFlight = false
        }
    }

    private inline fun runStep(step: Step, name: String, body: () -> Unit): Result? =
        try {
            body()
            null
        } catch (t: Throwable) {
            Result(false, step, "$name-threw:${t.javaClass.simpleName}")
        }

    /** 供测试与 dump 观察。 */
    val busy: Boolean get() = inFlight
}