package com.bigfish.dshpet.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.bigfish.dshpet.AudioFade
import java.io.File

/**
 * 语音播放器（P3.1）：SoundPool + 三级降级链 + **抢占式单通道**。
 *
 * 四条纪律：
 * 1. **只用 SoundPool**，不用 `MediaPlayer`（主线程卡顿）。
 * 2. **静默降级**：任何一层找不到/解不开 → 返回 false，调用方只显示文字气泡，
 *    **绝不弹错误、绝不崩溃**（用户第 5 条：坏文件静默丢弃）。
 * 3. **懒加载**：第一次用到某条才 load，不一次解 49 个。
 * 4. **单通道抢占**（用户第 6、7 条）：同一时刻**只有一条语音在响**。
 *    来者优先级更高 → 先 `stop()` 旧的（彻底销毁）再播新的；
 *    同级或更低 → 直接丢弃新的。**没有暂停、没有队列、没有结束后恢复**。
 *    这一条正是"互动说完碎碎念又续上了"那个违和感的根治手段——
 *    旧代码从不 stop，两条音轨叠在一起，听着就像前面那条自己接上了。
 *
 * 播放单位是**录音 key**（`lore6`、`click3`…），不是"第几句"。key 由
 * [VoiceLines.keyOfText] 从正在显示的台词反查而来，因此文案与录音天然对应。
 *
 * ## P4.5 第 6 条最后一半：自定义台词也要出声
 * 台词池的条目带 `audioUri`（私有目录相对路径）。`playPhrase()` 的优先级是
 * **用户录音 > 内置 key > 静音**——"有没有录音"由文件本身回答，不由文本像不像
 * 内置语料决定。`play(key)` / `playText(text)` 是内置语料那条路，两者共用同一套
 * 抢占与延迟补播通道（[arbitrate] / [start]）。
 */
