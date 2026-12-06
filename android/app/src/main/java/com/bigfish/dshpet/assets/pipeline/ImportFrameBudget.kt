package com.bigfish.dshpet.assets.pipeline

/**
 * **导入期**帧预算：决定一个 clip 落盘多少帧、按多少 fps 播。
 *
 * 注意与 `com.bigfish.dshpet.FrameBudget` 的区别（同名坑）：
 * - 那个是**运行时帧 LRU 缓存**（已解码 Bitmap 的淘汰策略，`record/markUsed/overflow`）；
 * - 这个是**导入期预算计算**（帧数/时长/字节三道闸门，纯函数）。
 * 两者都叫"预算"但管的阶段完全不同，所以这里显式加 `Import` 前缀避免 import 错。
 *
 * 为什么需要这套计算而不是写死「最多 60 帧」：
 * 60 帧对 640×360 是 52.7MB（安全），对 1080×608 是 157MB（必崩），
 * 对 241 帧原素材是 212MB（必崩）。**同一个帧数在不同分辨率下是完全不同的东西**，
 * 所以预算必须按字节算，60 只是上限的第二个闸门。
 *
 * 全对象零 Android 依赖，纯函数，可被单测穷举。
 */
object ImportFrameBudget {

    /** P2 附录 J 的帧数上限（第二道闸门）。**只用于单文件动图**。 */
    const val MAX_FRAMES = 60

    /** P2 附录 J 的时长上限。**只用于单文件动图**。 */
    const val MAX_DURATION_MS = 10_000L

    /** 专业序列帧的帧数上限（用户 2026-11-07 拍板：放宽到 1500）。 */
    const val MAX_SEQUENCE_FRAMES = 1500

    /** 专业序列帧的时长上限（用户 2026-11-07 拍板：放宽到 60 秒）。 */
    const val MAX_SEQUENCE_DURATION_MS = 60_000L

    /**
     * 两套闸门，别混用（用户 2026-11-07 的最高红线）：
     *
     * - [ANIMATED_FILE]：GIF / APNG / 单文件 WebP 这类**一整个文件就是一串帧**的东西。
     *   解码器会把整段读进内存，所以维持 60 帧 / 10 秒的硬截断。
     * - [FRAME_SEQUENCE]：`f_0001.webp … f_0242.webp` 连续命名目录（4.4 素材包）。
     *   帧是**独立文件、逐帧按需解码**，全程只驻留 lookahead 帧，所以可以放宽到
     *   1500 帧 / 60 秒；并且**禁止任何抽帧、截断、变速**——241 帧 @24fps 必须原速播完。
     */
    enum class Profile(
        val maxFrames: Int,
        val maxDurationMs: Long,
        /** 超限时允不允许截断。序列帧永远不允许。 */
        val allowTruncation: Boolean,
    ) {
        ANIMATED_FILE(MAX_FRAMES, MAX_DURATION_MS, true),
        FRAME_SEQUENCE(MAX_SEQUENCE_FRAMES, MAX_SEQUENCE_DURATION_MS, false),
    }

    /** 帧缓存预算 = 56MB（用户 2026-10-31 裁定，是红线不是目标）。 */
    const val HEAP_BUDGET_BYTES = 56L * 1024 * 1024

    /** 少于这个帧数就当动图退化，直接拒收（不是截断）。 */
    const val MIN_FRAMES = 8

    /** 每帧 ARGB_8888 的字节数。 */
    fun bytesPerFrame(width: Int, height: Int): Long = width.toLong() * height.toLong() * 4L

    /** 截断策略。 */
    enum class Strategy {
        /** 未触发任何截断。 */
        AS_IS,

        /** 保留前 N 帧：动画变短，但节奏（fps）不变。打磨期的默认选择。 */
        TRIM_TAIL,

        /**
         * 均匀抽帧并保持总时长：fps 会降到 `accepted / 时长`。
         * 10 秒 60 帧 ≈ 6fps，通常会很卡，只在调用方明确要「保留完整动作」时用。
         */
        RESAMPLE_KEEP_DURATION,
    }

    /** 被哪道闸门拦下的（用于日志与验收，不参与决策）。 */
    enum class DropReason { NONE, FRAME_CAP, DURATION_CAP, HEAP_CAP }

    data class Plan(
        val sourceFrames: Int,
        val sourceFps: Double,
        val sourceDurationMs: Long,
        /** 落盘并参与播放的帧数；0 = 被拒收（序列帧超限时只允许拒收，不允许截断）。 */
        val acceptedFrames: Int,
        /** 渲染层应该按多少 fps 播（可能低于 sourceFps）。 */
        val playbackFps: Double,
        val strategy: Strategy,
        val droppedBy: DropReason,
        /**
         * 预算小到连 [MIN_FRAMES] 都放不下：调用方**必须**先降分辨率，
         * 不能靠截帧硬塞（8 帧的 4K 动画既不能看也不安全）。
         */
        val needsDownscale: Boolean,
        /** 整段被拒收：调用方应跳过这个 clip 并在结果里记账，不要静默播残缺动画。 */
        val rejected: Boolean = false,
    )

