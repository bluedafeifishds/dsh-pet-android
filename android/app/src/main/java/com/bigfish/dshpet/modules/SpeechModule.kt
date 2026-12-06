package com.bigfish.dshpet.modules

import android.util.Log
import com.bigfish.dshpet.ModuleIds
import com.bigfish.dshpet.PetMode
import com.bigfish.dshpet.PetHandle
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.PhraseBook
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.PoolRepository
import com.bigfish.dshpet.voice.VoiceLines
import kotlin.random.Random

/**
 * 台词气泡与碎碎念（P2.4 互动池重构后的版本）。
 *
 * 与旧版的区别：旧版只有**一个全局池**、**两个触发点**（定时 + 点击）；
 * 现在按 [PhraseState] 分池，触发点扩到 6 个：
 *
 * | 触发 | 来源 |
 * |---|---|
 * | 待机 / 行走 / 拖动 / 点击 | 本模块每帧比较 `engine.mode` 的跳变（不碰引擎） |
 * | 生气 | [PetEvent.AngerStarted]（服务已经在发） |
 * | 吃食 | [PetEvent.AteStarted]（FeedingModule 新发） |
 * | 菜单 | [PetEvent.MenuOpened]（服务新发） |
 * | 碎碎念 | 本模块的定时器（原来的 20–60 秒） |
 * | 分身互动 / 点击 | [PetEvent.Clicked]（按 `isCompanion` 分池） |
 *
 * **红线：绝不改动 `PetEngine` 的状态机**——所有判断都发生在模块侧，
 * 通过读快照 + 监听事件实现。
 */
class SpeechModule(private val random: Random = Random.Default) : HostBoundModule() {
    override val id = ModuleIds.SPEECH

    private val nextAt = HashMap<Int, Long>()

    /** 上一次看到的引擎模式，用来识别「刚进入某个状态」。 */
    private val lastMode = HashMap<Int, PetMode>()

    /** 每个宠物上次开口的时间，避免 IDLE↔MOVE 抖动时连环说话。 */
    private val lastSpokeAt = HashMap<Int, Long>()

    private var spoken = 0L
    private var byState = 0L

    /**
     * 被 [host] 的 `petSpeechAllowed()` 拦下的条数（198）。
     *
     * **必须有这个计数**：真机上"没听到声音"和"它刚好没说话"用耳朵分不开，
     * 而 dump 里的 `muted` 增长 + 一条日志能直接证明闸门在工作（复核用）。
     */
    private var muted = 0L

    /** dump 用：被拦条数。 */
    val mutedCount: Long get() = muted

    override fun onFrame(pet: PetHandle, dt: Double) {
        if (pet.isCompanion || pet.engine.paused) return
        observeMode(pet)
        ramble(pet)
    }

    /**
     * 引擎模式跳变 → 说对应池的一句。
     *
     * 只有**真的变了**才说：`IDLE` 保持 IDLE 的每一帧都不该说话，
     * 否则气泡会被反复顶掉。
     */
    private fun observeMode(pet: PetHandle) {
        val mode = pet.engine.mode
        val previous = lastMode.put(pet.id, mode)
        if (previous == null || previous == mode) return
        val state = when (mode) {
            PetMode.IDLE -> PhraseState.IDLE
            PetMode.MOVE -> PhraseState.WALK
            // 拖动有**自己的**台词池（内置 drag1「哇，飞起来了！」/ drag2「放我下来啦，我要晕鱼了。」）。
            // ⚠️ 这行以前是 `DRAG, CLICK -> PhraseState.CLICK`，旁边还写着「需求：拖动复用点击台词池」。
            //    那条旧需求用户 2026-11-21 已推翻：「在拖动桌宠在空中的时候说的居然不是拖动的
            //    碎碎念 drag1 和 drag2，而是点击的碎碎念」。别再合回去。
            PetMode.DRAG -> PhraseState.DRAG
            PetMode.CLICK -> PhraseState.CLICK
            // 转身与抛掷没有说话池。
            PetMode.TURN, PetMode.THROWN -> return
        }
        speakState(pet, state, respectingGap = true)
    }