class VoicePlayer(
    private val context: Context,
    customDir: File?,
    /**
     * 私有根目录，`PhraseItem.audioUri` 的相对路径都相对它解析（通常是 `context.filesDir`）。
     *
     * 默认取 `customDir` 的父目录（= `filesDir`）：`custom_voices` 就在 filesDir 下，
     * 所以两处指向同一个根，不会出现"语音包能播、台词录音找不到"的错位。
     */
    private val privateRoot: File? = customDir?.parentFile,
) {

    private val customRoot = customDir
    private val resolver = VoiceResolver(
        // 自定义语音按 key 命名（`lore1.ogg`），用户不必还原 assets 的子目录结构。
        hasCustom = { key -> VoiceImporter.hasCustom(customRoot, key) },
        hasAsset = { path -> assetExists(path) },
    )

    private var pool: SoundPool? = null
    private val loaded = mutableMapOf<String, Int>()
    private val failed = mutableSetOf<String>()
    /** key -> 估算时长（毫秒），用来判断上一段是否还在响。 */
    private val durations = mutableMapOf<String, Long>()

    /**
     * 已经**解码完成**的 sampleId。
     *
     * `SoundPool.load()` 是异步的：它返回 sampleId 只代表"已受理"，
     * 此时立刻 `play()` 会返回 0 —— 真机日志实测就是这个：
     * `play returned 0 ... occupied=false hadStream=false verdict=PLAY`（不是流耗尽！）。
     * 只有 `OnLoadCompleteListener` 回调 `status == 0` 之后才能播。
     */
    private val readySamples = mutableSetOf<Int>()

    /** 因为 sample 还没解码完而被推迟的播放请求（回调到达后补播一次）。 */
    private var pendingPlay: (() -> Unit)? = null
    private var closed = false

    /** 当前流 id；0 表示没有在播。 */
    private var currentStream = 0
    private var currentPriority: VoiceArbitration.Priority? = null

    /**
     * 当前流的播放音量（dsh173）：抢占淡出要从**当前音量**往下拉，不能假设是 1.0。
     * `SoundPool` 不暴露"读取某条流当前音量"的接口，只能自己记。
     */
    private var currentVolume = 1f

    /** 估算的播完时刻（uptimeMillis）。SoundPool 没有播完回调，只能按时长算。 */
    private var busyUntil = 0L

    /** 尾部淡出用的主线程调度器（dsh111）：`SoundPool` 没有 `VolumeShaper`，只能逐级 `setVolume`。 */
    private val ui = Handler(Looper.getMainLooper())

    /** 已经排进消息队列的淡出任务；停播/关闭时必须逐个撤掉，否则会去动别人的流。 */
    private val fadeTasks = mutableListOf<Runnable>()

    /** 尾部淡出的心跳（dsh205）：`Runnable` 自己重投自己，撤掉它就是停掉淡出。 */
    private var tailTicker: Runnable? = null

    /** 最近一次播放的路径，供 dump 观测（`voice=`）。 */
    var lastPath: String = "none"
        private set

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun ensurePool(): SoundPool? {
        if (closed) return null
        val existing = pool
        if (existing != null) return existing
        return try {
            SoundPool.Builder().setMaxStreams(MAX_STREAMS).setAudioAttributes(attributes)
                .build()
                .also { created ->
                    created.setOnLoadCompleteListener { _, sampleId, status ->
                        if (status != 0) {
                            // 解码失败：记进 failed，下次直接跳过，不再重试。
                            loaded.entries.firstOrNull { it.value == sampleId }?.key?.let { failed += it }
                        } else {
                            readySamples += sampleId
                            // 有请求在等这个 sample 解码完成 → 立刻补播，不用调用方重试。
                            pendingPlay?.let { resume ->
                                pendingPlay = null
                                if (currentStream == 0) resume()
                            }
                        }
                    }
                    pool = created
                }
        } catch (error: Throwable) {
            Log.e(TAG, "SoundPool unavailable", error)
            null
        }
    }

    /**
     * 一次播放请求的结局。
     *
     * 调用方**必须**区分这三种：用户第 8 条要求「语音被拦截，气泡必须立刻消失」，
     * 所以 `DISCARDED` 时不能只当作"没声音"，而要把**整条台词（含气泡）一起丢掉**。
     */
    enum class Outcome {
        /** 真的开始播了。 */
        PLAYED,

        /** 被正在播的更高或同级音频挡下——什么都不该发生，气泡也不要出。 */
        DISCARDED,

        /** 这条台词本来就没有可播录音（用户自写 / 坏文件 / 缺文件）——允许只显示文字。 */
        UNAVAILABLE,
    }

    /**
     * 播放一个录音 key。
     *
     * @return [Outcome] 见其注释；`DISCARDED` 时调用方必须把气泡也拦掉。
     */
    fun play(
        key: String,
        priority: VoiceArbitration.Priority = VoiceArbitration.Priority.LOW,
        volume: Float = 1f,
    ): Outcome {
        if (closed) return Outcome.UNAVAILABLE
        // 仲裁（丢新的 / 掐旧的）抽到 arbitrate()：台词录音走的是同一套规则，
        // 不能因为它"来自文件"就绕过抢占纪律。
        val verdict = arbitrate(key, priority) ?: return Outcome.DISCARDED
        val resolved = resolver.resolve(key) ?: run {
            lastPath = "miss:$key"
            return Outcome.UNAVAILABLE
        }
        return start(resolved, key, priority, volume, verdict)
    }

    /**
     * 播**一句台词**：先看这句有没有配套录音（`PhraseItem.audioUri`），没有才降级。
     *
     * 降级链（P4.5 第 6 条的最后一半）：
     * ```
     * 1. PhraseItem.audioUri 指向的私有文件   ← 用户自己配的录音，最高优先
     * 2. VoiceLines 反查内置 key（custom_voices → assets）
     * 3. null：只出文字气泡
     * ```
     * 自定义录音排在内置 key 之前是刻意的：用户给"我游啊游"配了自己的声音，
     * 就不该因为这句话恰好命中内置语料而被偷偷换成内置录音。
     *
     * @param audioUri 私有目录**相对路径**（`audio/<uuid>.wav`）；null/空 = 没配录音
     */
    fun playPhrase(
        text: String,
        audioUri: String?,
        priority: VoiceArbitration.Priority = VoiceArbitration.Priority.LOW,
        volume: Float = 1f,
    ): Outcome {
        if (closed) return Outcome.UNAVAILABLE
        val local = resolver.resolveLocal(audioUri, privateRoot)
        if (local == null) {
            // 有 audioUri 但文件不在（被清理 / 迁移没复制成功）：如实记一笔再降级。
            // 不静默是有用的——dump 里 `voice=text-only` 与 `voice=file:…` 一眼能分清
            // "用户没配录音"和"配了但文件丢了"。
            if (!audioUri.isNullOrBlank()) {
                Log.d(TAG, "phrase audio missing: $audioUri -> fallback to built-in key")
            }
            return playText(text, priority, volume)
        }
        val label = local.path.substringAfterLast(File.separatorChar)
        val verdict = arbitrate(label, priority) ?: return Outcome.DISCARDED
        return start(local, label, priority, volume, verdict)
    }

    /**
     * 仲裁：返回 null 表示"丢弃新的"——此时**整条台词（含气泡）都要放弃**，
     * 不能只是"没声音但字照出"（用户第 8 条的反面）。
     */
    private fun arbitrate(
        label: String,
        priority: VoiceArbitration.Priority,
    ): VoiceArbitration.Verdict? {
        val now = SystemClock.uptimeMillis()
        val verdict = VoiceArbitration.decide(priority, currentPriority, now < busyUntil)
        VoiceStats.record(verdict)
        Log.d(
            TAG,
            "arbitrate label=$label incoming=$priority playing=$currentPriority " +
                "busy=${now < busyUntil} -> $verdict",
        )
        return when (verdict) {
            // 同级或更低：直接丢弃，不打断、不排队、不补播。
            VoiceArbitration.Verdict.DISCARD -> {
                lastPath = "skip:$label"
                null
            }

            // 更高优先级：**彻底销毁**正在播的那条，再播新的。
            VoiceArbitration.Verdict.STOP_THEN_PLAY -> {
                stopCurrent()
                verdict
            }

            VoiceArbitration.Verdict.PLAY -> verdict
        }
    }

    /**
     * 装载并播放一条**已解析**的音频。`label` 只用于日志与 dump。
     *
     * 抽出来是为了让"按 key 播"和"按 audioUri 播"共用同一条装载/延迟补播通道，
     * 不出现两套 readySamples 逻辑。
     */
    private fun start(
        resolved: VoiceResolver.Resolved,
        label: String,
        priority: VoiceArbitration.Priority,
        volume: Float,
        verdict: VoiceArbitration.Verdict,
    ): Outcome {
        val sampleId = load(resolved) ?: run {
            // load() 里已经把具体原因写进 lastPath，这里不再覆盖（便于诊障）。
            if (lastPath == "none") lastPath = "fail:$label"
            return Outcome.UNAVAILABLE
        }
        val sp = ensurePool() ?: return Outcome.UNAVAILABLE
        // ★ 关键：SoundPool.load() 是**异步**的。返回 sampleId 只代表"已受理"，
        //   此时立刻 play() 会返回 0 —— 真机日志实测正是这个（不是流耗尽）：
        //   `play returned 0 ... occupied=false hadStream=false verdict=PLAY`
        //   所以没解码完就先排队，等 OnLoadCompleteListener 回调再补播。
        if (sampleId !in readySamples) {
            pendingPlay = {
                val result = playReady(sp, sampleId, resolved, label, priority, volume, verdict)
                Log.d(TAG, "deferred play phrase=$label -> $result")
            }
            Log.d(TAG, "defer phrase=$label sampleId=$sampleId (awaiting decode)")
            // 乐观返回 PLAYED：这条台词**确实会播**，只是晚几十毫秒，
            // 不能因为它暂时没出声就把气泡也拦掉。
            return Outcome.PLAYED
        }
        return playReady(sp, sampleId, resolved, label, priority, volume, verdict)
    }

    /** 真正调用 SoundPool.play()；解码完成的 sample 才能走到这里。 */
    private fun playReady(
        sp: SoundPool,
        sampleId: Int,
        resolved: VoiceResolver.Resolved,
        label: String,
        priority: VoiceArbitration.Priority,
        volume: Float,
        verdict: VoiceArbitration.Verdict,
    ): Outcome {
        val now = SystemClock.uptimeMillis()
        return try {
            // 再保险一次：即便上面判成 PLAY，也确保没有残留的旧流在响。
            // 记下"调用前是否还有流在播"——stopCurrent() 会把它清 0，之后就没法判断了。
            val hadStreamBefore = currentStream != 0
            stopCurrent()
            val stream = sp.play(sampleId, volume, volume, 1, 0, 1f)
            if (stream == 0) {
                // 0 有两种含义，用户看到的都是"没声音"，但排查时必须分开：
                //   ①拿不到流（maxStreams 耗尽 / 音频资源被系统占着）→ busy
                //   ②音频池真失败（解码没完成 / 资源问题）→ fail
                // 判据：调用前有别的流在播、或刚抢占过 = 大概率是占满。
                val occupied = hadStreamBefore || verdict == VoiceArbitration.Verdict.STOP_THEN_PLAY
                lastPath = if (occupied) "busy:$label" else "fail:$label"
                Log.d(
                    TAG,
                    "play returned 0 phrase=$label priority=$priority occupied=$occupied " +
                        "hadStream=$hadStreamBefore verdict=$verdict ready=$sampleId",
                )
                Outcome.UNAVAILABLE
            } else {
                currentStream = stream
                currentPriority = priority
                currentVolume = volume
                val duration = durationOf(resolved, label)
                busyUntil = now + duration
                // dsh111（用户死命令）：尾部 90ms 淡出到 0 再停，消除「说完那一下的咔哒爆音」。
                // dsh205：改成**按真实时间**算增益（晚到会压缩斜坡），并把结束点提前 [END_MARGIN_MS]。
                scheduleTailFade(stream, volume, duration, now)
                lastPath = "${resolved.source.name.lowercase()}:$label"
                Log.d(
                    TAG,
                    "play ok phrase=$label priority=$priority stream=$stream " +
                        "dur=${duration}ms verdict=$verdict",
                )
                Outcome.PLAYED
            }
        } catch (error: Throwable) {
            Log.w(TAG, "play failed: $label (${error.javaClass.simpleName})")
            lastPath = "error:$label"
            Outcome.UNAVAILABLE
        }
    }

    /**
     * 这句台词有可播录音时就播；没有返回 `UNAVAILABLE`（= 只出文字）。
     */
    fun playText(
        text: String,
        priority: VoiceArbitration.Priority = VoiceArbitration.Priority.LOW,
        volume: Float = 1f,
    ): Outcome {
        val key = VoiceLines.keyOfText(text) ?: run {
            lastPath = "text-only"
            return Outcome.UNAVAILABLE
        }
        return play(key, priority, volume)
    }

    /**
     * 这句台词对应录音的**真实时长**（毫秒）；没有录音 / 解析失败返回 null。
     *
     * 用户 2026-10-31 定案：「把 bubbleUntil 改成跟着音频走（也就是 max(字估算, 音频时长)），
     * 用户看到的效果是：声音念完的那一刻，气泡刚好消失」。
     *
     * 走的是和播放同一条 `durationOf` 缓存，不会因为算气泡时长多读一次文件。
     */
    fun durationOfText(text: String): Long? {
        val key = VoiceLines.keyOfText(text) ?: run {
            Log.d(TAG, "durationOfText text has no key: ${text.take(16)}")
            return null
        }
        val resolved = resolver.resolve(key) ?: run {
            Log.d(TAG, "durationOfText key=$key not resolvable")
            return null
        }
        val millis = durationOf(resolved, key)
        Log.d(TAG, "durationOfText key=$key -> ${millis}ms source=${resolved.source}")
        return millis.takeIf { it > 0 }
    }

    /**
     * 这句台词**实际会播的那段录音**有多长（毫秒）；都没有返回 null。
     *
     * 与 [durationOfText] 的唯一区别是起点：有配套录音（`audioUri`）就以它为准，
     * 否则退回内置 key。气泡时长必须用这个值——用户给一句台词配了 8 秒的录音，
     * 气泡若只按"字数估算"挂 3 秒，就又回到"字没了声音还在半空飘"那个毛病上。
     */
    fun durationOfPhrase(text: String, audioUri: String?): Long? {
        val local = resolver.resolveLocal(audioUri, privateRoot)
        if (local != null) {
            val millis = durationOf(local, local.path)
            Log.d(TAG, "durationOfPhrase file=${local.path} -> ${millis}ms")
            return millis.takeIf { it > 0 }
        }
        return durationOfText(text)
    }

    /** 立刻静音并把播放器置回空闲（暂停宠物、进后台时用）。 */
    fun silence() {
        lastPath = "silent"
        stopCurrent()
    }

    fun close() {
        if (closed) return
        closed = true
        cancelFade()
        // dsh173：关闭时**不要**走抢占淡出 —— 紧接着 `pool.release()` 会把流连池子一起销毁，
        // 排 40ms 后的 setVolume/stop 只会落到已释放的池上。
        stopCurrent(graceful = false)
        try {
            pool?.release()
        } catch (e: Throwable) {
            // 红线「严禁空 catch」：关闭路径的异常也必须留痕（常见：池已被系统/驱动释放）。
            Log.w(TAG, "close: SoundPool.release failed", e)
        }
        pool = null
        loaded.clear()
        failed.clear()
        durations.clear()
    }

    // ---- 内部 ----------------------------------------------------------------

    /**
     * 彻底停掉当前流：stop + 清状态。
     *
     * **绝不能**改写成"记录进度等会儿续播"——用户明确禁止断点续传。
     */
    private fun stopCurrent(graceful: Boolean = true) {
        val stream = currentStream
        val sp = pool
        // 先记下"这条流现在还响不响"，再清状态 —— 清了就判断不了了。
        val stillAudible = busyUntil > SystemClock.uptimeMillis()
        val gain = currentVolume
        // 状态**立刻**清干净：新流紧接着就要播，不能留脏值。
        currentStream = 0
        currentPriority = null
        busyUntil = 0L
        // 旧的尾部淡出任务一律取消（无论是自然播完还是上一次抢占排的）。
        cancelFade()
        if (stream == 0 || sp == null) return
        if (graceful && stillAudible) {
            // dsh173 / UB-29：**抢占路径也要淡出**，否则就是硬切 = 那声「咔哒」。
            //
            // 之前这里直接 `pool.stop(stream)`，而 `play()` 每次播放前都调本方法 ——
            // 所以"下一句开始那一下"永远是硬切，用户听到的爆音其实多来自这里，
            // 不是"自然播完那一下"（那条路径有 90ms 尾巴淡出，一直是好的）。
            //
            // 为什么 40ms 不算"拖延"：宪法 ④「高优先级抢占 → 立刻断音」里的「立刻」
            // 指的是**不排队、不拖到下一轮**，不是零毫秒。40ms 短于一帧，人耳分辨不出
            // "起播晚了"，但能分辨出"波形硬切的咔哒"。用户 2026-11-19 明确批准。
            //
            // **一行可回退**：若日后觉得抢占响应变慢，把这些 graceful 调用改成
            // `stopCurrent(graceful = false)` 即可恢复旧的硬切行为。
            //
            // ⚠️ 这里的 setVolume / stop **故意不加 `currentStream == stream` 守卫**：
            // 新流马上就会把 `currentStream` 覆盖掉，加了守卫旧流就永远停不掉，
            // 会变成两条同时响。`SoundPool.stop()` 对已回收的流是 no-op，无条件调安全。
            val ramp = AudioFade.ramp(gain, fadeMs = PREEMPT_FADE_MS, steps = PREEMPT_FADE_STEPS)
            ramp.forEach { (delay, target) ->
                val task = Runnable { runCatching { sp.setVolume(stream, target, target) } }
                fadeTasks += task
                ui.postDelayed(task, delay)
            }
            val stopTask = Runnable { runCatching { sp.stop(stream) } }
            fadeTasks += stopTask
            ui.postDelayed(stopTask, PREEMPT_FADE_MS + AudioFade.SLACK_MS)
            lastPath = "preempt-fade:${PREEMPT_FADE_MS}ms"
            Log.d(TAG, "preempt fade: stream=$stream ${PREEMPT_FADE_MS}ms x$PREEMPT_FADE_STEPS from=$gain")
            return
        }
        runCatching { sp.stop(stream) }
    }

    /**
     * 给正在播的流排一条**尾部淡出**（dsh111）：在结尾前 [AudioFade.TAIL_MS] 内把音量拉到 0，再 `stop()`。
     *
     * ## dsh205：为什么从"排 6 个固定延迟"改成"10ms 一跳、按时间算"
     *
     * 旧实现把 6 级音量写成 `postDelayed(15ms × i)`。主线程只要晚触发一次（60Hz 渲染 +
     * 物理 + 气泡都在主线程），**整条斜坡就整体后移** —— 音频真正播完时音量还停在 20~30%，
     * 末尾依旧是硬切，于是那声「咔哒」**只在某些时候**出现。用户这次报的就是这一族。
     *
     * 现在的写法有三条性质：
     * 1. 增益是 `(endAt - now) / fadeMs`，**晚到会自动压缩斜坡**，不会后移；
     * 2. `endAt` 比元数据时长提前 [END_MARGIN_MS] —— 元数据偶尔比真实长度长几十毫秒，
     *    提前收尾比赌它准确更稳（代价是最后几十毫秒听不到，用户听不出）；
     * 3. `stop()` 只在**增益已经到 0 之后**才发，任何时刻断流时波形都已是静音。
     *
     * 仍然不用 `VolumeShaper`：`SoundPool` 的流没有可操作句柄（见 [AudioFade] 的说明）。
     */
    private fun scheduleTailFade(stream: Int, volume: Float, durationMs: Long, startedAt: Long) {
        cancelFade()
        val sp = pool ?: return
        val fadeMs = AudioFade.fadeWindow(durationMs)
        if (fadeMs <= 0L) return
        val margin = AudioFade.endMargin(durationMs)
        val endAt = startedAt + durationMs - margin
        val tick = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val gain = AudioFade.gainAt(now, endAt, volume, fadeMs)
                if (currentStream == stream) runCatching { sp.setVolume(stream, gain, gain) }
                if (now >= endAt + AudioFade.SLACK_MS) {
                    if (currentStream == stream) {
                        runCatching { sp.stop(stream) }
                        currentStream = 0
                        currentPriority = null
                        busyUntil = 0L
                    }
                    tailTicker = null
                    Log.d(TAG, "tail fade done stream=$stream window=${fadeMs}ms")
                    return
                }
                ui.postDelayed(this, FADE_TICK_MS)
            }
        }
        tailTicker = tick
        val begin = (endAt - fadeMs - startedAt).coerceAtLeast(0L)
        ui.postDelayed(tick, begin)
        lastPath = "tail-fade:${fadeMs}ms"
        Log.d(TAG, "tail fade armed stream=$stream window=${fadeMs}ms begin=+${begin}ms dur=${durationMs}ms")
    }

    private fun cancelFade() {
        tailTicker?.let { ui.removeCallbacks(it) }
        tailTicker = null
        fadeTasks.forEach { ui.removeCallbacks(it) }
        fadeTasks.clear()
    }

    /**
     * 按录音自身时长估算占用时间；读不出来就用保守值。
     *
     * 只读一次并缓存——`MediaMetadataRetriever` 打开文件有开销，不能每帧调。
     *
     * ## dsh205：先试 WAV 头，再退回元数据
     *
     * 爆音的两个真因都在这里：
     * 1. **下限 200ms 把极短片段判成"读失败"**（TTS 单字、剪短的用户音频），
     *    退回 [FALLBACK_DURATION_MS]=4000ms ⇒ 尾部淡出排在 4 秒后 ⇒ **等于没淡出** ⇒ 自然结束处爆音；
     * 2. 读不出元数据时同样退 4000ms，同样的后果。
     *
     * WAV 的时长能从头部精确算出（[AudioLength.wavMillis]），不需要解码器，
     * 所以这里**先走 WAV 头**，失败才用量级元数据。下限降到 [MIN_DURATION_MS]。
     */
    private fun durationOf(resolved: VoiceResolver.Resolved, key: String): Long {
        durations[key]?.let { return it }
        val millis = runCatching { wavDurationOf(resolved) }.getOrNull()
            ?: runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    when (resolved.source) {
                        VoiceResolver.Source.CUSTOM -> {
                            val file = VoiceImporter.findCustom(customRoot, key) ?: return@runCatching null
                            retriever.setDataSource(file.absolutePath)
                        }

                        VoiceResolver.Source.ASSET -> {
                            val fd = context.assets.openFd("voice/${resolved.path}")
                            retriever.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                        }

                        // 台词自带的录音：`resolved.path` 就是绝对路径（resolveLocal 给的是
                        // canonicalFile），直接按文件读，不再经过 assets。
                        VoiceResolver.Source.FILE -> retriever.setDataSource(resolved.path)
                    }
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrNull()
        val safe = millis?.takeIf { it in MIN_DURATION_MS..MAX_DURATION_MS } ?: FALLBACK_DURATION_MS
        durations[key] = safe
        return safe
    }

    /** 用 WAV 头算精确时长；不是 WAV / 读不到头 ⇒ null（交给元数据那条路）。 */
    private fun wavDurationOf(resolved: VoiceResolver.Resolved): Long? {
        return when (resolved.source) {
            VoiceResolver.Source.FILE -> wavMillisOfFile(File(resolved.path))

            VoiceResolver.Source.CUSTOM -> {
                val file = VoiceImporter.findCustom(customRoot, resolved.path) ?: return null
                wavMillisOfFile(file)
            }

            // assets 里的内置语料是成品音色包，走元数据那条（`openFd` 需要未压缩资源）。
            VoiceResolver.Source.ASSET -> null
        }
    }

    private fun wavMillisOfFile(file: File): Long? {
        if (!file.name.endsWith(".wav", ignoreCase = true)) return null
        val header = runCatching {
            file.inputStream().use { stream ->
                val buffer = ByteArray(AudioLength.HEADER_BYTES)
                var read = 0
                while (read < buffer.size) {
                    val n = stream.read(buffer, read, buffer.size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read <= 0) null else buffer.copyOf(read)
            }
        }.getOrNull() ?: return null
        return AudioLength.wavMillis(header, file.length())
    }

    private fun load(resolved: VoiceResolver.Resolved): Int? {
        val key = "${resolved.source}:${resolved.path}"
        loaded[key]?.let { return it }
        if (key in failed) {
            lastPath = "cached-fail:${resolved.path}"
            return null
        }
        val sp = ensurePool() ?: run {
            lastPath = "nopool:${resolved.path}"
            return null
        }
        val id = try {
            when (resolved.source) {
                VoiceResolver.Source.CUSTOM -> {
                    // 0 字节、被截断、解不开的文件都在这里被挡掉：返回 null -> 调用方静音出字。
                    val file = VoiceImporter.findCustom(customRoot, resolved.path) ?: run {
                        lastPath = "nofile:${resolved.path}"
                        return null
                    }
                    file.inputStream().use { input ->
                        sp.load(input.fd, 0L, file.length(), 1)
                    }
                }

                VoiceResolver.Source.ASSET -> {
                    // 刻意**不用 use{} 立刻关闭**：SoundPool.load 是异步解码，
                    // fd 提前关掉会让它在某些机型上直接返回 0（真机实测过
                    // `voice=fail:idle1`）。每个文件只 load 一次，留一个 fd 可接受。
                    val fd = context.assets.openFd("voice/${resolved.path}")
                    sp.load(fd.fileDescriptor, fd.startOffset, fd.length, 1)
                }

                // 台词自带的录音：`resolved.path` 是 canonicalFile 的绝对路径，
                // 交给 SoundPool 自己开 fd —— 不走 inputStream().fd，避免上面那个
                // "fd 被关掉、异步解码拿到空流"的老坑。
                VoiceResolver.Source.FILE -> sp.load(resolved.path, 1)
            }
        } catch (error: Throwable) {
            // 坏文件 / 爆音 / 编码不支持：静默丢弃，只出字（用户清债指令第 5 条）。
            Log.w(TAG, "load failed: ${resolved.path} (${error.javaClass.simpleName})")
            lastPath = "loaderr:${error.javaClass.simpleName}:${resolved.path}"
            failed += key
            return null
        }
        if (id == 0) {
            lastPath = "zeroload:${resolved.path}"
            failed += key
            return null
        }
        loaded[key] = id
        return id
    }

    private fun assetExists(path: String): Boolean = try {
        context.assets.openFd("voice/$path").close()
        true
    } catch (_: Throwable) {
        false
    }

    private companion object {
        const val TAG = "PetOverlay"

        /**
         * dsh173 / UB-29：**抢占路径**的淡出时长（毫秒）。
         *
         * 比自然播完的 [AudioFade.TAIL_MS]（90ms）短得多，因为抢占要求"尽快让位"。
         * 40ms 短于一帧，人耳分辨不出起播延迟，但足以消除硬切的「咔哒」。
         */
        const val PREEMPT_FADE_MS = 40L

        /** 抢占淡出分几级：2 级（20ms → 半音量，40ms → 0）。级数太多在 40ms 里意义不大。 */
        const val PREEMPT_FADE_STEPS = 2

        /**
         * 允许同时存在的流数量。
         *
         * 原来是 2，实测在「碎碎念 + 互动台词 + 抢占」快速交替时会被占满：
         * `SoundPool.play()` 返回 0（拿不到流），用户听到的就是**气泡出来了但完全没声音**。
         * 调到 6 留足余量——多出来的流不会自动响，只有真的 play 才会占用。
         */
        const val MAX_STREAMS = 6
        // ⚠️ 不变量（dsh174）：**抢占淡出依赖 ≥2 个并发流槽** —— 新旧两条流会重叠
        // PREEMPT_FADE_MS + SLACK_MS = 50ms（旧的还没 stop，新的已经在播）。
        // 把这个值改小（尤其改成 1）会让 `play()` 在新旧重叠时返回 0，
        // **表现为"气泡出来了但没声音"，且不报任何错**。改小此值必须重审 `stopCurrent`。
        // （同类坑：`GlassTier.ordinal` 的档位顺序 —— 常量之间靠人脑维系的不变量最易静默翻车。）

        /** 读不出时长时按 4 秒算：宁可多占一会儿，也不要让两条语音叠上。 */
        const val FALLBACK_DURATION_MS = 4_000L

        /**
         * 时长的合法下界（dsh205，原来是 200ms）。
         *
         * 200ms 会把"TTS 单字 / 剪短的碎碎念片段"判成**读失败**，然后退回
         * [FALLBACK_DURATION_MS]=4000ms —— 尾部淡出被排到 4 秒后，**等于没淡出**，
         * 片段在非零波形处自然结束就是那声「咔哒」。
         *
         * 实测 GT2 的 `files/audio/` 里就有 **40ms / 110ms / 130ms** 的 wav（32kHz 单声道），
         * 所以下限压到 16ms（一个 60Hz 帧）——低于它的读数按"没读到"处理才合理。
         */
        const val MIN_DURATION_MS = 16L

        /** 时长合法上界，与 `AudioStore.MAX_SECONDS` 对齐（导入侧已经拦过）。 */
        const val MAX_DURATION_MS = 30_000L

        /**
         * 淡出心跳间隔（dsh205）。10ms 一跳：比一帧短，听不出台阶；
         * 又足够密，能把"晚到"的误差压缩在 10ms 以内（旧实现是整条斜坡后移 15ms×n）。
         */
        const val FADE_TICK_MS = 10L

    }
}