    /**
     * 计算预算。
     *
     * @param frames 源帧数（必须 > 0）
     * @param fps 源帧率（必须 > 0）
     * @param width/height 单帧像素尺寸（已按显示尺寸归一，不是画布尺寸）
     * @param strategy 被截断时采用哪种策略（序列帧忽略此参数）
     * @param profile 走哪套闸门：[Profile.ANIMATED_FILE] 截断，[Profile.FRAME_SEQUENCE] 不截断
     */
    fun plan(
        frames: Int,
        fps: Double,
        width: Int,
        height: Int,
        strategy: Strategy = Strategy.TRIM_TAIL,
        profile: Profile = Profile.ANIMATED_FILE,
    ): Plan {
        require(frames > 0) { "frames must be > 0" }
        require(fps > 0.0) { "fps must be > 0" }
        require(width > 0 && height > 0) { "size must be > 0" }

        val sourceDurationMs = (frames / fps * 1000.0).toLong()
        val perFrame = bytesPerFrame(width, height)

        // 序列帧：只判「允许的上限」，超了整段拒收，**绝不截断、绝不抽帧**
        if (!profile.allowTruncation) {
            val tooMany = frames > profile.maxFrames
            val tooLong = sourceDurationMs > profile.maxDurationMs
            if (tooMany || tooLong) {
                return Plan(
                    sourceFrames = frames,
                    sourceFps = fps,
                    sourceDurationMs = sourceDurationMs,
                    acceptedFrames = 0,
                    playbackFps = fps,
                    strategy = Strategy.AS_IS,
                    droppedBy = if (tooMany) DropReason.FRAME_CAP else DropReason.DURATION_CAP,
                    needsDownscale = false,
                    rejected = true,
                )
            }
            // 逐帧解码 + LRU：整段不需要同时驻留，所以这里**不设字节闸门**
            return Plan(
                sourceFrames = frames,
                sourceFps = fps,
                sourceDurationMs = sourceDurationMs,
                acceptedFrames = frames,
                playbackFps = fps,
                strategy = Strategy.AS_IS,
                droppedBy = DropReason.NONE,
                needsDownscale = false,
            )
        }

        // 闸门 1：时长
        val byDuration = (profile.maxDurationMs / 1000.0 * fps).toInt().coerceAtLeast(1)
        // 闸门 2：字节预算（这里**不** coerce 到 MIN_FRAMES，否则会偷偷超预算）
        val byHeap = (HEAP_BUDGET_BYTES / perFrame).toInt().coerceAtLeast(0)
        // 闸门 3：帧数硬上限
        val cap = minOf(byDuration, byHeap, profile.maxFrames)

        val needsDownscale = byHeap < MIN_FRAMES
        val accepted = minOf(frames, cap).coerceAtLeast(1)

        if (accepted >= frames) {
            return Plan(
                sourceFrames = frames,
                sourceFps = fps,
                sourceDurationMs = sourceDurationMs,
                acceptedFrames = frames,
                playbackFps = fps,
                strategy = Strategy.AS_IS,
                droppedBy = DropReason.NONE,
                needsDownscale = false,
            )
        }

        // 哪道闸门最小就是它拦下的（三选一，按同值优先级给最"硬"的解释）
        val droppedBy = when (cap) {
            byHeap -> DropReason.HEAP_CAP
            byDuration -> DropReason.DURATION_CAP
            else -> DropReason.FRAME_CAP
        }

        // 两种策略对"时长"的语义完全不同，搞混就会得到一个既卡又短的四不像：
        // - TRIM_TAIL：只播前面一段，所以时长变短、fps 不变；
        // - RESAMPLE：保留完整动作，所以时长不变、fps 下降（10s 60 帧 = 6fps）。
        val keptDurationMs = minOf(sourceDurationMs, profile.maxDurationMs)

        val playbackFps = when (strategy) {
            Strategy.RESAMPLE_KEEP_DURATION ->
                if (keptDurationMs > 0) accepted / (keptDurationMs / 1000.0) else fps
            // TRIM_TAIL（含被时长/字节闸门截断的情况）：帧少了但每帧间隔不变，动画整体变短
            else -> fps
        }

        return Plan(
            sourceFrames = frames,
            sourceFps = fps,
            sourceDurationMs = sourceDurationMs,
            acceptedFrames = accepted,
            playbackFps = playbackFps,
            strategy = strategy,
            droppedBy = droppedBy,
            needsDownscale = needsDownscale,
        )
    }

    /**
     * 按计划挑出源帧下标（1-based），返回落盘顺序。
     *
     * TRIM_TAIL：1..N
     * RESAMPLE：等间隔取 N 个，**永远包含首帧与末帧**（否则动画会缺头少尾）
     */
    fun pickFrames(plan: Plan, sourceFrames: Int): IntArray {
        require(sourceFrames > 0)
        val n = plan.acceptedFrames.coerceAtMost(sourceFrames)
        if (n >= sourceFrames) return IntArray(sourceFrames) { it + 1 }

        return when (plan.strategy) {
            Strategy.RESAMPLE_KEEP_DURATION -> {
                if (n == 1) return intArrayOf(1)
                val out = IntArray(n)
                val step = (sourceFrames - 1).toDouble() / (n - 1)
                for (i in 0 until n) out[i] = (i * step).toInt() + 1
                out[n - 1] = sourceFrames          // 消除浮点误差，末帧必取
                out
            }

            else -> IntArray(n) { it + 1 }        // 含 AS_IS 与 TRIM_TAIL
        }
    }
}