    /** 碎碎念：按配置的间隔说一句（用户 2026-10-25 口径 3–10 分钟，归 `ramble` 池）。 */
    private fun ramble(pet: PetHandle) {
        val config = PoolRepository.current().ramble
        // 「自动」关掉 = 定时器整个停摆。
        if (!config.auto) return
        // **两个输出都关 = 空转**，定时器也不该跑。只要开了一个就继续：
        // 气泡关、语音开 = 只出声不显示字幕（用户的合法组合）。
        if (!config.bubble && !config.voice) return
        val now = host.now()
        val due = nextAt.getOrPut(pet.id) { now + host.options.speechDelayMs(random) }
        if (now < due) return
        nextAt[pet.id] = now + host.options.speechDelayMs(random)
        speakState(pet, PhraseState.RAMBLE, respectingGap = false, withBubble = config.bubble)
    }

    /**
     * 手动说一句（悬浮菜单【立即说一句】）。
     *
     * 与自动的区别：**不受间隔限制**、总开关关着也能用、允许顶掉当前气泡/图片
     * （用户 2026-10-25 的红线「谁最后触发谁顶掉前一个」）。
     *
     * @param petId `dsh285` C3：菜单打开的是**哪一只**就让它说（长按分身时不能说母宠的话与音）。
     *   找不到那只（刚被关掉）才退回母宠，绝不静默什么都不做。
     *
     * ## ⚠️ 这个入口**唯一**的调用方是长按菜单的 `MenuCommand.RAMBLE_SAY`
     *
     * 它最后仍然汇进 [speakState] 的那道统一闸门（`PetModule.petSpeechAllowed`）。也就是说
     * 桌宠被「在本应用里隐藏」或暂停时，从这里叫它说一句会**什么都不发生** —— 而不幸的是，
     * 那个长按菜单在隐藏期间本来就不可达，所以用户**无法分辨**"被闸门吃掉了"和"菜单没生效"。
     * 这条不是 bug，是两条设计撞在一起的结果；记在这里，免得下一个人以为这里坏了。
     *
     * ## 将来给 `sayNow` 加新入口时（比如别处也叫它）
     *
     * **必须在 `sayNow` 自己这里放行**（例如明确接受"用户刚点的、所以允许出声"），
     * **绝不许去改 `speakState` 里那道共享闸门** —— 那道闸门是四条自动发起方（碎碎念 /
     * 状态台词 / 点击 / 菜单事件）能不能出声的唯一真源，改它等于给自动行为开后门。
     * 插件语音同理，但它连 `speakState` 都不经过（在 `PluginHost` 那一层就问过
     * `PluginBridge.speechAllowed()` 了），理由见 `PluginBridge` 的 KDoc。
     */
    fun sayNow(petId: Int = 0) {
        val pet = host.pets.firstOrNull { it.id == petId }
            ?: host.pets.firstOrNull { !it.isCompanion } ?: return
        val config = PoolRepository.current().ramble
        // dsh268：只读诊断 —— 区分"菜单没点到"与"点到了被挡"。
        Log.i("RambleSay", "sayNow enter petId=$petId bubble=${config.bubble} voice=${config.voice}")
        if (!config.bubble && !config.voice) {
            Log.i("RambleSay", "sayNow blocked: bubble=false voice=false")
            return
        }
        speakState(pet, PhraseState.RAMBLE, respectingGap = false, withBubble = config.bubble)
        Log.i("RambleSay", "sayNow speakState returned pet=${pet.id}")
        // 手动说过之后重置自动计时，避免紧接着又自动说一句。
        nextAt[pet.id] = host.now() + host.options.speechDelayMs(random)
    }

    /**
     * 播指定的那一条（P3.1 清债第 2 条：「用户可浏览所有台词，点击哪条就播哪条
     * 对应的语音和文字」）。
     *
     * 文字取自 [VoiceLines]，key 就是同一条录音——**音画天生同源**，不存在配错。
     * 这条是**用户主动触发**，所以按 `PhraseState.MENU`（HIGH 优先级）走：
     * 可以打断正在播的碎碎念，并把旧的彻底 stop。
     */
    fun sayKey(key: String) {
        val text = VoiceLines.textOf(key) ?: return
        val pet = host.pets.firstOrNull { !it.isCompanion } ?: return
        PetRuntime.lastPhraseKey.set(key)
        PetRuntime.lastPhraseState.set(PhraseState.MENU)
        host.showPhrase(pet, text, host.options.speechDurationMs(), withBubble = true)
        // 手动播过之后重置自动计时，避免紧接着又自动说一句。
        nextAt[pet.id] = host.now() + host.options.speechDelayMs(random)
    }

