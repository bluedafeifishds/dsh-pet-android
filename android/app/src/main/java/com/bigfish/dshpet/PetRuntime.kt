package com.bigfish.dshpet

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow

data class RuntimeState(val running: Boolean = false, val paused: Boolean = false,
                        val error: String? = null, val companions: Int = 0,
                        val modules: List<String> = emptyList())

object PetRuntime {
    val state = MutableStateFlow(RuntimeState())

    /**
     * 当前形象可用的动作清单（dsh116）。
     *
     * 由服务在「素材装载 / 换形象」后发布，设置页直接读它画动作选择器——
     * 这样 UI 不必自己解析 manifest，也不会出现"设置页看到的和宠物实际能播的不一致"。
     * 已经是**带 group 的原始清单**，过滤交给 `ActionCatalog.select`（数据层过滤）。
     */
    val actionClips = MutableStateFlow<List<com.bigfish.dshpet.actions.ActionClip>>(emptyList())

    /**
     * 218：服务侧已按 `ActionPurpose` 分好的池。
     *
     * `actionClips` 是**原始清单**；互动池「全部动作/全部喂食」若自己再调
     * `ActionCatalog.select`，同一份数据就有两个过滤入口。这里由服务在
     * `publishActionClips()` 里一次算好，UI 只读结果。
     */
    val actionPool = MutableStateFlow<List<com.bigfish.dshpet.actions.ActionClip>>(emptyList())
    val actionFeeding = MutableStateFlow<List<com.bigfish.dshpet.actions.ActionClip>>(emptyList())
    /** 219：只含 random/events 等非核心组的“动作”随机池；四类权重/查看弹窗用它。 */
    val actionActs = MutableStateFlow<List<com.bigfish.dshpet.actions.ActionClip>>(emptyList())

    /**
     * dsh253：当前形象的台词来源（UI 用它在"这个形象没有自带台词"时给提示）。
     *
     * 只发布**事实**，不发布结论文案：提示的文案在 `strings_pool.xml` 里定义一次。
     */
    data class SkinPhraseInfo(
        /** 当前激活形象（null = 内置）。 */
        val skinId: String? = null,
        /** 该形象有没有自带台词（内置形象 = false，因为内置语料不算"包自带"）。 */
        val hasOwnPhrases: Boolean = false,
    )

    val skinPhraseInfo = MutableStateFlow(SkinPhraseInfo())
    val draws = AtomicLong()
    val windowCount = AtomicInteger()
    /** Window geometry transactions: the counter that shows the resize churn is gone. */
    val windowOps = AtomicLong()
    /** Bubble windows created; stays 0 while the speech module is disabled. */
    val bubbles = AtomicLong()
    /** Frames the decoder was not ready for. The display keeps the previous frame. */
    val staleFrames = AtomicLong()
    /** Last phrase drawn, so device tests can verify a user-edited pool. */
    val lastPhrase = AtomicReference("")

    /**
     * 正在显示这句台词对应的录音 key（P3.1）。
     *
     * 语音层按**文本反查 key**（`VoiceLines.keyOfText`）来播，这里只留一份给 dump
     * 观测用：`voiceKey=none` 表示这句是用户自写的、没有配套录音。
     */
    val lastPhraseKey = AtomicReference<String?>(null)

    /**
     * 正在播报的台词状态（P3.1 音频抢占用）。
     *
     * `SpeechModule` 在调 `showPhrase` 前写入；服务据此判断这条语音是
     * **用户主动互动**（可打断碎碎念）还是**自动碎碎念/自动行为**（不许打断任何东西）。
     */
    val lastPhraseState = AtomicReference<com.bigfish.dshpet.pool.PhraseState?>(null)

    val audioPlays = AtomicLong()
    val audioError = MutableStateFlow(false)

    /**
     * dsh241 天气播报请求（UI/定时器 → 服务）。
     *
     * 为什么走进程内 StateFlow 而不是让页面直接 `PetOverlayService.command`：
     * 现有架构判据 `WeatherWiringTest` 明确「页面不许碰 Overlay」；而且"页面 / 菜单 / 定时"
     * 三条入口需要共用同一份节流账本。服务侧 collect 后调 `SpeechModule.sayWeather`，
     * 消费完置回 null。
     */
    val weatherSpeech = MutableStateFlow<com.bigfish.dshpet.weather.WeatherSpeechRequest?>(null)

    /**
     * dsh249：**试听**通道（天气页「试听台词」用）：key to 是否出声。
     *
     * 与 [weatherSpeech] 的区别：**不走 WeatherPipeline**（无冷却、不写状态），
     * 服务直接 `sayWeather`；只用于试听，**不接管正常天气播报**。
     */
    val weatherPreview = MutableStateFlow<Pair<String, Boolean>?>(null)

