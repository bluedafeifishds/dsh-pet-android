package com.bigfish.dshpet

/**
 * 音频尾部淡出包络（dsh111，用户死命令）。
 *
 * 为什么需要：`SoundPool.stop()` / `MediaPlayer.stop()` 都是**硬切**——波形在非零处
 * 直接断掉，喇叭会听到一声「咔哒」（爆音）。真机上语音说完、点击音播完都可能有。
 * 正确做法是先把音量在 80–100ms 内线性拉到 0，再停：切断点已经是静音，听不出断口。
 *
 * 为什么不是 `VolumeShaper`：那是 `MediaPlayer` / `AudioTrack` / ExoPlayer 的 API，
 * `SoundPool` 的流没有句柄（它内部自己管 AudioTrack，也不暴露 `drain()`）。
 * 所以：
 * - `MediaPlayer` 路径用原生 [AudioFade.shaperCurve] + `createVolumeShaper`；
 * - `SoundPool` 路径用同一套包络 + `setVolume` 逐级拉低（听感等价）。
 *
 * 这个对象是**纯函数**，没有任何 Android 依赖，包络本身可以用 JVM 单测钉死。
 */
object AudioFade {

    /** 尾巴淡出时长（毫秒）。用户指定 80–100ms，取中值 90ms。 */
    const val TAIL_MS = 90L

    /** 淡出分几级拉低。6 级 × 15ms = 90ms，人耳听不出台阶。 */
    const val STEPS = 6

    /** 淡出结束到真正 `stop()` 之间再留一点余量，确保最后一级音量已经生效。 */
    const val SLACK_MS = 10L

    /**
     * 线性下降的音量包络：从 [from] 到 0，共 [steps] 级，每级间隔 `TAIL_MS / steps`。
     *
     * @return `(延迟毫秒, 目标音量)` 列表；最后一项音量恒为 0，延迟之和 = [TAIL_MS]。
     */
    fun ramp(from: Float, fadeMs: Long = TAIL_MS, steps: Int = STEPS): List<Pair<Long, Float>> {
        val start = from.coerceIn(0f, 1f)
        if (start <= 0f || fadeMs <= 0L || steps <= 0) return emptyList()
        val stepMs = fadeMs / steps
        return (1..steps).map { i ->
            val delay = stepMs * i
            val gain = start * (1f - i.toFloat() / steps)
            delay to gain
        }
    }

    /**
     * `VolumeShaper` 的音量曲线。
     *
     * `VolumeShaper.Configuration.Builder.setCurve(times, volumes)` 收**两个等长数组**：
     * 时间点（0..1，相对窗口）与对应音量。配合 `setDuration(AudioFade.TAIL_MS)`，
     * 就是在 90ms 内从满音量线性降到静音。给 `MediaPlayer` 路径用。
     */
    fun shaperCurve(): FloatArray = floatArrayOf(1f, 0f)

    /** 与 [shaperCurve] 配套的时间轴：起点 0、终点 1（相对窗口，不是毫秒）。 */
    fun shaperTimes(): FloatArray = floatArrayOf(0f, 1f)

    /** 这条音频是否短到不该做淡出（淡出会把整个声音都吃掉）。 */
    fun tooShort(durationMs: Long, fadeMs: Long = TAIL_MS): Boolean = durationMs <= fadeMs * 2

    /**
     * 淡出窗口的下限（毫秒）。
     *
     * 实测设备上真有 **40ms** 的台词录音（`files/audio/probe-adb-*.wav`，32kHz 单声道）；
     * 若下限取 20ms，40ms 的片段有一半在淡出 —— 听感上像被"掐掉"。
     * 12ms ≈ 一个 48kHz 音频块，既能平滑收尾，又不吃掉可听内容。
     */
    const val MIN_FADE_MS = 12L

    /**
     * 这条音频实际该用多长的淡出窗口（dsh205）。
     *
     * 以前对短音频**直接不做淡出**（[tooShort]），于是 100~180ms 的碎碎念片段
     * 在非零波形处自然结束 ⇒ **爆音**。现在改成"按比例缩短窗口"，短音频也一定有淡出：
     * - 长音频 → [TAIL_MS]（90ms）；
     * - 短音频 → 时长的 1/3，不小于 [MIN_FADE_MS]；
     * - 时长为 0 或负数 → 0（调用方据此判断"没有可用的时长"）。
     */
    fun fadeWindow(durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        val proportional = durationMs / 3
        return proportional.coerceIn(MIN_FADE_MS, TAIL_MS)
    }

    /**
     * 结束点提前量上限（毫秒，dsh205）。
     *
     * `MediaMetadataRetriever` 报的时长偶尔比真实解码长度长几十毫秒（容器 padding / 编码延迟）。
     * 淡出按"按时长算出的结尾"**提前**这么点时间走完：宁可最后几十毫秒听不到，
     * 也不要赌元数据准确 —— 赌错的代价就是用户听见的那声爆音。
     */
    const val END_MARGIN_MS = 40L

    /**
     * 这条音频实际该提前多少收尾：长音频用 [END_MARGIN_MS]，**短音频按 1/4 时长缩**。
     *
     * 不缩的后果很具体：60ms 的片段若按 40ms 提前，结尾点落在 20ms，
     * 整条淡出窗口都跑在负数区间 ⇒ 整个片段被静音。
     */
    fun endMargin(durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        return END_MARGIN_MS.coerceAtMost(durationMs / 4)
    }

    /**
     * **按真实时间**算淡出增益（dsh205，替代"按计划延迟逐级 setVolume"）。
     *
     * ## 为什么必须按时间算
     *
     * 旧实现是「在 `duration - 90ms` 时排 6 个 `postDelayed(15ms×i)`」——
     * 主线程只要晚触发一次，**整条斜坡就整体后移**，等到音频真正播完时音量还停在
     * 20~30%，于是末尾仍是硬切 ⇒ 爆音。这也是它"**有时候**才出现"的原因。
     *
     * 按时间算之后，晚到会**自动压缩斜坡**（而不是后移），增益始终对应"离结尾还剩多少"。
     *
     * @param now 当前时刻（`SystemClock.uptimeMillis`）
     * @param endAt 这条流**应该结束**的时刻（已含安全余量）
     * @param from 起始音量
     * @param fadeMs 淡出窗口；0 表示不淡出
     * @return 0f..from；`now >= endAt` 恒 0
     */
    fun gainAt(now: Long, endAt: Long, from: Float, fadeMs: Long): Float {
        val start = from.coerceIn(0f, 1f)
        if (start <= 0f) return 0f
        if (fadeMs <= 0L) return if (now >= endAt) 0f else start
        val remaining = endAt - now
        if (remaining <= 0L) return 0f
        if (remaining >= fadeMs) return start
        return start * (remaining.toFloat() / fadeMs.toFloat())
    }
}