    /**
     * 天气播报（dsh240）：**定向**说某一条预录台词，不走随机池。
     *
     * 为什么单独一个入口而不是复用 [sayKey]：
     * - `sayKey` 是「用户主动试听」，优先级按 `PhraseState.MENU`，且**不该**重置天气节流；
     *   天气播报必须记成 `PhraseState.WEATHER`（dump 里要能看出"这句是天气"），
     *   并且说完要把碎碎念计时往后推 —— 否则天气句结束 1 秒后碎碎念就会接上。
     * - 走 [PhraseState.WEATHER] ⇒ 服务侧 `priorityOf()` 已把它归 HIGH：可以打断碎碎念，
     *   碎碎念永远打不断它。
     *
     * 用户把这条台词在设置里关掉（`hiddenBuiltin`）时，`phrasesFor` 里就没有它的文本 ⇒ 直接不播。
     */
    fun sayWeather(key: String, withVoice: Boolean = true) {
        val text = VoiceLines.textOf(key)
        if (text == null) {
            Log.i("WeatherSay", "blocked reason=noText key=$key")
            return
        }
        val pet = host.pets.firstOrNull { !it.isCompanion }
        if (pet == null) {
            Log.i("WeatherSay", "blocked reason=noPet key=$key")
            return
        }
        if (!host.petSpeechAllowed()) {
            Log.i("WeatherSay", "blocked reason=muted key=$key")
            return
        }
        // 只播"用户没关掉"的那条：隐藏 = hiddenBuiltin 过滤后不在可见内置表里。
        if (text !in host.phrasesFor(PhraseState.WEATHER, pet)) {
            Log.i("WeatherSay", "blocked reason=hidden key=$key")
            return
        }
        Log.i("WeatherSay", "speak key=$key voice=$withVoice")
        PetRuntime.lastPhraseKey.set(key)
        PetRuntime.lastPhraseState.set(PhraseState.WEATHER)
        // 无语音模式：气泡固定 4.5 秒（用户口径），仍按 WEATHER=HIGH 走。
        val duration = if (withVoice) host.options.speechDurationMs() else WEATHER_MUTE_BUBBLE_MS
        host.showPhrase(pet, text, duration, withBubble = true, withVoice = withVoice)
        // 与 sayNow 一致：手动/定向播完之后重置自动碎碎念计时，避免紧接着又自动说一句。
        nextAt[pet.id] = host.now() + host.options.speechDelayMs(random)
    }


    /**
     * dsh256：**试听专用**：不做 hiddenBuiltin 过滤、强制出声。
     *
     * 与 [sayWeather] 的差别只在"试听"场景：用户点哪条就想听哪条，
     * 即使那条被「内置台词屏蔽」隐藏了也要能试听；正常天气播报仍走 [sayWeather]。
     */
    fun sayWeatherPreview(key: String) {
        val text = VoiceLines.textOf(key)
        if (text == null) {
            Log.i("WeatherSay", "blocked reason=noText key=$key preview=true")
            return
        }
        val pet = host.pets.firstOrNull { !it.isCompanion }
        if (pet == null) {
            Log.i("WeatherSay", "blocked reason=noPet key=$key preview=true")
            return
        }
        if (!host.petSpeechAllowed()) {
            Log.i("WeatherSay", "blocked reason=muted key=$key preview=true")
            return
        }
        Log.i("WeatherSay", "speak preview key=$key voice=true")
        PetRuntime.lastPhraseKey.set(key)
        PetRuntime.lastPhraseState.set(PhraseState.WEATHER)
        host.showPhrase(pet, text, host.options.speechDurationMs(), withBubble = true, withVoice = true)
        nextAt[pet.id] = host.now() + host.options.speechDelayMs(random)
    }