    /**
     * 最近一次素材包导入的摘要（P4 阶段 C 观测口）。
     *
     * 形如 `clips=11 keptFrames=660 bytes=31.2MB elapsed=4200ms copyMode=STREAM heapPeak=48.1MB`。
     * 形如 `failed:IOException` 表示失败；`cleared` 表示手动清掉。
     */
    val lastImport = AtomicReference("never")

    /**
     * 行为状态的**并行投影**结果（P4 阶段 D）。
     *
     * 形如 `idle` / `move+attached` / `drag`。由 [com.bigfish.dshpet.state.PetStateProjector]
     * 从现有隐式状态推导，**只读、不影响行为**——这一阶段只是让"它现在在干什么"变得可见，
     * 等真机 dump 稳定后再逐模块让状态机接管。
     */
    val petState = AtomicReference("idle")

    /** 投影结果是否自洽（如 DRAG 不该同时有 CLICK）。false 说明投影规则有洞。 */
    val petStateOk = AtomicReference(true)

    // ---- 局部触摸区（contentInsets）的运行时状态 -------------------------------
    /** 反射挂 OnComputeInternalInsetsListener 的结果：installed / fail:<异常>:<消息> / vto-dead。 */
    val regionProbe = AtomicReference("idle")
    /** 回调次数。装上了但恒为 0 = 系统根本没问过我们，等于没生效。 */
    val regionCallbacks = AtomicInteger()

    /**
     * 最近一次**开机自启**的结果（问题 6：绝不静默失败）。
     *
     * 形如 `ok:BOOT_COMPLETED` / `off:bootStart` / `nooverlay` / `refused:<异常名>`。
     * `dumpsys activity service` 与设置页的「权限与兼容性」都读它 —— 重启后宠物没出现时，
     * 这一行直接说明是「广播没到」「开关没开」「没授权」还是「系统拒绝后台启动」。
     */
    val bootNote = AtomicReference("never")

    /**
     * 我们自己的应用此刻在不在前台（196）。
     *
     * 谁写：`MainActivity.onResume/onPause`（全库唯一 Activity，已核实）。
     * 谁读：`PetOverlayService.applyInAppHidden()` —— 它是"应用内隐藏"的两个输入之一
     * （另一个是设置 `hideInApp`）。
     *
     * ## 为什么不全靠命令通道带值
     *
     * 命令通道只在**服务已经在跑**时才发（避免为了一条状态把服务拉起来）。但"用户在应用里
     * 点【启动】"这一刻服务还没跑、应用**是**前台：若只靠命令，宠物会当着用户的面出现在
     * 应用里并挡住按钮 —— 正是这次要修的缺陷。所以状态放进程内，服务启动时能直接读到。
     *
     * ⚠️ 这**不是**第二个真相：真正的合成只有 `applyInAppHidden()` 一处；
     * 命令带的那份 extra 只是"叫醒服务重算"的载荷，读的仍是这里。
     */
    val appForeground = AtomicBoolean(false)

    /**
     * 用户筛的**第三方**应用此刻在不在前台（200 前台应用感知）。
     *
     * 谁写：无障碍服务 `IslandA11yService.onAccessibilityEvent`（事件驱动），
     * 以及 `onUnbind/onDestroy`（无障碍被关/被杀时清零，宁可多显示不可永久藏着）。
     * 谁读：`PetOverlayService.applyInAppHidden()` —— 与 [appForeground] **并列的两个输入**，
     * 在那一处 OR 成最终态。
     *
     * ## ⚠️ 为什么必须与 [appForeground] 分开
     *
     * 两者回答的不是同一个问题：
     * - [appForeground]：「我们自己的应用是不是在前台」—— 信号源是 Activity 生命周期；
     * - 本字段：「用户挑的第三方应用是不是在前台」—— 信号源是无障碍事件。
     *
     * 合并成一个判断会让两条一起失效：GT8 真机实测过系统把无障碍关掉
     * （`docs\05_方案与对账\DIAG_GT8无障碍被系统关闭.md`），那一刻若同源，
     * 用户会连「应用内隐藏」一起丢 —— 那是 196 已经交付且验收过的功能。
     *
     * 放进程内的理由与 [appForeground] 相同：服务没跑时也要能读到（服务启动瞬间补算一次）。
     */
    val watchedForeground = AtomicBoolean(false)

    /**
     * 「前台应用感知」当前要监视的包名集合（200），由 [PetOverlayService.reloadOptions] 灌入。
     *
     * 为什么要放进程内而不是让无障碍服务自己读设置：`onAccessibilityEvent` 是热路径，
     * 一次设置读取就是一次 `pet.json` 解析 + 一堆字符串操作，**绝不能在回调里做**。
     * 这里只允许一次 `Set.contains`。
     *
     * 开关关掉时服务会把这里清成空集 ⇒ 回调立刻短路（`isEmpty()` 早退），
     * 不会出现"开关关了还在后台算"的空转。
     */
    val watchedApps: AtomicReference<Set<String>> = AtomicReference(emptySet())
}