    override fun onEvent(event: PetEvent) {
        when (event) {
            is PetEvent.Clicked ->
                speakState(
                    event.pet,
                    if (event.pet.isCompanion) PhraseState.COMPANION else PhraseState.CLICK,
                    // 用户点了就要立刻有反应，不受间隔限制。
                    respectingGap = false,
                )
            is PetEvent.AngerStarted -> speakState(event.pet, PhraseState.ANGRY, respectingGap = false)
            is PetEvent.AteStarted -> speakState(event.pet, PhraseState.EAT, respectingGap = false)
            is PetEvent.MenuOpened -> speakState(event.pet, PhraseState.MENU, respectingGap = true)
            else -> Unit
        }
    }

    override fun onOptionsChanged() {
        // 新的间隔/新的池从下一句开始生效，不用等重启。
        nextAt.clear()
        lastMode.clear()
    }

    override fun onDisable() {
        host.pets.forEach { host.clearPhrase(it) }
        nextAt.clear()
        lastMode.clear()
        lastSpokeAt.clear()
    }

    /**
     * **立刻闭嘴**（dsh113 锁屏防扰民）：清掉所有待说的定时、气泡与状态记忆。
     *
     * 用户原话：「手机锁屏状态下（屏幕黑了），我们的桌宠居然还在后台继续播放碎碎念语音，
     * 半夜吓死个人！」光 `voicePlayer.silence()` 不够——`nextAt` 里还排着"下一句什么时候说"，
     * 灭屏后一两秒它又会自己开口。所以这里必须把**计时器本身**清掉。
     */
    fun hush() {
        host.pets.forEach { host.clearPhrase(it) }
        nextAt.clear()
        lastMode.clear()
    }

    override fun diagnostics() = "spoken=$spoken byState=$byState muted=$muted"

    /**
     * 说一句 [state] 的台词。池为空（或该状态关着）就什么都不做。
     *
     * [respectingGap] 为真时，同一个宠物 [STATE_GAP_MS] 内不重复开口——
     * 状态抖动（IDLE→MOVE→IDLE）不该变成连珠炮。
     */
    private fun speakState(
        pet: PetHandle,
        state: PhraseState,
        respectingGap: Boolean,
        withBubble: Boolean = true,
    ) {
        // 198：**宠物自己开口的闸门**。放在这里而不是每个调用点，是因为四条入口
        // （自动碎碎念 / 状态台词 / `sayNow` / `onEvent`）全部汇进本函数 ——
        // 一处判断就不会漏。`sayKey()`（用户主动试听）**故意不经过这里**。
        //
        // 隐藏期间连气泡一起不出：用户看不见宠物，浮一行字更奇怪（197 已经拦了气泡窗口，
        // 这里从更上游拦住，连"算了这句再排下一句"的记账都不做）。
        if (!host.petSpeechAllowed()) {
            muted++
            host.noteSpeechMuted()
            return
        }
        val lines = host.phrasesFor(state, pet)
        if (lines.isEmpty()) return
        val now = host.now()
        if (respectingGap) {
            // 注意：**没有上一次记录时不能被挡**。早先写成 `?: 0L` 让 now−0 < 1200 的
            // 头 1.2 秒整体哑掉（服务刚起来时 clock 可能就几百毫秒）。
            val last = lastSpokeAt[pet.id]
            if (last != null && now - last < STATE_GAP_MS) return
        }
        val line = PhraseBook.pick(lines, random) ?: return
        lastSpokeAt[pet.id] = now
        spoken++
        byState++
        // 记下这句对应的录音 key（用户自写台词 -> null，即"只出文字"），供 dump 观测。
        PetRuntime.lastPhraseKey.set(VoiceLines.keyOfText(line))
        // 状态决定音频优先级：自动碎碎念不许打断别人，用户互动可以打断碎碎念。
        PetRuntime.lastPhraseState.set(state)
        host.showPhrase(pet, line, host.options.speechDurationMs(), withBubble = withBubble)
    }

    companion object {
        /** 状态跳变时两次开口的最小间隔。 */
        const val STATE_GAP_MS = 1200L

        /** 无语音模式的气泡时长（用户 2026-12-06 口径：4.5 秒淡出）。 */
        const val WEATHER_MUTE_BUBBLE_MS = 4_500L
    }
}