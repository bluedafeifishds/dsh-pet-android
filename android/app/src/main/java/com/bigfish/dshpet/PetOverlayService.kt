package com.bigfish.dshpet

import com.bigfish.dshpet.diag.diagAddView
import com.bigfish.dshpet.diag.diagRemoveView
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.bigfish.dshpet.modules.ClickSoundModule
import com.bigfish.dshpet.modules.CollisionModule
import com.bigfish.dshpet.modules.CompanionModule
import com.bigfish.dshpet.modules.FeedingModule
import com.bigfish.dshpet.modules.IdleModule
import com.bigfish.dshpet.modules.ModuleFactory
import com.bigfish.dshpet.lifecycle.AppHideFusion
import com.bigfish.dshpet.lifecycle.AttachmentRegistry
import com.bigfish.dshpet.lifecycle.ScreenPowerPolicy
import com.bigfish.dshpet.lifecycle.SelfHealPolicy
import com.bigfish.dshpet.lifecycle.WindowHealth
import com.bigfish.dshpet.lifecycle.WindowHealthProbe
import com.bigfish.dshpet.physics.EdgeAttachController
import com.bigfish.dshpet.physics.PetGeometrySource
import com.bigfish.dshpet.physics.PhysicsFlags
import com.bigfish.dshpet.state.PetStateProjector
import com.bigfish.dshpet.voice.DurationProvider
import com.bigfish.dshpet.voice.VoiceArbitration
import com.bigfish.dshpet.voice.VoicePlayer
import java.io.File
import com.bigfish.dshpet.modules.ModuleHost
import com.bigfish.dshpet.modules.ModuleRegistry
import com.bigfish.dshpet.modules.PetEvent
import com.bigfish.dshpet.modules.SpeechModule
import com.bigfish.dshpet.modules.WanderModule
import com.bigfish.dshpet.plugin.PluginBridge
import com.bigfish.dshpet.plugin.api.NotifyResult
import com.bigfish.dshpet.plugin.api.SpeakResult
import com.bigfish.dshpet.config.ConfigMigrator
import com.bigfish.dshpet.pool.ImageEvent
import com.bigfish.dshpet.actions.ActionClip
import com.bigfish.dshpet.actions.ActionCatalog
import com.bigfish.dshpet.actions.ActionConfig
import com.bigfish.dshpet.actions.ActionConfigStore
import com.bigfish.dshpet.actions.ActionMenu
import com.bigfish.dshpet.actions.ActionPurpose
import com.bigfish.dshpet.actions.ActionSettings
import com.bigfish.dshpet.actions.ActionTempoKind
import com.bigfish.dshpet.actions.ActionTempoPolicy
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.PoolRepository
import com.bigfish.dshpet.pool.PoolRules
import com.bigfish.dshpet.assets.pipeline.AssetLayout
import com.bigfish.dshpet.skin.SkinCatalog
import com.bigfish.dshpet.skin.SkinManifest
import com.bigfish.dshpet.skin.SkinResult
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.VoiceBindingStore
import java.io.FileDescriptor
import java.io.PrintWriter
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * The single in-process overlay host. It owns the pets (0 is the mother, 1..4
 * are baby whales), their windows, the shared decoder and the module registry;
 * optional behaviour lives in modules that are only built while enabled.
 */
class PetOverlayService : Service(), Choreographer.FrameCallback, ModuleHost,
    PetView.Listener, RiceView.Listener {
    companion object {
        /** 吸附的最大松手速度（引擎单位/秒）。超过它算「甩」，走抛掷反弹，不吸附。 */
        private const val SNAP_MAX_SPEED = 700.0

        /** 帧循环看门狗周期。1 秒一次足够：断链后最多晚 1 秒恢复，正常时是空操作。 */
        private const val FRAME_WATCHDOG_MS = 1000L
        const val START = "pet.START"
        const val PAUSE = "pet.PAUSE"
        const val RESUME = "pet.RESUME"
        const val STOP = "pet.STOP"
        const val RESET = "pet.RESET"

        /**
         * C5 应用重置的第一段：**拆除运行中的宠物，但保留服务**。
         *
         * 为什么不是 `STOP`：`STOP` 会 `stopSelf()`，而销毁是异步投递的，`onDestroy` 里
         * `rememberPositions()` 会把旧位置写回 `settings/pet.json` —— 与"删完再重建"没有先后保证。
         * 这里要的是"主线程同步拆完、服务还活着、通知还在"，删除结束后由调用方发 `START` 重建。
         */
        const val RESET_BEGIN = "pet.RESET_BEGIN"

        /** `RESET_BEGIN` 的回执口（明确回执，不靠时间猜）。 */
        const val EXTRA_RESET_ACK = "pet.RESET_ACK"

        /**
         * START 的可选附加项：标记这条启动来自开机自启。
         *
         * 用 extra 而不是第二个 action，是为了让「开机」与「用户点启动」在服务里只差
         * 一个初始位置，其余路径完全一致 —— 多开一条 action 只会多出一条没人测的分支。
         */
        const val EXTRA_FROM_BOOT = "pet.FROM_BOOT"

        /** 从菜单打开全屏页时，指定落到哪一页（值见 [EXTRA_PAGE_PHRASE_PICK]）。 */
        const val EXTRA_PAGE = "pet.PAGE"

        /** 「选择台词」页。 */
        const val EXTRA_PAGE_PHRASE_PICK = "phrase-pick"

        /** dsh117：`--es pet.PAGE physics` 直达【物理与互动】（调试/验证 Compose 页面用）。 */
        const val EXTRA_PAGE_PHYSICS = "physics"

        /** dsh118：`--es pet.PAGE pool` 直达【互动池】（验证文字/图片两个分类）。 */
        const val EXTRA_PAGE_POOL = "pool"

        /** 播某一条指定录音（key 走 [EXTRA_VOICE_KEY]）。 */
        const val SAY_KEY = "pet.SAY_KEY"

        /**
         * dsh240 天气播报：天气页拿到结果后发这条命令（key 走 [EXTRA_VOICE_KEY]）。
         *
         * 与 [SAY_KEY] 分开是因为语义不同：用户主动试听 → MENU 优先级、不重置天气节流；
         * 天气播报 → `PhraseState.WEATHER`（HIGH，可打断碎碎念）且说完要推后碎碎念计时。
         */
        const val WEATHER_SAY = "pet.WEATHER_SAY"

        const val EXTRA_VOICE_KEY = "pet.VOICE_KEY"
        const val SPAWN = "pet.SPAWN"

    /** 只弹「生成子代理 / 再来一只」的形象列表（快捷操作卡片的按钮用，`dsh275`）。 */
    const val PICK = "pet.PICK"
        const val EXIT = "pet.EXIT"

        /** 喂一碗白饭（需求 5）：设置页按钮与长按菜单都走这一条。 */
        const val FEED = "pet.FEED"

        /**
         * 设置页里"点一下就播这个动作"（dsh116 动作选择器的预览）。
         *
         * 走服务而不是在 Activity 里自己搭播放器：动作的渲染/时长/贴墙倾斜全在服务侧，
         * 预览必须与真实播放**同一条路径**，否则"预览能播、真正触发不播"这种鬼故事迟早出现。
         */
        const val PREVIEW_CLIP = "pet.PREVIEW_CLIP"
        const val EXTRA_CLIP_ID = "pet.CLIP_ID"

        /** 设置页保存动作配置后发一条：服务重读 `actions.json` 并立刻生效。 */
        const val RELOAD_ACTIONS = "pet.RELOAD_ACTIONS"
        /** 装扮变更（P3 第 16 条）：装扮页保存后发这条，服务侧重读造型并重画。 */

        /**
         * dsh228：**素材目录变了**（装形象包 / 并入增补卷 / 删除形象）≠ **换形象**。
         *
         * 旧实现（dsh153）只有 `RELOAD_SKIN`，而且安装点用
         * `if (activeId == 装进去的 entry.id)` 才发 —— 等于把两件事当成一件：
         * 装的是内置形象、或装的是另一个形象时，**这条路径直接不触发**，
         * 服务里的 catalog 仍是旧动作表。用户看到的就是「1.09 GB 装好了，全部动作还是 12 条」
         * （2026-11-21 真机复现：`clips=12` 而 `已就绪（1090 MB）`）。
         *
         * 所以这条命令的语义是「**素材目录变了，重扫一遍**」，**与 activeId 无关**：
         * - 装着的是当前形象 → 重建 catalog 并就地换掉（位置按归一化坐标保持）；
         * - 装着的是别的形象 / 内置形象 → 至少把动作表重新发布一次（幂等、零成本）。
         *
         * **重扫在后台线程做**（官方素材包 2.5 万个文件，要扫目录 + 量首帧），
         * 回到主线程才换 catalog —— 不能卡在"安装完成"那一刻。
         */
        const val RESCAN_ASSETS = "pet.RESCAN_ASSETS"

        /**
         * dsh126：语音生成进度球（用户要求「悬浮球进度」）。
         *
         * 设计取舍：进度球挂在**服务**的覆盖窗口上，而不是编辑页里，因为用户可能一边生成
         * 一边切走应用；页内进度会随 Activity 一起消失，覆盖窗不会。
         */
        const val TTS_PROGRESS = "pet.TTS_PROGRESS"
        const val EXTRA_TTS_DONE = "pet.TTS_DONE"
        const val EXTRA_TTS_TOTAL = "pet.TTS_TOTAL"
        const val EXTRA_TTS_RUNNING = "pet.TTS_RUNNING"

        /**
         * 唤起应用内全屏界面（MainActivity）时由 Activity 发出：悬浮窗菜单必须
         * **立刻关闭销毁**、桌宠恢复待机（用户 2026-10-25 架构铁律第 3 条）。
         *
         * 不复用 `MenuCommand.CLOSE_MENU`：那条走的是菜单内部命令通道，前提是菜单
         * 已经开着；这条是「从外部无条件收摊」，服务没起来时也不该把进程拉起来。
         */
        const val HIDE_MENU = "pet.HIDE_MENU"

        /**
         * 196：**我们自己的应用在前台/离开前台**（用户 2026-12-03 裁决「我们自己的应用在前台时，
         * 桌宠隐藏」）。
         *
         * 载荷是 [EXTRA_APP_FOREGROUND]（true/false）。真正的状态放在
         * `PetRuntime.appForeground`（见那边的 KDoc：服务没跑时也要能读到，否则
         * 「在应用里点启动」会让宠物当着用户的面挡住按钮）。
         *
         * ⚠️ 这条命令**不需要 catalog**：它只读/改窗口 flag 与 visibility，不碰形象、动作、
         * 解码器。所以它必须在 `onStartCommand` 的 `catalogReady()` 闸门**之前**处理 ——
         * 否则服务没跑时会被记一条「command dropped」噪音日志并 `stopSelf()`。
         */
        const val APP_FOREGROUND = "pet.APP_FOREGROUND"
        private const val EXTRA_APP_FOREGROUND = "pet.APP_IN_FOREGROUND"

        /**
         * 200：**用户筛的第三方应用**在前台/离开前台。
         *
         * 载荷是 [EXTRA_WATCHED_FOREGROUND]（true/false），真源在
         * `PetRuntime.watchedForeground`（理由与 [APP_FOREGROUND] 相同：服务没跑时也要读得到）。
         *
         * ⚠️ 与 [APP_FOREGROUND] **并列、不合并**：一个回答"我们自己的应用在前台"，
         * 一个回答"别人在前台"。两条各自独立，只在 `applyInAppHidden()` 里 OR 成一次最终态。
         * 同理这条也**不需要 catalog**，必须在 `catalogReady()` 闸门之前处理。
         */
        const val WATCHED_FOREGROUND = "pet.WATCHED_FOREGROUND"
        private const val EXTRA_WATCHED_FOREGROUND = "pet.WATCHED_IN_FOREGROUND"
        private const val CHANNEL = "pet-running"

/**
 * 插件提醒的**独立**通知渠道（199）。
 *
 * 为什么不复用 [CHANNEL]：那条挂的是前台服务的常驻通知（`notify(1, …)`，`IMPORTANCE_LOW`、
 * 静默、不可划掉）。插件提醒是普通提醒，两者混在一个渠道里，用户对任一条的
 * 重要性设置都会连带影响另一条（在最坏情况下关掉一个就等于关掉另一个）。
 *
 * 渠道 id 一旦创建会被系统记住（卸载重装也在）⇒ **定了就别改**，要重置重要性只能换 id。
 */
private const val PLUGIN_CHANNEL = "plugins"
        private const val TAG = "PetOverlay"

        /** About 26 decoded frames; the cache is measured in bytes, not entries. */
        private const val FRAME_BUDGET_BYTES = 24L * 1024 * 1024

        /** Frames decoded ahead of every pet's play head. */
        private const val LOOKAHEAD = 4

        /** First frames of each tap animation, decoded while nothing is happening. */
        private const val WARM_FRAMES = 2

        /** One decode loop keeps a full house of five pets inside its budget. */
        private const val DECODE_THREADS = 1

        /** 欢迎语在气泡里多停一会儿：它每次启动只说一次，读不完就可惜了。 */
        private const val WELCOME_MILLIS = 4500L

        // ── 已删除：MENU_LEAVE_CLOSE_DP / MENU_DISTANCE_CHECK_MS（dsh238，2026-11-21）────
        //
        // 「走远自动关」整条路已删，**不是调参，是这条路没有场景了**：
        // 1. 用户 2026-11-21 的原话给了结论：「删掉之后并不会有影响，因为呼出菜单后
        //    要是想移动桌宠，**碰触（活动）到桌宠的同时菜单会自动关闭**。」
        //    ⚠️ 但他说的这条实测路径是 **`WATCH_OUTSIDE_TOUCH`**（点到菜单窗口外），
        //    **不是"碰到宠物本身"** —— `PetView.menuOpen` 期间宠物窗口一条触摸都不接
        //    （dsh109 的修法）。这条区别必须留着，否则将来菜单改成跟随宠物/全屏时，
        //    会有人以为"点宠物就会关"这条兜底还在。
        // 2. 它和问题 3（菜单不冻结、宠物能走动）互相排斥：走远的前提是"它能走远"，
        //    而实测这块屏幕上"从屏幕中部开菜单，一辈子最多走 412 引擎单位 < 阈值 479.6"
        //    ⇒ 它永远不触发，留着只会让下一个人以为它在工作。
        // 3. 唯一的活口（息屏再解锁）已经被"解锁自动关菜单"接管。
        //
        // ⚠️ **不自动关的前提是"点外面能关"这条路始终有效**（`WATCH_OUTSIDE_TOUCH`）。
        // 如果哪天它被去掉，这条要重新评估是否需要距离兜底。

        fun command(
            context: Context,
            action: String,
            fromBoot: Boolean = false,
            voiceKey: String? = null,
            clipId: String? = null,
            ttsDone: Int = 0,
            ttsTotal: Int = 0,
            ttsRunning: Boolean = false,
            appForeground: Boolean = false,
            watchedForeground: Boolean = false,
            resetAck: android.os.ResultReceiver? = null,
        ) {
            try {
                val intent = Intent(context, PetOverlayService::class.java).setAction(action)
                if (resetAck != null) intent.putExtra(EXTRA_RESET_ACK, resetAck)
                // 开机自启要把「这条命令是开机来的」带进服务：只有开机这条路把宠物放
                // 屏幕中央，用户在应用里点「启动」仍然回到上次待的地方（用户 2026-10-25）。
                if (fromBoot) intent.putExtra(EXTRA_FROM_BOOT, true)
                // 「选择台词」页点某一条：要播的那条录音 key 随命令带进来。
                if (voiceKey != null) intent.putExtra(EXTRA_VOICE_KEY, voiceKey)
                // dsh116 动作预览：要点播的那个 clipId 随命令带进来。
                if (clipId != null) intent.putExtra(EXTRA_CLIP_ID, clipId)
                if (action == TTS_PROGRESS) {
                    intent.putExtra(EXTRA_TTS_DONE, ttsDone)
                    intent.putExtra(EXTRA_TTS_TOTAL, ttsTotal)
                    intent.putExtra(EXTRA_TTS_RUNNING, ttsRunning)
                }
                // 196：前后台状态随命令带进来。**同时**写进程内状态，理由见
                // `PetRuntime.appForeground` 的 KDoc（服务没跑时也要留着，供启动瞬间读）。
                if (action == APP_FOREGROUND) {
                    PetRuntime.appForeground.set(appForeground)
                    intent.putExtra(EXTRA_APP_FOREGROUND, appForeground)
                }
                // 200：同理。第三方应用前后台也写进程内状态（无障碍服务是调用方）。
                if (action == WATCHED_FOREGROUND) {
                    PetRuntime.watchedForeground.set(watchedForeground)
                    intent.putExtra(EXTRA_WATCHED_FOREGROUND, watchedForeground)
                }
                when (action) {
                    STOP -> context.stopService(intent)
                    START -> ContextCompat.startForegroundService(context, intent)
                    else -> context.startService(intent)
                }
            } catch (e: RuntimeException) {
                Log.e(TAG, "Service command failed", e)
                // 问题 6：把失败原因留下来，而不是只打一行日志让用户去翻 logcat。
                PetRuntime.bootNote.set("refused:${e.javaClass.simpleName}")
                PetRuntime.state.value = PetRuntime.state.value.copy(error = context.getString(R.string.start_failed))
            }
        }

        private val MODULE_FACTORIES = listOf(
            ModuleFactory(ModuleIds.WANDER) { WanderModule() },
            ModuleFactory(ModuleIds.SPEECH) { SpeechModule() },
            ModuleFactory(ModuleIds.CLICK_SOUND) { ClickSoundModule() },
            ModuleFactory(ModuleIds.COMPANION) { CompanionModule() },
            ModuleFactory(ModuleIds.COLLISION) { CollisionModule() },
            ModuleFactory(ModuleIds.FEEDING) { FeedingModule() },
            ModuleFactory(ModuleIds.IDLE) { IdleModule() },
        )
    }

    /** Android-side attachment of a pet: window, view, bubble, decoder cursor. */
    private class Surface(val handle: PetHandle, intervalMs: Long) {
        var view: PetView? = null
        var params: WindowManager.LayoutParams? = null
        var cursor: FrameLoader.Cursor? = null
        var bubble: BubbleView? = null
        var scale = 1.0
        var dismissBubble: Runnable? = null

        /** 最近一次摆放用到的眩晕摇摆（世界源像素），以及历史峰值——dump 取证用。 */
        var swayNow = 0.0
        var swayPeak = 0.0

        /** 窗口重排节流（回炉问题 4）：MOVE 事件再密，updateViewLayout 也不会超过 60fps。 */
        val layout = LayoutThrottle(intervalMs)

        /**
         * 最近一次真正落到系统里的**屏幕**摆放（含留边）。真机验收靠它换算点击点：
         * 引擎坐标是"世界像素"，窗口矩形才是屏幕像素，两者之间还有旋转外接框的 pivot，
         * 只靠 dumpsys 的 mAttrs 猜会算错（本轮就为此绕过一次弯路）。
         */
        var winX = 0
        var winY = 0
        var winW = 0
        var winH = 0

        /**
         * 上一次真正渲染的 clip id。换段（尤其是**按下起手** idle→drag）会同时改窗口的
         * x/y/宽/高——idle crop 252×274、drag crop 264×308，一次跳 12×34。这种「尺寸突变」
         * 如果被 16ms 节流挡下，画面已经按新 clip 画了、窗口还是旧尺寸，第一帧就会错位再跳，
         * 手感上正是用户报的「长按开始拖动第一瞬间卡顿」。所以换段那一次必须立刻落地。
         */
        var lastClipId = ""

        /**
         * 渲染漂移：**期望窗口位置**减去**已经落到系统里的窗口位置**。
         * 窗口位置是异步 IPC + 16ms 节流的，而精灵是按新 clip 同步画的，
         * 两者一旦不同步，宠物在屏幕上就会「跳一下」——用户肉眼看到的喂食弹跳
         * 就是它（物理坐标明明锁死了）。[driftPeak] 记住整段进食期间的最大偏移，
         * 这样 2.4 秒里哪怕只抖一两帧也逃不掉。
         */
        var driftX = 0
        var driftY = 0
        var driftPeakX = 0
        var driftPeakY = 0
    }

    /** 一碗白饭的窗口：视图 + 布局参数 + 它被缩放到的比例。 */
    private class RiceWindow(val rice: Rice, intervalMs: Long) {
        var view: RiceView? = null
        var params: WindowManager.LayoutParams? = null
        var scale = 1.0

        /** 拖饭时同样节流：一次拖动不该把主线程钉在 IPC 上。 */
        val layout = LayoutThrottle(intervalMs)
    }

    private val handler = Handler(Looper.getMainLooper())

    /** dsh241：天气定时器（Handler + 墙钟，理由见 `WeatherSchedule` 的 KDoc）。 */
    private val weatherScheduleRunnable = Runnable { fireWeatherSchedule() }

    /** dsh241：亮屏补偿 —— 定点模式错过 ≤3 小时内补报一次（用户口径）。 */
    private val weatherScreenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_ON) return
            val o = preferences.options()
            if (!o.weatherEnabled) return
            val state = com.bigfish.dshpet.weather.WeatherStateStore.load(filesDir)
            val catchUp = com.bigfish.dshpet.weather.WeatherSchedule.shouldCatchUp(
                o.weatherScheduleMode, o.weatherScheduleAt, state.lastFireAt,
                System.currentTimeMillis(),
            )
            if (catchUp) queryWeatherNow(active = false)
            scheduleWeatherNext()
        }
    }

    /**
     * 窗口重排节流间隔：按**实际显示刷新率**算，不再写死 16ms（用户 2026-10-25 死磕跟手性）。
     *
     * 原来固定 16ms（=60fps），在 120Hz 屏上等于把窗口位置更新的频率钳到 62.5Hz：
     * 手指 120Hz 采样、画面却隔一帧才挪一次，拖动起来发涩。改成 `1000/refreshRate`
     * 之后 120Hz 屏上一次 MOVE 一次重排，正好对齐 vsync。
     * 取不到刷新率（或拿到离谱值）就退回 [LayoutThrottle.DEFAULT_INTERVAL_MS]，绝不让节流停摆。
     */
    private val layoutIntervalMs: Long by lazy {
        val rate = runCatching { display?.refreshRate ?: 0f }.getOrDefault(0f)
        if (rate.isFinite() && rate > 1f) {
            (1000.0 / rate).toLong().coerceIn(4L, 20L)
        } else {
            LayoutThrottle.DEFAULT_INTERVAL_MS
        }
    }
    private lateinit var windows: WindowManager
    private lateinit var preferences: PetPreferences
    /** 基准尺子（内置形象的 scale）：物理与饭碗的反算都以它为 1.0。 */
    private var baseScaleRef = 1.0

    private lateinit var catalog: AssetCatalog

    /**
     * 每形象一份的**运行期资源包**登记表（`dsh269` 地基 + `dsh282` C1）。
     *
     * 一个包 = `catalog` + `frameSource` + `loader`，三者同生共死；帧缓存键是 `clipId#index`、
     * 预算 24MB 与解码线程都是 per-loader，所以**同形象两只必须共用一个包**，不同形象各一个。
     * 用户 2026-11-22 拍的预算就是"最多 5 个形象 × 24MB = 120MB 绝对上限"
     * （`SkinRuntimeRegistry.maxSkins`）。
     *
     * ⚠️ C1 只做**登记**：读取点（几何/渲染/动作/预热）仍是下面的 `catalog` / `frameSource`
     * 字段，C2 才逐个迁到 [runtimeFor]。**别在 C1 就删那两个字段** —— 删了会一次性改动
     * 全部几何路径，回归面太大。
     */
    private val runtimes =
        SkinRuntimeRegistry<SkinRuntime<AssetCatalog, FrameSource, FrameLoader>>(FRAME_BUDGET_BYTES)

    /** 非当前形象的"包自带台词"缓存（`dsh276` 3-2A）：形象增删/改分类时整体清空。 */
    private val skinPhrasesCache = HashMap<String, Map<PhraseState, List<String>>>()

    /** 当前形象（[activeSkinId]）那一个 loader；换形象时跟着换。 */
    private val loader: FrameLoader? get() = runtimes.peek(activeSkinId)?.loader

    /** 当前帧来源（内置 assets 或已装形象目录），与 [catalog] 必须成对切换。 */
    private var frameSource: FrameSource? = null

    /** 当前生效的形象 id；null = 内置。 */
    private var activeSkinId: String? = null

    /**
     * dsh228：素材重扫的代数。每收到一条 `RESCAN_ASSETS` 就 +1，后台线程回来时代数对不上
     * 就直接丢弃 —— 连装多卷时只认最后一次，避免旧结果覆盖新结果。
     *
     * 只在主线程读写（`onStartCommand` 与 `handler.post` 都在主线程）。
     */
    private var rescanGeneration = 0

    /**
     * dsh231：内置形象「后台合并动作包」的代数（甲路径）。
     *
     * 摘要缓存没命中时，主线程先用内置 12 条起宠物，后台线程现算合并（真机实测最坏 2776ms），
     * 回到主线程时**必须**同时满足三条才热替换：代数没变、`activeSkinId` 仍是 null（没被换形象抢走）、
     * 目标非空 —— 否则就是拿一份过期的合并结果盖掉用户刚切过去的形象。
     *
     * 只在主线程读写（`onStartCommand` 与 `handler.post` 都在主线程）。
     */
    private var mergedBuiltinGeneration = 0

    /** 热切换次数与最后一次结果，dump 用。 */
    private var swapCount = 0
    private var lastSwap = "none"

    /**
     * dsh149：**形象绑定的音色**这一轮的落点（dump 用）。
     *
     * `voice=auto` 表示没绑定（`:tts` 自己挑）；`voice=builtin` 表示强制内置；
     * 其他是模型目录名。`voiceStatus` 是 `:tts` 回来的那一行（切换失败时是 `none`）。
     */
    private var lastVoice = "auto"
    private var lastVoiceStatus = "none"
    private var registry: ModuleRegistry? = null
    private var settings = PetOptions()
    private val petMap = LinkedHashMap<Int, PetHandle>()
    private val surfaces = LinkedHashMap<Int, Surface>()
    private var motherScale = 1.0
    private var safe = Rect()
    private var started = false
    /**
     * C5：正在执行「应用重置」的拆除→重建之间。
     *
     * 只用于 dump 取证（真机要能一眼分清"宠物是被用户停了"还是"正在重置"）；
     * 拆除本身不需要它做判断 —— `started=false` 已经让 `reloadOptions()` 全部早退。
     */
    private var resetting = false
    private var registered = false
    private var userPaused = false
    /** 欢迎语待播位（需求 6）：由 startPet 置位，等桌宠真的上屏再消费。 */
    private var welcomePending = false
    private var frameScheduled = false

    /**
     * 屏幕电源态（P4 阶段 4）。锁屏时降到 1fps 且冻结物理，
     * **但绝不拆窗、绝不断链**（`Phase4-Architecture-Design.md` §4.5）。
     */
    private var powerState = ScreenPowerPolicy.PowerState.INTERACTIVE

    /** 最近一次强制恢复的原因与时刻（dump 用）：`userPresent@12345`。 */
    @Volatile
    private var lastResumeNote = "never"
    /** 224：最近一次摸头/回旋结果（诊断用）。 */
    private var lastGestureNote = ""

    /** 宿主登记表：petId ↔ Surface 的唯一真源，防幽灵实体。 */
    private val attachments = AttachmentRegistry()

    /** 本次唤醒周期内的自愈尝试记录，`USER_PRESENT` 时清零。 */
    private var healAttempts = SelfHealPolicy.Attempts()

    /** 最近一次健康结论（dump 用）。 */
    @Volatile
    private var healthLabel = "ok"

    /** 重挂载累计次数（dump 用）。 */
    @Volatile
    private var remountCount = 0

    /** 累计自愈次数，按档位分。 */
    @Volatile
    private var healL1 = 0

    @Volatile
    private var healL2 = 0

    @Volatile
    private var healL3 = 0
    private var lastFrameNanos = 0L

    /**
     * 固定步长物理时钟（宪法第一部分第 2 条）。
     *
     * 物理永远按 1/60 秒推进，渲染按屏幕刷新率取任意时刻并用 [PhysicsClock.alpha]
     * 在两个物理快照之间插值 —— 这样 60/120/144Hz 的**积分序列完全一致**，
     * 「换个屏幕手感就变」这条结构性毛病才真正消失（此前是变步长 `min(dt, .05)`）。
     */
    private val physicsClock = PhysicsClock()

    /** 下一个该出帧的时刻（[FramePacing] 的累加器）：不要改成「距上次 ≥ 1/fps」。 */
    private var nextFrameNanos = 0L
    private var actions: View? = null
    private var actionsPetId = -1

    /**
     * `dsh285` C3：这次菜单会话是**哪一只**打开的（`-1` = 没有会话）。
     *
     * 菜单的动作列表/播放命令/手动碎碎念都必须落在这一只身上，不能再落到 `petMap[0]`
     * （否则长按分身、播的却是母宠的动作与台词）。
     */
    private var menuAnchorPetId = -1

    /** 菜单锚点对应的 handle（会话已关时退回母宠，绝不返回 null 让调用方崩）。 */
    private fun menuAnchor(): PetHandle? = petMap[menuAnchorPetId] ?: petMap[0]

    /** 阶段2 菜单宿主（遮罩层 + Compose 卡片层），生命周期跟随服务。 */
    private var menu: MenuHost? = null

    /**
     * P2.5 批 2：图片事件的**独立悬浮层**。
     *
     * 恒带 `FLAG_NOT_TOUCHABLE`，只加窗口、绝不参与 `contentInsets` 触摸区计算——
     * 用户红线是「不能影响我们刚做好的穿透底座」。
     */
    private var imageHost: ImageHost? = null

    // ---- P3.1 语音（碎碎念的定时与状态机已由 SpeechModule 负责，这里只管出声）------

    /** 语音播放器；内置 assets 已就绪，用户导入的包在 filesDir/custom_voices。 */
    private var voicePlayer: VoicePlayer? = null

    /** 图片事件触发（模式跳变 + 模块事件）。 */
    private var imageRunner: ImageRunner? = null

    /**
     * 每只宠物当前贴在哪条墙上（[EdgeSnap.Edge]）。
     *
     * 存 Edge 而不是角度：tick 里要判断「它还贴着吗」，只有角度的话分不清
     * 是左墙 +8° 还是右墙 -8°。
     */
    private val snappedEdges = HashMap<Int, EdgeSnap.Edge>()

    /**
     * 吸附时记录的**沿边比例**（0..1）。P4 阶段 E。
     *
     * 旋转/分屏后按比例放回，而不是沿用旧像素——旧 x=-20 在竖屏贴墙，
     * 转到横屏后 rightEdge 变了，同样 -20 可能变成"半个身子悬在屏幕外"。
     */
    private val snappedRatio = HashMap<Int, Float>()

    /**
     * 静止挂起判定（dsh112 / UB-03）：10 秒无交互 + 全场静止 → 停物理/停绘制、降到 1fps。
     *
     * 判定本身在 [IdleSuspender]（纯类，可 JVM 单测）；这里只负责喂时间戳和"静止"判据。
     */
    private val idleSuspender = IdleSuspender()

    /** 每只宠物一份"闲置动作"计数器（dsh115）；dsh124 起按**槽位**各一套。 */
    private val idleActions = HashMap<Int, IdleActionPolicy>()

    /** dsh126 语音生成进度球（覆盖窗，服务销毁时必须摘掉，否则泄漏一个窗口）。 */
    private var ttsBall: TextView? = null

    /** 进度球当前文案（进 dump，供 adb 取证；票面文字见更新处注释）。 */
    private var ttsBallNote: String = ""

    /** dsh124 多槽位：槽位 → (宠物 id → 计数器)。贴墙/点击/超长闲置各算各的。 */
    private val slotPolicies = HashMap<String, HashMap<Int, IdleActionPolicy>>()

    /** 216：四类自主动作的 gap 截止时刻（uptimeMillis）；没有条目 = 无 gap。 */
    private val tempoGapUntil = HashMap<Int, Long>()

    /** 与 [IdleSuspender] 共用同一时钟：Choreographer 的 frameTimeNanos 也是 CLOCK_MONOTONIC。 */
    private fun idleNowMs(): Long = android.os.SystemClock.uptimeMillis()

    /** 动作配置（dsh116）：设置页写文件后发 `RELOAD_ACTIONS`，这里重读并应用到闲置动作。 */
    private var actionSettings: ActionSettings = ActionSettings.EMPTY
    /**
     * 动作配置的读写点（dsh253：跟着形象走）。
     *
     * **不能**用 `by lazy` 缓存：配置目录随激活形象变化，懒加载会把第一个形象的目录记一辈子。
     * 每次取时比对当前形象，变了就重建（`ActionConfigStore` 本身只是目录句柄，重建极廉价）。
     */
    private var actionStore: ActionConfigStore? = null
    private var actionStoreSkinId: String? = null

    private fun actionStoreForActiveSkin(): ActionConfigStore {
        // dsh253：迁移失败时退回老路径（files/actions.json），不许静默变空配置。
        val dir = ConfigMigrator.actionsDir(filesDir, activeSkinId)
        val cached = actionStore
        if (cached != null && actionStoreSkinId == activeSkinId) return cached
        return ActionConfigStore(dir).also {
            actionStore = it
            actionStoreSkinId = activeSkinId
        }
    }

    /** dump 用：最近一次动作预览的结果（`ok:<id>` / `miss:<id>`），证明预览走的是服务侧真路径。 */
    private var lastPreview: String = "none"

    /**
     * 窗口顶部加 [padPx]：高度加高、旋转中心/锚点下移；**绘制偏移由 PetView 另加**，
     * 所以这里不动 shiftY。用 copy 而不是原地改，保证 shell 缓存不被污染。
     */
    private fun paddedShell(base: RotationFrame, padPx: Float): RotationFrame =
        if (padPx <= 0f) base else base.copy(
            height = base.height + kotlin.math.ceil(padPx).toInt(),
            pivotY = base.pivotY + padPx,
        )

    /** dsh251：装扮已移除，顶部余量恒为 0（保留调用点以免窗口/触摸几何大改）。 */
    private fun extraTopPad(crop: SourceBox, body: AssetCatalog = catalog): Float = 0f


    /**
     * 把当前形象的 clips 发布到 [PetRuntime.actionClips]（设置页的动作选择器直接读它）。
     * 只发布"原始清单"，过滤由 `ActionCatalog.select` 在数据层做——UI 不许自己筛。
     */
    /**
     * 某个形象的原始 clips → `ActionClip`（菜单/设置页共用的唯一映射）。
     *
     * `dsh285` C3：菜单打开的是**这一只**，所以按 `runtimeFor(petId, skinId)` 取；
     * 设置页仍读 [PetRuntime.actionClips]（那是"当前正在编辑的形象"的锚，语义不同，别合并）。
     */
    private fun actionClipsFor(petId: Int, skinId: String?): List<ActionClip> =
        runtimeFor(petId, skinId).catalog.clips.map {
            // dsh122：显示名优先用素材里的 `name`（内置 manifest 的中文名 / 形象包的动作名），
            // 素材没给就退回 id。**id 原样不动**——它才是取帧与配置的唯一键。
            ActionClip(id = it.id, name = it.name.ifBlank { it.id }, group = it.group, synthetic = it.synthetic)
        }

    private fun publishActionClips() {
        val all = actionClipsFor(0, activeSkinId)
        val actions = ActionCatalog.select(all, ActionPurpose.ACTION)
        val feeding = ActionCatalog.select(all, ActionPurpose.FEEDING)
        val acts = ActionCatalog.selectActs(all)
        PetRuntime.actionClips.value = all
        PetRuntime.actionPool.value = actions
        PetRuntime.actionFeeding.value = feeding
        PetRuntime.actionActs.value = acts
        Log.i(
            TAG,
            "actionClips published n=${all.size} action=${actions.size} " +
                "food=${feeding.size} acts=${acts.size} synthetic=${all.count { it.synthetic }}",
        )
        // ★ 2026-11-20 dsh188：分组表覆盖检查（**不许静默丢弃**）。
        //
        // `ActionMenu` 是按用户定稿的 106 条素材转录的；形象包可能带进表里没有的动作。
        // 那种动作会落到「未分类」——**功能上不丢**，但用户看不出来，所以必须留痕：
        // 没有这一行，"怎么少了一个动作 / 它跑哪去了"永远查不出来。
        //
        // 用 `warn` 而不是 `info`：内置素材是 106/106 全覆盖，走到这里说明**素材或分组表有一边变了**，
        // 那是"不该发生"，不是常态。
        val unknown = catalog.clips.map { it.name.ifBlank { it.id } }.filter { ActionMenu.topOf(it) == null }
        if (unknown.isNotEmpty()) {
            Log.w(TAG, "action menu unclassified n=${unknown.size} e.g. ${unknown.take(3)}")
        }
    }

    /** 重读动作配置（闲置动作下一次判定即生效）。 */
    private fun reloadActionSettings() {
        actionSettings = runCatching { actionStoreForActiveSkin().read() }
            .getOrDefault(ActionSettings.EMPTY)
        // C3：配置是按形象存的，重读时把别的形象的缓存也作废（设置页可能刚改过它）。
        actionSettingsBySkin.clear()
        actionSettingStores.clear()
        actionSettingsBySkin[activeSkinId] = actionSettings
        // 「点击」槽位要给到引擎；贴墙/闲置槽位由 maybePlayIdleAction 每帧自己取。
        runCatching { applyClickClips() }
    }

    /**
     * 每个形象的动作配置（`dsh285` C3）。
     *
     * 配置单位是**形象**不是宠物（用户拍板的「别做按只编辑」），所以按 `skinId` 缓存；
     * 与 [actionStoreForActiveSkin] 的区别：那条给设置页锚定"正在编辑的形象"，
     * 这条给**每只宠物**读它自己形象的槽位。读失败按空配置降级，不抛。
     */
    private fun actionSettingsFor(skinId: String?): ActionSettings {
        actionSettingsBySkin[skinId]?.let { return it }
        val store = actionSettingStores.getOrPut(skinId) {
            ActionConfigStore(ConfigMigrator.actionsDir(filesDir, skinId))
        }
        val loaded = runCatching { store.read() }.getOrDefault(ActionSettings.EMPTY)
        actionSettingsBySkin[skinId] = loaded
        return loaded
    }

    private val actionSettingsBySkin = HashMap<String?, ActionSettings>()
    private val actionSettingStores = HashMap<String?, ActionConfigStore>()

    /**
     * 灵动岛（P4 模块 3）。独立窗口、独立 View，叠在所有桌宠窗口之上。
     *
     * 与宠物的穿透底座完全无关：它不读也不改 `contentInsets`，只在
     * [PetOptions.islandEnabled] 打开时才创建窗口（关掉时连 View 都不存在）。
     */
    private var island: IslandHost? = null

    /**
     * 当前这个岛窗口是不是用**无障碍的 `WindowManager`** 建的（即令牌 `type=2032`、嵌在状态栏里）。
     *
     * 窗口令牌是**创建时**定死的，运行中改不了；所以无障碍开关一变，只能把岛整个重建。
     * 比对与重建在 [syncIslandWithStatusBar] 的 0.5 秒节流里做。
     */
    private var islandEmbedded: Boolean = false

    /** 正被收在灵动岛里的宠物 id；`-1` = 没有。 */
    private var islandPetId = -1

    /** 上岛瞬间暂存的分身位置（引擎坐标），出岛时按它原样恢复；不放 prefs，见 enterIsland。 */
    private var islandSavedCompanions: List<Pair<Double, Double>> = emptyList()

    /** 上岛瞬间暂存的分身形象（petId → skinId），出岛时原样还给它们；理由同位置。 */
    private var islandSavedSkins: Map<Int, String?> = emptyMap()

    /**
     * 服务正在关闭：此时的分身拆除（模块 onDisable、exitAllCompanions）**不许**回写存档，
     * 否则会把好好的 `companionSkins` 清成 `{}` —— 2026-11-29 真机实测：停止→启动后
     * 白厄分身变回内置形象，根因就是关机路径把存档写成空表。
     */
    @Volatile private var stopping = false

    /** 状态栏可见性检查的节流计数（每 30 帧查一次 insets）。 */
    private var barCheckFrames = 0

    /**
     * 因菜单打开而被冻结物理的宠物。
     *
     * 用户 2026-10-25 问题 4/5：长按出菜单那一瞬，宠物必须**原地定住**——
     * 空中呼出菜单更不能继续下坠。
     *
     * ⚠️ dsh236 起语义变了：这里**不再"冻结"**，只记录"哪些宠物正处于菜单会话"
     * （用来收回姿态覆盖与触摸锁）。真正让宠物定住的是 `settleAtWall` 清动量，
     * 之后它**照常**受重力/漫游支配 —— 用户 2026-11-21 明确要"保住移动的原汁原味"。
     */
    private val menuSession = HashSet<Int>()

    // ── 已删除：menuAnchor / lastMenuDistanceCheckMs（dsh238）──────────────────────
    //
    // `menuAnchor` 记的是"菜单打开那一刻宠物在哪"，**唯一用处**就是「走远自动关」的判据。
    // 那条路已删（理由见 MENU_LEAVE_CLOSE_DP 处的注释），所以这个字段一起删 ——
    // 留一个没人用的字段当"将来菜单跟随宠物"的伏笔，正是 `actionsPetId` 的教训
    // （死字段留了半年，最后没人知道它从来没被赋值过）。将来真要跟随，再加。

    /**
     * 这次锁屏时菜单是否开着（dsh236）。
     *
     * 用途：解锁后必须关菜单，而某些 ROM 送不到 `ACTION_USER_PRESENT`，
     * 于是 [closeMenuIfUnlockedAfterLock] 靠这个标记 + `keyguardLocked()` 自行判定。
     */
    private var menuOpenAcrossLock = false

    /**
     * 本次关闭过程中**碰到过菜单的所有路径**（dsh237 合并审计）。
     *
     * 为什么不一条路径一行：2026-11-21 真机一次锁屏打了 5 行
     * （screenOff / invisible×2 / keyguard / watchdog），**这 5 行是信息不是噪音** ——
     * 它证明"锁屏这一路有 5 个地方都碰到了菜单"。但它们分散在 5 行里，
     * 用户报"菜单自己关了"时看不出"这是一次事件"。
     *
     * ⇒ 改成：**同一次关闭只打一行汇总**，窗口真的摘掉时统一输出
     * `menu closed: paths=[screenOff,invisible×2,keyguard,watchdog] released total=1`。
     * **不做按 reason 去重** —— 去重会丢掉"哪几条路真的走了"。
     */
    private val menuClosePaths = LinkedHashMap<String, Int>()
    private var menuCloseReleased = 0

    /**
     * 这次菜单会话**真的露出过**吗（dsh238 自关审计的第三个证据）。
     *
     * 为什么需要：`MenuHost` 自关（点外面/返回键/点一项）时 `onClosed` 在 detach **之后**
     * 回调 ⇒ 那一刻 `isOpen`/`isAttached` 都是 false；如果这次会话里姿态又被别的路径
     * 先收回（`released == 0`），`wasOpen || released > 0` 两条证据同时失效 ⇒ 静默。
     * 这个标记直接来自 `open()` 的返回值，不依赖任何"事后状态"。
     */
    private var menuOpenedThisSession = false

    /**
     * 这条 START 是不是开机自启发来的。
     *
     * 只在 [startPet] 读一次就复位：手动启动必须回到上次位置，不能因为上一次是
     * 开机启动就一直居中。
     */
    private var bootCenteredStart = false
    private var decodedTotal = 0L
    private var reusedTotal = 0L
    private var hitsTotal = 0L
    private var missesTotal = 0L

    /** 白饭（需求 5）：模型、窗口，以及手机朝向带来的重力方向。 */
    private val rices = LinkedHashMap<Int, Rice>()
    private val riceWindows = LinkedHashMap<Int, RiceWindow>()
    private var nextRiceId = 1
    private var tiltX = 0.0
    private var tiltY = 1.0
    /** 低通滤波的原始读数：下限（需求 3）只作用在对外暴露的 [tiltX]/[tiltY] 上。 */
    private var rawTiltX = 0.0
    private var rawTiltY = 1.0
    private var tiltSensor: Sensor? = null
    /** Bug-06：屏幕旋转的防抖闸门（稳定 500ms 才换重力方向）。 */
    private val rotationGate = RotationGate()
    private var activeRotation = 0
    /** 刚换过方向：传感器下一个有效读数直接当基准，不做平滑。 */
    private var snapTilt = false

    /**
     * 手机朝向 → 屏幕坐标系里的重力方向（需求 5 的「根据手机动作方向坠落」）。
     *
     * Bug-06：设备坐标到屏幕坐标的换算按 **Display.getRotation()** 分四支（见 [Tilt]），
     * 旧实现只写了竖屏那一支，横屏/倒置时重力方向是错的；换方向要经 [rotationGate]
     * 稳定 500ms 才生效，生效那一刻把动量清零，免得碗和桌宠顺旧方向滑出去。
     * 低通一下，手抖不该让碗乱跳。
     */
    @Suppress("DEPRECATION")
    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val settled = activeRotation
            val gravity = Tilt.fromDevice(event.values[0].toDouble(), event.values[1].toDouble(),
                settled)
            if (hypot(gravity[0], gravity[1]) < 1.0) return
            val unit = SensorManager.GRAVITY_EARTH
            if (snapTilt) {
                // 刚换了方向：别拿旧方向的读数做平滑，否则会有一段「斜着拽」的过渡。
                rawTiltX = gravity[0] / unit
                rawTiltY = gravity[1] / unit
                snapTilt = false
            } else {
                rawTiltX = rawTiltX * .8 + (gravity[0] / unit) * .2
                rawTiltY = rawTiltY * .8 + (gravity[1] / unit) * .2
            }
            // 需求 3：给竖直分量加保底（0.45）。手机平放时传感器只读到 ~0.09，
            // 「下方」几乎没有重力，桌宠会贴地乱飘；下限只抬 y，不改 x。
            tiltX = rawTiltX
            tiltY = PetOrientation.down(rawTiltY)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /**
     * 屏幕旋转的生效点（Bug-06）：放在**帧循环**里而不是传感器回调里。
     *
     * 平放在桌面上的手机拿不到有效重力（`hypot(gx, gy) < 1` 会被丢掉），传感器回调可能
     * 一整个下午都不触发——旋转闸门挂在它身上就等于永远不会生效。屏幕旋转本来就是
     * 显示属性，跟加速度计无关。换方向那一刻把所有实体的动量清零，免得碗和宠物顺旧方向滑。
     */
    @Suppress("DEPRECATION")
    private fun settleRotation() {
        val settled = rotationGate.settle(windows.defaultDisplay.rotation,
            SystemClock.elapsedRealtime())
        if (settled == activeRotation) return
        activeRotation = settled
        snapTilt = true
        petMap.values.forEach { it.engine.freezePhysics() }
    }
    /**
     * 订阅设置仓库（架构铁律 5：单一数据源 + Flow 流向 Service 和 Activity）。
     *
     * 以前这里是 `SharedPreferences.OnSharedPreferenceChangeListener`：服务去「追」磁盘，
     * 谁写漏一个 key 就永久不同步。现在只订阅 [SettingsRepository.options] 一条流，
     * 主线程调度，收到就重算（`drop(1)` 跳过 [PetOverlayService.onCreate] 里那次初值，
     * 因为 `startPet()` 自己会读一遍）。
     */
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val permissionListener = AppOpsManager.OnOpChangedListener { op, pkg ->
        if (op == AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW && pkg == packageName) handler.post {
            if (started && !Settings.canDrawOverlays(this)) fail(R.string.permission_required)
        }
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                // C7 上滑解锁后打招呼（用户需求，原「锁屏播放」改口径，2026-11-21）。
                //
                // **不能把 `welcomePending` 改成常驻**：它是"开机欢迎语只播一次"的语义
                // （消费即清，见 `showPendingWelcome`），改成常驻会让它每帧都可能重播。
                // 正确做法就是这里**按开关重新置位**，让解锁后的那一次 `showPendingWelcome()`
                // 把它当"新的一轮欢迎"消费掉。
                //
                // 默认关（`welcomeOnUnlock = false`）＝升级前行为：解锁后一声不吭。
                if (settings.welcomeOnUnlock && settings.welcomeEnabled &&
                    settings.welcomeText.isNotBlank()
                ) {
                    welcomePending = true
                }
                // ★ 用户 2026-10-31 定的暴力兜底：**不再信任 keyguard 查询**。
                // 上一版只清 engine.paused 修不好，因为还有一个独立的
                // physicsSuspended 闸门（菜单冻结/进食/贴墙都会置真），
                // 而且服务的每帧自愈恰好把 menuSession 里的宠物排除在外。
                // 收到广播立刻强推一次：清 menuSession + 逐个 resumePhysics。
                forceResumeAll("userPresent")
                updateVisibility(forceVisible = true)
                // ★ dsh236（用户 2026-11-21 新报的问题）：**解锁后必须关菜单**。
                //
                // 用户原话：「解锁手机时，桌宠受到重力掉下来了，但桌宠菜单还留在原地。」
                // 原因：锁屏会解冻宠物（[forceResumeAll]），宠物立刻恢复重力/游走，
                // 而菜单是独立窗口、钉在打开那一刻的位置 —— 它必然变成一个"宠物已经跑掉"的菜单。
                //
                // ⚠️ 必须走 [closeMenu]（内部 [exitMenuSession] 是唯一 owner），
                // **不许在这里直接 `menu?.close()`** —— 否则又回到"两个地方各关一半"的老毛病。
                closeMenu("unlock")
                // 二次强制：防系统紧接着又给一个错误的锁屏态把引擎重新挂起。
                handler.postDelayed({
                    if (started) {
                        forceResumeAll("userPresent+500ms")
                        updateVisibility(forceVisible = true)
                    }
                }, 500)
            } else if (intent.action == Intent.ACTION_SCREEN_OFF) {
                // ★ dsh113 深夜扰民（用户 2026-11-07）：「锁屏即冻结：监听 ACTION_SCREEN_OFF，
                // 一旦触发，立刻强制挂起，不要去等那 10 秒！必须立刻切断音频播放
                // （停止并清空碎碎念/台词队列），并停止物理和渲染。」
                freezeForLock("screenOff")
                updateVisibility()
            } else if (intent.action == Intent.ACTION_SCREEN_ON) {
                // 屏幕亮起**不等于**解锁（dsh113 真机补刀，用户 2026-11-07）：
                // 「熄屏后确实不会再出现扰民现象，但是在锁屏状态下会出现碎碎念现象，
                //   而桌宠目前是没有在锁屏状态下显示的，这个需要你修改一下，
                //   让他在锁屏状态下也是保持冻结的，在锁屏状态解锁后才会同步解冻。」
                // 原因：这条分支原来无条件 `forceResumeAll("screenOn")` + `forceVisible = true`，
                // 把「屏亮但还在锁屏界面」也当成了解锁 —— 于是锁屏界面上桌宠继续说话。
                if (keyguardLocked()) {
                    freezeForLock("keyguard")
                    // 不 force：让 updateVisibility 自己按 interactive() 判定为不可见。
                    updateVisibility()
                } else if (powerState == ScreenPowerPolicy.PowerState.THROTTLED) {
                    forceResumeAll("screenOn")
                    updateVisibility(forceVisible = true)
                } else {
                    updateVisibility()
                }
            } else {
                updateVisibility()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // 诊断：只启动日志，**不包装 WindowManager**（包过一次，真机直接崩，见 DiagWindows 的注释）。
        com.bigfish.dshpet.diag.Diag.start(this)
        com.bigfish.dshpet.diag.Diag.rememberContext(this)
        windows = getSystemService(WindowManager::class.java)
        // 设置只有一个来源（架构铁律 5）：这里只装持久层并订阅，不再自己读盘。
        // preferences 仍保留：宠物位置/小鲸鱼布局这些**不是设置**的状态还挂在同一个 xml 上。
        SettingsRepository.install(this)
        // 互动池同样只有一个来源（P2.4）：台词/图片/碎碎念走 filesDir 的 JSON，
        // 与 pet.xml 分开但订阅入口同样唯一。
        PoolRepository.install(this)
        // 三条全局订阅放在 `onCreate`（C5 应用重置起）：重置会在**同一实例**里拆除再重建，
        // 若订阅写在 `startPet()` 里就会注册第二份。这里都走 `drop(1)`，只对"变化"有反应。
        //
        // 设置变更订阅：仓库推什么、这里就重算什么（不再监听 SharedPreferences）。
        settingsScope.launch {
            SettingsRepository.options.drop(1).collect { reloadOptions() }
        }
        // 互动池同理：改了台词/碎碎念开关，下一句就生效，不用重启服务。
        settingsScope.launch {
            PoolRepository.pool.drop(1).collect { reloadOptions() }
        }
        // dsh241：天气播报请求（UI/菜单 → 服务，页面不直接碰 Overlay）。
        settingsScope.launch {
            PetRuntime.weatherSpeech.collect { req ->
                if (req == null) return@collect
                // 先置回 null 再播：避免同一请求被二次消费（collect 是热流）。
                PetRuntime.weatherSpeech.value = null
                // dsh249：可自证日志 —— 用户连点十几次可核对气候/温度比例。
                val category = if (req.key.startsWith("temp_")) "temperature" else "climate"
                Log.i("WeatherSay", "category=$category key=${req.key} voice=${req.withVoice}")
                (registry?.instance(ModuleIds.SPEECH) as? SpeechModule)
                    ?.sayWeather(req.key, req.withVoice)
            }
        }
        // dsh249：试听通道（不进 WeatherPipeline、无视冷却、不写状态）。
        settingsScope.launch {
            PetRuntime.weatherPreview.collect { req ->
                if (req == null) return@collect
                PetRuntime.weatherPreview.value = null
                Log.i("WeatherSay", "preview received key=${req.first}")
                (registry?.instance(ModuleIds.SPEECH) as? SpeechModule)
                    ?.sayWeatherPreview(req.first)
            }
        }
        // dsh241：亮屏补偿。ACTION_SCREEN_ON 是受保护的系统广播，注册不需要导出标志。
        runCatching {
            registerReceiver(weatherScreenOn, IntentFilter(Intent.ACTION_SCREEN_ON))
        }
        // ⚠️ dsh242 P0：这里**不能**调 `scheduleWeatherNext()` —— 它读 `preferences`，
        // 而 `preferences` 在本函数更后面才赋值（241 因此在点「启动」时直接
        // `lateinit property preferences has not been initialized` 崩溃）。
        // 真正的启动排在 `preferences = PetPreferences(this)` 之后，见那一段。
        // 形象热切换（用户 2026-11-01 第 3 条）：页面写登记簿 → 这里收到广播后原地换形象。
        settingsScope.launch {
            SkinStore.state.drop(1).collect { s ->
                // C5：重置期间服务处于"拆除态"（`started=false`）—— 这时 `SkinStore.reload()` 的
                // 空状态不该驱动换形象/关运行包（那是"空服务里跑一半初始化"）。
                // 重建走 `startPet()`，它会从新登记簿重新读。
                if (!started) return@collect
                // 必须包 runCatching：collector 抛一次异常这条 Flow 就永久死掉，
                // 表现正是用户报的「无法切回内置形象」——之后再点都没反应。
                runCatching {
                    // C4（`dsh292`）：**先算差集再动其它**（设计稿 §6 顺序红线）。
                    // `removeWithFiles` 是"先删目录、后发状态"，所以服务只能在这次状态变化里
                    // 立刻关闭 —— 晚一次变化，那只分身的游标就会对着已删目录一直重试。
                    val exist = runCatching {
                        SkinStore.state.value.entries.mapTo(HashSet<String?>()) { it.id }
                            .also { it.add(null) }
                    }.getOrNull()
                    val removed = if (exist == null) emptySet() else {
                        knownSkinIds?.minus(exist) ?: emptySet()
                    }
                    if (exist != null) knownSkinIds = exist
                    onSkinSelection(s.activeId)
                    // 形象增删/停用（不一定是"换形象"）也要让分身跟着回落，
                    // 否则会永久引用一个已经不存在的形象（`dsh274` 3-1）。
                    // ① 先归一 companion（上面这行），② 再关运行包（下面那行），③ 目录已在
                    // `SkinStore.removeWithFiles` 里删掉了 —— ①② 的顺序不能反。
                    reconcileCompanionSkins()
                    if (removed.isNotEmpty()) {
                        Log.i(TAG, "skins removed: ${removed.map { keyOf(it) }} ⇒ closing runtimes")
                        removed.forEach { closeRuntimeIfIdle(it, "uninstalled") }
                    }
                    // 3-2A：包自带台词是磁盘数据，登记表一变就重读。
                    skinPhrasesCache.clear()
                }.onFailure { lastSwap = "fail:collect:${it.javaClass.simpleName}" }
            }
        }
        preferences = PetPreferences(this)
        // dsh242 P0：**必须在 preferences 赋值之后**才能启动天气定时器（它要读 preferences）。
        // 241 把这一行写在 onCreate 早段，点「启动」就崩在 lateinit —— 生命周期顺序单测抓不到，
        // 已补 `WeatherScheduleOrderTest` 做源码顺序守卫（按行号比较，不许用"初始化过了吗"静默跳过）。
        scheduleWeatherNext()
        // 灵动岛在宠物窗口之后创建 —— 同 type 的 overlay 按添加顺序叠放，后加的在上层，
        // 所以它天然压在桌宠之上，不需要任何 z-order 技巧（用户要求「独立 View 叠在上层」）。
        if (preferences.options().islandEnabled) {
            mountIsland()
        }
        menu = MenuHost(
            service = this,
            windows = windows,
            onOpenSettings = {
                startActivity(
                    Intent(this, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    ),
                )
            },
            onCommand = { command -> runMenuCommand(command) },
            // P2.4「菜单」台词池：菜单真的弹出来时说一句。
            onOpened = {
                petMap[0]?.let { mother -> registry?.onEvent(PetEvent.MenuOpened(mother)) }
            },
            // 用户 2026-10-25 问题 4：返回键/遮罩关菜单也必须解冻宠物物理。
            onClosed = { reason -> unfreezeMenuPets(reason) },
        )
        // 图片层：安全区取 `safe`（物理边界 = 整块屏幕），锚点用桌宠 View 的真实屏幕矩形。
        // 两个 lambda 都是**惰性**求值的：构造这一刻 surfaces 通常还是空的。
        val imageLayer = ImageHost(this, windows, {
            SafeRect(safe.left, safe.top, safe.right, safe.bottom)
        }) { petId ->
            // 图片抢在气泡前面：同一个宠物的气泡立刻隐藏（不销毁 View，只清可见性 + 取消延时）。
            surfaces[petId]?.let { clearPhrase(it.handle) }
        }
        imageHost = imageLayer
        // 命名参数必须写：`ImageRunner` 的最后一个参数是 `random`，
        // 用 trailing lambda 会被当成 Random，编译报「期望 Random」。
        imageRunner = ImageRunner(
            imageLayer,
            anchorOf = { petId -> surfaces[petId]?.spriteRect() },
            // 3-2B：`local` 按这只自己的形象取；模块自发（拿不到 handle）的那条路
            // 走母宠/全局池（`skinOf` 的默认实现即 null = 内置全局那份）。
            skinOf = { pet -> if (pet.isCompanion) pet.skinId else activeSkinId },
            // dsh244：彩蛋优先内置 assets；本机缺素材（干净克隆）时回退用户图库。
            assetAvailable = { name ->
                runCatching { assets.open("egg/$name").close() }.isSuccess
            },
        )
        // 199：插件那五条通道的宿主端。**必须在这里注册**：插件宿主是纯 JVM 的，
        // 而说话/播音效/播动作/发通知全落在本服务与 Android API 上（见 `PluginBridge` 的 KDoc）。
        // 现读不缓存 —— 服务销毁时注销，插件立刻退化成 Unavailable。
        PluginBridge.install(pluginBridge)
    }

    /**
     * 服务是否已经"跑起来"到可以接指令的程度 —— **唯一先决条件**。
     *
     * 起因（2026-12-02 GT2 真机实证）：`RESCAN_ASSETS` 是 `startService` 语义，**它会把服务拉起来**，
     * 而它的第一个消费者 `rescanAssetsAsync` 第一行就读 `catalog.phrases`（`lateinit`）⇒
     *   `Unable to start service … Intent { act=pet.RESCAN_ASSETS }`
     *   `Caused by: UninitializedPropertyAccessException: lateinit property catalog has not been initialized`
     * 触发路径极普通：**桌宠已停 → 删掉一个形象 → 客户端顺手发一条 RESCAN_ASSETS** ⇒ 崩；
     * 而且崩在 `onStartCommand` 里，服务被系统再拉起又崩一次，观感就是"点启动就崩"。
     *
     * 所以判据不是"给 rescan 补一个 if"，而是：**任何读 `catalog`（或依赖 `startPet` 已跑过）的
     * 指令，都必须先过这一道闸门**。闸门放在 `onStartCommand` 的**分派之前**，这样以后新增 action
     * 时"忘了判断"在结构上写不出来；反过来，每个分支各写一遍就等于同一条件写了 N 份，必漂移。
     */
    private fun catalogReady(): Boolean = this::catalog.isInitialized

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // dsh112：任何一条外部指令（喂食/暂停/恢复/开菜单…）都算交互，必须先把静止挂起唤醒，
        // 否则"挂着的时候点喂食，碗出来了但宠物一步不走"。
        idleSuspender.noteInteraction(idleNowMs())
        val action = intent?.action
        // 196：应用前后台。**必须放在 catalogReady() 闸门之前**（理由见 APP_FOREGROUND 的 KDoc：
        // 这条命令不碰 catalog，服务没跑时也不该留下"command dropped"的噪音日志）。
        // 函数体只做一次合成 `hideInApp && appForeground`，与设置变化走同一个出口。
        if (action == APP_FOREGROUND) {
            val foreground = intent.getBooleanExtra(EXTRA_APP_FOREGROUND,
                PetRuntime.appForeground.get())
            PetRuntime.appForeground.set(foreground)
            if (started) {
                applyInAppHidden()
            } else {
                // 服务没跑 ⇒ 没有窗口可藏，直接忽略（调用方 MainActivity 已按
                // `PetRuntime.state.running` 闸过一道；能走到这里多半是服务刚停）。
                // 用 `stopSelf(startId)` 而不是 `stopSelf()`：只收掉"由这次 startService 拉起"
                // 的那一次，不会误杀并发的 START。
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        // 200：第三方应用前后台（前台应用感知）。与 APP_FOREGROUND 同一个理由放在闸门之前：
        // 这条命令也不碰 catalog，服务没跑时不该留下"command dropped"噪音。
        if (action == WATCHED_FOREGROUND) {
            val watched = intent.getBooleanExtra(EXTRA_WATCHED_FOREGROUND,
                PetRuntime.watchedForeground.get())
            PetRuntime.watchedForeground.set(watched)
            if (started) {
                applyInAppHidden()
            } else {
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        // C5：应用重置的第一段 —— 拆除但**不销毁**（见 `teardownForReset`）。
        // 必须放在 catalogReady 闸门之前：宠物没在跑时这条命令也要能回执（回执 = 无需拆除）。
        if (action == RESET_BEGIN) {
            val ack = IntentCompat.getParcelableExtra(intent, EXTRA_RESET_ACK, android.os.ResultReceiver::class.java)
            resetting = true
            val ok = runCatching { teardownForReset() }
                .onFailure { Log.e(TAG, "reset teardown failed", it) }
                .isSuccess
            if (!ok) resetting = false
            ack?.send(if (ok) android.app.Activity.RESULT_OK else android.app.Activity.RESULT_CANCELED, null)
            return START_NOT_STICKY
        }
        // 唯一先决条件（见 `catalogReady` 的 KDoc）。三条例外是**能自己把服务跑起来**的：        // `START` / `FEED` 会走 `startPet()`（它才是 `catalog` 的初始化者），`STOP` 必须随时可收摊。
        if (!catalogReady() && action != START && action != FEED && action != STOP) {
            Log.i(TAG, "command dropped: service not started (action=${action ?: "-"})")
            // 被这条指令拉起来、却什么也做不了 —— 直接收摊，别留一个空转的服务。
            stopSelf()
            return START_NOT_STICKY
        }
        when (action) {
            START -> {
                bootCenteredStart = intent.getBooleanExtra(EXTRA_FROM_BOOT, false)
                // 问题 6：开机自启成功与否必须留下痕迹。startPet 里有权限/窗口异常，
                // 抛出去会被系统吞成 "Service crashed"，用户只看到"宠物没出来"。
                if (bootCenteredStart) PetRuntime.bootNote.set("ok:start-from-boot")
                try {
                    startPet()
                } catch (e: Throwable) {
                    val note = "crashed:${e.javaClass.simpleName}:${e.message ?: ""}"
                    PetRuntime.bootNote.set(note)
                    Log.e(TAG, "startPet failed ($note)", e)
                    throw e
                }
            }
            PICK -> if (started) showSpawnPicker()
            STOP -> {
                // 先落一次形象（此时 petMap 还在），再标记关闭，避免拆除路径把存档写成空表。
                persistCompanionSkins()
                stopping = true
                stopSelf()
            }
            PAUSE -> if (started) { userPaused = true; updateVisibility(); updateNotification() }
            RESUME -> if (started) {
                userPaused = false
                updateVisibility()
                updateNotification()
                // 同上：恢复必须把断掉的帧链重新拉起来。
                scheduleFrame()
            }
            RESET -> if (started) {
                petMap[0]?.engine?.restorePosition(.7, 1.0)
                exitAllCompanions()
                reloadOptions()
            }
            // ⚠️ `dsh295` 语义陷阱（此分支目前**走不到**：`pet.SPAWN` 全仓没有发送方，
            //    含 tts 子包）。复活它时**不要**直接传 `activeSkinId` —— `spawnCompanion` 现在
            //    无条件把它记成"用户显式选择"，而这里表达的是"复制一只当前形象、跟着母宠换"。
            //    正确做法是给接口加一个"是否用户显式选择"的入参（`spawnCompanion(skinId, explicit)`），
            //    否则会把"跟随"静默钉死成"固定"。
            SPAWN -> if (started) spawnCompanion(activeSkinId)
            EXIT -> if (started) petMap[0]?.let { exitCompanion(it) }
            // 全屏界面起来了：菜单收摊、桌宠回到待机（铁律 3）。服务没跑就什么也不做，
            // 更不能为了关一个不存在的菜单把服务拉起来。
            HIDE_MENU -> if (started) closeMenu() else stopSelf()
            // 「选择台词」页点了某一条：播它（文字 + 语音同一条 key）。
            SAY_KEY -> {
                val key = intent.getStringExtra(EXTRA_VOICE_KEY)
                if (started && !key.isNullOrBlank()) {
                    (registry?.instance(ModuleIds.SPEECH) as? SpeechModule)?.sayKey(key)
                }
            }
            // dsh240：天气播报（指定 key，WEATHER 状态）。key 必须是 14 条天气台词之一，
            // 服务侧只做白名单校验，真正的节流在天气页（进程内 gate）。
            WEATHER_SAY -> {
                val key = intent.getStringExtra(EXTRA_VOICE_KEY)
                if (started && key != null && key in WEATHER_VOICE_KEYS) {
                    (registry?.instance(ModuleIds.SPEECH) as? SpeechModule)?.sayWeather(key)
                }
            }
            // 设置页的「现在就喂一碗」：桌宠没起来就先把它叫起来。
            FEED -> {
                if (!started) startPet()
                spawnRice()
            }
            // dsh116 动作预览：与真实播放同一条路径（引擎 + 渲染都走这里）。
            PREVIEW_CLIP -> {
                val clipId = intent.getStringExtra(EXTRA_CLIP_ID)
                if (started && !clipId.isNullOrBlank()) {
                    // dsh236：`playClip` 现在返回**拒绝原因**而不是 Boolean。
                    // 设置页的试播入口要能说人话（dsh150 红线：不许把内部词抛给用户）。
                    val result = petMap[0]?.engine?.playClip(clipId) ?: PlayResult.UNKNOWN_CLIP
                    lastPreview = "${if (result == PlayResult.OK) "ok" else "miss:$result"}:$clipId"
                    if (result != PlayResult.OK) Log.w(TAG, "preview refused: ${result.name} $clipId")
                }
            }
            // 设置页保存动作配置后：重读 + 清掉闲置计数，让新配置立刻参与判定。
            RELOAD_ACTIONS -> {
                reloadActionSettings()
                slotPolicies.values.forEach { perPet -> perPet.values.forEach { it.noteInteraction() } }
            }
            // 装扮变更（P3 第 16 条）：只重读造型，不动窗口几何——装扮不参与碰撞。
            // dsh228：素材目录变了（装/并入增补卷/删）→ 后台重扫当前形象，别等用户切形象。
            RESCAN_ASSETS -> rescanAssetsAsync()
            // dsh126 语音生成进度球：编辑页每变一次进度就发一条，服务侧只负责画。
            // 队列本身在 UI 进程（TtsQueue），这里不掺和合成，纯显示。
            TTS_PROGRESS -> {
                val done = intent.getIntExtra(EXTRA_TTS_DONE, 0)
                val total = intent.getIntExtra(EXTRA_TTS_TOTAL, 0)
                val running = intent.getBooleanExtra(EXTRA_TTS_RUNNING, false)
                updateTtsBall(done, total, running)
            }
            else -> if (!started) stopSelf()
        }
        return START_NOT_STICKY
    }

    /**
     * 语音生成进度球（dsh126）：右下角一个小小的圆角卡片，写着「语音生成 3/10」。
     *
     * 三条约束：
     * ①**不可触摸**（`FLAG_NOT_TOUCHABLE`）——它只是提示，绝不能抢走宠物的点击；
     * ②**不参与布局**（`WRAP_CONTENT` + `Gravity.BOTTOM|CENTER_HORIZONTAL`），
     *   挂左下角会盖住宠物脚下的地板，挂右下角也会挡；放到底部居中偏上一点，避开宠物常用区；
     * ③**结束自动淡出**（2 秒后移除窗口），不留一个常驻的"0/0"。
     */
    private fun updateTtsBall(done: Int, total: Int, running: Boolean) {
        val text = if (running) getString(R.string.tts_ball_running, done, total)
        else getString(R.string.tts_ball_done, done, total)
        val view = ttsBall ?: try {
            TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 13f
                val padH = (14 * resources.displayMetrics.density).roundToInt()
                val padV = (8 * resources.displayMetrics.density).roundToInt()
                setPadding(padH, padV, padH, padV)
                background = GradientDrawable().apply {
                    cornerRadius = 999f
                    setColor(Color.argb(214, 24, 28, 34))
                }
            }.also { v ->
                val p = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                )
                p.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                p.y = (140 * resources.displayMetrics.density).roundToInt()
                windows.diagAddView(v, p)
                ttsBall = v
                v
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "cannot attach tts ball", e)
            null
        } ?: return

        view.text = text
        view.visibility = View.VISIBLE
        // 进度球是 FLAG_NOT_TOUCHABLE 的覆盖窗，uiautomator dump 抓不到它的文本
        // （dsh126 实测：窗口在 dumpsys window 里能看到，dump 树里没有）。
        // 所以这里必须留一行日志 + 一个 dump 字段，否则"球到底显示了没"永远无法取证。
        ttsBallNote = text
        Log.i(TAG, "tts ball: $text running=$running")
        handler.removeCallbacks(ttsBallHide)
        if (!running) handler.postDelayed(ttsBallHide, 2_000L)
    }

    private val ttsBallHide = Runnable { detachTtsBall() }

    private fun detachTtsBall() {
        val v = ttsBall ?: return
        ttsBall = null
        runCatching { windows.diagRemoveView(v) }
    }

    private fun startPet() {
        // 消费式读取：这条标记只生效一次，不管后面是成功、重入还是权限不足提前返回。
        // 否则开机广播 + 用户点启动撞车时，标记会挂到下一次手动启动上，把宠物搬去中央。
        val centerOnStart = bootCenteredStart
        bootCenteredStart = false
        if (started) return
        stopping = false
        if (!Settings.canDrawOverlays(this)) { fail(R.string.permission_required); return }
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL,
                getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW))
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, 1, notification(), type)
            // 形象：先看登记簿里「正在使用」的是哪个已装包（P3.2 第 4 步）。
            // 包坏了/目录被删都必须静默退回内置 —— 开机路径不能因为一个形象挂掉就起不来。
            // 启动耗时必须可观测（dsh203）：用户报「每次启动桌宠都很卡」，
            // 而在这之前**没有任何一行日志能说出卡在哪一步**。
            // 每个里程碑打一次增量毫秒数，最后一行给总账；只进 logcat，不上界面。
            val tStart = SystemClock.elapsedRealtime()
            var tPrev = tStart
            fun mark(step: String) {
                val now = SystemClock.elapsedRealtime()
                Log.i(TAG, "startup: $step +${now - tPrev}ms total=${now - tStart}ms")
                tPrev = now
            }
            SkinStore.install(applicationContext)
            mark("skinStore")
            val builtin = AssetCatalog.load(assets)
            mark("builtinCatalog")
            // 基准尺子 = 内置形象的尺子。物理/饭碗都要按它反算，才能「换个形象手感不变」。
            baseScaleRef = scaleFor(settings.size, builtin.body.height)
            // dsh231：官方动作包已并进内置形象（列表里也不再出现，见 `SkinList.rows`），
            // 所以登记簿里残留的 `activeId = shenshen` 一律按内置处理 —— 否则会出现
            // "列表里没有它、服务却切到它"的分裂：动作表只有素材包那 107 段，
            // 内置的 12 段（含 eat 吃白饭）反而没了。
            val wanted = SkinStore.peek()?.current()?.activeId
                ?.takeUnless { it == MergedBuiltinCatalog.OFFICIAL_PACK_ID }
            val skin = wanted?.let { id ->
                runCatching { SkinCatalog.build(this, id, builtin.phrases) }.getOrNull()
            }
            if (skin != null) {
                catalog = skin.catalog
                frameSource = DirFrameSource(skin.dir)
                activeSkinId = wanted
                lastSwap = "restore:$wanted"
            } else {
                // dsh231：内置形象要把官方动作包的 95 段"补进来"，否则用户装完 1.4 GB
                // 还得先去「切换形象」才看得到动作（用户 2026-11-21 原话：「动作包下载完之后
                // 把剩下的动作都补进基础形象中」，理由之一是「这两个本质上是一个东西，
                // 甚至 shenshen 只是动作的补充而已」）。
                // dsh231（用户 2026-11-21 原话）：「先启动桌宠的形象，要用户可以看到形象出来，
                // 随后再从后台加载动作。流程为**保证桌宠形象先出来→加载动作包**」。
                //
                // ⇒ **这里只用内置 catalog，一行都不等合并**（`AssetCatalog.load` 实测 9~11ms，
                //   和改之前完全一样）。合并（读缓存或现算）全部交给
                //   [scheduleMergedBuiltinRefresh] 的后台线程，好了再 `applySkin` 热替换。
                //   之前我把合并放在这个分支里、主线程直接算，实测卡 252ms（冷缓存 2776ms），已回滚。
                catalog = builtin
                frameSource = AssetFrameSource(assets)
                activeSkinId = null
                if (wanted != null) {
                    lastSwap = "fail:restore:$wanted"
                    SkinStore.activate(null)
                }
                scheduleMergedBuiltinRefresh()
            }
            mark("activeSkinCatalog")
            // dsh253：启动时 catalog 是直接赋值的（没走 applySkin），这里也要发布台词来源。
            PetRuntime.skinPhraseInfo.value = PetRuntime.SkinPhraseInfo(
                skinId = activeSkinId,
                hasOwnPhrases = catalog.hasAnyOwnPhrases,
            )
            // dsh253：启动时也要把配置切到"恢复出来的那个形象"，否则开机读到的是内置配置。
            switchConfigTo(activeSkinId)
            // `dsh282` C1：母宠形象就位 ⇒ 登记成资源包（loader 也在这里建）。
            // 放在 switchConfigTo 之后：那个调用是启动路径的既有锚点（有测试钉着）。
            registerActiveRuntime("startPet")
            settings = SettingsRepository.current()
            safe = safeBounds()
            motherScale = scaleFor(settings.size)
            // dsh149：开机也按"当前形象绑定的音色"起（用户要求"App 启动时立即检查"）。
            // 此时还没有窗口，不弹 Toast。
            syncVoiceToSkin(announce = false)
            // Pets and their positions come back first: every module sees the
            // full household when it is enabled below.
            val mother = PetHandle(0, PetEngine(catalog.clips), activeSkinId)
            applyFeel(mother.engine)
        publishActionClips()
            mother.engine.wander = settings.wander
            resizeEngine(mother.engine, motherScale)
            val saved = preferences.position()
            // 用户 2026-10-25 原话：「开机静默在屏幕中央。」
            // 只有**开机自启**把宠物放中央；应用内手动启动照旧恢复上次位置 —— 用户
            // 特意把它放在左下角，重启后就不该被搬到中间。
            if (centerOnStart) {
                mother.engine.restorePosition(0.5, 0.5)
            } else {
                mother.engine.restorePosition(saved.first, saved.second)
            }
            petMap[0] = mother
            started = true
        // dsh116：动作配置在启动时先读一遍。`reloadOptions()` 会读，但它早于 started
        // 时直接 return —— 少了这一句，闲置动作要等用户改一次设置才生效（真机踩到）。
        reloadActionSettings()
        // P3 第 16 条：装扮在启动时也读一遍（解析在后台线程，窗口起来时已就绪）。
            // 帧循环看门狗：断链后最多 1 秒自愈（见 frameWatchdog 的注释）。
        handler.postDelayed(frameWatchdog, FRAME_WATCHDOG_MS)
            // P3.1：语音播放器（碎碎念的定时仍由 SpeechModule 负责）
            // 第三个参数是"私有根"：`PhraseItem.audioUri` 是 `audio/<uuid>.wav` 这样的
            // 相对路径，只有 filesDir 能把它还原成真实文件（P4.5 第 6 条）。
            voicePlayer = VoicePlayer(this, File(filesDir, "custom_voices"), filesDir)
            restoreCompanions()
            mark("voiceAndPets")
            registry = ModuleRegistry(this, MODULE_FACTORIES).also { it.apply() }
            mark("modules")
            // 三条全局订阅**不在这里**（C5 起挪到 `onCreate`）：重置会用"拆除→删→重建"在原地
            // 再跑一次 `startPet()`，若订阅留在这里就会被注册第二份（每次改设置 `reloadOptions` 跑两遍）。
            // 它们都走 `drop(1)`，只对"变化"有反应，注册得早没有副作用。
            ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            getSystemService(AppOpsManager::class.java).startWatchingMode(
                AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, permissionListener)
            // 欢迎语（需求 6）：在这里置位、到真的上屏那一帧才消费。开机自启时系统
            // 可能还锁着屏，那时窗口是被移除的，直接在这里说就等于白说。
            welcomePending = settings.welcomeEnabled && settings.welcomeText.isNotBlank()
            publishState()
            updateVisibility()
            // 196：启动这一刻就可能是"应用在前台点【启动】"（`PetRuntime.appForeground`
            // 已由 MainActivity 写好）—— 必须当场藏，否则宠物会当着用户的面挡住按钮。
            // 200：启动这一刻也先把「要监视谁」灌进进程内快照（无障碍服务可能已经在发事件了）。
            syncWatchedApps()
            applyInAppHidden()
            // C5：重建完成，dump 的 `resetting=1` 到此为止（只在"拆除→重建"之间为 1）。
            resetting = false
        } catch (e: Exception) {
            Log.e(TAG, "Pet startup failed", e)
            fail(if (e is SecurityException) R.string.permission_required else R.string.assets_failed)
        }
    }

    private fun interactive() = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /**
     * 锁屏界面（屏可能亮着，但没解锁）。dsh113 补刀 —— 用户 2026-11-07：
     * 「在锁屏状态下会出现碎碎念现象…让他在锁屏状态下也是保持冻结的。」
     *
     * 用 `runCatching` 包住：个别 ROM/分屏场景下 `isKeyguardLocked` 会抛异常，
     * 抛出去会让整条广播处理中断 —— 那才是真正的"锁屏不冻"。
     */
    private fun keyguardLocked(): Boolean =
        runCatching { getSystemService(KeyguardManager::class.java).isKeyguardLocked }
            .getOrDefault(false)

    /** One place for the observable state the settings screen reads. */
    private fun publishState() {
        PetRuntime.state.value = RuntimeState(running = started, paused = userPaused,
            error = PetRuntime.state.value.error, companions = companionCount(),
            modules = registry?.activeIds()?.sorted() ?: emptyList())
    }

    /**
     * 从锁屏/后台回来时的健康检查与分级自愈（P4 阶段 4，§4.5）。
     *
     * 调用时机：`updateVisibility()` 发现从 THROTTLED 回到 INTERACTIVE。
     * 用 `USER_PRESENT` 语义（真的解锁了），而不是 `SCREEN_ON`（锁屏还在）。
     */
    /**
     * 强制恢复所有引擎（用户 2026-10-31 定的暴力兜底）。
     *
     * ## 为什么光清 `paused` 不够
     * `PetEngine.settle()` 第一句是 `if (physicsSuspended) { holdStill(); return }`。
     * 也就是**有两个独立闸门**：`paused`（整帧）与 `physicsSuspended`（物理积分）。
     * 只清前者，后者照样让宠物"画面在动、位置不动、点不动"。
     *
     * ## 谁会留下 `physicsSuspended = true`
     * ①菜单弹出；②进食动画；③贴墙吸附。菜单那条最阴：服务的每帧自愈
     * `if (physicsSuspended && !edgePinned && id !in menuSession) resumePhysics()`
     * **恰好把 menuSession 里的宠物排除在外** —— 锁屏时菜单没关干净，解锁后就永远卡住。
     */
    private fun forceResumeAll(reason: String) {
        if (!started) return
        lastResumeNote = "$reason@${System.currentTimeMillis() % 100000}"
        powerState = ScreenPowerPolicy.PowerState.INTERACTIVE
        // dsh113：解锁/点亮 → 解除锁屏挂起（用户要求「解锁自动恢复」）。
        idleSuspender.resumeOnUnlock(idleNowMs())
        // ⚠️ dsh235（真机 bug「菜单开着锁屏，解锁后宠物彻底不动、dump 还报 none」）：
        // 这里原来写的是 `menuSession.clear()` —— 只清了**归属集合**，没调 releaseMenuHold()，
        // 于是 engine.menuHold 永真 ⇒ advanceFixed() 永远 early-return；而 physicsSuspended
        // 已被下面的 resumePhysics() 清掉 ⇒ pauseReasonOf() 匹配不到任何分支、打印 "none"。
        // **现象和 dump 互相矛盾**，所以这一行必须是"结束菜单会话"而不是"清一个集合"。
        // 注意 exitMenuSession 不碰菜单窗口：锁屏只解冻，菜单的存在状态由 CLOSE_MENU/返回键/点外面管。
        exitMenuSession("resume:$reason")
        for (handle in petMap.values) {
            val engine = handle.engine
            engine.paused = userPaused
            // 贴墙是合法稳定态，不强行解除；其余一律恢复物理
            if (!engine.edgePinned) engine.resumePhysics()
        }
        if (surfaces.isEmpty()) attachPets()
        renderAll()
        if (!userPaused) scheduleFrame()
    }

    /**
     * dump 用：这只宠物**究竟被哪个标志位卡住**。
     * 用户要求：「必须能在 dump 里打印出当前究竟是被哪个标志位卡住了」。
     */
    private fun pauseReasonOf(handle: PetHandle): String {
        val engine = handle.engine
        return when {
            engine.paused && userPaused -> "manual"
            engine.paused -> "screensaver"
            engine.physicsSuspended && handle.id in menuSession -> "menuSuspended"
            engine.physicsSuspended && engine.edgePinned -> "edgePinned"
            engine.physicsSuspended -> "suspended"
            engine.edgePinned -> "edgePinned"
            else -> "none"
        }
    }

    private fun healIfNeeded() {
        if (!started) return
        if (surfaces.isEmpty()) {
            // 窗口全没了：按 L4 处理（走既有 attachPets 重建）
            healthLabel = "rebuilt"
            if (!userPaused) {
                attachPets()
                renderAll()
                scheduleFrame()
            }
            return
        }
        // regionCallbacks 初值 0 是"还没开始计数"，不能当成"系统没问过"。
        // 真实判据是 regionProbe == installed 且有回调；初值阶段按乐观处理。
        val probe = PetRuntime.regionProbe.get()
        val cb = PetRuntime.regionCallbacks.get().coerceAtLeast(1).toLong()
        var bad = false
        for (surface in surfaces.values.toList()) {
            val h = WindowHealthProbe.probe(
                view = surface.view,
                params = surface.params,
                insetsCb = cb,
                drawDelta = 1L,
                frozenMs = 0L,
                insetsInstalled = probe != "fail" && !probe.startsWith("fail:"),
            )
            // ★ UB-40 的修复点：**"看不见"是不是我们自己造成的？**
            //
            // 宠物收进灵动岛时 `enterIsland()` 会把它的 view 设成 `View.GONE`。
            // 那是我们自己造成的隐藏，不是窗口故障。但自愈探针只看
            // `view.visibility == VISIBLE`，于是判出 `INVISIBLE` → 策略给 `L2_RESTORE`
            // → `restoreWindow()` 把 visibility 改回 VISIBLE **并顺手清掉
            // FLAG_NOT_TOUCHABLE** —— 用户看到的就是「宠物从岛里被踢出来、而且完全正常能点」，
            // 同时 `exitIsland()` 从未被调用，岛还挂着（只剩一块背景）。
            //
            // 真源只有 `islandPetId`（服务自己持有），这里读它、传进去，
            // **不在 WindowHealth 里再加一份状态** —— 那个 bug 的根因正是
            // "同一个事实两套表达、没人负责同步"，多存一份就是换个位置复发。
            //
            // ★ 197：第二种自造隐藏 —— **应用内隐藏**（196）。
            //
            // 它的形状与岛不同：岛只把 view 设成 `GONE`、flags 不动；应用内隐藏是
            // 「`GONE` **且** `FLAG_NOT_TOUCHABLE`」。只传 `hiddenByDesign` 不够：
            // 探针据实报 `touchable=false` ⇒ `UNTOUCHABLE` ⇒ `L2_RESTORE` ⇒
            // `restoreWindow()` 把宠物**放回应用界面并恢复可点**，而
            // `applyInAppHidden()` 的幂等短路让这次会话不再纠正它。
            //
            // 真机现场：应用在前台（`inAppHidden=true`）→ 手机自动锁屏 → 解锁后
            // 停在我们应用里 ⇒ `updateVisibility(forceVisible=true)` 看到
            // `powerState == THROTTLED` 就一定会走到这里。调设置时自动锁屏是常态。
            //
            // 意图同样只从这里传进去：`inAppHidden` 是服务自己的字段，不新增状态。
            val verdict = h.verdict(
                hiddenByDesign = surface.handle.id == islandPetId,
                inAppHidden = inAppHidden,
            )
            if (verdict == WindowHealth.Verdict.OK) continue
            bad = true
            healthLabel = verdict.name.lowercase().replace('_', '-')
            val decision = SelfHealPolicy.decide(verdict, healAttempts)
            if (decision.giveUp) {
                notifyRecovery()
                continue
            }
            if (!decision.actionable) continue
            healAttempts = healAttempts.bump(decision.level)
            when (decision.level) {
                SelfHealPolicy.Level.L1_INVALIDATE -> {
                    surface.view?.invalidate()
                    healL1++
                }
                SelfHealPolicy.Level.L2_RESTORE -> {
                    restoreWindow(surface)
                    healL2++
                }
                SelfHealPolicy.Level.L3_INSETS -> {
                    // insets 每帧由 render() 重装，这里只需触发一次重绘让它重跑
                    surface.view?.invalidate()
                    healL3++
                }
                SelfHealPolicy.Level.L4_REMOUNT -> {
                    remountCount++
                    rebuildWindows()
                }
                else -> Unit
            }
        }
        if (!bad) healthLabel = "ok"
    }

    /**
     * L2：复位窗口属性。
     *
     * **顺序硬约束**（§4.4，踩过坑）：`alpha` 必须最先——alpha 过低会让窗口被判
     * 不可见而穿透；`FLAG_NOT_TOUCHABLE` 最后清。最后一次性 `updateViewLayout` 提交。
     */
    private fun restoreWindow(surface: Surface) {
        val view = surface.view ?: return
        val lp = surface.params ?: return
        view.alpha = 1f
        view.visibility = View.VISIBLE
        lp.alpha = 1f
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        runCatching { windows.updateViewLayout(view, lp) }
    }

    /** L4 的等效动作：拆掉重来。走既有路径，避免另开一套重建逻辑。 */
    private fun rebuildWindows() {
        removeWindows()
        if (surfaces.isEmpty()) attachPets()
        renderAll()
        if (!userPaused) scheduleFrame()
    }

    /**
     * 重挂载彻底失败时的召回入口（§4.6 裁决 13）。
     *
     * 通知栏是唯一可靠的召回路径：桌宠窗口已经被系统拒绝，只有通知还能点。
     * **不自动无限重试**——国产 ROM 会把反复重建悬浮窗判成恶意行为并强杀。
     */
    private fun notifyRecovery() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            val n = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.pet_recovered))
                .setOngoing(false)
                .setAutoCancel(true)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this, 0,
                        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .build()
            // id=2：不覆盖前台服务通知（id=1），两者并存
            nm.notify(2, n)
        }.onFailure { PetRuntime.bootNote.set("notify-fail:${it.javaClass.simpleName}") }
    }

    private fun updateVisibility(forceVisible: Boolean = false) {
        // forceVisible：ACTION_USER_PRESENT 到达那一瞬间，KeyguardManager.isKeyguardLocked
        // 可能还没同步成 false（系统状态滞后于广播），于是 interactive() 算出 visible=false，
        // 把 engine.paused 置真后再也没有广播来纠正 —— 真机表现就是
        // 「锁屏解锁后画面还在，但点不动、不弹跳、喂食没反应」。
        // 用户在菜单里点一次「暂停/继续」能救活，正是因为 RESUME 走了另一条路径。
        if (!started) return
        if (!Settings.canDrawOverlays(this)) { fail(R.string.permission_required); return }
        val visible = forceVisible || interactive()
        // 解锁时只认用户显式暂停：锁屏期间的临时暂停绝不能被带出来（真机 bug 的落点）。
        val paused = if (forceVisible) {
            ScreenPowerPolicy.enginePausedAfterUnlock(userPaused)
        } else {
            userPaused || !visible
        }
        petMap.values.forEach { it.engine.paused = paused }
        publishState()
        Choreographer.getInstance().removeFrameCallback(this)
        frameScheduled = false
        lastFrameNanos = 0L
        nextFrameNanos = 0L
        if (!visible) {
            rememberPositions()
            petMap.values.forEach { it.engine.cancelDrag() }
            // ★ 锁屏**不拆窗**（Phase4 §4.5）。旧实现在这里 island.detach() + removeWindows()，
            // 主动拆窗会被国产 ROM 记住，唤醒后可能拒绝建窗 —— 这正是
            // 「锁屏 10 分钟再解锁，桌宠幽灵化 / 不复活」的根因之二（之一是帧链断）。
            // 现在窗口原样留着，只降到 1fps + 冻结物理（上面已设 engine.paused = true）。
            powerState = ScreenPowerPolicy.PowerState.THROTTLED
            // dsh113：窗口不可见（含部分 ROM 吞掉 SCREEN_OFF 广播的情况）同样立刻冻结 + 静音，
            // 不能指望广播一定到——用户听到半夜说话时，广播是否送达已经不重要了。
            freezeForLock("invisible")
            scheduleFrame()   // 链必须保持存活，靠 frameRate() 的 THROTTLED 分支变 1fps
            return
        }
        // 回到前台：恢复交互态帧率；从锁屏回来先体检一次（§4.5 用 USER_PRESENT 做全量检查）
        val wasThrottled = powerState != ScreenPowerPolicy.PowerState.INTERACTIVE
        powerState = ScreenPowerPolicy.PowerState.INTERACTIVE
        // dsh113：真的可见了（解锁了）就必须解除锁屏挂起，否则 tick 会一直返回 true，
        // 出现"画面回来了但宠物是死的"。
        idleSuspender.resumeOnUnlock(idleNowMs())
        if (wasThrottled) healIfNeeded()
        if (surfaces.isEmpty()) attachPets()
        // 解锁回来：岛被上一步拆过（或首次在解锁后才允许创建），这里补挂。
        //
        // ⚠️ UB-38（真机实测的真 bug）：**必须先 detach 旧实例再新建**。
        // `island?.isAttached != true` 在「island 非空但窗口已不在」时同样成立，
        // 旧实例的 capsule 还挂在 WindowManager 上，而 `island` 被重新赋值后就再也
        // 没有人能 removeView 它 —— **每走一次这条路径就多一个岛窗口**。
        // 实测症状：`dumpsys window` 里出现两个同名岛窗口、位置尺寸完全重叠，
        // 触摸落到哪一个变得不确定。detach() 是幂等的，capsule 为空时直接返回。
        if (preferences.options().islandEnabled && island?.isAttached != true) {
            island?.detach()
            mountIsland()
        }
        if (surfaces.isEmpty()) return
        renderAll()
        showPendingWelcome()
        if (!userPaused) scheduleFrame()
    }

    /**
     * 欢迎语只在桌宠真的出现在屏幕上时播一次（需求 6）。暂停中不消费，
     * 等用户继续后再补上——否则「开机时说的那句话」会在锁屏期间静默消失。
     */
    private fun showPendingWelcome() {
        if (!welcomePending || userPaused) return
        val mother = petMap[0] ?: return
        welcomePending = false
        showPhrase(mother, settings.welcomeText, WELCOME_MILLIS)
    }

    /**
     * 统一尺寸基准（用户 2026-11-01 第五轮：「建立一个统一的尺寸基准（Base Scale），无论是
     * 内置形象、第三方形象、物理边界计算、还是饭碗附件，所有东西都必须乘以这个基准」）。
     *
     * 定义只有这一处：**屏幕像素 / 源像素**，让「身体的视觉高度」恒等于
     * `112dp × 设置里的体型`。形象包的画布可以是 512 也可以是 1536，换形象只换
     * `catalog.body.height`，尺子跟着变，视觉大小不变。
     *
     * @param bodyHeight 该形象源像素里的身体高度（`catalog.body.height`）
     */
    private fun scaleFor(size: Float, bodyHeight: Double = catalog.body.height) =
        112.0 * resources.displayMetrics.density * size / bodyHeight.coerceAtLeast(1.0)

    private fun companionScale(bodyHeight: Double = catalog.body.height) =
        scaleFor(settings.size, bodyHeight) * CompanionCodec.COMPANION_SCALE

    /**
     * 每只宠物按**自己形象**的身体算尺子（`dsh282` C2）：
     * 视觉高度恒等于 `112dp × 体型`（分身再乘 0.75），换形象只换身体像素数。
     */
    private fun scaleOf(handle: PetHandle): Double {
        val body = runtimeFor(handle.id, handle.skinId).catalog.body
        return if (handle.isCompanion) companionScale(body.height) else motherScale
    }

    private fun resizeEngine(engine: PetEngine, scale: Double, body: SourceBox = catalog.anchor) {
        engine.resize(max(0.0, safe.width() / scale - body.width),
            max(0.0, safe.height() / scale - body.height), body)
        // ★ 重力反向换算（用户 2026-11-01 第 2 条）：引擎的世界单位是**源像素**，
        //   同一套重力常量在 scale 小的形象上视觉加速度就会等比变小 → 表现为「慢吞吞」。
        //   要让视觉一致，就必须把引擎重力乘 `基准尺 / 当前尺`（内置 = 1.0，原样不动）。
        engine.gravityMul = if (scale > 0.0) baseScaleRef / scale else 1.0
        // 半沉浸出界（用户 2026-10-25）：贴墙时身体探出屏幕的比例。窗口带
        // FLAG_LAYOUT_NO_LIMITS，透明区飞出屏幕不影响桌面；可见那半边仍在触摸区里。
        // 身体探出屏幕（沉浸感）但绝不切脸：出界量 = min(18% 身宽, 脸部余量)。
        // 分身按自己 0.75 倍的真实身宽算，视觉比例与本体完全一致（用户点名要求）。
        engine.edgeOverhang = EdgeSnap.safeOverhang(engine.bodyWidth)
        // 用户 2026-10-25 三号问题【限制顶部活动区域】：状态栏高度动态测，不写死像素。
        // 关掉时给 0 = 允许飞进挖孔区（旧行为）。
        engine.setTopLimit(if (settings.limitTopArea) statusBarPx() / scale else 0.0)
        // 落脚面（世界坐标，源像素）：按**这台设备的安全区**动态算，不写死任何屏幕尺寸——
        // 状态栏下沿那条：面在可用区之上（就是状态栏自己占的那条），所以站上去的宠物
        // 身体正好落在可用区最顶部，既不压住系统状态栏，也不必画任何新素材。
        // 批 2 的自绘灵动岛会注册成同一个接口的第二条面（PC 侧也是这么干的）。
        // 用户 2026-10-25：顶部只是**一条边界线**，不是落脚面。
        //
        // 旧实现把状态栏注册成一条横跨整屏的支撑面（top = body.height）。宠物一旦被
        // 往上甩进顶部，`floorLine()` 就认为它「站在状态栏上」（真机 dump：floor=0/1668、
        // airborne=false），于是永久钉在那儿——既不反弹也不下落，整个屏幕弹跳不起来。
        // 这就是用户说的「死气沉沉贴在状态栏下方」。
        //
        // 走 [PetEngine.setTopLimit] 的硬边界 + `applyStep` 的顶部反弹就够，
        // 不需要再有一条面。Support 机制保留（灵动岛将来要站宠物时可以直接注册）。
        engine.supports = emptyList()
    }

    /**
     * 所有悬浮窗共用一套参数。**必须带 [WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS]**：
     * 窗口是按引擎世界坐标定位的（宠物中心 + 外接框留边），而带 LAYOUT_IN_SCREEN 却不带
     * NO_LIMITS 的窗口**会被系统贴回屏幕内**——尺寸不变、位置平移。真机实测（RMX3300）：
     * App 设 (626,1959) 648×530，系统实际给的 frame 是 [432,1882][1080,2412]，即横向推回 194px、
     * 纵向推回 77px。后果不是"窗口被裁"这么轻：精灵是画在窗口里的，窗口一被推回，精灵的**可见
     * 位置就与引擎认为的位置错位**（这台机器上窗口底边常年超出屏幕，于是精灵被永久上抬 77px，
     * 白饭碰撞、气泡、点击落点全部按引擎坐标算），而且贴回量随屏幕尺寸/长宽比变化——是跨设备缺陷。
     * 带上 NO_LIMITS 后窗口就能落在引擎要求的位置，悬到屏幕外的那部分正好是透明边，也吃不到点击。
     */
    private fun layout(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
    }

    // ---- 应用内隐藏（196）-----------------------------------------------------
    //
    // 用户裁决（2026-12-03）：**我们自己的应用在前台时，桌宠隐藏**；开关默认开
    // （开＝修缺陷：宠物窗口可触摸、会挡住应用内按钮），关掉＝恢复旧行为。
    //
    // ## 为什么是"轻路径"，而不是复用 updateVisibility()
    //
    // `updateVisibility()` 是**锁屏**闸门：不可见就 THROTTLED 1fps + `freezeForLock("invisible")`
    // + 改 `powerState`，恢复时还要 `healIfNeeded()` / `idleSuspender.resumeOnUnlock()` /
    // 岛重挂 / 欢迎语重播。拿它当"应用在前台"的隐藏手段，等于把锁屏语义借过来，
    // 恢复路径必然出错（本项目已经因为这条链栽过一次）。所以这里只做两件事：
    //
    // ✅ 窗口 `visibility = GONE`（**不拆窗**：主动拆窗会被国产 ROM 记住，重建可能被拒，
    //    就是「锁屏 10 分钟再解锁，桌宠幽灵化」那个坑）；
    // ✅ `FLAG_NOT_TOUCHABLE`（这一刻连"看不见但能点到"都不允许）。
    //
    // ❌ 不动 `alpha`（窗口 alpha 是系统可见性判定量，压低＝触摸穿透）；
    // ❌ 不暂停引擎（`engine.paused` 一律不碰 —— 回来时不该有 resume/heal 那套动作，
    //    宠物也不该因为我们藏了一下就改变物理状态）；
    // ❌ 不拆窗口、不重建窗口（token 保持不变，回来时不会闪一下白/重新挂载）。
    //
    // ## 已接受的代价
    //
    // 从应用跳出去（选图、跳无障碍授权页）会 `onPause` ⇒ 宠物**闪回一次**再隐藏。
    // 这是**故意接受**的：为了消掉它引入延迟定时器，会变成"回到应用后宠物还挡着按钮几百
    // 毫秒"，比闪回更坏。**不要加延迟。**
    //
    // 200 追加：这个字段从此表示「**由我们自己**把宠物藏起来了」，原因有两种：
    // ①应用内隐藏（196，我们自己的应用在前台）②前台应用感知（200，用户筛的第三方在前台）。
    // 两种原因**形状完全相同**（GONE + NOT_TOUCHABLE）⇒ 自愈判定的豁免不需要改
    // （`WindowHealth.verdict` 的 `inAppHidden` 入参本来就是"我们自己藏的"）。
    // 名字保留 `inAppHidden` 不改：它是 `verdict(...)` 的入参名，改名要动自愈那条链。
    private var inAppHidden = false

    /** 把一只宠物的窗口藏起来/放回去。flags 只**增删我们加的那一位**。 */
    private fun setSurfaceHidden(surface: Surface, hidden: Boolean) {
        val view = surface.view ?: return
        val params = surface.params ?: return
        if (hidden) {
            // 先提交 flag 再改 visibility：顺序反了会有一帧"看不见但仍能点到"。
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { windows.updateViewLayout(view, params) }
            view.visibility = View.GONE
            // 宠物都不在了，气泡/图片层单独留着就是鬼影（它们各自独立窗口）。
            // 气泡不在这里恢复：它有时长（`dismissBubble` 定时器），回来时再弹一句是新的语义。
            surface.bubble?.visibility = View.INVISIBLE
            imageHost?.clear(surface.handle.id)
        } else {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { windows.updateViewLayout(view, params) }
            view.visibility = View.VISIBLE
        }
    }

    /**
     * 合成**唯一**的最终态并落地：`(hideInApp && appForeground) || (watchApps && watchedForeground)`。
     *
     * 三个输入（设置 / 我们自己的前后台 / 第三方前台）都只调这一个函数，不许各写一条半截分支 ——
     * 否则"拨了开关、但人在桌面"这种组合一定会有人算错。
     *
     * ⚠️ **两项是 OR、各管各的，不是互相覆盖**（200）：`hideInApp` 管"我们自己的应用在前台"，
     * `watchApps` 管"用户筛的第三方应用在前台"。合并成一个判断会让两条一起失效
     * （GT8 上系统关过无障碍，见 `PetRuntime.watchedForeground` 的 KDoc）。
     *
     * 幂等：最终态没变就直接返回（命令来得比状态变化频繁，例如每次 onResume）。
     */
    private fun applyInAppHidden() {
        if (!started) return
        val hide = hiddenByOurIntent()
        if (hide == inAppHidden) return
        inAppHidden = hide
        for ((id, surface) in surfaces.toMap()) {
            // 岛里装着的宠物**不参与**：它的窗口本来就 GONE（那是岛的语义），
            // 我们若在这里把 visibility 设回 VISIBLE，等于把它从岛里"放"到屏幕上。
            // 与 C8 解吸那段同一个判据、同一个理由。
            if (id == islandPetId) continue
            setSurfaceHidden(surface, hide)
        }
        // 198：藏起来的那一刻必须**立刻安静**（用户：「隐藏了还能说话就有点奇怪」）。
        //
        // 放在幂等短路**之后**是硬约束：命令比状态变化频繁（每次 onResume 都来一条），
        // 放前面等于每次切回应用都切一次音频（`hushAudio` 会 silence 当前流 + 清定时器 +
        // 清气泡）。只有"真的从响变哑"这一帧才需要。
        //
        // 复用现成的 `hushAudio()`（= voicePlayer.silence + SpeechModule.hush + 每只 clearPhrase），
        // 与锁屏防扰民走同一条路，不另造一套静音逻辑。
        // 200：第三方应用把宠物藏起来时同样静音 —— 语义是"看不见就不该出声"，
        // 不是"应用内才安静"，所以**不给新路径加第二个静音判断**。
        if (hide) hushAudio()
        Log.i(TAG, "in-app hide: $hide (hideInApp=${settings.hideInApp} " +
            "foreground=${PetRuntime.appForeground.get()} watchApps=${settings.watchApps} " +
            "watchedForeground=${PetRuntime.watchedForeground.get()} " +
            "watched=${settings.watchedApps.size} windows=${surfaces.size})")
    }

    /**
     * 200：**唯一**的"要不要由我们自己把宠物藏起来"的计算式 —— 委托给纯函数
     * [AppHideFusion.shouldHide]（16 种组合的真值表在 `AppHideFusionTest` 里逐行钉死）。
     *
     * 这里只负责**取四个值**（两个设置 + 两个进程内信号），不写第二份 OR。
     */
    private fun hiddenByOurIntent(): Boolean = AppHideFusion.shouldHide(
        hideInApp = settings.hideInApp,
        appForeground = PetRuntime.appForeground.get(),
        watchApps = settings.watchApps,
        watchedForeground = PetRuntime.watchedForeground.get(),
    )

    // ---- pets and surfaces -------------------------------------------------

    private fun attachPets() {
        // C2：还没建包的形象先登记到后台（不阻塞挂窗）；建好后 applyRuntimeToPets 热替换。
        prewarmRuntimes(petMap.values.map { it.skinId }.distinct(), "attachPets")
        if (loader == null) {
            // 解码完成只**叫醒**帧循环，不直接整屏重画：帧循环本来每个 vsync 都会跑，
            // 两边都渲染实测是 46 次 render/秒而真正只画了 21 帧/秒——白白多做一倍工作。
            //
            // `dsh269`：loader 按**形象**登记（同形象两只共用），不再是一个字段。
            loaderFor(activeSkinId)
            warmFrames()
        }
        for (handle in petMap.values.toList()) {
            if (!attach(handle)) return
        }
        attachRices()
    }

    private fun attach(handle: PetHandle): Boolean {
        if (surfaces.containsKey(handle.id)) return true
        // C2：窗口几何/外壳/游标全部按**这只宠物自己的形象**取（母宠 = 自己的包）。
        val rt = runtimeFor(handle.id, handle.skinId)
        val scale = scaleOf(handle)
        resizeEngine(handle.engine, scale, rt.catalog.anchor)
        val engine = handle.engine
        // 窗口一次算成**所有 clip 的并集外壳**，此后只改 x/y（见 TouchInsets 的类注释）：
        // 任何 clip 都不再触发 updateViewLayout 的 resize，换贴图那一次也不例外。
        // 但退回动态窗口时必须一开始就按当前 clip 建窗，否则首帧要先把 566×403 缩成
        // 339×340，用户会看到一次闪跳。
        val precise = settings.preciseTouch
        val crop = if (precise) rt.catalog.unionCrop else engine.clip.crop
        val baseShell = if (precise) shellFor(rt.catalog, scale)
            else WindowGeometry.rotation(rt.catalog.anchor, engine.clip.crop, scale, 0.0)
        // 211：装扮（头饰）可能画到 crop 上方 ⇒ 窗口顶部留余量，只加高/上移，不动 crop。
        val padTop = extraTopPad(crop, rt.catalog)
        val padPx = kotlin.math.ceil(padTop * scale).toFloat()
        val shell = paddedShell(baseShell, padPx)
        val placement = WindowGeometry.anchored(engine.x, engine.y, rt.catalog.anchor,
            scale, safe.left, safe.top, shell)
        val surface = Surface(handle, layoutIntervalMs)
        surface.scale = scale
        surface.cursor = cursorFor(handle)
        surface.dismissBubble = Runnable {
            surface.bubble?.visibility = View.INVISIBLE
            PetRuntime.lastPhrase.set("")
            // ★ 气泡时间到**不再停语音**（P4.5 第 8 条，覆盖 P3.1 的"同生共死"口径）。
            // 旧实现在这里调 voicePlayer.silence()，于是长音频被气泡定时器硬生生截断。
            // 现行裁决：气泡只管气泡，音频由播放器管到自然结束；
            // 真正需要掐断的只有"被更高优先级抢占"，走 clearPhrase()。
        }
        return try {
            val view = PetView(this, handle.id, engine, this)
            applyFeel(view)
            view.configure(crop, scale, padTop.toDouble())
            view.applyFrame(shell)
            // 装扮（P3 第 16 条）：新窗口一挂上就带着当前造型，避免先裸奔一帧。
                val params = layout(placement.width, placement.height).apply {
                x = placement.x
                y = placement.y
            }
            windows.diagAddView(view, params)
            // 等 ViewRootImpl 挂上、尺寸定下来再装（此时 viewTreeObserver 才 isAlive）。
            view.post { view.installTouchInsets() }
            surface.view = view
            surface.params = params
            // 初值必须写进 surface：attach 时 params 已经就是最终尺寸，第一帧 render 的
            // `moved` 是 false（不提交），winW 若保持 0 会让 dump 显示 0x0，
            // 并把 driftPeak 误报成 placement.x（看着像「画面自己跳了一大下」）。
            surface.winX = placement.x; surface.winY = placement.y
            surface.winW = placement.width; surface.winH = placement.height
            surfaces[handle.id] = surface
            PetRuntime.windowCount.set(surfaces.size + riceWindows.size)
            render(surface)
            // 196：隐藏期间新建的窗口（分身 / 换形象重建）也必须当场藏起来，
            // 否则它会带着 `VISIBLE` 出现在应用里，直到下一次 onResume 才被纠正。
            // 岛主不参与（同上：岛的 GONE 是岛自己的语义）。
            if (inAppHidden && handle.id != islandPetId) setSurfaceHidden(surface, true)
            // 图片层必须赶在**气泡窗口之前**建好：同一 type 的 overlay 窗口按添加顺序叠放，
            // 后加的在上层。若等第一次点击才建，图片就会盖住台词气泡（用户 2026-10-25 明确
            // 要求「图片在气泡下方，不能遮挡文字」）。这里紧贴宠物窗口创建，气泡永远更晚。
            imageHost?.prewarm(handle.id)
            true
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot attach overlay", e)
            surface.cursor?.close()
            fail(R.string.permission_required)
            false
        }
    }

    private fun detachSurface(id: Int) {
        val surface = surfaces.remove(id) ?: return
        surface.dismissBubble?.let { handler.removeCallbacks(it) }
        removeAuxiliary(surface.bubble)
        surface.bubble = null
        removeAuxiliary(surface.view)
        surface.view = null
        surface.params = null
        surface.cursor?.close()
        surface.cursor = null
        if (actionsPetId == id) closeMenu()
        PetRuntime.windowCount.set(surfaces.size + riceWindows.size)
    }

    private fun removeWindows() {
        closeMenu()
        // 饭的窗口跟着一起收，但模型留着：灯再亮起来时它还在原地（需求 5）。
        riceWindows.keys.toList().forEach { detachRice(it) }
        surfaces.keys.toList().forEach { detachSurface(it) }
        releaseLoader()
        PetRuntime.windowCount.set(0)
    }

    /**
     * C5 应用重置的**拆除段**：把运行中的宠物收干净，但**不销毁服务、不撤通知**。
     *
     * 为什么不用 `STOP` + 等 `onDestroy`：销毁是异步投递的，而 `onDestroy` 里
     * `rememberPositions()` 会把位置/分身布局写回 `settings/pet.json`（见 `:5262` 附近），
     * 与"删完再重建"没有先后保证 —— 删除先跑完就会被旧值复活。
     *
     * ## 只撤 `startPet()` 会重建的东西
     * `menu` / `imageHost` / `imageRunner` / `PluginBridge` 是 `onCreate` 建的，
     * **这里一律不置空**：原地重启不会再走一次 `onCreate`，动了它们就等于把菜单/图片层/插件桥
     * 永久拆掉。
     *
     * 调用方（`RESET_BEGIN`）随后会发 `START`，走的就是正常的 `startPet()`。
     */
    private fun teardownForReset() {
        island?.detach()
        island = null
        // 图片层只清画面，不释放宿主对象（见上面的 KDoc）。
        imageRunner?.clearAll()
        voicePlayer?.close()
        voicePlayer = null
        Choreographer.getInstance().removeFrameCallback(this)
        handler.removeCallbacksAndMessages(null)
        if (registered) {
            unregisterReceiver(screenReceiver)
            getSystemService(AppOpsManager::class.java).stopWatchingMode(permissionListener)
            registered = false
        }
        registry?.shutdown()
        registry = null
        ensureTilt(false)
        closeMenu("reset")
        removeWindows()
        // 宠物与显式形象选择的**内存**清掉：磁盘马上要空了，留着只会让重建时引用已删的形象。
        petMap.clear()
        explicitSkins.clear()
        // 下一次 `startPet` 之前不许拿旧集合做差集（差集会去关已经不存在的运行包）。
        knownSkinIds = null
        started = false
        stopping = false
        PetRuntime.state.value = RuntimeState(error = PetRuntime.state.value.error)
    }

    private fun releaseLoader() {
        runtimes.clear {
            decodedTotal += it.loader.decoded.get()
            reusedTotal += it.loader.reused.get()
            hitsTotal += it.loader.cacheHits.get()
            missesTotal += it.loader.cacheMisses.get()
            it.loader.close()
        }
    }

    /** 新建一个 loader；默认用当前形象的帧来源（母宠路径），C2 起按包的 source 建。 */
    private fun newLoader(source: FrameSource = frameSource ?: AssetFrameSource(assets)): FrameLoader =
        FrameLoader(source, ::scheduleFrame, { onFramesFailed(it) }, FRAME_BUDGET_BYTES, LOOKAHEAD, DECODE_THREADS)

    /** 当前形象的包；没有就现场登记（只可能发生在启动早期）。 */
    private fun activeRuntime(): SkinRuntime<AssetCatalog, FrameSource, FrameLoader> {
        runtimes.peek(activeSkinId)?.let { return it }
        registerActiveRuntime("activeRuntime")
        return runtimes.peek(activeSkinId) ?: SkinRuntime(activeSkinId, catalog, frameSource ?: AssetFrameSource(assets), newLoader())
    }

    /**
     * 把**当前** catalog/frameSource 登记成一个资源包（`dsh282` C1）。
     *
     * 调用点只有两个：`startPet`（母宠形象就位后）与 `applySkin`（换完数据后）。
     * 同名形象"就地重载"时调用方已先 `closeLoader`，所以这里正常是新建。
     */
    private fun registerActiveRuntime(reason: String) {
        val source = frameSource ?: AssetFrameSource(assets)
        val existing = runtimes.peek(activeSkinId)
        // 同一形象"就地重载"（补装素材/合并内置包）⇒ catalog/source 换了，包必须重建；
        // 身份没变就复用，别把正在用的 loader 关掉。
        if (existing != null && existing.catalog !== catalog) closeLoader(activeSkinId)
        runtimes.getOrCreateCapped(activeSkinId, fallbackSkinId = null) { id ->
            SkinRuntime(id, catalog, source, newLoader(source))
        }
        Log.d(
            TAG,
            "runtime registered: skin=${activeSkinId ?: "builtin"} reason=$reason " +
                "skins=${runtimes.skinCount()} budgetMB=${runtimes.budgetBytes() / (1024 * 1024)}",
        )
    }

    // ---- C2：每形象资源包的按需构建（**只在后台/生命周期路径**，渲染路径只 peek）----

    private val runtimeBuilding = HashMap<String?, String>()   // skinId → reason
    private val runtimeFailed = HashMap<String?, String>()     // skinId → 失败原因

    /**
     * 上一次 `SkinStore.state` 里**存在**的形象集合（含 `null` = 内置）。`null` = 还没收到过。
     *
     * C4（`dsh292`）用它算"这次变化里哪些形象被删/被停用了"，进而关掉它们的运行包。
     * 单纯看"现在的集合里少了不少"是看不出来的 —— 必须留上一份才比得出来。
     */
    private var knownSkinIds: Set<String?>? = null

    /** 形象数撞顶（`MAX_SKINS`）时给用户说过话的 skinId，避免同一件事刷屏。 */
    private val capWarned = HashSet<String?>()

    /** 撞顶气泡的原文（dsh150 口径：不出现路径 / id / 目录名）。 */
    private fun skinCapText() = "最多同时显示 ${SkinRuntimeRegistry.MAX_SKINS} 个形象"

    private fun keyOf(skinId: String?) = skinId ?: "builtin"

    /** 后台建包的**纯数据**部分（catalog + frameSource）；不碰 loader/UI。 */
    private fun loadRuntimeSource(skinId: String?): Pair<AssetCatalog, FrameSource> {
        val builtinPhrases = catalog.phrases
        if (skinId == null) return AssetCatalog.load(assets) to AssetFrameSource(assets)
        val entry = SkinStore.state.value.find(skinId) ?: error("skin not installed: $skinId")
        val built = SkinCatalog.build(this, entry.id, builtinPhrases) ?: error("SkinCatalog.build failed: $skinId")
        return built.catalog to DirFrameSource(built.dir)
    }

    /**
     * 预热若干形象的资源包（`dsh282` C2）。
     *
     * **绝不阻塞调用方**：catalog 在 IO 线程建，loader 在主线程建（`FrameLoader` 与窗口/帧
     * 调度同线程），建好后热应用给正在用该形象的宠物。
     *
     * 为什么必须真落实：`runtimeFor` 在 attach/渲染热路径上，**在那里同步建 catalog 就是 ANR**
     * （`SkinCatalog.build` 是几百毫秒级，和 177 的 `engineName` 同一类事故）。
     */
    private fun prewarmRuntimes(ids: Collection<String?>, reason: String) {
        val todo = ids.filter { id ->
            runtimes.peek(id) == null && !runtimeBuilding.containsKey(id)
        }
        if (todo.isEmpty()) return
        for (id in todo) runtimeBuilding[id] = reason
        Log.d(TAG, "runtime prewarm start: reason=$reason skins=${todo.map { keyOf(it) }}")
        settingsScope.launch {
            for (id in todo) {
                val built = runCatching {
                    withContext(Dispatchers.IO) { loadRuntimeSource(id) }
                }
                runtimeBuilding.remove(id)
                built.onFailure { e ->
                    val reasonText = "${e.javaClass.simpleName}:${e.message.orEmpty().take(60)}"
                    runtimeFailed[id] = reasonText
                    Log.w(TAG, "runtime prewarm failed: skin=${keyOf(id)} reason=$reasonText ⇒ pets stay on mother")
                }.onSuccess { (rtCatalog, rtSource) ->
                    if (runtimes.skinCount() >= SkinRuntimeRegistry.MAX_SKINS) {
                        // lead 要求：撞顶日志必须说清"当时在场几个、都是谁"。
                        Log.e(
                            TAG,
                            "skin cap reached: skins=${runtimes.skinCount()} " +
                                "cap=${SkinRuntimeRegistry.MAX_SKINS} inUse=${runtimes.inUse()} " +
                                "skin=${keyOf(id)} → reuse an existing runtime (no throw)",
                        )
                    }
                    runtimes.getOrCreateCapped(id, fallbackSkinId = null) {
                        SkinRuntime(id, rtCatalog, rtSource, newLoader(rtSource))
                    }
                    // ⚠️ 不能无条件打 "runtime registered"：撞顶时那行会骗人（实测 18:29:53
                    // 同一毫秒既出现 cap reached 又出现 "runtime registered skins=5"，
                    // 事后看日志会以为第 6 个形象也装上了）。
                    if (runtimes.peek(id) == null) {
                        if (capWarned.add(id)) {
                            val text = skinCapText()
                            Toast.makeText(this@PetOverlayService, text, Toast.LENGTH_SHORT).show()
                            petMap[0]?.let { showBubbleOnly(it, text, 2500) }
                            Log.w(
                                TAG,
                                "skin cap hit: skin=${keyOf(id)} not registered ⇒ pets on this skin " +
                                    "render with mother (inUse=${runtimes.inUse()})",
                            )
                        }
                    } else {
                        Log.d(
                            TAG,
                            "runtime registered: skin=${keyOf(id)} reason=prewarm:$reason " +
                                "skins=${runtimes.skinCount()} budgetMB=${runtimes.budgetBytes() / (1024 * 1024)}",
                        )
                    }
                    applyRuntimeToPets(id)
                }
            }
        }
    }

    /**
     * 某形象的包建好后，把**正在用它的宠物**逐个切过去（尺寸/外壳/贴图/游标/动作表）。
     *
     * 与 `applySkin` 的区别：这里不换母宠形象、不动登记簿，只做"资源到位后的一次热应用"。
     * 每一次取包都走 [runtimeFor]（回退路径保留），单只失败也只影响那一只。
     */
    private fun applyRuntimeToPets(skinId: String?) {
        val handles = petMap.values.filter { it.skinId == skinId }
        if (handles.isEmpty()) return
        for (handle in handles) applyRuntimeToPet(handle)
        // 包刚建好：把这个形象自己的 loader 也预热一下（与 attachPets 同口径）。
        runtimes.peek(skinId)?.let { rt ->
            rt.loader.warm(rt.catalog.clipsIn("click") + rt.catalog.clipsIn("drag"), WARM_FRAMES)
        }
        Log.i(TAG, "runtime applied: skin=${keyOf(skinId)} pets=${handles.map { it.id }}")
    }

    /**
     * 把**某一只**宠物热切到它当前 `skinId` 对应的包上：尺寸 / 动作表 / 游标 / 窗口外壳，一次换齐。
     *
     * `dsh292`（188）从 [applyRuntimeToPets] 抽出来的**单独入口**，给"分身被回落"用（见
     * [reconcileCompanionSkins]）。为什么必须单独抽：回落只改 `handle.skinId` 是不够的 ——
     * 引擎里还挂着**旧形象**的动作表（`PetEngine.reloadClips` 没跑过），于是渲染时按旧 clip id
     * 向新 loader 要帧 ⇒ 永远要不到，`drawn` 不涨、`skipNoFrame` 也不涨（不是"缺帧"而是"查无此
     * clip"），表现就是**那只宠物停在最后一帧不动、还在世界里走来走去**。
     * 2026-12-02 真机实测：删掉在用形象后，分身 `drawn` 冻结在 8002、`clip=self.baie.q#walk`
     * 而 `skin=builtin` —— 这就是设计稿 §6 警告的那个形态，必须在 C4 里一并修掉。
     */
    private fun applyRuntimeToPet(handle: PetHandle) {
        val rt = runtimeFor(handle.id, handle.skinId)
        val scale = scaleOf(handle)
        resizeEngine(handle.engine, scale, rt.catalog.anchor)
        runCatching { handle.engine.reloadClips(rt.catalog.clips) }
        val surface = surfaces[handle.id]
        if (surface != null) {
            surface.cursor?.close()
            surface.cursor = cursorFor(handle)
            surface.scale = scale
            surface.view?.configure(rt.catalog.unionCrop, scale, extraTopPad(rt.catalog.unionCrop, rt.catalog).toDouble())
            clampToSafeBounds(surface)
            render(surface)
        } else {
            attach(handle)
        }
    }

    /**
     * 取某只宠物的资源包（`dsh282` C2）：**只查表，绝不在这里建 bundle**。
     *
     * 命中 ⇒ 返回该形象自己的包；未命中 ⇒ 返回母宠包，并按原因分开留痕：
     * - 正在预热 ⇒ `Log.i("runtime pending …")`（这是**预期**的短暂态，不算回退 W）；
     * - 预热失败/没装 ⇒ `Log.w("… ⇒ render with mother runtime")`（真回退，验收看这条必须为 0）。
     */
    private fun runtimeFor(
        petId: Int,
        skinId: String?,
    ): SkinRuntime<AssetCatalog, FrameSource, FrameLoader> {
        runtimes.peek(skinId)?.let { return it }
        val active = activeRuntime()
        val key = "$petId:${keyOf(skinId)}"
        if (runtimeBuilding.containsKey(skinId)) {
            if (missingSkinWarned.add(key)) {
                Log.i(
                    TAG,
                    "runtime pending: skin=${keyOf(skinId)} pet=$petId reason=${runtimeBuilding[skinId]} " +
                        "⇒ draw with mother until ready",
                )
            }
            return active
        }
        if (missingSkinWarned.add(key)) {
            Log.w(
                TAG,
                "skin '${keyOf(skinId)}' has no runtime for pet $petId " +
                    "(failed=${runtimeFailed[skinId] ?: "not built"}) ⇒ render with mother runtime " +
                    "(active=${keyOf(activeSkinId)})",
            )
        }
        return active
    }

    /**
     * 取这个形象的 loader；**没有就退回母宠的**（不再建包 —— 建包只走 [prewarmRuntimes]）。
     *
     * 到 5 个形象上限时的 `Log.e` 在 [prewarmRuntimes] 的登记处（`getOrCreateCapped` 不抛）。
     */
    private fun loaderFor(skinId: String?): FrameLoader =
        (runtimes.peek(skinId) ?: activeRuntime()).loader

    /**
     * 给这只宠物建**属于它自己形象**的游标（`dsh297`）。
     *
     * 为什么不直接用 `runtimeFor(...).loader`：`runtimeFor` 在"包还没建好/建包失败"时会**回退母宠**，
     * 而拿母宠的 loader 去服务另一只形象的 clip 是**必死组合** —— 请求的路径在母宠的源里根本不存在
     * ⇒ `open` 永远返回 null ⇒ 解码线程成片 miss（旧实现里 3 次就让整个服务 `stopSelf`，
     * 用户丢全部桌宠）。所以：**包不在就暂时不给游标**。
     *
     * 渲染端本来就支持 `cursor == null`（`render()` 里是 `surface.cursor?.request(...)`，
     * 拿不到帧时 `present(null)` 会保留最后一帧），等 [applyRuntimeToPets] 把包建好后
     * [applyRuntimeToPet] 会把真游标补上。
     */
    private fun cursorFor(handle: PetHandle): FrameLoader.Cursor? {
        val rt = runtimes.peek(handle.skinId)
        if (rt == null) {
            Log.i(
                TAG,
                "cursor deferred: skin=${keyOf(handle.skinId)} pet=${handle.id} (runtime not ready)",
            )
            return null
        }
        return rt.loader.cursor(handle.id)
    }

    private fun closeLoader(skinId: String?) {
        runtimes.remove(skinId) {
            decodedTotal += it.loader.decoded.get()
            reusedTotal += it.loader.reused.get()
            hitsTotal += it.loader.cacheHits.get()
            missesTotal += it.loader.cacheMisses.get()
            it.loader.close()
        }
    }

    /**
     * 关掉一个形象的 loader —— **只在没有任何宠物用它时**。
     *
     * `dsh269`：换形象只洗"跟随这次切换"的那批宠物，别的形象的分身还在用旧 loader 的游标；
     * 提前关掉会让它们的画面永久冻住（游标挂在已关闭的 loader 上，解码不再回来）。
     */
    private fun closeLoaderIfUnused(skinId: String?) {
        if (activeSkinId == skinId) return
        if (petMap.values.any { it.skinId == skinId }) return
        closeLoader(skinId)
    }

    /**
     * `dsh292`（188）C4：**没有任何宠物在用**这个形象时，关掉它的运行包并留一行审计日志。
     *
     * 与 [closeLoaderIfUnused] 的区别只有两件事，都很重要：
     * 1. **在途建包跳过**（[runtimeBuilding]）：正在建的包被关掉，建完就是一个没人引用的孤儿包
     *    （设计稿 §6 红线）。在途那个建完后会自己走一遍 `applyRuntimeToPets`，那时再判。
     * 2. **关闭时打一条统一格式的审计行**，把 loader 自己的计数与关闭后的登记表状态一起记下 ——
     *    真机验收要靠这一行证明"loader 真的释放了"，而不是"日志说它释放了"：
     *    `runtime closed: skin=… reason=… decoded=… reused=… hits=… misses=… skins=… budgetMB=… inUse=…`
     *
     * @param reason 调用点语义（`exit-companion` / `uninstalled` / 将来别的），不做枚举是为了
     *   不影响调用方的可读性；日志里原样出现，验收时按它 grep。
     */
    private fun closeRuntimeIfIdle(skinId: String?, reason: String) {
        if (activeSkinId == skinId) return
        if (petMap.values.any { it.skinId == skinId }) return
        if (runtimeBuilding.containsKey(skinId)) {
            // 在途建包不许关；建完之后它的 onSuccess 会 applyRuntimeToPets，那里再判一次。
            Log.i(TAG, "runtime close skipped: skin=${keyOf(skinId)} reason=$reason (build in flight)")
            return
        }
        val rt = runtimes.peek(skinId) ?: return
        val decoded = rt.loader.decoded.get()
        val reused = rt.loader.reused.get()
        val hits = rt.loader.cacheHits.get()
        val misses = rt.loader.cacheMisses.get()
        closeLoader(skinId)   // 它把四个计数并入全局累计，并真的 close() 了 loader
        Log.i(
            TAG,
            "runtime closed: skin=${keyOf(skinId)} reason=$reason decoded=$decoded reused=$reused " +
                "hits=$hits misses=$misses skins=${runtimes.skinCount()} " +
                "budgetMB=${runtimes.budgetBytes() / (1024 * 1024)} inUse=${runtimes.inUse()}",
        )
    }

    private fun warmFrames() {
        // C2：每个在场形象各预热自己的 loader（同形象两只只跑一次）。
        for (skinId in (petMap.values.map { it.skinId } + activeSkinId).distinct()) {
            val rt = runtimes.peek(skinId) ?: continue
            rt.loader.warm(rt.catalog.clipsIn("click") + rt.catalog.clipsIn("drag"), WARM_FRAMES)
        }
    }

    private fun onFramesFailed(error: Exception) {
        Log.e(TAG, "Frame decode failed", error)
        fail(R.string.assets_failed)
    }

    // ---- companions --------------------------------------------------------

    private fun companionIds() = petMap.keys.filter { it != 0 }.sorted()

    override fun companionCount() = companionIds().size

    /**
     * 取某只宠物**可用的**资源包（`dsh282` C1）；取不到就回退母宠包并 `Log.w` 一次。
     *
     * 与 178 的 `catalogFor` 语义等价（178 只保证"不静默、不崩、画成母宠"），
     * 区别是现在返回的是**整个包**（catalog + frameSource + loader），C2 从这里开始按形象取。
     * **回退分支不能删**：卸载中、构建失败、撞 5 形象上限时它是最后一道保险。
     */
    private fun runtimeOf(petId: Int, skinId: String?): SkinRuntime<AssetCatalog, FrameSource, FrameLoader> =
        runtimeFor(petId, skinId)

    /** 只看 catalog 的便捷入口（造引擎时用）；语义与 [runtimeOf] 一致。 */
    private fun catalogFor(petId: Int, skinId: String?): AssetCatalog = runtimeOf(petId, skinId).catalog

    /** 已经为哪只宠物警告过"形象没资源包"（每只每形象只打一次，避免刷屏）。 */
    private val missingSkinWarned = HashSet<String>()

    /**
     * 生成一只分身（`dsh271`）。
     *
     * @param skinId 这只分身用哪个形象（`null` = 内置）。菜单「生成子代理」列表把选中项传进来。
     *   C1 仍只登记 bundle；渲染真正按只取是 C2。
     */
    override fun spawnCompanion(skinId: String?): Boolean {
        if (!started) return false
        if (companionCount() >= CompanionCodec.MAX_COMPANIONS) return false
        val mother = petMap[0] ?: return false
        val id = (1..CompanionCodec.MAX_COMPANIONS).firstOrNull { !petMap.containsKey(it) } ?: return false
        // C2：预建命中就用它；没命中 ⇒ 先按母宠出生 + 后台建包，建好后 applyRuntimeToPets 变身。
        // "变过身"必须永远有证据（lead 红线：用户说"我明明选了白厄"时要能对账）。
        val rt = runtimes.peek(skinId)
        if (rt == null) {
            Log.w(
                TAG,
                "runtime not ready for skin=${keyOf(skinId)} pet=$id ⇒ spawn with mother, " +
                    "transform when built (build=${runtimeBuilding[skinId] ?: "queued"})",
            )
            prewarmRuntimes(listOf(skinId), "spawn")
        }
        val mine = rt ?: activeRuntime()
        val engine = PetEngine(mine.catalog.clips)
        applyFeel(engine)
        engine.wander = settings.wander
        resizeEngine(engine, companionScale(mine.catalog.body.height), mine.catalog.anchor)
        val index = companionCount() + 1
        // 世界坐标对齐：分身和本体在世界里是同一个位置、同一双脚底，
        // 只是各自的引擎坐标要按自己的比例除回去。以前直接把本体的引擎坐标
        // 塞给分身的引擎，两者根本不在一个坐标系里。
        val ratio = CompanionCodec.COMPANION_SCALE
        val worldX = mother.engine.x * scaleRatio(mother) +
            catalog.anchor.width + CompanionCodec.spawnOffset(index)
        val worldFeet = mother.engine.y * scaleRatio(mother) + catalog.anchor.height
        engine.placeAt(worldX / ratio, worldFeet / ratio - mine.catalog.anchor.height)
        val handle = PetHandle(id, engine, skinId)
        petMap[id] = handle
        if (surfaces.isNotEmpty() || interactive()) attach(handle)
        registry?.onEvent(PetEvent.Spawned(handle))
        // `dsh295`（用户 2026-12-02）：「召唤的分身形象若是当前使用的主形象，则切换形象的时候会自动切换过去
        // （分身也会同步变成切换过去的形象）」。
        // 根因就是下面这行：**把"选成母宠当前形象"当成"跟随"**（`remove`），于是母宠一换这只也跟着换 ——
        // 用户明明做过一次显式选择。现在**无条件记录**：选成母宠当前形象同样算一次显式选择。
        // `SkinScope.follows` 的判据**没变**（表里有 = 不跟、表里没有 = 跟随），变的是"选了一样的"不再等于跟随。
        // ⚠️ 别改回 `if (skinId == activeSkinId) explicitSkins.remove(id)`：那样会重演本缺陷。
        explicitSkins[id] = skinId
        rememberPositions()
        persistCompanionSkins()
        publishState()
        renderAll()
        return true
    }

    override fun exitCompanion(pet: PetHandle): Boolean {
        val id = if (pet.isCompanion) pet.id else companionIds().lastOrNull() ?: return false
        val handle = petMap.remove(id) ?: return false
        // `dsh286`：这只没了，它的显式选择也跟着作废（否则下次生成会复活旧形象）。
        explicitSkins.remove(id)
        // 顺序红线（设计稿 §6）：**先关游标**，再判"还有没有人用这个形象"。
        detachSurface(id)
        registry?.onEvent(PetEvent.Exited(handle))
        rememberPositions()
        persistCompanionSkins()
        // C4（`dsh292`）：退出分身之后，如果这个形象已经没有任何宠物在用，就把它的运行包关掉。
        // 位置必须在 detachSurface 之后 —— 反了就是"游标挂在已关闭的 loader 上"（`dsh269` 冻屏）。
        closeRuntimeIfIdle(handle.skinId, "exit-companion")
        publishState()
        renderAll()
        return true
    }

    /**
     * 台词状态 → 音频优先级（用户第 6、7、8 条）。
     *
     * - `LOW`（自动行为）：碎碎念、待机、行走、生气。**不许打断任何正在响的东西**，
     *   撞上了就丢掉自己——包括「自动行为台词不许顶掉正在播的碎碎念气泡」。
     * - `HIGH`（用户主动 / 事件驱动）：点击、菜单、进食、伴侣、天气、解锁、应用感知。
     *   可以打断碎碎念，并把旧的**彻底 stop**、绝不续播。
     */
    private fun priorityOf(state: PhraseState?): VoiceArbitration.Priority = when (state) {
        PhraseState.RAMBLE, PhraseState.IDLE, PhraseState.WALK, PhraseState.ANGRY, null ->
            VoiceArbitration.Priority.LOW

        else -> VoiceArbitration.Priority.HIGH
    }

    private fun exitAllCompanions() {
        companionIds().toList().forEach { id -> petMap[id]?.let { exitCompanion(it) } }
    }

    /**
     * 用户**显式**给某只分身选过的形象（`dsh286`）。
     *
     * - `containsKey(id)` = 用户选过（值可以是 `null`，那表示"显式选内置"）；
     * - 不在表里 = 跟随母宠：母宠换形象时它跟着换，**而且跟随出来的新值绝不写回本表**。
     *
     * 【为什么不在 `persistCompanionSkins` 里直接读 `petMap` 的 skinId】
     * 旧实现就是那样，于是"跟随"产生的值在下一帧就被当成用户选择落了盘：
     * 2026-11-29 真机实测，母宠切白厄 → 两只内置分身跟着变白厄 → 落盘把 `2=白厄` 洗成
     * `2=builtin`/`3=白厄`，用户原来那条显式选择**永久丢失**。跟随只是运行期状态，不是选择。
     *
     * 【老存档】读出来"每只都记"的老数据一律当显式（见 [CompanionSkins] 的 KDoc），
     * 那些分身因此不再自动跟随母宠——这比再吃一次用户选择安全。
     */
    private val explicitSkins = HashMap<Int, String?>()

    private fun restoreCompanions() {
        if (!settings.companions) return
        // `dsh274` 3-1：每只分身用哪个形象存在 `settings/pet.json`；没有存档（老版本）⇒ M2 继承母宠。
        val saved = preferences.companionSkins()
        // `dsh286`：存档里有的都是**用户显式选择**；表里没有的才跟随母宠。
        explicitSkins.clear()
        explicitSkins.putAll(saved)
        Log.i(TAG, "restore companions: saved=$saved explicit=$explicitSkins active=$activeSkinId")
        for ((x, y) in preferences.companionLayout()) {
            val id = (1..CompanionCodec.MAX_COMPANIONS).firstOrNull { !petMap.containsKey(it) } ?: break
            val skinId = CompanionSkins.resolve(saved, id, activeSkinId)
            val rt = runtimes.peek(skinId) ?: activeRuntime()
            val engine = PetEngine(rt.catalog.clips)
            applyFeel(engine)
            engine.wander = settings.wander
            resizeEngine(engine, companionScale(rt.catalog.body.height), rt.catalog.anchor)
            engine.restorePosition(x, y)
            petMap[id] = PetHandle(id, engine, skinId)
        }
        // C2：恢复出来的分身如果各有别的形象，后台把它们的包建好（不在启动路径同步建）。
        prewarmRuntimes(petMap.values.map { it.skinId }.distinct(), "restore")
        persistCompanionSkins()
        // 启动恢复出来的 skinId 也要**立刻**校验一次：`reconcileCompanionSkins()` 平时只在
        // 形象登记表变化时被调用，而"重启后指向一个已删除/已停用形象"恰恰不伴随登记表变化，
        // 以前要等用户再动一次形象才被修正（`dsh281` 止血）。
        reconcileCompanionSkins()
    }

    /** 把**用户显式选过的**分身形象写回存档（`dsh286`：跟随出来的值不落盘）。 */
    private fun persistCompanionSkins() {
        // 关闭中、或还没起来时绝不回写：拆除分身不是"用户不要这个形象了"。
        if (stopping || !started) return
        // 只写显式选择，且只写**当前仍存在**的分身：退出/关子代理留下的陈旧 id 不许复活。
        val alive = companionIds().toHashSet()
        val byId = explicitSkins.filterKeys { it in alive }
        Log.d(TAG, "persist companion skins (explicit): $byId")
        runCatching { preferences.saveCompanionSkins(byId) }
            .onFailure { Log.w(TAG, "save companion skins failed: ${it.javaClass.simpleName}") }
    }

    /**
     * 形象被删掉/停用后，把还在用它的分身**回落到母宠当前形象**（不是内置，`dsh274` 3-1）。
     *
     * 只在形象登记表真的变了时调用；每只只改一次并 `Log.w` 留痕（否则用户只会看到
     * "某只分身自己变了形象"却查不到原因）。
     */
    private fun reconcileCompanionSkins() {
        val exist = runCatching {
            SkinStore.state.value.entries.mapTo(HashSet<String?>()) { it.id } + setOf<String?>(null)
        }.getOrDefault(setOf<String?>(null))
        // 只有**登记簿还没装好**时才不判：`SkinStore.peek() == null` 表示 `install()` 还没跑，
        // 这时 `entries` 空是"还没加载"，不是"形象被删"。
        //
        // ⚠️ 不能用 `exist.size <= 1` 代替：用户**真的把唯一那个第三方形象删了**时，
        // `entries` 只剩内置、`size` 也正好是 1 —— 那种时候必须判，否则那只分身的
        // `skinId` 会一直指着一个已经不存在的形象。
        if (runCatching { SkinStore.peek() }.getOrNull() == null) return
        var changed = false
        // 被回落过的这几只，等下要逐只热应用（`dsh292`）。
        val fallen = ArrayList<PetHandle>()
        Log.i(TAG, "reconcile companion skins: exist=$exist active=$activeSkinId")
        for (handle in petMap.values) {
            if (!handle.isCompanion) continue
            val fixed = CompanionSkins.reconcile(handle.skinId, exist, activeSkinId)
            if (fixed != handle.skinId) {
                Log.w(TAG, "companion ${handle.id} skin removed: ${handle.skinId} → ${fixed ?: "builtin"}")
                handle.skinId = fixed
                // `dsh286`：显式选择指向的形象已经不存在了 ⇒ 删掉这条，改回"跟随母宠"。
                explicitSkins.remove(handle.id)
                changed = true
                fallen.add(handle)
            }
        }
        if (changed) persistCompanionSkins()
        // `dsh292`（188）：**回落不只是改个 id** —— 必须把这只热切到新形象的动作表/外壳/游标上，
        // 否则引擎里挂着旧形象的动作表，渲染按旧 clip id 向新 loader 要帧，永远要不到：
        // 表现是那只宠物停在最后一帧不动、`drawn` 不再增长（2026-12-02 真机实测踩到）。
        // 放在最后：先把所有 skinId 改完，再逐只热应用，避免中途 attach 到半旧状态。
        for (handle in fallen) {
            runCatching { applyRuntimeToPet(handle) }
                .onFailure { Log.w(TAG, "companion ${handle.id} hot apply failed: ${it.javaClass.simpleName}") }
        }
        if (fallen.isNotEmpty()) {
            Log.i(TAG, "companion skins re-applied: pets=${fallen.map { it.id }} " +
                "skin=${keyOf(activeSkinId)}")
        }
    }

    private fun rememberPositions() {
        // onDestroy saves once before shutdown; module cleanup must not erase that household.
        if (!started) return
        petMap[0]?.let { preferences.savePosition(it.engine.normalizedX, it.engine.normalizedY) }
        preferences.saveCompanionLayout(companionIds().mapNotNull { id ->
            petMap[id]?.let { it.engine.normalizedX to it.engine.normalizedY }
        })
    }

    // ---- module host -------------------------------------------------------

    override val options: PetOptions get() = settings

    override val builtinPhrases: List<String> get() = catalog.phrases

    override val pets: List<PetHandle> get() = petMap.values.toList()

    override val bodyBox: SourceBox get() = catalog.anchor

    /** The collision module needs both pets in one space; the mother is the unit. */
    override fun scaleRatio(pet: PetHandle): Double {
        val mother = motherScale
        return if (mother > 0.0) scaleOf(pet) / mother else 1.0
    }

    override val context: Context get() = this

    override fun phrase(resId: Int): String = getString(resId)

    override fun now(): Long = SystemClock.elapsedRealtime()

    /**
     * 198：**应用内隐藏期间，宠物不许自己开口**。
     *
     * 用户原话：「需要在隐藏期间默认关闭语音语气包（不然隐藏了还能说话就有点奇怪。）」
     *
     * 只拦"宠物自己开口"（`SpeechModule.speakState` 那一处闸门）；用户在音色/台词页
     * 主动试听走 `sayKey()` → `showPhrase()`，不经过这个闸门（他就是要听）。
     *
     * 真源就是 [inAppHidden] —— 这里**不存**第二份状态，也不额外订阅任何东西。
     */
    override fun petSpeechAllowed(): Boolean = !inAppHidden

    /** 被 [petSpeechAllowed] 拦掉的台词条数（198 的 dump 证据）。 */
    private var speechMuted = 0L

    override fun noteSpeechMuted() {
        speechMuted++
        // 每次只打一行：隐藏期间台词触发频率很低（碎碎念 3–10 分钟一条），
        // 不会刷屏；没有这一行，"没听到"就只能靠耳朵判。
        Log.i(TAG, "speech muted: in-app hidden (count=$speechMuted)")
    }

    override fun effectivePhrases(): List<String> =
        PhraseBook.resolve(settings.phrases, catalog.phrases)

    /**
     * 某只宠物某个状态的候选台词（P2.4 / dsh253 / `dsh276` 3-2A）。
     *
     * **四级优先级不变**，只把"读哪份配置、读哪个 catalog"从"母宠当前形象"换成"**这只自己的形象**"：
     * 母宠（id 0）仍用 `activeSkinId`（零变化）；分身用 `handle.skinId`；`null` = 内置配置。
     *
     * 1. 用户为该形象写的台词（`PoolRepository.forSkin`）；
     * 2. 形象包自带（读该形象自己的 `manifest.json` 的 `phrases`；RAMBLE 可退到该包的 idle）；
     * 3. 内置形象：内置语音语料（带录音）→ 通用短语；
     * 4. 第三方形象：**沉默**（绝不 `return catalog.phrases` —— 那是内置短语）。
     */
    override fun phrasesFor(state: PhraseState, pet: PetHandle): List<String> {
        val skinId = if (pet.isCompanion) pet.skinId else activeSkinId
        val pool = PoolRepository.forSkin(skinId)
        val config = pool.phrasesOf(state)
        if (!config.enabled) return emptyList()
        // 1) 用户自己写的台词：最高优先级
        if (config.texts.isNotEmpty()) {
            return PhraseBook.clean(config.texts).also {
                logPhraseSource(pet, state, skinId, "user", it)
            }
        }

        // 2) 形象包自带（dsh253）。RAMBLE 没有自己的 key 时退到该包的 idle ——
        //    这只影响"包自带"这一级；内置形象的 RAMBLE 仍走下面的 `PhraseBook.STATE_GROUP`。
        val ownPhrases = ownPhrasesFor(skinId)
        val own = ownPhrases[state].orEmpty().ifEmpty {
            if (state == PhraseState.RAMBLE) {
                ownPhrases[PhraseState.IDLE].orEmpty()
            } else {
                emptyList()
            }
        }
        if (own.isNotEmpty()) return own.also { logPhraseSource(pet, state, skinId, "skin", it) }

        // 3) 内置形象：内置语音语料（文本与录音同 key 绑定），再兜到通用短语
        if (skinId == null) {
            val voiced = pool.visibleBuiltin(state, PhraseBook.builtinFor(state))
            if (voiced != null) return voiced.also { logPhraseSource(pet, state, skinId, "builtin-voice", it) }
            return catalog.phrases.also { logPhraseSource(pet, state, skinId, "builtin-generic", it) }
        }

        // 4) 第三方形象且没有任何台词 ⇒ 沉默（SpeechModule 看到空表就不弹气泡、不出声）
        logPhraseSource(pet, state, skinId, "silent", emptyList())
        return emptyList()
    }

    /** 台词来源的观测点（`dsh276` 3-2A 真机验收就是靠这一行分辨"是哪只、哪份"）。 */
    private fun logPhraseSource(pet: PetHandle, state: PhraseState, skinId: String?, level: String, lines: List<String>) {
        Log.d(TAG, "phrases pet=${pet.id} skin=${skinId ?: "builtin"} state=${state.key} level=$level n=${lines.size}")
    }

    /**
     * 某形象包自带的台词表（`dsh276` 3-2A）。
     *
     * 母宠当前形象直接用现成的 `catalog.phrasesByState`（零 IO）；其它形象读它自己目录里的
     * `manifest.json`（只解析这一份 JSON，不 build 整套素材），解析失败/没装 ⇒ 空表 + `Log.w`，
     * 由四级分流的第 4 级决定"沉默"。
     */
    private fun ownPhrasesFor(skinId: String?): Map<PhraseState, List<String>> {
        if (skinId == activeSkinId) return catalog.phrasesByState
        if (skinId == null) return emptyMap()
        skinPhrasesCache[skinId]?.let { return it }
        val root = runCatching { SkinStore.peek()?.entryDir(skinId) }.getOrNull() ?: return emptyMap()
        val file = File(root, AssetLayout.MANIFEST)
        if (!file.isFile) return emptyMap()
        val parsed = runCatching { SkinManifest.fromJson(file.readText()) }.getOrNull()
        val manifest = when (parsed) {
            is SkinResult.Ok -> parsed.value
            else -> {
                Log.w(TAG, "skin phrases unreadable for $skinId")
                return emptyMap()
            }
        }
        return manifest.phrases.also { skinPhrasesCache[skinId] = it }
    }

    /** 模块之间的事件广播（FeedingModule 进食 → SpeechModule 说吃食台词）。 */
    override fun emitEvent(event: PetEvent) {
        if (started) registry?.onEvent(event)
        // 图片层同样吃模块事件：进食的 `AteStarted` 由 FeedingModule 经这里发出。
        if (started && !userPaused) imageRunner?.onEvent(event)
    }

    /**
     * 说一句话。
     *
     * 199 起把实现搬到 [speakPhrase]（多一个**来源**参数）：插件也会说，而"谁说的"决定
     * `cancel()` 该掐哪一句。**公开签名没变** —— 来源是宿主内部账本，不是给插件/调用方看的参数。
     */
    override fun showPhrase(
        pet: PetHandle,
        text: String,
        durationMs: Long,
        withBubble: Boolean,
        withVoice: Boolean,
    ) {
        speakPhrase(pet, text, durationMs, withBubble, owner = null, withVoice = withVoice)
    }

    /**
     * 说话的唯一实现。
     *
     * @param owner `null` = 宠物自己 / 用户试听；`plugin:<id>` = 某个插件要说的（只用于
     *   [speechOwner] 记账，让插件 `cancel()` 只掐自己那一句）。
     */
    private fun speakPhrase(
        pet: PetHandle,
        text: String,
        durationMs: Long,
        withBubble: Boolean,
        owner: String?,
        withVoice: Boolean = true,
    ) {
        com.bigfish.dshpet.diag.Diag.count("pet.phrase")
        if (!started || userPaused) return
        // 来源账本只在这一个出口更新：任何一句真的说出口的话都会经过这里。
        speechOwner = owner
        val surface = surfaces[pet.id] ?: return
        // 语音与气泡是一个整体（用户第 8 条「同生共死」）：
        // 先问语音层能不能播，被更高优先级挡下就**连气泡一起丢弃**，
        // 绝不允许出现「字没了声音还在响」或「声音被换了但字还在」。
        // P4.5 第 6 条最后一半：这一句如果有配套录音（用户自己配的 audioUri），
        // 必须优先播它；没有才反查内置 key，再没有就只出文字。
        val phraseState = PetRuntime.lastPhraseState.get()
        val audioUri = PoolRepository.current().audioUriOf(text, phraseState)
        val outcome = if (!withVoice) {
            // dsh241 无语音模式：不出声，但要把**正在响的那句掐掉** —— 天气气泡仍是 HIGH，
            // 用户口径「气泡同样打断碎碎念」。气泡时长由调用方给（天气固定 4.5s）。
            voicePlayer?.silence()
            VoicePlayer.Outcome.UNAVAILABLE
        } else if (
            // dsh267：天气与天气试听有自己的开关（weatherVoice / 试听强制 true），
            // 不受「关碎碎念」连带。sayKey（音色页试听）也是用户主动，日后要拆时在这里一起放行。
            phraseState == PhraseState.WEATHER ||
            PoolRepository.pool.value.ramble.voice
        ) {
            voicePlayer?.playPhrase(text, audioUri, priorityOf(phraseState))
                ?: VoicePlayer.Outcome.UNAVAILABLE
        } else {
            VoicePlayer.Outcome.UNAVAILABLE
        }
        if (outcome == VoicePlayer.Outcome.DISCARDED) {
            // 这条台词整个作废：气泡不出、图片也不动，等下一次触发。
            return
        }
        // dsh258：试听"只弹字没声"的定位日志 —— 区分有无 VoicePlayer、音频解析结果。
        Log.i(
            "WeatherSay",
            "voice outcome=$outcome player=${voicePlayer != null} " +
                "state=$phraseState uri=${audioUri != null} text=${text.take(8)}",
        )
        if (!withBubble) return
        // 双向抢占（后手方向）：气泡要出来的这一刻，同宠物的图片立刻收掉。
        // 两条方向合成「绝对不许共存」，谁后触发谁活（用户 2026-10-25 拍板）。
        imageHost?.clear(pet.id)
        val view = surface.bubble ?: createBubble(surface) ?: return
        view.setPhrase(text)
        // dsh244 文图共放：**每次有图就配**（没有概率）；只对"宠物自己说的话"配，
        // plugin 语音 / 用户试听不配；系统提示走 showBubbleOnly，不经过这里。
        // 图源：事件自己的池 → 空则全局库 → 都没有就只显示文字。
        val pick = if (settings.poolMixedPlay && owner == null) {
            phraseState?.let { imageRunner?.pickForBubble(pet, it) }
        } else {
            null
        }
        val imageShown = view.applyImage(pick?.key, pick?.local == true, safe.height())
        // 这一次触发已经有气泡配图 ⇒ 独立图片层跳过这一张（只跳这一次，不是永久跳过这类图）。
        if (imageShown && pick?.event != null) imageRunner?.markBubbleImage(pet.id)
        // 图片加载会改变气泡高度，贴完图必须重新落位。
        if (imageShown) view.post { positionBubble(surface) }
        PetRuntime.lastPhrase.set(text)
        if (view.visibility != View.VISIBLE) {
            // 197：宠物被「应用内隐藏」藏起来时，气泡**不许单独浮在应用界面上**
            // （气泡是独立窗口，setSurfaceHidden 只把它设成 INVISIBLE，台词一来
            // 又会把我们自己设的 INVISIBLE 覆盖成 VISIBLE ⇒ 宠物没了、字还在）。
            view.visibility = if (inAppHidden) View.INVISIBLE else View.VISIBLE
            view.post { positionBubble(surface) }
        }
        val dismiss = surface.dismissBubble ?: return
        handler.removeCallbacks(dismiss)
        // ★ 气泡时长跟着音频走（用户 2026-10-31 定案）：
        //   bubbleUntil = max(字数估算, 音频真实时长)，取不到音频就退回调用方传的值。
        //   效果「声音念完的那一刻气泡刚好消失」，绝不允许"字没了声音还在半空飘"。
        val audioMs = if (withVoice) voicePlayer?.durationOfPhrase(text, audioUri) else 0L
        val bubbleMs = maxOf(durationMs, DurationProvider.bubbleMs(text, audioMs))
        // 【2026-11-20 已撤销：岛不再显示台词】
        //
        // dsh185 曾在这里接过 SAY 槽：`if (islandPetId == pet.id) island?.say(text, bubbleMs)`，
        // 判据是"宠物已被收进岛"（在屏幕上时气泡已经显示这句话，岛上再来一遍是重复）。
        // 用户 2026-11-20 拍板「**其实可以不显示台词的，岛内宠物不说话**」⇒ 这一行撤掉。
        //
        // ⚠️ **不要因为"反正没人用"去删 `IslandMachine` 的 SAY 槽**：三槽位是 dsh177 为
        // "播报打断驻留"设计的，删它要改 `activeSlot` 优先级 + 一批单测，收益为零。
        // 也不要在 `SpeechModule` 里加"岛内不说话"的拦截：**没有证据它会说**，
        // 现在拦等于给未证实的行为写代码，还可能拦错闸门（见 `§45.10 ③`）。
        handler.postDelayed(dismiss, bubbleMs)
        positionBubble(surface)
    }

    override fun clearPhrase(pet: PetHandle) {
        val surface = surfaces[pet.id] ?: return
        surface.dismissBubble?.let { handler.removeCallbacks(it) }
        surface.bubble?.visibility = View.INVISIBLE
        // 气泡消失 = 这一句彻底结束：语音也立刻 stop，不做任何续播
        //（用户第 8 条「气泡消失，语音必须 Stop」）。
        voicePlayer?.silence()
        // 气泡已经不在屏幕上了，`phrase` 也必须跟着空：它是「当前显示的话」而不是
        // 「最后说过的话」。不清的话，dump 里 `phrase=` 仍是非空，就完全无法判断
        // 双向抢占到底有没有生效（图片层靠这个字段做验收）。
        PetRuntime.lastPhrase.set("")
    }

    /**
     * 后台服务要给用户看的提示，**一律走这里，不要用 `showPhrase`**（`dsh272`）。
     *
     * 1. `showPhrase` 与语音同生共死（气泡时长 = max(字数估算, 音频真实时长)，且
     *    「语音被拦截则气泡必须消失」是宪法 ⑤）⇒ 正在播语音时整条会被 `DISCARDED`。
     *    **实测 164 用 `showPhrase` 发"最多 5 只"时根本没出现**，dump 的 `phrase=` 还是上一句台词。
     * 2. **Toast 也不行**：GT2 上后台服务的 Toast 在 `dumpsys window` 里连窗口都没有，用户看不见。
     *    「点了没反应」是本项目已经栽过三次的形态，别再往它上面加第四次。
     *
     * 所以这条旁路只做 `showPhrase` 里"出气泡"那一段（`imageHost.clear` + 复用/新建气泡 +
     * 定时收起），**完全不碰语音**。
     *
     * 验证方式：dump 里的 `phrase=` 会等于这句话（气泡窗口不进 a11y 树，`uiautomator` 看不到）。
     */
    private fun showBubbleOnly(pet: PetHandle, text: String, durationMs: Long) {
        val surface = surfaces[pet.id] ?: return
        imageHost?.clear(pet.id)
        val view = surface.bubble ?: createBubble(surface) ?: return
        view.setPhrase(text)
        // 系统提示/彩蛋空提示：**只文字、不配图**（用户 2026-12-06 口径）。
        view.hideImage()
        PetRuntime.lastPhrase.set(text)
        if (view.visibility != View.VISIBLE) {
            // 197：宠物被「应用内隐藏」藏起来时，气泡**不许单独浮在应用界面上**
            // （气泡是独立窗口，setSurfaceHidden 只把它设成 INVISIBLE，台词一来
            // 又会把我们自己设的 INVISIBLE 覆盖成 VISIBLE ⇒ 宠物没了、字还在）。
            view.visibility = if (inAppHidden) View.INVISIBLE else View.VISIBLE
            view.post { positionBubble(surface) }
        }
        val dismiss = surface.dismissBubble ?: return
        handler.removeCallbacks(dismiss)
        handler.postDelayed(dismiss, durationMs)
        positionBubble(surface)
    }

    /** The desktop''s Q 弹 pulse, triggered by a tap (in the view) or a real hit. */
    override fun squash(pet: PetHandle) {        surfaces[pet.id]?.view?.squash()
    }

    private fun createBubble(surface: Surface): BubbleView? {
        // dsh244：气泡结构 = 文字（上）+ 图片（下），两条通道仍分开（事件图/彩蛋图走 ImageHost）。
        val view = BubbleView(this).apply { visibility = View.INVISIBLE }
        val p = layout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        // Android 12+ only permits pass-through overlays below its opacity limit.
        p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        p.alpha = .8f
        return try {
            windows.diagAddView(view, p)
            surface.bubble = view
            PetRuntime.bubbles.incrementAndGet()
            view
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot attach bubble", e)
            fail(R.string.permission_required)
            null
        }
    }

    /** One bubble window per pet, created once and only retexted afterwards. */
    private fun positionBubble(surface: Surface) {
        val view = surface.bubble ?: return
        if (view.visibility != View.VISIBLE) return
        val p = view.layoutParams as? WindowManager.LayoutParams ?: return
        val engine = surface.handle.engine
        val x = (safe.left + engine.x * surface.scale).roundToInt()
            .coerceIn(safe.left, max(safe.left, safe.right - view.width))
        val above = (safe.top + engine.y * surface.scale - view.height -
            8 * resources.displayMetrics.density).roundToInt()
        val y = if (above >= safe.top) above else
            (safe.top + (engine.y + catalog.anchor.height) * surface.scale).roundToInt()
                .coerceAtMost(safe.bottom - view.height)
        if (p.x == x && p.y == y) return
        p.x = x; p.y = y
        try {
            windows.updateViewLayout(view, p)
            PetRuntime.windowOps.incrementAndGet()
        } catch (_: RuntimeException) {
            removeAuxiliary(view)
            surface.bubble = null
        }
    }

    // ---- 喂食：白饭（需求 5）------------------------------------------------
    // 模型与物理在 Rice.kt（纯逻辑、可单测），这里只管窗口、触摸和传感器。
    // 分工：模块决定「谁走过去吃」，服务决定「东西在哪儿、怎么动」。

    override fun riceCount() = rices.size

    override fun rices(): List<RiceSnapshot> = rices.values.map { it.snapshot() }

    override fun spawnRice() = spawnRice(null)

    /**
     * 生成在 [near] 身边（长按哪只就在哪只旁边喂）。
     *
     * [near] 的位置先换算到**世界坐标**（本体尺度），碗只存世界坐标；分身的
     * 引擎坐标乘自己的 ratio 之后才和本体在同一个世界里。
     */
    override fun spawnRice(near: PetHandle?): Boolean {
        if (!started || !settings.feeding) return false
        if (rices.size >= Rice.MAX_ACTIVE) return false
        val anchor = near ?: petMap[0] ?: return false
        val ratio = scaleRatio(anchor)
        val worldX = anchor.engine.x * ratio
        val worldY = anchor.engine.y * ratio
        val rice = Rice(nextRiceId++)
        rice.k = riceSizeK()
        groundRice(rice, motherScale)
        // 生成在宠物附近（约一个半身宽外，让它自己走过去），而且比脚底高一点，
        // 好让它先掉下来（需求 5）。
        rice.placeAt(worldX + catalog.anchor.width * 1.4,
            (worldY - rice.height).coerceAtLeast(0.0))
        rices[rice.id] = rice
        if (surfaces.isNotEmpty()) attachRice(rice)
        ensureTilt(tiltNeeded())
        return true
    }

    override fun clearRices(): Int {
        val cleared = rices.size
        rices.keys.toList().forEach { detachRice(it) }
        rices.clear()
        // 传感器的开关归 doFrame 管（宠物也要跟着倾斜），这里不碰。
        return cleared
    }

    override fun biteRice(id: Int, remaining: Double) {
        val window = riceWindows[id] ?: return
        window.rice.bite(remaining)
        window.view?.remaining = window.rice.remaining.toFloat()
    }

    override fun removeRice(id: Int): Boolean {
        if (rices.remove(id) == null) return false
        detachRice(id)
        ensureTilt(tiltNeeded())
        return true
    }

    private fun attachRices() {
        if (!settings.feeding) return
        rices.values.toList().forEach { attachRice(it) }
    }

    private fun attachRice(rice: Rice): Boolean {
        if (riceWindows.containsKey(rice.id)) return true
        val window = RiceWindow(rice, layoutIntervalMs)
        window.scale = motherScale
        val placement = ricePlacement(rice, window.scale)
        val view = RiceView(this, rice.id, this)
        view.remaining = rice.remaining.toFloat()
        val params = layout(placement.width, placement.height).apply {
            x = placement.x
            y = placement.y
        }
        return try {
            windows.diagAddView(view, params)
            window.view = view
            window.params = params
            riceWindows[rice.id] = window
            PetRuntime.windowCount.set(surfaces.size + riceWindows.size)
            true
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot attach rice", e)
            false
        }
    }

    private fun detachRice(id: Int) {
        val window = riceWindows.remove(id) ?: return
        removeAuxiliary(window.view)
        window.view = null
        window.params = null
        PetRuntime.windowCount.set(surfaces.size + riceWindows.size)
    }

    /**
     * 碗的场地 = **世界坐标系**里的整块屏幕：右沿与地板线都按本体尺度算。
     *
     * 宠物有了重力之后（`PetEngine.settle`），本体和分身都会落到同一条地板线上，
     * 所以「碗落在屏幕底」就等于「碗落在所有宠物的脚底线上」——两边在同一个
     * 坐标系里对齐，不再有「米饭落不到底」或「分身吃不到」的错位。
     */
    private fun groundRice(rice: Rice, scale: Double) {
        rice.resize(max(0.0, safe.width() / scale - rice.width),
            max(0.0, safe.height() / scale - rice.height))
    }

    private fun resizeRices() {
        if (rices.isEmpty()) return
        val k = riceSizeK()
        rices.values.forEach {
            it.k = k
            groundRice(it, motherScale)
        }
        riceWindows.values.forEach { it.scale = motherScale }
        riceWindows.values.toList().forEach { renderRice(it) }
    }

    /**
     * 饭碗相对当前形象的放大系数 = `基准尺 / 当前尺`（用户 2026-11-01 第 5 条）。
     *
     * 碗的尺寸是**内置形象源像素**里定的（120×104，约内身宽一半）。换到画布大得多的形象上，
     * 同一个 120 源像素会被 scale 压成几十像素 → 真机看到「饭碗极小」。把碗在**世界坐标**
     * 里放大 k 倍，渲染出来就还是内置形象那口碗的大小；因为仍在同一个世界坐标系里，
     * 宠物走向它、开口吃的判定全都不用改。
     */
    private fun riceSizeK(): Double =
        if (motherScale > 0.0) (baseScaleRef / motherScale).coerceIn(0.2, 5.0) else 1.0

    private fun ricePlacement(rice: Rice, scale: Double) = WindowPlacement(
        (safe.left + rice.x * scale).roundToInt(),
        (safe.top + rice.y * scale).roundToInt(),
        max(1, (rice.width * scale).roundToInt()),
        max(1, (rice.height * scale).roundToInt()))

    /** 物理推进：只有窗口在的时候才需要刷位置，模型本身一直存在。 */
    private fun stepRices(seconds: Double) {
        if (riceWindows.isEmpty()) return
        val gravity = settings.gravity.toDouble()
        // 白饭**始终**要有向下重力（见 `foodDirOf` 的 KDoc）：碗一失重就永远 `settled` 不了，
        // `FeedingModule` 的"能不能吃"永远不成立 ⇒ 宠物永远吃不到饭。
        // 重力三选一针对的是桌宠本身，不是食物。
        val (foodTiltX, foodTiltY) = foodDirOf(settings.gravityMode, tiltX, tiltY)
        for (window in riceWindows.values.toList()) {
            // 碗的世界也是源像素：重力同样要乘 k，否则碗在包里掉得慢吞吞。
            window.rice.step(seconds, foodTiltX, foodTiltY, gravity, window.rice.k)
            renderRice(window)
        }
    }

    private fun renderRice(window: RiceWindow) {
        val view = window.view ?: return
        val params = window.params ?: return
        val placement = ricePlacement(window.rice, window.scale)
        if (params.x == placement.x && params.y == placement.y &&
            params.width == placement.width && params.height == placement.height) return
        // 拖饭同样是高频事件：16ms 节流，挡下的那次由帧循环补（回炉问题 4）。
        if (!window.layout.allow(SystemClock.uptimeMillis())) return
        params.x = placement.x
        params.y = placement.y
        params.width = placement.width
        params.height = placement.height
        try {
            windows.updateViewLayout(view, params)
            PetRuntime.windowOps.incrementAndGet()
        } catch (e: RuntimeException) {
            detachRice(window.rice.id)
        }
    }

    /**
     * 现在到底需不需要加速度计 —— **唯一判据**（FR-03）。
     *
     * 只有「陀螺仪方向」模式才用得到读数；`固定向下` / `关闭重力` 两个模式下
     * [dirOf] 会丢掉倾斜值，挂着传感器纯属费电。白饭也一样：非常规模式下它按
     * [foodDirOf] 拿到的是"始终向下"，同样不需要传感器。
     */
    private fun tiltNeeded(): Boolean =
        settings.gravityMode == GravityMode.TILT && (petMap.isNotEmpty() || rices.isNotEmpty())

    /**
     * 桌上有宠物（或碗）的时候才挂加速度计；手机没这个传感器就用默认的正下方。
     * 宠物跟着倾斜滑动也要它，所以只要有宠物就挂着 —— 但 `固定向下` / `关闭重力`
     * 两种模式下**一律不挂**（判据见 [tiltNeeded]）。
     */
    private fun ensureTilt(active: Boolean) {
        val manager = getSystemService(SensorManager::class.java)
        if (active && tiltSensor == null) {
            val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            if (manager.registerListener(tiltListener, sensor, SensorManager.SENSOR_DELAY_GAME)) {
                tiltSensor = sensor
            }
        } else if (!active && tiltSensor != null) {
            manager.unregisterListener(tiltListener)
            tiltSensor = null
        }
    }

    override fun onRicePressed(id: Int) {
        rices[id]?.dragging = true
    }

    override fun onRiceDragged(id: Int, dx: Float, dy: Float) {
        val window = riceWindows[id] ?: return
        val scale = window.scale
        if (scale <= 0.0) return
        window.rice.dragTo(window.rice.x + dx / scale, window.rice.y + dy / scale)
        renderRice(window)
    }

    override fun onRiceReleased(id: Int, vx: Float, vy: Float) {
        val window = riceWindows[id] ?: return
        val scale = window.scale
        // 屏幕像素/秒 → 源像素/秒；太慢就是「原地放下」，由重力接手。
        val velocity = if (scale > 0.0) {
            ThrowMath.released(vx / scale, vy / scale, scaleK = window.rice.k)
        } else null
        window.rice.drop(velocity)
    }

    // ---- frame loop --------------------------------------------------------

    private fun scheduleFrame() {
        if (!frameScheduled && started && !userPaused && surfaces.isNotEmpty()) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /**
     * 帧循环看门狗（用户 2026-10-25「帧死锁」的根治）。
     *
     * 死锁机理：[doFrame] 里 `!started / userPaused / surfaces.isEmpty()` 与
     * `engine.paused` 这两处是**直接 return，不重新 post**；而 [scheduleFrame]
     * 自己又用同一组条件把重试挡回去。于是只要有一次早退，Choreographer 链就
     * 永久断开——`draws`/`renders`/`sim` 三个计数一起冻结，宠物肉眼不动，
     * 且没有任何路径能把它救回来。进出灵动岛（窗口 detach/attach）最容易命中。
     *
     * 修法：每 1 秒无条件尝试一次 [scheduleFrame]——条件满足且链确实断了才真的
     * 会 post，正常运行时是空操作，代价可忽略。
     */
    private val frameWatchdog = object : Runnable {
        override fun run() {
            scheduleFrame()
            handler.postDelayed(this, FRAME_WATCHDOG_MS)
        }
    }

    /**
     * 出帧速率：宠物在走 / 在飞时按屏幕刷新率（60Hz），其余按当前 clip 自己的帧率
     * （素材是 24fps）。**具体出帧时刻交给 [FramePacing]**——直接用墙钟闸门会把
     * 24fps 量化成 20fps，真机就是肉眼可见的卡顿。
     */
    private fun frameRate(): Double {
        // 锁屏期间降到 1fps（用户 2026-10-31 定案）：不停帧是为了**保住 Choreographer 链**，
        // 停帧后解锁重建链的耗时和风险极高。物理另由 engine.paused 冻结。
        if (powerState == ScreenPowerPolicy.PowerState.THROTTLED) {
            return ScreenPowerPolicy.LOCKED_FPS.toDouble()
        }
        // dsh112：静止挂起期间同样只留 1fps 心跳（同样不停帧，只为省电）。
        if (idleSuspender.suspended) return idleSuspender.frameRateWhileSuspended()
        val moving = surfaces.values.any {
            val mode = it.handle.engine.mode
            mode == PetMode.MOVE || mode == PetMode.THROWN
        }
        return if (moving) 60.0
        else surfaces.values.firstOrNull()?.handle?.engine?.clip?.fps ?: 24.0
    }

    /**
     * 全场是否"静止"（dsh112 静止挂起的判据）。任何一项不满足就当作还在动。
     *
     * **吸附态算静止**——用户 2026-11-07 拍板「选含吸附态（贴墙本来就不该动，直接冻结）」。
     * 菜单开着永远不算静止：菜单背后的宠物可能正在播进食/点击回应。
     */
    private fun stillNow(): Boolean {
        if (menu?.isOpen == true) return false
        for (surface in surfaces.values) {
            val engine = surface.handle.engine
            if (engine.mode == PetMode.MOVE || engine.mode == PetMode.THROWN ||
                engine.mode == PetMode.DRAG
            ) {
                return false
            }
        }
        for (rice in rices.values) if (!rice.settled) return false
        return true
    }

    /**
     * 立刻冻结：挂起物理/绘制 + **切断所有音频**（dsh113 锁屏防扰民）。
     *
     * 为什么不是只让 `powerState` 变 THROTTLED：那条路只管帧率与物理，
     * `VoicePlayer` 的流还在响、`SpeechModule` 的 `nextAt` 里还排着下一句 ——
     * 用户半夜听到的就是这个（「碎碎念语音半夜吓死个人」）。
     *
     * 三层一起断才叫"立刻安静"：
     * ① 当前正在播的流 → `voicePlayer.silence()`（stop，不允许断点续传）；
     * ② 待说的定时与气泡 → `SpeechModule.hush()`（清 nextAt/lastMode + clearPhrase）；
     * ③ 物理与绘制 → `idleSuspender.suspendForLock()`，`doFrame` 会整段跳过。
     */
    private fun freezeForLock(reason: String) {
        // dsh235：锁屏 = 菜单会话必然结束（屏幕都灭了，没有任何菜单还能用）。
        // 这里必须走 exitMenuSession 而不是只挂起：否则 menuHold 会跨过锁屏活下来，
        // 解锁后就是「完全不动 + dump 报 none」。它**不关菜单窗口**（见 exitMenuSession 的注释）。
        //
        // dsh236：但"解锁后关菜单"要记住"这次锁屏时菜单是开着的"——某些 ROM 送不到
        // ACTION_USER_PRESENT（见本文件里那条注释），所以解锁判定必须还有一条低频兜底。
        if (menu?.isOpen == true) menuOpenAcrossLock = true
        exitMenuSession("lock:$reason")
        idleSuspender.suspendForLock(reason)
        hushAudio()
        lastResumeNote = "frozen:$reason@${System.currentTimeMillis() % 100000}"
        rememberPositions()
    }

    /**
     * 解锁兜底（dsh236）：**某些 ROM 送不到 `ACTION_USER_PRESENT`**，光靠广播关不掉菜单。
     *
     * 判据 = "这次锁屏时菜单开着"（[menuOpenAcrossLock]，在 [freezeForLock] 里记）
     * ＋ "现在真的不在锁屏了"（`keyguardLocked()` 为假）。1Hz 检查，满足就关菜单。
     *
     * 真机 2026-11-21（GT2）实测：`USER_PRESENT` 没到，这条兜底才是让菜单消失的那条路；
     * 关掉它，用户看到的就是「解锁后宠物走了，菜单钉在原地」。
     *
     * ★ **判据（不是事实，是以后每次接系统事件都要问的一句）**：
     * 「**这个事件在没有到达的情况下，会有什么现象？**」
     * 如果答案是"什么都没发生"，那它就必须配一条轮询兜底 —— 否则它在某台机器上就是
     * **死功能，而且不报错**。同一天里已经踩到三次同形状：`playClip` 的静默拒绝、
     * `menuFrozen.clear()` 漏了配对释放、这条 `USER_PRESENT` 送不到。
     *
     * 落地手法：新接一个系统广播时，**先在该分支打一行 `enter <事件名>`，验完删掉**；
     * 看到那行日志才继续验功能 —— 否则功能写得再对也没用（广播压根没来）。
     */
    private fun closeMenuIfUnlockedAfterLock() {
        if (!menuOpenAcrossLock || menu?.isOpen != true) return
        if (keyguardLocked()) return
        menuOpenAcrossLock = false
        Log.i(TAG, "menu auto-closed: unlocked after lock")
        closeMenu("unlock")
    }

    /** 把所有会出声的东西按"立刻静音、不留尾巴"的顺序停掉。 */
    private fun hushAudio() {
        voicePlayer?.silence()
        (registry?.instance(ModuleIds.SPEECH) as? SpeechModule)?.hush()
        for (handle in petMap.values) clearPhrase(handle)
        // 199：静音是"全部安静"，插件那句的来源账本也一起清 —— 否则插件后来 `cancel()`
        // 会把一句已经不属于它的（用户试听的）语音掐掉。
        speechOwner = null
    }

    // ---- 199 / 0.18.12：插件五条通道的宿主实现 ----

    /**
     * 当前这句话的**来源**（宿主内部账本键，**不是给插件看的参数**）。
     *
     * - `null` = 宠物自己说的 / 用户在音色页点的试听；
     * - `"plugin:<id>"` = 某个插件要说的。
     *
     * 为什么需要它：`VoicePlayer` 只有一个，而 `cancel()` 只该掐**本插件**那一句。
     * 没有账本就只能"全砍"，那会连用户自己的试听一起砍 —— 观感是"音频坏了"。
     *
     * 为什么不存在"第三份状态"：它就是"谁在说话"这一个事实，写入口只有
     * [speakPhrase]（说话的唯一实现）与 [hushAudio]（全部安静）。
     */
    private var speechOwner: String? = null

    /** 插件来源的账本键（与 `PluginHost` 的日志前缀同构）。 */
    private fun pluginOwnerOf(pluginId: String): String = "plugin:$pluginId"

    private val pluginBridge = object : PluginBridge {

        /**
         * 闸门**再查一次**：插件线程拿到"能说话"之后、真正落屏之前，状态可能已经变了
         * （用户刚点了隐藏）。这里返回 `Muted`，宿主原样转给插件。
         */
        override fun speechAllowed(): Boolean = petSpeechAllowed()

        override fun speak(pluginId: String, text: String, durationMs: Long): SpeakResult {
            if (!petSpeechAllowed()) return SpeakResult.Muted
            if (!started || userPaused) return SpeakResult.Muted
            val mother = petMap[0] ?: return SpeakResult.Failed("桌宠还没启动")
            // 说话必须回主线程（`showPhrase`/气泡/`VoicePlayer` 全在主线程上）。
            // 立刻返回 `Accepted` = "受理了"，不是说完了 —— 真结果进日志。
            handler.post {
                speakPhrase(mother, text, durationMs, withBubble = true, owner = pluginOwnerOf(pluginId))
            }
            return SpeakResult.Accepted
        }

        override fun cancelSpeech(pluginId: String) {
            handler.post {
                if (speechOwner != pluginOwnerOf(pluginId)) return@post
                voicePlayer?.silence()
                petMap[0]?.let { clearPhrase(it) }
                speechOwner = null
                Log.i(TAG, "plugin speech cancelled: $pluginId")
            }
        }

        // ⚠️ 这里必须写全名 `com.bigfish.dshpet.plugin.api.PlayResult`：本文件已经有一个
        // `com.bigfish.dshpet.PlayResult`（引擎 `playClip` 的返回值），import 进来会把它顶掉。
        override fun playSound(pluginId: String, name: String): com.bigfish.dshpet.plugin.api.PlayResult {
            // 宿主内置音效只有"点击音"一个样本集（`ClickSoundModule` 管着它）。
            // 插件不能播自己的音频文件：那要一套导入 / 体积 / 解码预算，属另一件事。
            if (name != "click") {
                return com.bigfish.dshpet.plugin.api.PlayResult.Failed("没有这个音效：「$name」（当前只有 click）")
            }
            val module = registry?.instance(ModuleIds.CLICK_SOUND) as? ClickSoundModule
                ?: return com.bigfish.dshpet.plugin.api.PlayResult.Unavailable
            handler.post { module.playClick() }
            return com.bigfish.dshpet.plugin.api.PlayResult.Ok
        }

        override fun playAnimation(
            pluginId: String,
            name: String,
            loop: Boolean,
        ): com.bigfish.dshpet.plugin.api.PlayResult {
            if (loop) {
                return com.bigfish.dshpet.plugin.api.PlayResult.Failed("暂不支持循环播放，只支持播一次")
            }
            if (!started) return com.bigfish.dshpet.plugin.api.PlayResult.Unavailable
            val mother = petMap[0]
                ?: return com.bigfish.dshpet.plugin.api.PlayResult.Failed("桌宠还没启动")
            // ⚠️ 用 `catalogReady()`，不要自己再判一次 lateinit 是否就绪：那个先决条件
            // 全文件只许有一处（`RuntimeReleaseWiringTest` 用它的关键字出现次数钉住，
            // 连注释里写一遍都会红 —— 这里不重复那个词）。
            if (!this@PetOverlayService.catalogReady()) {
                return com.bigfish.dshpet.plugin.api.PlayResult.Unavailable
            }
            val clip = catalog.clips.firstOrNull { it.id == name || it.name == name }
                ?: return com.bigfish.dshpet.plugin.api.PlayResult.Failed("当前形象里没有叫「$name」的动作")
            handler.post {
                // 引擎不是线程安全的：一律回主线程播。结果进日志（不谎报到返回值里）。
                val result = runCatching { mother.engine.playClip(clip.id) }.getOrNull()
                Log.i(TAG, "plugin animation: $pluginId -> ${clip.name} result=$result")
            }
            return com.bigfish.dshpet.plugin.api.PlayResult.Ok
        }

        override fun postNotification(
            pluginId: String,
            key: String,
            title: String,
            body: String,
        ): NotifyResult {
            // Android 13+ 没授通知权限时必须**明确告诉插件**它是缺系统权限，
            // 不能静默丢：插件那边无法区分"发出去了"和"被系统吃了"。
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission("android.permission.POST_NOTIFICATIONS") !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                return NotifyResult.NeedsSystem
            }
            val manager = getSystemService(NotificationManager::class.java)
                ?: return NotifyResult.Unavailable
            // ⚠️ **独立渠道**：绝不许复用 `CHANNEL`（"pet-running"）。那条渠道挂的是前台服务
            // 常驻通知（`notify(1, …)`）；复用渠道本身不会互相顶掉，但用户一旦在系统里把那条
            // 渠道的重要性调低/关掉，插件提醒会跟着一起消失 —— 两种通知的性质完全不同。
            manager.createNotificationChannel(
                NotificationChannel(
                    PLUGIN_CHANNEL,
                    getString(R.string.plugin_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
            // 匿名 object 里的 `this` 是它自己，显式写 `this@PetOverlayService` 才是服务的 Context。
            val notification = NotificationCompat.Builder(this@PetOverlayService, PLUGIN_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this@PetOverlayService,
                        0,
                        Intent(this@PetOverlayService, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .build()
            // `tag` = 插件 id、`id` = key 的散列 ⇒ **同 key 覆盖那一条**，不新增。
            // （`key` 的语义是一个"事件"，不是一个插件：同一插件可以有多个待办各占一条。）
            manager.notify(pluginOwnerOf(pluginId), key.hashCode(), notification)
            return NotifyResult.Ok
        }
    }

    /**
     * 状态自定义动作 · 闲置态（dsh115）。
     *
     * 判据（"真的闲着"才计数）：模式 IDLE、没有按住的姿势（`hold` 已到期）、不在拖拽/抛掷、
     * 菜单没开、没被暂停。任何一条不满足就 [IdleActionPolicy.noteInteraction] 清零——
     * 这样"点一下 → 立刻又播闲置动作"这种接续不会发生。
     */
    private fun maybePlayIdleAction(handle: PetHandle, engine: PetEngine, dt: Double, steps: Int) {
        // dsh124：改成"按槽位逐个判定"。
        // 每个槽位有自己的阈值与动作池，互不干扰（"闲置 45 秒"和"闲置超 5 分钟"要能共存）。
        val dtMs = if (steps > 0) (dt * 1000).toLong() else 0L
        val now = idleNowMs()
        // 贴哪一侧墙：贴墙时 `edgePinned` 为真且 x 已经夹在墙边。
        // 用该宠物自己的世界盒（`worldBody`）而不是全局字段——多只宠物各自的墙不一样。
        val bounds = runCatching { worldBody(handle) }.getOrNull()
        val side = when {
            !engine.edgePinned || bounds == null -> ""
            engine.x <= bounds.left + 1.0 -> ActionConfig.KIND_EDGE_LEFT
            engine.x >= bounds.right - 1.0 -> ActionConfig.KIND_EDGE_RIGHT
            else -> ""
        }
        val settled = engine.mode == PetMode.IDLE && !engine.poseHeld && menu?.isOpen != true
        val slots = listOf(
            ActionConfig.KIND_IDLE to settled,
            ActionConfig.KIND_IDLE_LONG to settled,
            ActionConfig.KIND_EDGE_LEFT to (settled && side == ActionConfig.KIND_EDGE_LEFT),
            ActionConfig.KIND_EDGE_RIGHT to (settled && side == ActionConfig.KIND_EDGE_RIGHT),
        )
        // 216：从这帧起由服务侧接管“待机片播完”的四类选择；旧引擎 60/40 不再跑。
        engine.ambientScheduler = true
        var anySlotPlayed = false
        slots.forEach { (kind, idling) ->
            val policy = slotPolicies.getOrPut(kind) { HashMap() }
                .getOrPut(handle.id) { IdleActionPolicy() }
            if (!idling) {
                policy.noteInteraction()
                return@forEach
            }
            // 旧设置里那个「单 clip」只服务 idle 槽位（向后兼容，老配置不会突然失效）。
            //
            // dsh255：`idle_long` 的候选 = idle_long 勾选 + feed 勾选（见 `ActionSettings.candidatesFor`）。
            // 喂食动作没有自己的时间语义，只能借这个"闲置超时"的时刻播；读取侧合并，`select` 的
            // `!isFood` 过滤一行不动（喂食仍不许进"动作"槽位）。
            // 防重入是引擎既有性质、不要自己再加：播放期间 `engine.poseHeld=true` ⇒ 下面的
            // `settled` 为 false ⇒ 本槽 policy 走 `noteInteraction()` 清零本轮计数；5 分钟冷却也保留。
            val idleCfg = actionSettingsFor(handle.skinId)
            val configured = idleCfg.candidatesFor(kind)
            val clipId = configured.randomOrNull()
                ?: if (kind == ActionConfig.KIND_IDLE) settings.idleActionClipId else ""
            val fire = policy.tick(
                dtMs = dtMs,
                clipId = clipId,
                afterSeconds = idleCfg.activeAfterSeconds(kind).toFloat(),
                idling = true,
                nowMs = now,
            )
            if (fire) {
                if (engine.playClip(clipId) == PlayResult.OK) {
                    anySlotPlayed = true
                } else {
                    // 绑定的是个不存在的 clip（换形象后 old clipId 失效是常见情况）：
                    // 不刷屏、不崩，清掉计数等下一次人工修正。
                    policy.noteInteraction()
                }
            }
        }

        // 待机片刚播完才掷四类；配置槽位已经抢先播了就不重复。没有新计时器。
        val cycleEnded = engine.consumeIdleCycleEnd()
        if (!settled || !cycleEnded || anySlotPlayed) return
        val gapUntil = tempoGapUntil[handle.id] ?: 0L
        if (gapUntil > now) return

        val pool = tempoActionPool(handle)
        val available = buildSet {
            add(ActionTempoKind.IDLE)
            if (settings.wander && !engine.edgePinned && !engine.airborne) {
                if (engine.hasPlayableGroup("move")) add(ActionTempoKind.MOVE)
                if (engine.hasPlayableGroup("turn")) add(ActionTempoKind.TURN)
            }
            if (pool.isNotEmpty() && !engine.airborne) add(ActionTempoKind.ACTION)
        }
        val choice = ActionTempoPolicy.pick(
            weights = settings.actionWeights,
            available = available,
            roll = kotlin.random.Random.nextDouble(),
        ) ?: return
        val started = when (choice) {
            ActionTempoKind.IDLE -> return
            ActionTempoKind.MOVE -> engine.wanderStep()
            ActionTempoKind.TURN -> engine.turnInPlace()
            ActionTempoKind.ACTION -> {
                val id = pool.randomOrNull() ?: return
                engine.playClip(id) == PlayResult.OK
            }
        }
        if (!started) return
        // gap 从这次动作开始算：动作时长 + 休息；下一次待机片结束若还没到点就继续待机。
        val gapMs = (settings.animationGapSeconds.coerceIn(0f, 3600f) * 1000f).toLong()
        val actionMs = (engine.clip.duration * 1000.0).toLong().coerceAtLeast(0L)
        tempoGapUntil[handle.id] = now + actionMs + gapMs
    }

    /** 216/219：动作类候选 = 只含 random/events 等非核心组的 [ActionCatalog.selectActs]。 */
    private fun tempoActionPool(handle: PetHandle): List<String> =
        ActionCatalog.selectActs(actionClipsFor(handle.id, handle.skinId)).map { it.id }

    /** 把动作配置里的「点击」槽位交给引擎（引擎只认 id 列表，不读配置文件）。 */
    private fun applyClickClips() {
        // C3：每只宠物拿**自己形象**的点击槽位（以前全屋共用当前形象那一份）。
        for (handle in petMap.values) {
            handle.engine.clickClips = actionSettingsFor(handle.skinId).activeClips(ActionConfig.KIND_CLICK)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {        frameScheduled = false
        // 灵动岛的驻留计时与桌宠物理无关：即使桌宠暂停、甚至窗口还没建好，
        // 它自己的展开计时也要走完，免得「点了展开又暂停」把胶囊卡在展开态。
        island?.tick()
        // ★ 广播兜底看门狗（2026-10-31 真机铁证 resume=never 后加的）。
        // 实测某些 ROM 下 ACTION_USER_PRESENT 根本送不到，于是 powerState 永远停在
        // THROTTLED、engine.paused 永远 true（dump 里 pause=screensaver / power=1fps）。
        // 这里**只用 PowerManager.isInteractive + keyguard**判断是否真的可交互，
        // 也不依赖任何广播：1fps 下最多 1 秒就能自己爬回来。
        // dsh113 补刀：锁屏界面（屏亮但没解锁）**不许**被这条兜底救回来 ——
        // 否则用户在锁屏上看不到桌宠，却还能听见它碎碎念（真机投诉）。
        if (powerState == ScreenPowerPolicy.PowerState.THROTTLED &&
            getSystemService(PowerManager::class.java).isInteractive &&
            !keyguardLocked()
        ) {
            // post 出去再恢复：updateVisibility 内部会 removeFrameCallback + 重排帧，
            // 在帧回调里直接调用等于自己踩自己的调度，容易留下重复回调。
            handler.post {
                if (started && powerState == ScreenPowerPolicy.PowerState.THROTTLED &&
                    getSystemService(PowerManager::class.java).isInteractive &&
                    !keyguardLocked()
                ) {
                    // C7 上滑解锁后打招呼（2026-11-21）：**必须在这里也接一次**。
                    // 上面这段注释已经写明「某些 ROM 下 ACTION_USER_PRESENT 根本送不到」——
                    // 只接广播 = C7 在这类机器上是死功能（本机 GT2 实测 resume=watchdog，
                    // 广播一次都没到）。看门狗认"真的解锁了"的那一次与广播到达是**同等事件**。
                    //
                    // 幂等：`welcomePending` 只是"待播"标记，置两次与一次等价（消费即清）；
                    // 且看门狗只在 `THROTTLED` 时进得来，恢复后 powerState 变了就不会重复触发。
                    if (settings.welcomeOnUnlock && settings.welcomeEnabled &&
                        settings.welcomeText.isNotBlank()
                    ) {
                        welcomePending = true
                    }
                    forceResumeAll("watchdog")
                    updateVisibility(forceVisible = true)
                }
            }
        }
        // 横屏沉浸模式联动：状态栏可能被系统藏起来，岛要跟着走（用户 2026-10-25）。
        // 每 ~0.5 秒查一次就够，insets 查询不算便宜，别放进每帧热路径。
        if (++barCheckFrames >= 30) {
            barCheckFrames = 0
            syncIslandWithStatusBar()
            // 200：无障碍被系统杀掉时 `onUnbind/onDestroy` 不一定来（GT8 上实测过），
            // 这里兜底：无障碍实例没了却还停在"第三方在前台" ⇒ 立刻放出来。
            // 宁可多显示宠物，也不可让它永久藏在屏幕外（用户看不到任何提示）。
            healWatchedIfA11yGone()
        }
        if (!started || userPaused || surfaces.isEmpty()) return
        if (surfaces.values.first().handle.engine.paused) {
            // ★ 锁屏/暂停时**绝不能直接 return**：Choreographer 链会断，
            // 解锁后只能重建链 —— 这是「锁屏 10 分钟解锁幽灵化」的根因之一。
            // 补一次调度（此时 frameRate() 已是 1fps），链保持存活，物理不推进。
            scheduleFrame()
            return
        }
        if (lastFrameNanos == 0L) lastFrameNanos = frameTimeNanos
        // dsh112（UB-03）：静止 10 秒挂起 —— 物理步进与绘制一起停，只保 Choreographer 链。
        // 放在物理推进**之前**判断：挂起帧一步都不积分，"冻结"才是真的冻结
        // （姿势钟 hold / 动画 elapsed 都靠 advance 推进，不调它就不会走）。
        if (idleSuspender.tick(idleNowMs(), stillNow(), powerState == ScreenPowerPolicy.PowerState.THROTTLED)) {
            // 必须继续推 lastFrameNanos：否则唤醒那一帧的 elapsed 是"挂起总时长"，
            // physicsClock 会一口气补上几百步，宠物瞬间飞出去。
            lastFrameNanos = frameTimeNanos
            nextFrameNanos = 0L
            scheduleFrame()
            return
        }
        val intervalNanos = (FramePacing.intervalSeconds(frameRate()) * 1e9).toLong()
        val due = FramePacing.due(frameTimeNanos, nextFrameNanos, intervalNanos)
        if (due == null) {
            scheduleFrame()
            return
        }
        nextFrameNanos = due
        val elapsed = (frameTimeNanos - lastFrameNanos) / 1e9
        lastFrameNanos = frameTimeNanos
        // 变步长 → 定步长（宪法）：这一帧跑几步由时钟决定，每步恒 1/60 秒；
        // 余下的零头留在 alpha 里交给渲染插值。
        val steps = physicsClock.advance(elapsed)
        // dsh110 每帧自愈（真机 Bug 2 的兜底）：菜单明明已经关了，却还有窗口挂着
        // 「菜单期触摸锁」——那是"点不动、拖不动、长按不出来"的植物人状态。
        // 宁可每帧多清一次（几次 volatile 写），也绝不允许它留在 true。
        if (menu?.isOpen != true && menuSession.isEmpty()) clearMenuTouchLock()
        // dsh236：锁屏期间用户离开过 ⇒ 解锁后菜单必须收掉（含 USER_PRESENT 送不到的 ROM）。
        closeMenuIfUnlockedAfterLock()
        // 手机朝向 → 所有实体（每只宠物 + 白饭）的重力方向，需求 5 的陀螺仪联动。
        // 整块世界共用同一个重力向量，分身和本体才会朝同一边滑。
        // Bug-06：屏幕旋转在这里生效（稳定 500ms 才换），而不是在传感器回调里。
        settleRotation()
        // FR-03 全局重力三选一（2026-12-02）：这里是**唯一**把重力方向写进物理的地方
        // （"整块世界共用同一个重力向量"，分身与本体才会朝同一边滑）。
        // `tiltX/tiltY` 只是传感器读数，真正进物理的是 `dirOf(mode, …)` 的结果 ⇒
        // 切模式不需要重置残留读数，所有消费点都过这个纯函数，残留自然被忽略。
        // ⚠️ OFF 传 `(0,0)` 就够：`RicePhysics.step` 的重力项是 `pull * tx * dt`，两个 0 即归零，
        // 而墙/地碰撞、反弹、地板摩擦、`atRest` 全保留。**绝不能改成把 gravity 设 0** ——
        // `RicePhysics` 会把 `gravity` 夹在 `.25..4.0`，0 会被抬成 0.25。
        // ⚠️ DOWN 会顺带改变朝向：`PetEngine` 按 `tiltX` 决定左右，传 0 之后不再跟倾斜翻转
        // （语义正确：固定向下时不该跟着手机的左右倾角转身）。
        val (worldTiltX, worldTiltY) = dirOf(settings.gravityMode, tiltX, tiltY)
        // 只有陀螺仪模式才需要挂传感器（判据唯一在 [tiltNeeded]）；另两种模式读到的值
        // 必然被 [dirOf] 丢弃，挂着纯属费电。
        ensureTilt(tiltNeeded())
        for (handle in petMap.values) {
            handle.engine.tiltX = worldTiltX
            handle.engine.tiltY = worldTiltY
        }
        // Collisions settle on the pre-integration snapshot, like the desktop.
        registry?.onTick(elapsed)
        // 需求 1/2：先把姿态推进到这一帧（空中护头），再摆放窗口并绘制。
        // **渲染角固定直立**（用户 2026-10-18 晚红牌：放弃旋转，改用水平镜像，
        // 「不管横屏竖屏、手机怎么倒置，宠物永远保持直立」）：重力只改坐标与左右朝向
        // （[PetEngine] 的 facingRight → `mirrored`），这里一次 rotate 都不做。
        for (surface in surfaces.values.toList()) {
            val handle = surface.handle
            val engine = handle.engine
            // 收进岛里的宠物不参与任何一帧：窗口已经藏起来，让它继续跑物理/渲染
            // 只会在出岛那一刻"掉"到别处（用户 2026-10-25 二号问题）。
            if (handle.id == islandPetId) continue
            // 安全网（2026-10-25 顶部死锁）：任何「物理被挂起，但既没贴着墙、
            // 也没被菜单冻住、又不在岛里」的宠物都必须解挂。否则帧循环再也推不动它，
            // 肉眼就是「死气沉沉贴在状态栏下方」，而且永远不会自愈。
            if (engine.physicsSuspended && !engine.edgePinned && handle.id !in menuSession) {
                engine.resumePhysics()
            }
            val wasAngry = engine.isAngry
            // 物理只走固定步（60Hz）；一帧内需要几步就补几步，顺序不变。
            repeat(steps) { engine.advanceFixed(physicsClock.stepSeconds) }
            // dsh115 状态自定义动作（第一批只做"闲置态"）：待在原地不动满 N 秒，
            // 就播用户绑定的那个动作（例：长时间待机吃白饭）。判定在 IdleActionPolicy 里，
            // 这里只负责喂 dt / 判"是否真的闲置" / 触发一次。
            maybePlayIdleAction(handle, engine, elapsed, steps)
            // 贴墙倾斜是**叠加在直立基准上**的：其余角度一律仍是 UPRIGHT
            // （360° 自由旋转已被用户 2026-10-18 红牌作废，这里只做 ±8° 的贴边姿态）。
            surface.view?.orient(
                PetOrientation.UPRIGHT + edgeTiltFor(handle),
                engine.guarding,
                elapsed,
            )
            // 拖动中窗口位置由手指那条路（onChanged）负责，但这里的重排不再被整个关掉：
            // 两条路共用 16ms 节流（回炉问题 4），手指停住时这一帧负责补最后一跳。
            render(surface, alpha = physicsClock.alpha)
            registry?.onFrame(handle, elapsed)
            // P2.5 批 2：图片层只看引擎模式**跳变**（拖动 / 行走），点击/进食/生气走事件。
            // 暂停时不触发，免得用户在「暂停」状态下还被图片糊一脸。
            if (!userPaused) imageRunner?.observe(handle)
            // Bug-04：生气叠加态的进入/退出按**边沿**广播，模块据此收尾（超时也算 finish）。
            val nowAngry = engine.isAngry
            if (wasAngry != nowAngry) {
                val event = if (nowAngry) PetEvent.AngerStarted(handle)
                else PetEvent.AngerEnded(handle, engine.lastEnd)
                registry?.onEvent(event)
                if (nowAngry && !userPaused) imageRunner?.onEvent(event)
            }
        }
        // 白饭的物理在这一帧里推进：重力方向来自手机朝向（需求 5）。
        // 与宠物同一套固定步：60Hz、每步 1/60 秒，帧快慢不影响落体手感。
        repeat(steps) { stepRices(physicsClock.stepSeconds) }
        scheduleFrame()
    }

    /**
     * 固定外壳缓存。
     *
     * 外壳只随 `scale` 变（`catalog` 在进程内是常量），而 `TouchInsets.shell()` 会跑一次
     * `rotation()`（分配 `RotationFrame` + doubleArray）。拖动时 render 是热路径，
     * 所以按 scale 缓存、失效才重算。
     */
    private var shellCache: RotationFrame? = null
    private var shellCacheScale = Double.NaN
    /** C2：外壳缓存也必须按**形象**区分（不同形象的 body/canvas 不同，只比 scale 会串壳）。 */
    private var shellCacheCatalog: AssetCatalog? = null

    private fun shellFor(body: AssetCatalog = catalog, scale: Double): RotationFrame {
        val cached = shellCache
        if (cached != null && shellCacheScale == scale && shellCacheCatalog === body) return cached
        val fresh = TouchInsets.shell(body, scale)
        shellCache = fresh
        shellCacheScale = scale
        shellCacheCatalog = body
        return fresh
    }

    /**
     * 这段动作的矩形是否「几乎就是整个外壳」（面积 ≥ 98%）。
     *
     * 命中这个条件的框没有任何收缩作用：算出来的 `contentInsets` 全是 0，窗口整块可点。
     * 那就是系统弹「正在当前页面悬浮显示，可能造成部分操作无响应」的典型形状
     * （用户 2026-11-07 报的 Bug 3）。此时必须退回 [AssetCatalog.body]，
     * 至少保证只有身体那一块吃点击。
     */
    private fun coversShell(crop: SourceBox, union: SourceBox): Boolean {
        val area = union.width * union.height
        if (!area.isFinite() || area <= 0.0) return true
        return crop.width * crop.height >= area * 0.98
    }

    /**
     * dsh149：**形象 ↔ 音色绑定**的运行时落地（用户 2026-11-18 的"杀手级功能"）。
     *
     * 三层优先级：用户给这个形象手动绑的 → 形象包 manifest 声明的 `voiceId` → 全局默认
     * （详见 [VoiceBindingStore.modelFor]）。都没有就让 `:tts` 自己挑（现状行为）。
     *
     * ## 为什么不在主线程做
     * 用户原话：「热切换 TTS 模型（尤其是加载几百兆的大模型）会耗时，请确保切换在后台线程
     * （Coroutine IO）进行，不要卡死 UI，并在 UI 上给个加载中的 Toast 提示。」
     * 所以：本方法只算"要谁"（纯读 JSON，微秒级）+ 起一个线程做绑定与 AIDL；
     * `:tts` 那侧只记意愿、关旧引擎，**不建图**，真正的建图推迟到下一次合成。
     */
    private fun syncVoiceToSkin(announce: Boolean) {
        val skinId = activeSkinId
        val entry = runCatching { SkinStore.state.value.find(skinId) }.getOrNull()
        val bindings = runCatching { VoiceBindingStore.load(applicationContext) }
            .getOrDefault(VoiceBindingStore.Bindings())
        val wanted = VoiceBindingStore.modelFor(bindings, skinId, entry?.voiceId)
        lastVoice = wanted ?: "auto"
        // 先落盘：`:tts` 进程随时可能被回收重启，只在内存里"告诉它一次"会丢（真机踩过）。
        runCatching { VoiceBindingStore.writeEffective(applicationContext, wanted) }
        Log.i(TAG, "voice sync: skin=${skinId ?: "builtin"} -> $lastVoice (declared=${entry?.voiceId})")
        if (announce) Toast.makeText(this, R.string.voice_bind_switching, Toast.LENGTH_SHORT).show()
        Thread {
            var status: String? = null
            runCatching {
                runBlocking {
                    val client = TtsClient(applicationContext)
                    status = client.selectVoice(wanted)
                    client.release()
                }
            }.onFailure { Log.w(TAG, "voice sync failed: ${it.javaClass.simpleName}: ${it.message}") }
            handler.post {
                lastVoiceStatus = status ?: "none"
                Log.i(TAG, "voice sync done: $lastVoiceStatus")
                if (announce) {
                    Toast.makeText(
                        this,
                        if (status == null) getString(R.string.voice_bind_failed)
                        else getString(R.string.voice_bind_done),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }.apply { name = "voice-sync"; priority = Thread.MIN_PRIORITY }.start()
    }

    // ---- 形象热切换（P3.2 第 4 步 / 用户 2026-11-01 第 3 条）------------------

    /**
     * dsh253：切形象后，**配置切换的四步是一个整体**（少任何一步都会留下旧形象的数据）。
     *
     * 1. [PoolRepository.switchTo] —— 台词/图片池换成该形象的；
     * 2. 重读动作配置（`actionStoreForActiveSkin` 会因 `activeSkinId` 变了而重建目录句柄）；
     * 3. **`publishActionClips()`** —— 把新形象的动作清单推给 UI。
     *    ⚠️ 漏掉这一步的现象是：**动作配置换了，但界面里还是上一个形象的动作列表**
     *    （本项目栽过同类："clips 与 pubClips 不一致 = publish 没跑"）；
     * 4. `reloadOptions()` —— 让依赖动作/设置的模块重新取一遍。
     */
    private fun switchConfigTo(skinId: String?) {
        PoolRepository.switchTo(skinId)
        reloadActionSettings()
        publishActionClips()
        reloadOptions()
        // UB-05 / 装扮 4a：造型按形象隔离。换形象后必须重读**这个形象自己的**造型，
        // 否则 A 的帽子会继续画在 B 身上（旧实现是全局一份，所以当年不需要这句）。
        }

    /** 一次切换的目标：新 catalog + 新帧来源 + 新形象 id（null = 内置）。 */
    private class SkinTarget(val catalog: AssetCatalog, val source: FrameSource, val id: String?)

    /** 页面改了「正在使用」→ 这里换形象。失败必须回滚登记簿。 */
    private fun onSkinSelection(activeId: String?) {
        if (activeId == activeSkinId) return
        if (activeId == null) {
            // dsh231：切回内置形象 = 内置素材 + 动作包（合并结果）。
            // **合并可能 252ms（冷缓存 2776ms），绝不许在主线程做** —— 这里先把内置 12 条
            // 立刻换上（用户马上看到形象），合并结果由后台热替换成 109 条。
            // 注意：不能走 `loadTarget(null)`，那条路会同步做缓存读取 + 现算合并。
            mergedBuiltinGeneration++ // 作废可能在途的旧合并
            val builtin = runCatching { AssetCatalog.load(assets) }.getOrNull()
            if (builtin == null) {
                lastSwap = "fail:build:builtin"
                Toast.makeText(this, R.string.avatar_switch_failed, Toast.LENGTH_SHORT).show()
                SkinStore.activate(activeSkinId)
                return
            }
            applySkin(SkinTarget(builtin, AssetFrameSource(assets), null))
            // dsh253：配置也必须跟着回到内置形象（四步整体，见 switchConfigTo）。
            switchConfigTo(activeSkinId)
            scheduleMergedBuiltinRefresh()
            return
        }
        // 切到第三方形象：作废在途的内置合并，避免它一会儿把动作表盖回内置。
        mergedBuiltinGeneration++
        val target = loadTarget(activeId)
        if (target == null) {
            lastSwap = "fail:build:${activeId ?: "builtin"}"
            Toast.makeText(this, R.string.avatar_switch_failed, Toast.LENGTH_SHORT).show()
            SkinStore.activate(activeSkinId)
            return
        }
        applySkin(target)
        // dsh253：切到第三方形象后，台词/图片/动作都换成它自己的那一份。
        switchConfigTo(activeSkinId)
    }

    /**
     * dsh228：**素材目录变了** → 重扫一次（异步，且与 activeId 无关）。
     *
     * 与 [onSkinSelection] 的区别：activeId 没变，所以既不能回滚登记簿也不能提示"切换失败"；
     * 位置由 `applySkin` 按归一化坐标保持，用户看到的是"原地多出几个动作"。
     *
     * 为什么必须异步：`loadTarget` 里 `SkinCatalog.build` 要枚举动作目录、量每段首帧的 alpha 框
     * （官方包 100+ 段 = 上百次位图解码）。同步跑在安装完成那一刻，界面会僵住几秒。
     *
     * 连装七卷时每卷都会发一条：用 [rescanGeneration] 只认最后一次，前面的结果直接丢掉，
     * 避免"旧扫描结果覆盖新结果"。
     */
    private fun rescanAssetsAsync() {
        // 先决条件由 `onStartCommand` 的统一闸门 `catalogReady()` 保证（见那里的 KDoc）：
        // 这里**故意不再写第二遍** —— 一个先决条件写两处，就是等着漂移。
        val id = activeSkinId
        // 主线程先取快照：后台线程不许读会被换掉的 `catalog`。
        val fallbackPhrases = catalog.phrases
        val gen = ++rescanGeneration
        Thread({
            val target = loadTarget(id, fallbackPhrases)
            handler.post {
                if (gen != rescanGeneration) return@post
                if (target == null) {
                    lastSwap = "fail:rescan:${id ?: "builtin"}"
                    // 静默失败最糟：用户看到"已装好"但动作没变。给一句能自救的人话。
                    Toast.makeText(this, R.string.skin_reload_failed, Toast.LENGTH_LONG).show()
                    return@post
                }
                if (id == null) {
                    // 内置形象在 APK assets 里，没有可重扫的目录；动作表仍重发一次
                    // （幂等、零成本），让设置页至少拿到一次最新状态。
                    publishActionClips()
                    lastSwap = "rescan:builtin"
                } else {
                    applySkin(target, announceVoice = false)
                }
            }
        }, "rescan-assets").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /**
     * dsh231 甲路径：摘要没命中时**在后台线程**现算合并，好了再热替换。
     *
     * 为什么必须先起宠物再合并：冷缓存现算实测 2776ms（`framesIndex` 1394 + `measureAll` 1295），
     * 放主线程会接近 ANR。用户的底线是"任何时候都能立刻看到桌宠"，所以这里是
     * 「先 12 条把这个宠物跑起来 → 后台算 → `applySkin` 热替换成 109 条」。
     *
     * 热替换复用 `applySkin` 而不是自己改字段：它已经处理了"① 记相对位置 ② 换 catalog/尺子
     * ③ 复位引擎 ④ 钳制 ⑤ publishActionClips + 帧同步"这一整套，自己拼一遍必漏。
     */
    private fun scheduleMergedBuiltinRefresh() {
        if (!MergedBuiltinCatalog.packDir(this).isDirectory) return
        val gen = ++mergedBuiltinGeneration
        val fallbackPhrases = catalog.phrases
        Thread({
            val target = loadTarget(null, fallbackPhrases)
            handler.post {
                if (gen != mergedBuiltinGeneration) return@post
                // 期间用户可能已经切到别的形象，或者又收到一次 RESCAN：都算"这次结果过期"。
                if (activeSkinId != null) return@post
                if (target == null) {
                    lastSwap = "fail:merge:builtin"
                    return@post
                }
                applySkin(target, announceVoice = false)
                lastSwap = "merge:builtin"
                Log.i(TAG, "merged: hot-swapped clips=${catalog.clips.size}")
            }
        }, "merge-builtin").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /**
     * 构建目标形象的渲染数据；失败返回 null（不抛）。
     *
     * [fallbackPhrases] 由调用方在**自己那条线程**上取好快照传进来：`rescanAssetsAsync` 在
     * 后台线程跑，直接读 `catalog.phrases` 会读到被换过的新 catalog（旧形象的台词）。
     */
    private fun loadTarget(
        id: String?,
        fallbackPhrases: List<String> = catalog.phrases,
    ): SkinTarget? = runCatching {
        if (id == null) {
            // dsh231：内置形象 = 内置素材 + 官方动作包（装了才有）。合并结果不落盘成真相，
            // 摘要只是加速缓存 —— 命中（乙）就毫秒级拿到；没命中（甲）由调用方先用内置 12 条起宠物。
            val builtin = AssetCatalog.load(assets)
            val cached = MergedBuiltinCatalog.loadCached(this, assets, builtin)
            val merged = cached ?: MergedBuiltinCatalog.build(this, assets, builtin) { mark, ms, suffix ->
                Log.i(TAG, "startup: merged:$mark +${ms}ms${suffix?.let { " $it" } ?: ""}")
            }
            SkinTarget(
                merged?.catalog ?: builtin,
                merged?.source ?: AssetFrameSource(assets),
                null,
            )
        } else {
            SkinCatalog.build(this, id, fallbackPhrases)?.let {
                SkinTarget(it.catalog, DirFrameSource(it.dir), id)
            }
        }
    }.getOrNull()

    /**
     * 真正换形象：先成功、再拆旧。
     *
     * ★ 真机三连 bug 的同一个根因（2026-11-01 第二轮）：**scale 是跟着 catalog.body 算的**，
     * 换形象时没有重算 —— `motherScale` 还停在上一个形像的 body 高度上：
     * ① 切到包（body 高得多）→ 用内置的 scale 画 → 精灵被放大到几倍，看着像"尺寸跳变"；
     * ② 切回内置 / 删包回退 → 用包的极小 scale 画 → 内置形象变成"很小很小"；
     * ③ 引擎的世界坐标是源像素、重力也按源像素算，scale 变小 → 视觉加速度等比变小，
     *    用户看到的就是"重力被破坏、降落和甩出都变慢"。
     * 所以这里**先重算 motherScale，再 resize 引擎**，两个形象视觉高度都等于
     * `112dp × size`（scaleFor 的定义），切过去不会有尺寸跳。
     */
    /**
     * 目标形象到底能不能播：真的去读第一帧的**第一个字节**。
     *
     * 用户 2026-11-01 第三轮 bug 3/4 的形状是「切过去之后画面里什么都没有，只能重启」——
     * 目录已被删/资产缺失时，`SkinCatalog.build` 仍可能成功（它只读元数据），
     * 于是服务切过去、窗口摆好、帧全是 null。**先验证再拆旧**是唯一稳的顺序。
     */
    private fun sourceIsPlayable(target: SkinTarget): Boolean {
        val idle = target.catalog.clips.firstOrNull { it.group == "idle" } ?: return false
        return runCatching {
            target.source.open(idle.framePath(0))?.use { it.read() != -1 } == true
        }.getOrDefault(false)
    }

    /**
     * 换形象（dsh101 重写）。顺序是**验证 → 换 → 复位 → 钳制 → 画**。
     *
     * 上一版（dsh100）漏了最关键的一步：`surface.scale` 没有跟着 `motherScale` 更新
     * —— 渲染层一直用旧形象的尺子摆放新形象的窗口，于是出现「闪出屏幕外 / 极小 /
     * 卡左上角 / 切换后找不到宠物」这一组幽灵现象（设置页改体型那条路径 L2345 是
     * 三步齐全的，这里当时只做了两步）。
     */
    private fun applySkin(target: SkinTarget, announceVoice: Boolean = true) {
        if (!sourceIsPlayable(target)) {
            lastSwap = "fail:src:${target.id ?: "builtin"}"
            Toast.makeText(this, R.string.avatar_switch_failed, Toast.LENGTH_SHORT).show()
            SkinStore.activate(activeSkinId)
            return
        }
        // `dsh269`：换形象只洗**跟随这次切换**的宠物（母宠 + 源自正在离开的那个形象的分身）。
        // 旧实现遍历全屋 ⇒ 多形象之后会把"别只的素材"一起洗掉。单形象阶段两者结果相同。
        val leavingSkinId = activeSkinId
        // `dsh286`：跟随判据改成"用户没显式选过这只的形象"。旧实现按 `skinId == leavingSkinId`
        // 判断，跟随出来的新值又被 [persistCompanionSkins] 当成显式选择写盘 ⇒ 一次实验吃掉用户选择。
        fun follows(handle: PetHandle) = SkinScope.follows(handle.id, explicitSkins.containsKey(handle.id))

        // ① 先记旧世界里的**相对位置**（用户要求：不能沿用旧窗口的绝对坐标）。
        val norms = petMap.mapValues { it.value.engine.normalizedX to it.value.engine.normalizedY }
        for ((id, surface) in surfaces) {
            if (!follows(surface.handle)) continue
            surface.cursor?.close()
            surface.cursor = null
            surface.lastClipId = ""
        }
        // ② 换数据：catalog 与 frameSource 同进同退，尺子立刻重算。
        //
        // **同一形象"就地重载"**（dsh154：补装动作素材后 `reloadActiveSkin(announceVoice=false)`）
        // 也必须重建 loader：旧实现每次换形象都重建，不加这一句的话 `attachPets()` 会看到
        // "loader 还在"而复用旧源/旧缓存，行为与以前不一致。
        // 换到真·另一个形象时不动这里 —— 旧 loader 由末尾的 `closeLoaderIfUnused` 关。
        if (target.id == leavingSkinId) closeLoader(leavingSkinId)
        catalog = target.catalog
        frameSource = target.source
        activeSkinId = target.id
        // `dsh282` C1：换完数据立刻登记成资源包（同名"就地重载"时上面已 closeLoader，这里是新建）。
        registerActiveRuntime("applySkin")
        // 旧 loader 先留着：不跟随的那批分身的游标还挂在它上面，等确认没人用再关（见下）。
        // dsh253：发布"当前形象的台词来源"，UI 据此在没自带台词时给提示（文案只定义一次）。
        PetRuntime.skinPhraseInfo.value = PetRuntime.SkinPhraseInfo(
            skinId = activeSkinId,
            hasOwnPhrases = catalog.hasAnyOwnPhrases,
        )
        shellCache = null
        shellCacheScale = Double.NaN
        motherScale = scaleFor(settings.size)
        // ③ 复位：世界尺寸、重力反算、**渲染层的尺子**、按旧相对比例重算 x/y。
        for ((id, handle) in petMap.toMap()) {
            if (!follows(handle)) continue
            val engine = handle.engine
            // C2：先改归属，再按**新形象**算尺子/身体（顺序反了会拿到旧形象的 body）。
            handle.skinId = target.id
            val scale = scaleOf(handle)
            resizeEngine(engine, scale, target.catalog.anchor)
            norms[id]?.let { (nx, ny) -> engine.restorePosition(nx, ny) }
            runCatching { engine.reloadClips(target.catalog.clips) }
            surfaces[id]?.let { surface ->
                surface.scale = scale
                surface.view?.configure(
            target.catalog.unionCrop,
            scale,
            extraTopPad(target.catalog.unionCrop, target.catalog).toDouble(),
        )
                surface.lastClipId = ""
            }
        }
        // ④ 钳制：新世界/新外壳下重新摆一遍，保证一定落在安全区内。
        attachPets()
        closeLoaderIfUnused(leavingSkinId)
        // dsh116：换形象后动作清单也换了，设置页的动作选择器要立刻跟着变。
        publishActionClips()
        for ((id, surface) in surfaces) {
            // 只给刚切过去的那批挂新游标；用别的形象的分身仍用自己那个 loader 的游标。
            if (surface.handle.skinId != target.id) continue
            surface.cursor = cursorFor(surface.handle)
            surface.scale = scaleOf(surface.handle)
            clampToSafeBounds(surface)
        }
        // ⑤ 旧姿态作废：贴墙标记按旧身体尺寸算的，留着会让新形象"莫名贴墙、比例不对"。
        snappedEdges.clear()
        resizeRices()
        swapCount++
        lastSwap = "ok:${target.id ?: "builtin"}"
        // dsh149：形象换了 → 立刻检查它绑的音色（用户要求"主形象发生变更时立即检查"）。
        // dsh154：**就地重载**（补装动作素材）不算换形象，不能弹音色 Toast、也不该白跑一次
        // AIDL 绑定——见 reloadActiveSkin 的 announceVoice=false。
        syncVoiceToSkin(announce = announceVoice)
        persistCompanionSkins()
        scheduleFrame()
        renderAll(force = true)
    }

    /**
     * 场景级兜底钳制：按**新的**外壳把窗口摆一遍，只要整块出了安全区就换算回世界坐标挪回来。
     *
     * 这不是 `engine.resize` 的替代品（那条按归一化位置复位），而是它之外的最后一道闸：
     * 换形象时 scale / body / shell 三者同时变，任何一个没跟上都会让窗口落在屏幕外，
     * 而屏幕外的窗口是看不见、也点不到的（用户报「宠物飞出屏幕，必须重启」）。
     */
    private fun clampToSafeBounds(surface: Surface) {
        val view = surface.view ?: return
        val scale = surface.scale
        if (scale <= 0.0) return
        val engine = surface.handle.engine
        val rt = runtimeFor(surface.handle.id, surface.handle.skinId)
        val crop = if (settings.preciseTouch) rt.catalog.unionCrop else engine.clip.crop
        val baseShell = if (settings.preciseTouch) {
            shellFor(rt.catalog, scale)
        } else {
            WindowGeometry.rotation(rt.catalog.anchor, engine.clip.crop, scale, view.rotationDegrees)
        }
        // 211：顶部装扮余量让窗口可以合法地超出屏幕顶部 padPx；
        // 不这样 clamp 的话，拖到屏幕顶部时窗口被贴回 safe.top，精灵反而被余量推下去。
        val padPx = kotlin.math.ceil(extraTopPad(crop, rt.catalog) * scale).toFloat()
        val shell = paddedShell(baseShell, padPx)
        val placed = WindowGeometry.anchored(engine.x, engine.y, rt.catalog.anchor, scale,
            safe.left, safe.top, shell)
        val maxX = safe.left + safe.width() - placed.width
        val maxY = safe.top + safe.height() - placed.height
        val minY = safe.top - kotlin.math.ceil(padPx).toInt()
        val targetX = placed.x.coerceIn(min(safe.left, maxX), max(safe.left, maxX))
        val targetY = placed.y.coerceIn(min(minY, maxY), max(minY, maxY))
        if (targetX == placed.x && targetY == placed.y) return
        // 屏幕像素差 ÷ 尺子 = 世界坐标差（窗口 x/y 与世界 x/y 是同一套线性换算）。
        engine.placeAt(
            engine.x + (targetX - placed.x) / scale,
            engine.y + (targetY - placed.y) / scale,
        )
    }

    private fun renderAll(force: Boolean = false) {
        updatePetStateShadow()
        surfaces.values.toList().forEach { render(it, force = force) }
    }

    /**
     * 并行投影行为状态（P4 阶段 D）。
     *
     * 只读：从现有隐式状态推导出一个 `PetState`，写进 [PetRuntime.petState] 供 dump 观测。
     * **不改变任何行为**——这是刻意的最小侵入：`PetMode` 有 40 处引用，
     * 直接重写会同时动物理/渲染/触摸三条链路，出问题无法二分定位。
     */
    private fun updatePetStateShadow() {
        val pet = petMap[0] ?: return
        val engine = pet.engine
        val feeding = (registry?.instance(ModuleIds.FEEDING) as? FeedingModule)?.isEating(pet.id) == true
        val state = PetStateProjector.project(
            mode = engine.mode,
            isAngry = engine.isAngry,
            isFeeding = feeding,
            // dsh237：`+menu` 后缀改成**跟会话集合走**（不再单独读 `menu?.isOpen`）。
            // 原来它和 `menuSession=` / `menuHold=` 各自表达同一个事实 ⇒ 必然漂移
            // （2026-11-21 真机就出现过 `menuSession=0` 而 petState 仍报 `idle+menu`）。
            // 现在三处只有**一个数据源**：会话集合。
            isMenuOpen = menuSession.isNotEmpty(),
            isIslanded = island?.isOccupied() == true,
            isAttached = engine.edgePinned,
        )
        PetRuntime.petState.set(state.toString())
        PetRuntime.petStateOk.set(PetStateProjector.isConsistent(state))
    }

    private fun render(surface: Surface, layoutWindow: Boolean = true, force: Boolean = false,
                      alpha: Double = physicsClock.alpha) {
        val view = surface.view ?: return
        val params = surface.params ?: return
        // C2：渲染只能 peek（[runtimeFor] 已改成只查表）——在这里建 catalog 就是 ANR。
        val rt = runtimeFor(surface.handle.id, surface.handle.skinId)
        val engine = surface.handle.engine
        val clip = engine.clip
        // 窗口 = **所有 clip 的并集外壳**（固定尺寸，只改 x/y）。旧方案贴在当前 clip 上，
        // 代价是每次换贴图都要 resize；现在靠 TouchInsets 的 contentInsets 把触摸区收缩到
        // 当前 clip，外侧透明区穿透给桌面 —— 真机已验证（progress.md §28）。
        // ⚠️ 窗口大 + 触摸区小必须**同时**生效：只放大不收缩会把死区从 45.1% 推到 53.3%，
        // 那正是用户 2026-10-24 明确否决的方案 B。
        val precise = settings.preciseTouch
        // 基准必须和窗口配对：固定外壳 → unionCrop；动态窗口 → 当前 clip。
        // 配错会让精灵相对窗口错位 (crop.left-union.left)*scale（真机实测 109px）。
        val crop = if (precise) rt.catalog.unionCrop else clip.crop
        val padTop = extraTopPad(crop, rt.catalog)
        val padPx = kotlin.math.ceil(padTop * surface.scale).toFloat()
        view.configure(crop, surface.scale, padTop.toDouble())
        val baseShell = if (precise) {
            shellFor(rt.catalog, surface.scale)
        } else {
            WindowGeometry.rotation(rt.catalog.anchor, clip.crop, surface.scale, view.rotationDegrees)
        }
        val shell = paddedShell(baseShell, padPx)
        if (precise) {
            // 触摸区 = 当前这段动作在固定外壳里的矩形；外侧透明区穿透给桌面。
            // 这一步和「窗口固定」是一对，缺一就会把死区吃回来（见 TouchInsets 类注释）。
            //
            // dsh108 Bug 3 兜底：如果这段动作的框几乎等于整个外壳（单动作素材、
            // 或包里只有一段动画），说明框里没有可用信息——此时必须退到 `body`，
            // 绝不能把整窗都算成可点区，否则系统判定"悬浮窗挡住底层操作"并弹黑框。
            val hitBox = if (coversShell(clip.crop, rt.catalog.unionCrop)) rt.catalog.anchor else clip.crop
            val sprite = TouchInsets.spriteBox(hitBox, rt.catalog.unionCrop, surface.scale, baseShell)
            // 窗口顶部多出 padPx：精灵在 View 里整体下移同量，触摸区也要跟着下移；
            // 屏幕坐标因窗口上移 padPx 而保持不变（触摸区不增大）。
            val shifted = com.bigfish.dshpet.SpriteBox(
                sprite.left,
                sprite.top + padPx,
                sprite.width,
                sprite.height,
            )
            // 229：25° 探头后 contentInsets 必须按旋转后的 AABB 重算；
            // 否则直立 crop 框会切掉倾斜后的可见头/身（点不到）。
            val rotated = TouchInsets.rotatedBox(
                shifted, baseShell.pivotX, baseShell.pivotY, view.visualRotationDegrees,
            )
            view.applyTouchInsets(TouchInsets.insetsFor(shell.width, shell.height, rotated))
        } else {
            // L2 降级：窗口贴回当前 clip，触摸区恢复整窗（旧行为），必须显式清掉旧的收缩量。
            // 211：窗口顶部多出的装扮余量是透明的，不能让它重新吃掉桌面点击；
            // 只把 top inset 加 padPx，触摸区与加余量前完全一致。
            if (padPx > 0f) {
                view.applyTouchInsets(
                    intArrayOf(0, kotlin.math.ceil(padPx).toInt(), 0, 0),
                )
            } else {
                view.applyTouchInsets(null)
            }
        }
        // 抛掷眩晕的摇摆（用户定 1.5s、零新素材）：只挪**窗口摆放**的 x，
// 引擎里的物理坐标一个像素都不动——所以它不会跟碰撞/喂食判定打架，
// 也不需要给窗口留任何透明余量（触控红线：透明边不许吃点击）。
        val sway = if (engine.dizzy > 0.0) Dizzy.sway(engine.dizzyElapsed) else 0.0
        surface.swayNow = sway
        if (abs(sway) > surface.swayPeak) surface.swayPeak = abs(sway)
        val placement = WindowGeometry.anchored(engine.visualX(alpha) + sway, engine.visualY(alpha),
            rt.catalog.anchor, surface.scale, safe.left, safe.top, shell)
        view.applyFrame(shell)
        // Bug-02 的第二个根因 + 回炉问题 4：拖动时手指的 ACTION_MOVE（120Hz 屏上每 8ms 一条）
        // 和帧循环都会走到这里，两条路共用同一个 16ms 节流（[LayoutThrottle]）：同一窗口期内
        // 只有第一条真的 updateViewLayout，被挡下的那次记成 pending，下一帧由帧循环补最后一跳。
        // 这样既不会重复 IPC（Bug-02），也不会让窗口落后于引擎（回炉问题 4）。
        // 宽高**必须一起比**，不能因为「精确模式下外壳恒定」就省掉：
        // 从动态窗口切回固定外壳的那一次它真的会变（339×340 → 566×403）。漏掉这一比，
        // 窗口就停在小尺寸上 —— 画布比外壳小，精灵右/下被裁（用户报「头和脚都被切」）；
        // 同时 contentInsets 是按外壳算的，系统拿小窗口去减 → 触摸区被推到窗口外，
        // 整窗变成不可点（用户报「彻底点不到」）。恒定尺寸下这个比较恒为 false，零开销。
        val moved = params.x != placement.x || params.y != placement.y ||
            params.width != placement.width || params.height != placement.height
        // 每次 render 都记一次漂移（不管有没有提交）：没提交就说明这一帧画面和窗口错位。
        // 拖动时落后是**正常**的（手指比 60fps 快，下一个节流窗口就追平），所以峰值只统计
        // 非拖动帧——它专门回答「站着/走路/吃食时画面会不会自己跳」。
        surface.driftX = placement.x - surface.winX
        surface.driftY = placement.y - surface.winY
        if (!engine.isDragged && surface.winW != 0) {
            if (abs(surface.driftX) > surface.driftPeakX) surface.driftPeakX = abs(surface.driftX)
            if (abs(surface.driftY) > surface.driftPeakY) surface.driftPeakY = abs(surface.driftY)
        }
        // 换动画段 = 窗口外接框可能整块变（按下起手 idle→drag 就是 252×274 → 264×308）。
        // 这一次不许被 16ms 节流挡：挡住就会出现「第一帧画面换了、窗口还没换」的错位，
        // 正是用户 2026-10-24 报的「长按并开始拖动第一瞬间卡顿」。之后照常 60fps 节流。
        val clipChanged = surface.lastClipId != clip.id
        if (clipChanged) surface.lastClipId = clip.id
        TouchTrace.renders.incrementAndGet()
        val allowLayout = layoutWindow && moved &&
            surface.layout.allow(SystemClock.uptimeMillis(), force || clipChanged)
        if (layoutWindow && moved && !allowLayout) TouchTrace.throttled.incrementAndGet()
        if (allowLayout) {
            params.x = placement.x; params.y = placement.y
            // 宽高**无条件写回**：精确模式下 `placement` 就是外壳尺寸（`anchored()` 直接返回
            // `frame.width/height`），恒定不变，因此不会每帧触发 resize；只有在模式切换
            // 那一次才真正变化。漏掉它窗口就会停在上一张/上一个模式的尺寸上。
            params.width = placement.width; params.height = placement.height
            try {
                val layoutStart = System.nanoTime()
                windows.updateViewLayout(view, params)
                // 这一次跨进程调用本身花了多少（Binder → system_server → relayout）。
                TouchTrace.layoutCost.addNanos(layoutStart, System.nanoTime())
                TouchTrace.layouts.incrementAndGet()
                PetRuntime.windowOps.incrementAndGet()
                // 只有真的落到系统里的那次才更新（被节流挡住的位置不能当真）。
                surface.winX = placement.x; surface.winY = placement.y
                surface.winW = placement.width; surface.winH = placement.height
            } catch (e: RuntimeException) {
                fail(R.string.permission_required)
                return
            }
        }
        val frame = surface.cursor?.request(clip, engine.frameIndex)
        if (frame == null) PetRuntime.staleFrames.incrementAndGet()
        // 镜像的最终决定权在 clip 自己：`no_mirror` 名单里的片子朝右也不翻
        // （PC 侧 pet/window.py 同一口径），否则含文字/方向性素材会反显。
        view.present(frame, clip.crop, clip.mirroredFor(engine.facingRight))
        positionBubble(surface)
    }

    // ---- view callbacks ----------------------------------------------------

    override fun onChanged(petId: Int) {
        idleSuspender.noteInteraction(idleNowMs())
        // 手指还按着（拖动中）走 16ms 节流；松手/点击这类要精确落地的时刻强制排一次。
        surfaces[petId]?.let { render(it, force = !it.handle.engine.isDragged) }
    }

    override fun onPressed(petId: Int) {
        idleSuspender.noteInteraction(idleNowMs())
        surfaces[petId]?.let { registry?.onEvent(PetEvent.Pressed(it.handle)) }
    }

    override fun onReleased(petId: Int) {
        idleSuspender.noteInteraction(idleNowMs())
        surfaces[petId]?.let { settleEdge(it) }
        rememberPositions()
        closeMenu()
    }

    override fun onClicked(petId: Int) {
        // 「狂点桌宠」是这次排查的输入侧：只累加计数，每秒汇总一行（不逐次落盘）。
        com.bigfish.dshpet.diag.Diag.count("pet.click")
        idleSuspender.noteInteraction(idleNowMs())
        surfaces[petId]?.let {
            val event = PetEvent.Clicked(it.handle)
            registry?.onEvent(event)
            if (!userPaused) imageRunner?.onEvent(event)
            render(it)
        }
    }

    override fun onMenu(petId: Int) {
        idleSuspender.noteInteraction(idleNowMs())
        // P3 裁决（用户 2026-11-07，覆盖 2026-10-25 的「长按先解除吸附再弹菜单」）：
        // **原地长按呼出，绝对不解除吸附**。贴墙姿态是用户的劳动成果，弹个菜单就把它
        // 抹掉等于每次开菜单都要重新贴一次墙。菜单自己是独立窗口，压在上面即可。
        showActions(petId)
    }

    /**
     * 224 摸头：只播一段 `click` 组反应动作，不走点击事件链（无点击音/Q 弹）。
     *
     * 素材里暂时没有独立 `head_pat` 组；这里**明确复用 `click` 组**的 5 条
     * “被点/被摸”反应。将来素材有 `head_pat` 组再切过去，不要按名字猜。
     */
    override fun onHeadPat(petId: Int) {
        val surface = surfaces[petId] ?: return
        idleSuspender.noteInteraction(idleNowMs())
        val handle = surface.handle
        val all = actionClipsFor(handle.id, handle.skinId)
        // 固定复用 click 组；池空才退现有动作池/点击动画，避免“摸了没反应”。
        val picked = all.filter { it.group.equals("click", ignoreCase = true) }.randomOrNull()
            ?: ActionCatalog.selectActs(all).randomOrNull()
            ?: ActionCatalog.select(all, ActionPurpose.ACTION).randomOrNull()
        if (picked == null) {
            handle.engine.click()
            lastGestureNote = "head-pat:fallback-click"
        } else {
            reportPlayIssue(handle.engine.playClip(picked.id))
            lastGestureNote = "head-pat:${picked.id}"
        }
        render(surface)
        listenerNote(petId, "head-pat")
    }

    private fun listenerNote(petId: Int, note: String) {
        // 诊断只留最近一条；真机验收用 `lastGesture` 与 dump 一起看。
        surfaces[petId]?.view?.let { Log.i(TAG, "pet=$petId gesture=$note") }
    }

    // ---- 边缘吸附（P4 模块 1） ---------------------------------------------

    /**
     * 松手时判定贴墙。位置改动只发生在这里和 tick 的物理推进里，别处一概不碰 `engine.x`。
     */
    /**
     * 设置变化后，把所有「已经贴在左右墙上」的宠物按新的出界比例重新落位。
     *
     * 只处理 LEFT/RIGHT：顶边是灵动岛语义，不参与出界比例。用 settleEdge 复用同一条
     * 判定，保证「拖动落位」与「参数调整落位」绝不会算出两个结果。
     */
    private fun reapplyAttachForSnapped() {
        if (!PhysicsFlags.edgeAttachV2) return
        for ((petId, edge) in snappedEdges.toMap()) {
            if (edge == EdgeSnap.Edge.TOP) continue
            val surface = surfaces[petId] ?: continue
            settleEdge(surface, force = true)
        }
    }

    private fun settleEdge(surface: Surface, force: Boolean = false) {
        val engine = surface.handle.engine
        // 用力甩出去的**不吸附**：那是抛掷，撞墙该反弹。
        if (kotlin.math.hypot(engine.vx, engine.vy) > SNAP_MAX_SPEED) {
            snappedEdges.remove(surface.handle.id)
            engine.edgePinned = false
            return
        }
        // 半沉浸目标位置 = 身体探出 overhang。v2 走 EdgeAttachController
        // （滑块比例 + 左右对称的头部天花板双控）。
        val overhangVal = if (PhysicsFlags.edgeAttachV2) {
            EdgeAttachController.overhangPercent(
                geometry = PetGeometrySource.current(),
                bodyWidthEngine = engine.bodyWidth.toFloat(),
                percent = settings.edgeOutsetPercent,
                guard = if (settings.headGuardEnabled) {
                    EdgeAttachController.Guard.HEAD_GUARD
                } else {
                    EdgeAttachController.Guard.SLIDER_ONLY
                },
            ).toDouble()
        } else {
            engine.edgeOverhang
        }
        // ⚠️ 必须把算出的出界量回写引擎：`PetEngine.clampX` 的夹取范围
        // （`value.coerceIn(-edgeOverhang, right + edgeOverhang)`）由这个字段决定，
        // 不同步就会用**旧值 25.92** 把滑块放大后的 -86.4 夹回屏幕内——
        // 真机表现正是「滑块越大宠物反而往回缩」（2026-10-31 报的 Bug 1）。
        engine.edgeOverhang = overhangVal
        val result = EdgeSnap.resolve(
            x = engine.x,
            y = engine.y,
            maxBodyX = engine.rightEdge,
            maxBodyY = engine.worldBottom,
            thresholdPx = edgeThresholdPx,
            // C8 边缘吸附总开关（2026-11-21）：走 `EdgeSnap.resolve` **本来就有的** `enabled` 参数，
            // 不是另造机制。关掉时它「原样返回、一行都不动」（不改位置也不夹坐标）——
            // 「关」必须是彻底的无操作；clamp 只发生在**拨开关那一刻**（见 `reloadOptions`）。
            enabled = settings.edgeSnapEnabled,
            overhang = overhangVal,
            topBound = engine.topLimit,
        )
        val id = surface.handle.id
        when {
            !result.snapped -> {
                snappedEdges.remove(id)
                engine.edgePinned = false
            }
            result.edge == EdgeSnap.Edge.TOP && !surface.handle.isCompanion -> {
                snappedEdges.remove(id)
                engine.edgePinned = false
                enterIsland(surface)
            }
            else -> {
                snappedEdges[id] = result.edge
                // 记沿边比例：屏幕尺寸变了以后用它把宠物放回相同的相对位置（防凸起）。
                snappedRatio[id] = if (engine.worldBottom > engine.topLimit) {
                    (((engine.y - engine.topLimit) / (engine.worldBottom - engine.topLimit))
                        .coerceIn(0.0, 1.0)).toFloat()
                } else {
                    0.5f
                }
                // force：设置变更（滑块/开关）时**按锚点重算**，不能靠 clamp。
                // resolve 只在坐标越界时才收紧，而旧位置本就在新范围内，
                // 于是宠物纹丝不动、滑块看起来完全无效（真机报的 bug）。
                val targetX = if (force) {
                    when (result.edge) {
                        EdgeSnap.Edge.LEFT -> -overhangVal
                        EdgeSnap.Edge.RIGHT -> engine.rightEdge + overhangVal
                        else -> result.x
                    }
                } else {
                    result.x
                }
                engine.settleAtWall(targetX)
                engine.suspendPhysics()
                engine.edgePinned = true
            }
        }
    }

    /**
     * 宠物被拖到顶部后收进灵动岛（P4 模块 2）。
     *
     * 行为：宠物窗口隐藏 + 物理挂起 → 岛展开驻留 5 秒 → 缩回时把宠物放回顶部待机。
     * 岛没打开时退化成「贴顶停放」，不假装能收进去。
     */
    private fun enterIsland(surface: Surface) {
        if (islandPetId >= 0) return
        // **自愈：清掉幽灵分身**。判据是「在 petMap 里但没有窗口」——它们既看不见
        // 又白占 MAX_COMPANIONS 名额，是上面那个「召唤不出来」bug 的遗留产物。
        petMap.keys.filter { it != 0 && surfaces[it] == null }.toList().forEach { ghost ->
            petMap.remove(ghost)
        }
        val engine = surface.handle.engine
        val host = island
        if (host == null) {
            engine.settleAtWall(engine.x)
            engine.placeAt(engine.x, 0.0)
            return
        }
        islandPetId = surface.handle.id
        // 用户 2026-10-25 Bug：主形象上岛后分身还留在桌面上走动。
        // 岛里只有一个位置（islandPetId 只有一个），分身留着既没意义又会和「主形象已消失」
        // 打架，所以上岛瞬间全部清掉；出岛时 restoreCompanions() 按记下的布局恢复。
        // **必须先用内存存一份位置**：exitCompanion 内部会 rememberPositions()，那时
        // 分身已从 petMap 移除，写进 prefs 的就是空布局；而且常驻的 rememberPositions()
        // 还会每帧把它再覆盖一次。所以走内存变量，不碰 prefs。
        islandSavedCompanions = companionIds().mapNotNull { cid ->
            petMap[cid]?.engine?.let { e -> e.x to e.y }
        }
        // 形象比位置更容易丢：exitAllCompanions 会把 companionSkins 写空，出岛时读到的就是空表。
        islandSavedSkins = petMap.values.filter { it.isCompanion }.associate { it.id to it.skinId }
        exitAllCompanions()
        // 挂起物理：窗口虽然藏了，引擎还在跑帧，不挂起它会一路掉到屏幕底部。
        engine.suspendPhysics()
        engine.settleAtWall(engine.x)
        surface.view?.visibility = View.GONE
        // ★ 2026-11-20 dsh187：上岛必须**当场打断正在说的话**。
        //
        // 用户原话：「桌宠在进入灵动岛后，如果此时正在说碎碎念，则造成**桌宠消失，台词和声音还在**
        // 的问题（需要等碎碎念结束才正常）。」
        //
        // 真因：上面这一行把 view 设成 GONE，但**语音流和气泡的生命周期没跟着断** ——
        // 它们是三条独立的命（`VoicePlayer` 的流 / 气泡定时器 / `SpeechModule.nextAt`），
        // 不会因为"画的人不见了"而自己停。
        //
        // 复用 [hushAudio]（锁屏防扰民那套三层一起断）：① 当前流 `silence()`；
        // ② `SpeechModule.hush()` 清 nextAt、不让它接着说下一句；③ 每只宠物 `clearPhrase()`
        // 撤掉气泡与 `bubbleUntil`。
        //
        // ⚠️ **不要写成"等它说完再收进岛"**：用户看到的顺序是"宠物先没了、声音还在"，
        // 等说完只是把 bug 藏起来，且会把宠物卡在屏幕上多待几秒。
        hushAudio()
        host.dwell { exitIsland() }
    }

    /** 岛缩回：把宠物从顶部放出来（用户要求「缩回后宠物继续在屏上」）。 */
    private fun exitIsland() {
        val id = islandPetId
        islandPetId = -1
        // 岛空了：恢复「完全透明 + 不收触摸」的空岛态（P3 前置巧思）。
        island?.setOccupied(false)
        // 主形象出来了：按上岛瞬间暂存的位置把分身放回去（用户 2026-10-25 要求
        // 「等主形象从灵动岛出来时，分身状态再做重置或按需恢复」）。
        val saved = islandSavedCompanions
        islandSavedCompanions = emptyList()
        val savedSkins = islandSavedSkins
        islandSavedSkins = emptyMap()
        if (saved.isNotEmpty() && settings.companions) {
            for ((cx, cy) in saved) {
                if (companionCount() >= CompanionCodec.MAX_COMPANIONS) break
                val cid = (1..CompanionCodec.MAX_COMPANIONS)
                    .firstOrNull { !petMap.containsKey(it) } ?: break
                val skinId = savedSkins[cid] ?: activeSkinId
                val rt = runtimes.peek(skinId) ?: activeRuntime()
                val ce = PetEngine(rt.catalog.clips)
            applyFeel(ce)
                ce.wander = settings.wander
                resizeEngine(ce, companionScale(rt.catalog.body.height), rt.catalog.anchor)
                ce.restorePosition(cx, cy)
                val handle = PetHandle(cid, ce, skinId)
                petMap[cid] = handle
                // **必须 attach 建窗口**：只往 petMap 里塞而不建 surface，会造出
                // 「占了名额但屏幕上没有」的幽灵分身；反复进出岛把 MAX_COMPANIONS
                // 攒满后就永远召唤不出来了（用户 2026-10-25 报的正是这个）。
                if (surfaces.isNotEmpty() || interactive()) attach(handle)
            }
            publishState()
            renderAll()
        }
        val surface = surfaces[id] ?: return
        val engine = surface.handle.engine
        // 用户 2026-10-25 顶部死锁：光 resumePhysics 会让它僵在顶边（vy=0 起加速），
        // releaseFromTop 给一个向下的微小初速度 + 清掉贴墙 pin，让它当场「掉」出来。
        engine.releaseFromTop()
        surface.view?.visibility = View.VISIBLE
        // 197：**意图优先**。岛里放出来的这只如果正赶上"应用在前台且开关开着"，
        // 上面的 VISIBLE 是我们自己拆掉的意图 —— 必须当场重新藏回去，
        // 否则它会出现在应用界面上，而且同样是"这次会话不再纠正"
        // （`applyInAppHidden()` 幂等短路：`inAppHidden` 仍是 true，没有新的
        // onPause/onResume 就不会再算一遍）。这与自愈那条是**同一类出口**：
        // 任何会改 `visibility` / `FLAG_NOT_TOUCHABLE` 的地方，都得让意图重新成立。
        if (inAppHidden) setSurfaceHidden(surface, true)
        render(surface, force = true)
    }

    /** 当前该给这只宠物叠多少倾斜；已经离开墙面就顺手把标记清掉。 */
    private fun edgeTiltFor(handle: PetHandle): Double {
        val edge = snappedEdges[handle.id] ?: return 0.0
        if (edge == EdgeSnap.Edge.NONE) return 0.0
        val engine = handle.engine
        if (!EdgeSnap.stillAtWall(edge, engine.x, engine.rightEdge, edgeThresholdPx,
                engine.edgeOverhang)) {
            snappedEdges.remove(handle.id)
            engine.edgePinned = false
            // **必须一起解挂**：只清 pin 会把宠物留在 suspendPhysics 状态里，
            // 帧循环再也推不动它——真机就是「贴在状态栏下方一动不动」。
            engine.resumePhysics()
            return 0.0
        }
        return EdgeSnap.tiltOf(edge, settings.edgeTiltDegrees.toDouble())
    }

    /**
     * 吸附阈值（**引擎坐标**）。
     *
     * 用户红线：不硬编码像素，所以从 dp 起算。但 dp→px 得到的是**屏幕像素**，
     * 而吸附判定跑在引擎坐标里（`rightEdge` = 屏宽/缩放 - 身宽），直接拿屏幕像素
     * 当引擎单位会让阈值虚高 24%，真机表现就是「怎么拖都吸附不上」（问题 1）。
     */
    private val edgeThresholdPx: Double
        get() = EdgeSnap.THRESHOLD_DP * resources.displayMetrics.density /
            (motherScale.takeIf { it > 0.0 } ?: 1.0)

    // ── 已删除：menuLeaveThreshold / closeMenuIfPetWalkedAway（dsh238）────────────
    //
    // 「走远自动关」整条路已删（理由与用户原话见 MENU_LEAVE_CLOSE_DP 位置的删除说明）。
    // 现在菜单只在这些时候关：点窗口外（WATCH_OUTSIDE_TOUCH）/ 返回键 / 点某一项 /
    // 锁屏 / 解锁自动关 / 服务销毁。**没有"走远"这一条**。

    // ---- long-press menu ---------------------------------------------------

    private fun showActions(petId: Int, startLevel: MenuLevel = MenuLevel.MAIN) {
        closeMenu()
        val surface = surfaces[petId] ?: return
        val engine = surface.handle.engine
        // dsh237（用户 2026-11-21 改口径）：菜单开着**不再冻结**宠物，
        // 只做两件事 —— 清掉旧动量、把姿态换成「被鼠标拖拽悬空反馈」（循环播）。
        // 旧实现 `holdForMenu()`（`menuHold` 整帧闸门）已退休；三个理由见 enterMenuSession。
        enterMenuSession(petId, surface)
        // 菜单开着的时候，宠物窗口的触摸一律不接（见 PetView.menuOpened 分支）：
        // 否则在卡片外点一下宠物就会 beginDrag → 解吸（真机 Bug 2）。
        surface.view?.let { it.menuOpen = true }        // 阶段2 起菜单由 MenuHost 承载：卡片层（dsh203 起**没有全屏遮罩窗**）。
        // 旧的 LinearLayout 面板（白底、无安全区约束、无滚动）已整体移除。
        // 快照只影响两处文案：暂停中显示「继续」、已有小鲸鱼时显示「退出小鲸鱼」。
        //
        // dsh238：把 open() 的返回值记下来 —— 自关审计的**第三个证据**。
        // `MenuHost` 自关时 `onClosed` 在 detach 之后回调，那一刻 `isOpen`/`isAttached`
        // 全是 false；若这次会话里姿态又被别的路径先收回（`released == 0`），
        // 只靠 `wasOpen || released > 0` 会漏掉一次关闭（低概率，但正是"最常走的路径"）。
        // 这个标记只记"这次会话真的把菜单露出过"，由 [exitMenuSession] 打印后清零。
        menuOpenedThisSession = menu?.open(
            companion = petId != 0,
            state = MenuHost.Snapshot(
            paused = userPaused,
            hasCompanion = companionCount() > 0,
            weatherOn = preferences.options().weatherEnabled &&
                preferences.options().weatherMenuEntry,
            anchorCompanion = surfaces[petId]?.handle?.isCompanion == true,
            skins = menuSkins(),
            // C3：动作清单按**这一只**取（菜单打开的是它，不是设置页正在编辑的那个形象）。
            clips = actionClipsFor(petId, surface.handle.skinId),
        ),
            // 菜单贴着桌宠弹：用 View 的真实屏幕位置，不用 LayoutParams（WRAP_CONTENT 时 width 是 -2）。
            anchor = surface.screenRect(),
            startLevel = startLevel,
        ) == true
    }

    /**
     * 「快捷操作」卡片上的「生成子代理 / 再来一只」按钮（`dsh275`）。
     *
     * 和菜单里那条**必须同一行为**（同一能力只允许一个入口）：直接弹出形象列表，
     * 而不是"按母宠形象悄悄生一只"。用母宠（id 0）当锚点。
     */
    private fun showSpawnPicker() {
        // C2 硬要求：列表**弹出那一刻**后台预热每个可选形象的资源包。
        // 用户看列表/犹豫的时间通常足够建完（常见路径零等待）；预建失败也只是晚一步变身。
        // 绝不阻塞列表（这里只登记 building 集合，构建在 IO 线程）。
        prewarmRuntimes(
            SkinStore.state.value.entries
                .map { it.id }
                .filterNot { it == com.bigfish.dshpet.MergedBuiltinCatalog.OFFICIAL_PACK_ID } + null,
            "spawnPicker",
        )
        // 锚点用母宠（id 0）；没有母宠窗口时自然什么都不做。
        showActions(0, MenuLevel.SKIN)
    }

    /**
     * 打开菜单会话（dsh237）：清动量 + 换姿态 + 记锚点 + 上触摸锁。
     *
     * ★ 用户 2026-11-21 的**三个理由**（写在这里，它会拦住将来"为了菜单不晃把宠物冻住"的人）：
     * 1. 「**保住了移动的原汁原味**」—— 菜单期间宠物该走走、该掉掉，不许为了界面方便冻住它；
     * 2. 为什么不"菜单跟着宠物走"：「**看起来有点冲突**，而且一直留在他头上也不是个事」；
     * 3. 为什么不"留在原地"：「这个**要冻结（不播放）所有关于移动坐标的动画，会少点新鲜感**」。
     *
     * ⇒ 所以这里是**姿态覆盖**（`menuPose`：drag 组那段当 idle 循环播），
     * 不是 `hold`（定格），也不是 `menuHold`（整帧冻结）。三者别混。
     *
     * **不动 [PetEngine.edgePinned]**：用户 2026-11-07 死命令「ATTACHED 标记不可侵犯」。
     */
    private fun enterMenuSession(petId: Int, surface: Surface) {
        val engine = surface.handle.engine
        engine.settleAtWall(engine.x)
        // 「被鼠标拖拽悬空反馈」= drag 组那段（内置形象与素材包同名，合并后都在 drag 组）。
        engine.setMenuPose(runtimeFor(petId, surface.handle.skinId).catalog.clips.firstOrNull { it.group == "drag" })
        menuAnchorPetId = petId
        menuSession.add(petId)
        // dsh238：这里原来还记 `menuAnchor[petId]`（走远自动关的判据），那条路已删。
        // 空中长按的"不掉"由 `PetEngine.settle()` 的 menuPose 竖直冻结负责，
        // 不需要服务侧记位置 —— 位置在引擎里，引擎自己就是唯一 owner。
    }

    /**
     * 桌宠**精灵本体**的屏幕矩形（窗口位置 + `hitBounds()` 的视图坐标）。
     *
     * 与 [screenRect] 的区别是关键：窗口是固定的 `unionCrop` 外壳（566×403），
     * 精灵只占里面一块，四周全是透明穿透区。图片层如果按**外壳**矩形定位，
     * 纵向会高出 52px（用户 2026-10-25 反馈「偏向左上角，离宠物有点远」）。
     */
    private fun Surface.spriteRect(): SafeRect? {
        val window = screenRect() ?: return null
        val view = view ?: return window
        val hit = view.hitBounds() ?: return window
        return SafeRect(
            window.left + hit.left.roundToInt(),
            window.top + hit.top.roundToInt(),
            window.left + hit.right.roundToInt(),
            window.top + hit.bottom.roundToInt(),
        )
    }

    /** 桌宠窗口当前的屏幕矩形；菜单靠它决定「弹在桌宠正上方还是下方」。 */
    private fun Surface.screenRect(): SafeRect? {
        val view = view ?: return null
        if (view.width <= 0 || view.height <= 0) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return SafeRect(
            left = location[0],
            top = location[1],
            right = location[0] + view.width,
            bottom = location[1] + view.height,
        )
    }

    /**
     * 菜单项命令的唯一执行点。
     *
     * 菜单层（[MenuCatalog]，纯 Kotlin、可单测）只产出命令字面量，不认识服务的方法签名；
     * 真正做事的地方在这里，所以「菜单里有的东西一定真能用」这条红线只在一个函数里守。
     */
    /**
     * 把"这个动作现在播不了"说给用户听（dsh236）。
     *
     * 项目红线（dsh150）：「点了没反应」这一族必须给反馈，且**不许出现内部词**
     * （clipId、group、异常类名一个都不许露）。三种原因各给一句，够用就好。
     */
    private fun reportPlayIssue(result: PlayResult) {
        val message = when (result) {
            PlayResult.OK -> return
            PlayResult.PAUSED -> getString(R.string.action_blocked_paused)
            PlayResult.DRAGGING, PlayResult.THROWN -> getString(R.string.action_blocked_moving)
            PlayResult.UNKNOWN_CLIP -> getString(R.string.action_blocked_missing)
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun runMenuCommand(command: String) {
        when (command) {
            MenuCommand.PAUSE -> {
                userPaused = !userPaused
                updateVisibility()
                updateNotification()
                // **恢复时必须重新上帧**：doFrame 开头 `if (userPaused) return` 不会
                // 再 post 下一帧，Choreographer 链就此断掉，暂停后恢复会永久不动
                // （用户 2026-10-25 报的「帧死锁」）。
                if (!userPaused) scheduleFrame()
            }

            // 方案 A（用户 2026-10-25）：生 与 退出 是两条独立命令，不再是 toggle。
            // 原来是 `if (companionCount() > 0) exitAllCompanions() else spawnCompanion()`，
            // 导致菜单点第二次变成「把刚生成的退掉」，看起来像只能生一只。
            //
            // ⚠️ `dsh295` 语义陷阱（此分支目前**走不到**）：菜单里「生成子代理 / 再来一只」那项
            //     其实是 `MenuAction.OPEN_SUBMENU`（`MenuItem.kt`），`MenuHost.onItem` 只 push
            //     形象子菜单、**忽略这里的 command**；`command` 仅被 `labelOf` 读来显示文案。
            //     将来若真把它接上，**不要**沿用 `activeSkinId`：那会把"跟随母宠"静默钉死成
            //     "固定在生成那一刻的形象"。需给 `spawnCompanion` 加"是否用户显式选择"入参。
            MenuCommand.COMPANION_SPAWN -> spawnCompanion(activeSkinId)

            MenuCommand.COMPANION_EXIT -> exitAllCompanions()

            // dsh247：单个退出当前子代理 —— 长按哪只就退哪只；长按母宠则退最后生成的那只。
            MenuCommand.COMPANION_EXIT_ONE -> {
                val anchor = menuAnchor()
                val target = when {
                    anchor?.isCompanion == true -> anchor
                    else -> surfaces.values
                        .map { it.handle }
                        .lastOrNull { it.isCompanion }
                }
                if (target != null) exitCompanion(target)
                else Log.w(TAG, "exit one companion: none found")
            }

            MenuCommand.STOP -> command(this, STOP)

            // P3.1：手动碎碎念（不受间隔限制，可顶掉当前气泡）
            // dsh268：只读诊断 —— 菜单项事件是否真的到达服务。
            MenuCommand.RAMBLE_SAY -> {
                Log.i("RambleSay", "menu dispatch RAMBLE_SAY anchor=${menuAnchor()?.id}")
                (registry?.instance(ModuleIds.SPEECH) as? SpeechModule)?.sayNow(menuAnchor()?.id ?: 0)
            }

            // dsh241：菜单「天气预报」= 立即查询一次（主动路径，见 WeatherPipeline 的 active 语义）。
            MenuCommand.WEATHER_QUERY -> queryWeatherNow(active = true)

            // P3.1：打开全屏「选择台词」页。悬浮窗不做长列表（架构铁律①）。
            MenuCommand.RAMBLE_PICK -> openActivityForPage(EXTRA_PAGE_PHRASE_PICK)

            MenuCommand.FEED_RICE -> if (!spawnRice()) {
                Log.w(TAG, "menu feed.rice: spawnRice refused")
            }

            // 224 黄金回旋：专用 700ms/−360° 通道，不走 TURN_RATE；结束由 PetView 归零。
            MenuCommand.GOLDEN_SPIN -> {
                val anchor = menuAnchor()
                val surface = anchor?.let { surfaces[it.id] }
                if (surface == null) {
                    Log.w(TAG, "menu golden.spin: no anchor")
                } else {
                    surface.view?.goldenSpin()
                    lastGestureNote = "golden-spin"
                    listenerNote(surface.handle.id, "golden-spin")
                }
            }

            // 229 彩蛋：复用 ImageHost 层，egg 模式才可点关闭；图片来自现有图片库。
            MenuCommand.EGG -> {
                val anchor = menuAnchor()
                val surface = anchor?.let { surfaces[it.id] }
                if (surface == null) {
                    Log.w(TAG, "menu egg: no anchor")
                } else {
                    val rect = surface.screenRect()
                    val shown = rect != null && imageRunner?.showEgg(surface.handle, rect) == true
                    if (!shown) {
                        showBubbleOnly(surface.handle, "还没有彩蛋图片", 2500)
                    }
                    lastGestureNote = if (shown) "egg" else "egg:empty"
                    listenerNote(surface.handle.id, lastGestureNote)
                }
            }

            // dsh123 动作快捷触发：随机播一段才艺动作。
            // C3：候选来自**菜单锚点那一只自己的形象**，播放也只落在它身上。
            MenuCommand.ACTION_RANDOM -> {
                val anchor = menuAnchor()
                val pool = anchor?.let {
                    ActionCatalog.select(actionClipsFor(it.id, it.skinId), ActionPurpose.ACTION)
                } ?: emptyList()
                val picked = pool.randomOrNull()
                if (picked == null) {
                    Log.w(TAG, "menu action.random: nothing playable (${pool.size} candidates)")
                } else {
                    reportPlayIssue(anchor?.engine?.playClip(picked.id) ?: PlayResult.UNKNOWN_CLIP)
                }
            }

            else -> {
                // dsh271：形象列表里的某一行：`companion.spawn:<skinId>`（内置是 `builtin` 哨兵）。
                if (command.startsWith(MenuCommand.COMPANION_SPAWN_PREFIX)) {
                    val raw = command.removePrefix(MenuCommand.COMPANION_SPAWN_PREFIX)
                    val skinId = if (raw == MenuCommand.BUILTIN_SKIN) null else raw
                    val spawned = spawnCompanion(skinId)
                    // 到上限必须**明说**，不许"点了没反应"（lead 2026-11-28 要求）。
                    // 只靠 Toast 不够：后台服务弹的 Toast 在部分 ROM 上会被拦，
                    // 真机实测（GT2）`dumpsys window` 里连 Toast 窗口都看不到 ⇒ 再用**自家气泡**
                    // 说一遍（气泡是我们自己的 overlay 窗口，一定显示）；日志给排查用。
                    if (!spawned && companionCount() >= CompanionCodec.MAX_COMPANIONS) {
                        val msg = "最多 5 只桌宠"
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        petMap[0]?.let { showBubbleOnly(it, msg, 2500) }
                        Log.w(TAG, "spawn refused: companion cap reached (companions=${companionCount()})")
                    }
                } else if (command.startsWith(MenuCommand.ACTION_PLAY_PREFIX)) {
                    val clipId = command.removePrefix(MenuCommand.ACTION_PLAY_PREFIX)
                    // dsh236：把"点了没反应"变成"说一句人话"。原因写日志，文案给用户。
                    // C3：动作落在打开菜单的那一只身上（以前固定 play 在 petMap[0]）。
                    val result = menuAnchor()?.engine?.playClip(clipId) ?: PlayResult.UNKNOWN_CLIP
                    if (result != PlayResult.OK) Log.w(TAG, "menu action.play refused: ${result.name} $clipId")
                    reportPlayIssue(result)
                } else {
                    Log.w(TAG, "menu command not handled: $command")
                }
            }
        }
    }

    /** dsh271：菜单「生成子代理」列表的可选形象：内置第一，然后各已装形象（单一真源 = SkinStore）。 */
    private fun menuSkins(): List<Pair<String?, String>> {
        val entries = runCatching { SkinStore.state.value.entries }.getOrDefault(emptyList())
        return buildList {
            add(null to "内置形象")
            // dsh247：与母宠形象列表同一份过滤（shenshen 只在动作包页显示，不进分身列表）。
            entries.filterNot { it.id == com.bigfish.dshpet.MergedBuiltinCatalog.OFFICIAL_PACK_ID }
                .forEach { add(it.id to it.name) }
        }
    }

    private fun openActivityForPage(page: String) {
        // 唤起全屏界面时菜单必须立刻收摊（架构铁律③）。
        if (started) closeMenu()
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java)
                    // dsh167 / UB-34 的真因②（实测）：**只带 NEW_TASK 不够**。
                    // `MainActivity` 是 standard 启动模式，Activity 已存在时系统把这次启动
                    // 判成「delivered to currently running top-most instance」，**连 onNewIntent
                    // 都不调**（探针实测：无 SINGLE_TOP 时 0 条 onNewIntent 日志；
                    // 加上 SINGLE_TOP 后立刻出现 `onNewIntent page=phrase-pick`）。
                    // 少了这一位，「碎碎念 → 选择台词」永远落在首页，且没有任何报错。
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_PAGE, page),
            )
        }.onFailure { error ->
            Log.w(TAG, "open activity failed: ${error.javaClass.simpleName}")
        }
    }

    /**
     * 关菜单的**唯一实现**（点外面 / 返回键 / 点一项 / 服务主动关 / 解锁自动关 / 走远自动关）。
     *
     * [reason] 只进日志与 [exitMenuSession]，便于复盘"这次是谁关的"——
     * 锁屏开着菜单、解锁后被自动关掉这类事，日志里必须能一眼看出结论。
     */
    private fun closeMenu(reason: String = "menuClosed") {
        removeAuxiliary(actions)
        actions = null
        actionsPetId = -1
        menu?.close()
        unfreezeMenuPets(reason)
        // dsh110：`menu?.close()` 在已经是关闭态时会提前 return（内部 `if (!isOpen)` 分支），
        // `onClosed` 可能压根不触发，所以这里再兜一次触摸锁，与 unfreeze 内部的那次幂等。
        clearMenuTouchLock()
    }

    /**
     * **结束菜单会话**（dsh235 建立，单一 owner）。
     *
     * 2026-11-21 真机 bug（锁屏时菜单开着 → 解锁后宠物彻底不动、dump 却报 `pause none`）：
     * 菜单冻结原来由**两个地方各管一半**——`menuSession` 集合记录"哪些宠物被冻"、
     * `engine.menuHold` 才是真正的整帧闸门；而 `forceResumeAll()` 只清了集合、
     * 没调 `releaseMenuHold()` ⇒ 闸门永真。唯一的解除入口 `unfreezeMenuPets()` 又是
     * **遍历那个集合**的 ⇒ 集合一空就再也解不开了。
     *
     * ⇒ 现在所有"菜单结束"的路径都走这里，幂等：
     * - 关菜单（点外面 / 返回键 / 点一项 / 服务主动关 / **解锁自动关**）→ `unfreezeMenuPets()` 转调；
     * - 锁屏 → `freezeForLock()`；
     * - 解锁 → `forceResumeAll()`。
     *
     * ⚠️ **这里不许碰菜单窗口**：锁屏只解冻，菜单的存在状态由 CLOSE_MENU / 返回键 / 点外面 /
     * 解锁自动关（[closeMenu] 的唯一入口）管。锁屏时把菜单关掉，用户会以为"菜单自己消失了"。
     */
    /**
     * 菜单"本来是开的"吗（dsh237 审计用）。
     *
     * **两个独立证据**（缺一个会漏一整类情况）：
     * - [MenuHost.isOpen]：状态机说逻辑上开着 —— 窗口可能已经被系统摘掉；
     * - [MenuHost.isAttached]：窗口真挂在 WindowManager 里 —— 状态机可能已经错了。
     *
     * ⚠️ 别再用 `actionsPetId` 判 —— 那个字段是死的（永远 -1，从未被赋值），
     * 用它写诊断等于写了一条**永远不触发的假证据**。
     */
    private val menuWasOpen: Boolean
        get() = menu?.let { it.isOpen || it.isAttached } == true

    private fun exitMenuSession(reason: String) {
        // 审计行**无条件**打：挂在 `released > 0` 上时，任何"会话已被别的路径清过"
        // 的关闭都会静默 —— 2026-11-21 我就是因为这个门槛，误判成"广播没到导致菜单消失"。
        val wasOpen = menuWasOpen
        var released = 0
        // 判据只看**引擎自己的标志**，与集合是否为空无关（dsh235 的教训：
        // 集合可能被别的路径清空过，状态却还留着 —— 那样"兜底"就兜不住）。
        for (handle in petMap.values) {
            val engine = handle.engine
            if (engine.menuPose == null) continue
            engine.setMenuPose(null)
            if (!engine.edgePinned) engine.resumePhysics()
            released++
        }
        menuAnchorPetId = -1
        menuSession.clear()
        // dsh110（真机 Bug 2「关菜单后彻底植物人」）：触摸锁必须**无条件**放开，
        // 不能只依赖 menuSession 里恰好有哪些 id —— 上一版漏掉一个 id 就是永久吃触摸。
        clearMenuTouchLock()
        if (wasOpen || released > 0 || menuOpenedThisSession) {
            // ⚠️ 三条证据缺一不可：
            // 1. `wasOpen`  —— 正常路径（关菜单前窗口还挂着）；
            // 2. `released > 0` —— 自关路径（回调在 detach 之后，wasOpen 已是 false），
            //    由"这次真的收回了 N 个姿态"作证；
            // 3. `menuOpenedThisSession` —— 自关 + 姿态已被别的路径先收回（released == 0）
            //    的边界情况，由 `open()` 的返回值作证。
            menuClosePaths[reason] = (menuClosePaths[reason] ?: 0) + 1
            menuCloseReleased += released
        }
        // 只有窗口**真的摘掉**了才打汇总行：锁屏期间窗口还挂着（只是不可见），
        // 那几行只累积，等解锁/关菜单真正 detach 时一次性给出结论。
        if (menu?.isAttached != true && menuClosePaths.isNotEmpty()) {
            val paths = menuClosePaths.entries.joinToString(",") { (r, n) -> if (n > 1) "$r×$n" else r }
            Log.i(TAG, "menu closed: paths=[$paths] released total=$menuCloseReleased")
            menuClosePaths.clear()
            menuCloseReleased = 0
            menuOpenedThisSession = false
        }
    }

    /**
     * 解冻因菜单而挂起物理的宠物（旧名字，保留全部调用点）。
     *
     * 两条路都要走到：服务主动关菜单（[closeMenu]）和菜单自己关（遮罩点击/返回键，
     * 经 [MenuHost.onClosed] 回调）。幂等，调两次不会出问题。
     */
    private fun unfreezeMenuPets(reason: String = "menuClosed") {
        exitMenuSession(reason)
    }

    /**
     * 放开所有宠物窗口的「菜单期触摸锁」（dsh110）。
     *
     * 幂等、无副作用，可以在任何关闭路径上无脑调用：`closeMenu()`、`unfreezeMenuPets()`、
     * 以及每帧的自愈检查。宁可多清一次，也绝不允许任何一个窗口把 `menuOpen` 留成 true
     * —— 那在真机上就是「点不动、拖不动、也长按不出来，只能杀进程」。
     */
    private fun clearMenuTouchLock() {
        for (surface in surfaces.values) {
            surface.view?.menuOpen = false
        }
    }

    // ---- preferences and system -------------------------------------------

    /**
     * 把 `SettingsRepository` 的最新值应用到窗口/引擎/模块上。
     *
     * ## 代价与频率（dsh250）
     *
     * 每次调用都会 **读一遍 `actions.json`**（[reloadActionSettings]），因为动作配置与
     * `pet.json` 分开存、没有"哪个键变了"的信息。它不做重建 catalog、不重新解码素材、
     * 不重建窗口，所以这是**轻量但有明确磁盘 I/O** 的一跳。
     *
     * 滑块预览类高频调用已在 UI 侧节流到 **30Hz**（`ui/SliderPreview.kt` 的 `PreviewGate`）。
     * **若将来要提高预览频率，先优化这一次 `actions.json` 读**（缓存 mtime / 只在文件变化时读），
     * 不要直接把频率加上去。
     */
    /** 220：把全局手感设置下发到引擎/视图；调用点覆盖创建与 reload。 */
    private fun applyFeel(engine: PetEngine) {
        engine.playbackSpeed = settings.playbackSpeed.toDouble()
        engine.throwSpeedCap = settings.throwStrength.cap
    }

    private fun applyFeel(view: PetView) {
        view.squashEnabled = settings.clickSquashEnabled
        view.squashDurationMs = settings.clickSquashMs
        view.squashBounces = settings.clickSquashBounces
        view.squashStrength = settings.clickSquashStrength
        view.headPatEnabled = settings.headPatEnabled
    }

    private fun reloadOptions() {
        if (!started) return        // dsh112：改设置本身也是"有人在动"——不唤醒的话，静止挂起期间拖滑块看不到反应。
        idleSuspender.noteInteraction(idleNowMs())
        // dsh116：设置变化时顺带重读动作配置（动作配置与 pet.json 分开存）。
        reloadActionSettings()
        // dsh241：天气定时/开关改了 ⇒ 重排下一次（关掉总开关会在这里被取消）。
        scheduleWeatherNext()
        // 设置只有一个来源（架构铁律 5）：不再读盘，直接拿仓库里的当前值。
        val previous = settings
        settings = SettingsRepository.current()
        // 220：手感变化即时下发（Q 弹/甩出/播放速率），不重启宠物。
        for (handle in petMap.values) applyFeel(handle.engine)
        for (surface in surfaces.values) surface.view?.let { applyFeel(it) }
        // ★ 宪法第二部分第 2 条：`accelerationY = G × gravityMultiplier`，**改系数的瞬间**
        //   必须同步 `engine.vy = 0.0` 清空旧惯性。旧实现只换常量不管速度，于是拖动重力
        //   滑块时宠物会把上一档的速度带进来，视觉上「改完还在按旧重力飞一段」。
        if (previous.gravity != settings.gravity) {
            for (handle in petMap.values) handle.engine.clearInertia()
        }
        safe = safeBounds()
        // 灵动岛开关即时生效：不用重启桌宠，打开就出现、关掉就消失。
        val islandWanted = preferences.options().islandEnabled
        when {
            islandWanted && island == null ->
                mountIsland()
            !islandWanted && island != null -> {
                island?.detach()
                island = null
            }
            // 安全区可能刚因为旋转/分屏变了，位置要跟着重算。
            else -> island?.relayout(islandTop())
        }
        motherScale = scaleFor(settings.size)
        for (handle in petMap.values.toList()) {
            val rt = runtimeFor(handle.id, handle.skinId)
            resizeEngine(handle.engine, scaleOf(handle), rt.catalog.anchor)
        }
        resizeRices()
        // P4 阶段 E：出界比例/保护开关变化时**立即**重新落位已吸附的宠物。
        // 用户要求「滑块拖动时必须实时更新，不能非得等重新吸附才生效」。
        reapplyAttachForSnapped()
        // C8 边缘吸附总开关（用户需求，2026-11-21）：**关掉就是当场解吸 + 夹回屏幕内**。
        // 只处理"关掉"这一个方向：重新打开后，下一次拖到边缘会走既有的 `settleEdge` 路径重新吸附，
        // 不需要在这里做恢复（也不该在这里凭空造一次吸附）。
        //
        // 为什么必须夹回屏内：吸附状态下 `engine.x` 可以是负数或大于 `rightEdge`（半身探出），
        // 关掉开关后那个出界量不再有任何东西兜着 —— 宠物会停在墙外、看不见也点不到。
        // 这里先把 `edgeOverhang` 归零（否则 `clampX` 仍按旧出界量放行），再用引擎自己的
        // `placeAt` 把 x 夹到 `[0, rightEdge]`（复用既有夹取，不另造一套 clamp）。
        if (!settings.edgeSnapEnabled) {
            for ((petId, _) in snappedEdges.toMap()) {
                val surface = surfaces[petId] ?: continue
                // 岛里装着的宠物优先保岛：它的窗口是 GONE 的，这里动坐标会让它出不来了。
                if (petId == islandPetId) continue
                val engine = surface.handle.engine
                snappedEdges.remove(petId)
                snappedRatio.remove(petId)
                if (!engine.edgePinned) continue
                engine.edgeOverhang = 0.0
                engine.placeAt(engine.x.coerceIn(0.0, engine.rightEdge), engine.y)
                engine.edgePinned = false
                engine.resumePhysics()
            }
        }
        for (surface in surfaces.values.toList()) {
            surface.scale = scaleOf(surface.handle)
            surface.view?.configure(
                catalog.unionCrop,
                surface.scale,
                extraTopPad(catalog.unionCrop, catalog).toDouble(),
            )
        }
        registry?.apply()
        if (!settings.speech) {
            surfaces.values.toList().forEach { surface ->
                surface.dismissBubble?.let { handler.removeCallbacks(it) }
                surface.bubble?.visibility = View.INVISIBLE
            }
        }
        publishState()
        renderAll()
        // 200：把「要监视谁」灌进进程内快照，然后再合成最终态。
        //
        // 为什么必须在这里灌而不是让无障碍服务自己读设置：`onAccessibilityEvent` 是热路径，
        // 一次 `PetPreferences.options()` 就是一次 `pet.json` 解析 ⇒ 绝不能在回调里做。
        // 开关关掉时同步清空集合与"第三方在前台"状态：否则关掉开关后事件还在被消费、
        // 状态还停在 true，下次打开开关会出现一次凭空的隐藏。
        syncWatchedApps()
        // 196：开关拨完**当场**生效（用户此刻就在应用里，改完应该马上看到宠物消失/出现，
        // 不能等下次重启）。放在最后：此时 `settings` 已是新值，`surfaces` 也已按新尺寸
        // 重配过，藏/放都不会被后面的 render 覆盖（render 不改 visibility/flags）。
        // 200：第三方应用筛选/开关的变化也走这一条出口（同一个最终态）。
        applyInAppHidden()
    }

    /**
     * 200：无障碍没了就别再假装"第三方在前台"。
     *
     * 为什么还需要这一条（`onUnbind/onDestroy` 已经清过一次）：系统杀服务时那两个回调
     * 不一定来（GT8 上实测无障碍被系统关掉过，见 `DIAG_GT8无障碍被系统关闭.md`）。
     * 只靠回调 ⇒ 宠物可能永久藏在屏幕外，而用户侧看不到任何提示，只会以为"应用坏了"。
     *
     * 放在 0.5 秒节流的这一侧（不是每帧）：它读一个静态实例引用，代价可忽略，
     * 但也没必要每帧问一次。
     */
    private fun healWatchedIfA11yGone() {
        if (!PetRuntime.watchedForeground.get()) return
        if (IslandA11yService.instance != null) return
        PetRuntime.watchedForeground.set(false)
        Log.w(TAG, "watch-apps healed: a11y instance gone")
        applyInAppHidden()
    }

    /**
     * 200：把设置里的筛选集合同步给无障碍服务（进程内快照）。
     *
     * `watchApps` 关掉 ⇒ 集合清空 + `watchedForeground` 归零。两条都要做：
     * 只清集合会让状态停在 true（宠物继续藏着），只清状态会让事件继续被消费（白算）。
     */
    private fun syncWatchedApps() {
        val wanted = if (settings.watchApps) settings.watchedApps else emptySet()
        PetRuntime.watchedApps.set(wanted)
        if (wanted.isEmpty()) PetRuntime.watchedForeground.set(false)
    }

    /**
     * 悬浮窗可以摆到的整块屏幕（世界像素）＝**屏幕物理边缘**。
     *
     * **用户 2026-10-24 回炉（问题 1）**：边界不许再减状态栏/导航栏/刘海 Insets——减了之后
     * 桌宠永远拖不进最上面那条，横屏时左右两侧也各剩一道死区（真机表现就是「拖不到屏幕
     * 绝对左上角/右边缘」）。窗口本身带 [WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS]
     * 且 `setFitInsetsTypes(0)`，画到状态栏/导航栏下面完全没问题。
     * `currentWindowMetrics.bounds` 本身会跟着屏幕旋转变，所以横屏/反向横屏自动同样生效。
     *
     * 守门测试：`OverlayBoundsTest`（扫这个函数体，禁止再出现 systemBars/displayCutout/insets）。
     */
    private fun safeBounds(): Rect {
        // 用户 2026-10-25 问题 7（小窗/分屏坐标系错位）：`currentWindowMetrics` 在
        // 多窗口/分屏/小窗下会返回**被压缩后的** bounds，按它算 unionCrop 的基准，
        // 整只宠物就会偏到屏幕外。这里必须回到**整块物理显示区**：
        // 三个来源取面积最大的那个（任一来源在个别 ROM 上失常都能被另外两个兜住）。
        val current = Rect(windows.currentWindowMetrics.bounds)
        val maximum = Rect(windows.maximumWindowMetrics.bounds)
        // `Display.getRealMetrics` 给的是**物理显示区**，与多窗口无关；这是问题 7 的兜底来源。
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        runCatching { windows.defaultDisplay.getRealMetrics(metrics) }
        val real = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        return listOf(current, maximum, real)
            .filter { it.width() > 0 && it.height() > 0 }
            .maxByOrNull { it.width().toLong() * it.height().toLong() }
            ?: current
    }

    // 【2026-11-20 已删除 `statusBarsVisible()`】
    //
    // 它只回答"系统状态栏此刻是否可见"，唯一的消费者是「跟随状态栏」那一档
    // （状态栏隐藏就把岛整个 `detach()`）。那一档已整档删除，补挂的守卫也去掉了
    // （岛该在就得在，全屏应用里也在），于是它成了孤儿函数，一并删。
    //
    // ⚠️ 将来**真需要监听状态栏时，用户指定的位置是「超时淡出」那条分支**
    //    （原话：「我们只需要在超时淡出里补串代码就行了」），**不要复活
    //    `syncIslandWithStatusBar()` 里那套 detach/attach 联动**。
    //
    // 注意 `import android.view.WindowInsets` **不能跟着删**：`islandTop()` 与
    // `statusBarPx()` 仍在用 `WindowInsets.Type.statusBars()`（用 `getInsets`，不是 `isVisible`）。

    /**
     * 岛窗口的「层级 / 挂载」同步（每约 0.5 秒一次，insets 查询不算便宜，别放进每帧热路径）。
     *
     * 现在只做两件事：
     * 1. **无障碍开关变了就重建窗口**（窗口令牌是创建时定死的，改不了）；
     * 2. **岛没挂上就补挂**。
     *
     * ⚠️ **它曾经负责"跟随状态栏"**：状态栏被系统隐藏时把岛整个 `detach()`、回来再挂上
     * （用户 2026-10-25 的「驻留行为」第二档）。**该行为已于 2026-11-20 被用户整档删除**，
     * 原话：「跟随状态栏基本上可以删了……以后驻留行为就只有超时淡出了」。
     * ⇒ **看到这里时不要以为那个联动是被误删的、又加回去。**
     * 真需要监听状态栏时，用户指定的位置是**超时淡出那条分支**。
     */
    private fun syncIslandWithStatusBar() {
        if (!preferences.options().islandEnabled) return
        val host = island ?: return
        // 无障碍开关可能在应用运行中被打开/关闭（用户刚去系统设置里拨的）。
        // 窗口令牌是**创建时**定死的，改不了 —— 只能整个重建，否则岛会一直停在旧层级：
        // 刚开启时它还压在状态栏下面（看不见也点不到），刚关闭时它还悬在状态栏里（随时可能被收走）。
        // 放在这个 0.5 秒节流里做，不放进每帧热路径（重建窗口是跨进程操作）。
        //
        // ⚠️ **岛里装着宠物时不重建。** 重建 = 旧的 IslandHost 丢掉，新的那份 `islandPetId`
        // 是 -1，而宠物的窗口在 `enterIsland()` 里已经被设成 `View.GONE` ——
        // 直接重建会让宠物**凭空消失**（窗口还在、但不可见，且没有任何路径把它拉回来）。
        // 等它出来（`exitIsland()` 把 islandPetId 清成 -1）再换层级，只影响"什么时候嵌进去"，
        // 不影响正确性。
        //
        // ⚠️ **先立后破**：新窗口挂上了才拆旧的。这条路径最常见的触发场景恰恰是
        // "用户刚把无障碍关掉" —— 那时 2032 令牌可能已经失效、`addView` 会被拒；
        // 若按"先拆后挂"写，旧岛已拆、新岛没挂上 ⇒ **屏幕上什么都没有**，
        // 而 `island` 还指着一个没挂上的对象，后续所有 `island?.relayout()` 都在对着死对象操作。
        // 挂失败就原样留旧岛，下一次 0.5 秒节流再试。
        if (islandEmbedded != canEmbedIsland() && islandPetId < 0) {
            if (mountIsland()) {
                host.detach()
            } else {
                Log.w(TAG, "island swap skipped: attach failed, old island kept " +
                    "(embedded=$islandEmbedded, want=${canEmbedIsland()})")
            }
            return
        }
        // 2026-11-20：「跟随状态栏」这一档已整档删除（用户拍板，理由见 `progress_shell.md` §40），
        // 所以 `!visible` 不再触发任何 `detach()` —— **全屏应用里岛会留着，只按超时淡出。**
        // ⚠️ 别因为"看起来该联动"就把这段改回去：用户的原话是「真需要监听状态栏的话，
        //    我们只需要在**超时淡出**里补串代码就行了」，也就是**补的位置是超时淡出分支**，
        //    不是这里。
        //
        // 这里也**不再看状态栏是否可见**（②b，2026-11-20）：补挂的语义是"岛该在就得在"，
        // 而全屏应用里岛恰恰也该在。原来那个 `visible &&` 会让"全屏时岛因故没挂上"
        // 一直等到**退出全屏**才补挂 —— 用户看到的是"岛没了，退出去又回来了"，日志还正常。
        if (!host.isAttached) host.attach(islandTop())
    }

    /**
     * 岛窗口用哪份 `WindowManager`。
     *
     * **这不是等价替换。** 2026-11-20 三组对照实测（`dumpsys window windows`，
     * 同一段代码只改"用谁的 WindowManager 创建"）：
     *
     * | 创建者 | `mAttrs` 的 `ty=` | 实际窗口令牌 | z 序 | 结果 |
     * |---|---|---|---|---|
     * | [IslandA11yService] | `APPLICATION_OVERLAY`(2038) | **`type=2032`** | StatusBar 之上 | 盖住 + 能点 |
     * | 应用自身 | `APPLICATION_OVERLAY`(2038) | `type=2038` | StatusBar 之下 | 被压住 + 点不到 |
     *
     * 也就是说：**`LayoutParams.type` 写什么都不重要，窗口挂在哪个令牌上才重要**，
     * 而令牌由"创建它的 WindowManager 来自谁"决定。
     *
     * 无障碍没开时退回应用自己那份 —— 岛落在状态栏下沿之外，**位置/尺寸/点击行为
     * 与历史版本逐位一致**（契约在 `IslandGeometryTest` 里），只是嵌不进去。
     */
    private fun islandWindows(embedded: Boolean): WindowManager =
        if (embedded) IslandA11yService.instance?.a11yWindowManager ?: windows else windows

    /** 无障碍在，岛就能嵌进状态栏那条带子里；不在就只能贴在它下沿。 */
    private fun canEmbedIsland(): Boolean = IslandA11yService.instance != null

    /**
     * 创建一个接好 insets 监听的灵动岛。
     *
     * **三条创建路径（onCreate / 解锁补挂 / 设置开关）必须共用它** ——
     * 漏掉 `onInsetsChanged` 的那条会在「状态栏进出全屏」时把岛停在旧位置；
     * 漏掉 `islandWindows()` 的那条会建出一个压在状态栏下面的岛（**看不见还点不到**）。
     */
    /**
     * 造一个岛（**只造，不挂、不改任何状态**）。
     *
     * ⚠️ 这里刻意**还没有** `onInsetsChanged` —— 那是下一笔（"状态栏进出全屏时岛跟着挪"）。
     * 它要同时改 `IslandHost`（挂 `setOnApplyWindowInsetsListener`）和
     * `syncIslandWithStatusBar`（判可见性翻转），属于用户拍的四步里的第 4 步，
     * 不塞进"嵌入 + 无障碍入口"这个包。**补的时候别忘了四条接管路径共用 [mountIsland]。**
     */
    private fun newIsland(embedded: Boolean): IslandHost = IslandHost(
        context = this,
        windows = islandWindows(embedded),
        embeddedInStatusBar = embedded,
    )

    /**
     * 造 + 挂 + 记账，**四条接管路径（onCreate / 解锁补挂 / 设置开关 / 无障碍开关变化）都走这里**。
     *
     * @return 窗口是否真的挂上了。`false` 时 `island` 与 [islandEmbedded] **一个字都没动** ——
     *   调用方可以安全地把旧岛原样留着（"先立后破"的前提）。
     */
    private fun mountIsland(): Boolean {
        val embedded = canEmbedIsland()
        val host = newIsland(embedded)
        if (!host.attach(islandTop())) {
            Log.w(TAG, "island mount failed, nothing adopted (embedded=$embedded)")
            return false
        }
        island = host
        islandEmbedded = embedded
        // 内容层：PET 槽显示「形象名 · 运行中」。形象名不归 IslandHost 读（它只管画），
        // 由这里喂一次；`SkinStore` 没有激活的第三方形象时返回 null ⇒ 岛上退回应用名。
        host.setSkinName(activeSkinName())
        return true
    }

    /**
     * 当前激活的形象包名字；没有激活的第三方形象（用内置形象）时为 `null`。
     *
     * **每条返回 `null` 的路径都留了日志**（2026-11-20 审查方要求）：
     * 这个函数喂的是岛上 PET 文本，它一旦静默降级成应用名，**"为什么岛上显示的是
     * 肥鱼百变盒而不是我的形象"就永远查不出来** —— 三种成因（注册表没装好 / 没激活形象 /
     * 激活了但名字是空白）在 dump 里长得一模一样。
     *
     * 日志级别按"这算不算异常"分：**用内置形象是常态 ⇒ `Log.i`**（不制造噪音）；
     * 注册表缺失、名字空白才是 `Log.w`（这两种是"不该发生"）。
     * 一律 `warn` 会把常态也刷成警告，噪音一起会让真警告失效。
     */
    private fun activeSkinName(): String? {
        val registry = runCatching { SkinStore.peek() }.getOrNull()
        if (registry == null) {
            Log.w(TAG, "island PET text: skin store not installed -> fallback to app name")
            return null
        }
        val active = runCatching { registry.state.value.active }.getOrNull()
        if (active == null) {
            Log.i(TAG, "island PET text: no active third-party skin (built-in) -> app name")
            return null
        }
        val name = active.name.trim().takeIf { it.isNotEmpty() }
        if (name == null) {
            Log.w(TAG, "island PET text: active skin id=${active.id} has a blank name -> app name")
        }
        return name
    }

    /**
     * 状态栏那一条的下沿（世界像素）= 屏幕顶 + 状态栏高度。**不是岛自己的 y** ——
     * 岛挂多高由 `IslandHost.topOffset()` → `IslandGeometry.topOffset()` 决定，
     * 这里给的是"状态栏有多高"这个事实（嵌入态下岛根本不用它）。
     *
     * ---
     * 【2026-11-20 逐句对账，原文保留作历史 —— 不要删，也不要当成当前结论】
     *
     * 原文：`TYPE_APPLICATION_OVERLAY` 的 z-order 永远低于 StatusBar / NotificationShade
     *      （dumpsys 里 #5 #6 在一切应用窗口之上），所以把岛放在 top=0 会被通知栏整个盖住、
     *      点也点不到。这里显式让出状态栏。
     *
     * 三组对照实测（同尺寸/同 flags/同 `LayoutParams.type=2038`，只变"用谁的 WindowManager 创建"）：
     *
     * | 分句 | 判定 | 证据 |
     * |---|---|---|
     * | 「z-order 低于 StatusBar」 | **对** | 应用自身创建时 `Window #9`，StatusBar 在 `#6`（列表顺序即 z 序）|
     * | 「**被通知栏整个盖住**」 | **不准确** | 状态栏背景本身是 `TRANSLUCENT`，色带**透过它仍然看得见**；但状态栏的文字/图标画在它之上 —— 像素取证：色带上出现「白字压绿底」的混合色 `(142,166,142)`（左 `x=191..215`、右 `x=864..999`）|
     * | 「点也点不到」 | **对** | 那条区域内的触摸被 SystemUI 吃掉（用户原话「在状态栏下面且点不到」）|
     * | 由此推出「所以嵌入这条路不通」 | **错** | 换 **无障碍服务的 `WindowManager`** 创建，令牌变 `type=2032`、排到 `Window #0`，**盖得住也点得到**（v113 真机验证）|
     *
     * ⇒ **错的不是"被遮挡"这个描述，而是"因此无解"这个推论** ——
     * 决定层级的是**窗口令牌类型**，令牌类型由**谁创建**决定，而 `LayoutParams.type` 写什么都一样。
     * 当年把它当成"权限不够"，于是放弃了嵌入方案，绕了很久。
     */
    private fun islandTop(): Int {
        // ⚠️ 必须用 `getInsetsIgnoringVisibility`，**不是 `getInsets`**（2026-11-20 修正）。
        //
        // `getInsets` 返回的是**当前可见**的 insets：全屏应用（沉浸/游戏）把状态栏藏起来时
        // 它变成 0，于是这里的返回值从 96 掉到 0，岛会被算到 `y=0`（屏幕最顶）。
        // 删掉「跟随状态栏」之前这条路走不到（全屏时根本不补挂）；删掉之后补挂不再看状态栏
        // **是否可见**，于是在全屏里补挂就会用 0 算出错误位置，而且离开全屏后没有任何路径
        // 会把它摆回来（`relayout` 只在设置变化/旋转时调）—— 表现为「岛压在状态栏上」。
        //
        // `getInsetsIgnoringVisibility` 拿到的是「状态栏**本该**有多高」，与可见性无关，
        // 所以岛的位置在进出全屏时保持一致。嵌入态下这个值根本用不上（`topOffset`
        // 对 `embedded=true` 直接返回 0），改了不影响。
        val inset = windows.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        return safe.top + inset
    }

    /**
     * 状态栏高度（世界像素）。顶部活动区限制与灵动岛定位共用这一处测量。
     *
     * ⚠️ 这里**故意保留 `getInsets`（可见性敏感）**，与 [islandTop] 不同：
     * 它喂的是 `engine.setTopLimit(...)`，含义是"宠物能不能飞到最顶上"。
     * 全屏应用里状态栏没了，宠物**应该**能占到那条区域 —— 换成 ignoringVisibility
     * 会把宠物永久挡在 y=96 以下，那是个可见的行为退化。
     */
    private fun statusBarPx(): Double = windows.currentWindowMetrics.windowInsets
        .getInsets(WindowInsets.Type.statusBars()).top.toDouble()

    private fun notification(): Notification {
        fun pending(action: String) = PendingIntent.getService(this, action.hashCode(),
            Intent(this, PetOverlayService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(if (userPaused) R.string.paused else R.string.running))
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(if (userPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
                getString(if (userPaused) R.string.resume else R.string.pause), pending(if (userPaused) RESUME else PAUSE))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.stop), pending(STOP))
            .build()
    }

    private fun updateNotification() = getSystemService(NotificationManager::class.java).notify(1, notification())

    private fun fail(message: Int) {
        PetRuntime.state.value = RuntimeState(error = getString(message))
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        stopSelf()
    }

    private fun removeAuxiliary(view: View?) {
        if (view == null) return
        // 红线「严禁空 catch」：删除辅助窗口失败**必须留痕**。
        // 最常见的失败是"窗口已被系统摘掉"（锁屏/ROM 回收），不是 bug；
        // 但真出现鬼影时，这行日志是唯一能区分"没删"与"删了但没生效"的证据。
        try {
            windows.removeViewImmediate(view)
        } catch (e: RuntimeException) {
            Log.w(TAG, "removeAuxiliary failed: 窗口可能已被系统摘掉", e)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // ★ 宪法第二部分第 1 条「旋转竞态」的四步（2026-11-07 补齐，此前只做了重算安全区）：
        //   ① 暂停物理一帧：清空累加器，本帧一步都不积分（旧实现会让宠物带着旧坐标系的
        //      vy 继续冲，横竖屏切换瞬间「飞出屏幕」正是这么来的）；
        //   ② 清零 vx/vy：新旧世界的速度尺度不同（世界宽高整体换了），沿用等于换了单位；
        //   ③ 强制刷新 LayoutParams：在下面 renderAll(force = true) 里一次提交；
        //   ④ 全局 clampToSafeBounds()：新安全区下重新夹一遍，保证没有宠物落在屏幕外。
        physicsClock.reset()
        for (handle in petMap.values) handle.engine.clearInertia()
        if (started) { reloadOptions(); rememberPositions() }
        // 灵动岛是独立窗口：横竖屏换了安全区，竖向偏移必须跟着重算，
        // 否则会压在状态栏下面或者悬在半空（用户要求「横竖屏位置重算」）。
        safe = safeBounds()
        island?.relayout(islandTop())
        // 贴墙宠物也要按新屏幕重算锚点（用户要求「旋转防凸起」）。
        reanchorSnappedPets()
        // ④ 全局钳制 + ③ 强制重排：先按新外壳把每只宠物夹回安全区，再强制提交一次窗口。
        for (surface in surfaces.values.toList()) clampToSafeBounds(surface)
        renderAll(force = true)
    }

    /**
     * 横竖屏旋转 / 分屏后，把贴墙的宠物放回新屏幕的对应位置（防凸起）。
     *
     * 不沿用旧像素：旧 x=-20 在竖屏贴墙，转到横屏后 rightEdge 变了，
     * 同样的 -20 可能变成"半个身子悬在屏幕外"。这里按吸附时记录的沿边比例重算。
     */
    private fun reanchorSnappedPets() {
        if (!PhysicsFlags.edgeAttachV2) return
        for ((petId, edge) in snappedEdges.toMap()) {
            if (edge == EdgeSnap.Edge.TOP) continue
            val surface = surfaces[petId] ?: continue
            val engine = surface.handle.engine
            val ratio = snappedRatio[petId] ?: 0.5f
            val overhang = EdgeAttachController.overhangPercent(
                geometry = PetGeometrySource.current(),
                bodyWidthEngine = engine.bodyWidth.toFloat(),
                percent = settings.edgeOutsetPercent,
                guard = if (settings.headGuardEnabled) {
                    EdgeAttachController.Guard.HEAD_GUARD
                } else {
                    EdgeAttachController.Guard.SLIDER_ONLY
                },
            )
            // 同 settleEdge：同步夹取范围，否则旋转后的大出界量会被旧值夹回屏内
            engine.edgeOverhang = overhang.toDouble()
            val dir = if (edge == EdgeSnap.Edge.LEFT) EdgeAttachController.Edge.LEFT
                      else EdgeAttachController.Edge.RIGHT
            val (nx, ny) = EdgeAttachController.reanchor(
                edge = dir,
                ratioAlongEdge = ratio,
                screenWidth = safe.width().toFloat(),
                screenHeight = safe.height().toFloat(),
                bodyWidth = engine.bodyWidth.toFloat(),
                bodyHeight = engine.bodyHeight.toFloat(),
                overhang = overhang,
            )
            // reanchor 返回 Float，引擎坐标是 Double —— 必须显式转换
            // 先 settleAtWall：清动量 + 回待机 + 把 x 落到新锚点
            // （它内部是 placeAt(bodyX, y)，只动 x，不动 y）
            engine.settleAtWall(nx.toDouble())
            // 再补 y：`y` 是 private，只能经 placeAt 写。
            // placeAt 内部会 clampX/clampY 到安全区，比手写 coerceIn 更稳
            // （不会因 topLimit > worldBottom 抛 IllegalArgumentException）。
            engine.placeAt(nx.toDouble(), ny.toDouble())
        }
    }

    override fun onDestroy() {
        stopping = true
        // 199：先注销插件桥。之后插件再调那五个通道拿到的是 `Unavailable`，
        // 而不是"看起来还行、实际丢进一个已经销毁的服务里"。
        PluginBridge.uninstall(pluginBridge)
        island?.detach()
        island = null
        if (started) rememberPositions()
        started = false
        Choreographer.getInstance().removeFrameCallback(this)
        handler.removeCallbacksAndMessages(null)
        voicePlayer?.close()
        voicePlayer = null
        settingsScope.cancel()
        if (registered) {
            unregisterReceiver(screenReceiver)
            getSystemService(AppOpsManager::class.java).stopWatchingMode(permissionListener)
        }
        // dsh241：亮屏补偿接收器（注册时包了 runCatching，注销也包一层）。
        runCatching { unregisterReceiver(weatherScreenOn) }
        registry?.shutdown()
        registry = null
        ensureTilt(false)
        // 菜单窗口必须在服务销毁前摘掉，否则残留一个吃触摸的透明窗口（dsh203 起只有卡片窗）。
        //
        // dsh237：**走 closeMenu("destroy") 而不是直接 `menu?.close()`** ——
        // 这是"关闭路径收口"的一部分：除了 MenuHost 自己关（点外面/返回键/点项）与
        // 这个销毁点，其它所有来源都从 [closeMenu] 进；这里入漏斗后，
        // 任何一次关闭都会留下同一条 `menu closed: reason=...` 审计行。
        closeMenu("destroy")
        menu = null
        // 图片层必须在窗口全部移除前摘掉并释放 Coil 的引用，否则残留一层永远在的 ImageView。
        imageRunner?.clearAll()
        imageRunner = null
        imageHost?.release()
        imageHost = null
        removeWindows()
        PetRuntime.state.value = RuntimeState(error = PetRuntime.state.value.error)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun dump(fd: FileDescriptor, writer: PrintWriter, args: Array<out String>) {
        // 观测值必须现场算：宠物静止时 renderAll() 不跑，依赖它更新会读到过期状态
        // （真机抓到过：菜单已开 menuSession=1，但 petState 仍是 idle）。
        updatePetStateShadow()
        val active = loader
        // C5：`resetting` = 正处在"拆除→重建"之间（1 时 `running` 必然是 0，别当成崩溃）。
        writer.println("running=$started resetting=$resetting paused=$userPaused interactive=${interactive()}")
        // 196 取证：应用内隐藏的三个量必须能一眼看到 —— 只写"隐藏了"不够，
        // 因为最终态是两个输入合成的（开关关掉时人在前台也不该藏）。
        writer.println("inAppHide=$inAppHidden hideInApp=${settings.hideInApp} " +
            "foreground=${PetRuntime.appForeground.get()}")
        // 200 取证：四项分开写，验收时才分得清"哪一路没接上"。
        // `watchApps`=开关、`watchedForeground`=第三方在前台、`watchedN`=筛了几个、
        // `a11y`=无障碍实例是否在（0 时前两项必然不产生隐藏）。
        writer.println("watchApps=${settings.watchApps} " +
            "watchedForeground=${PetRuntime.watchedForeground.get()} " +
            "watchedN=${settings.watchedApps.size} " +
            "a11y=${if (IslandA11yService.instance != null) 1 else 0} " +
            "watchedSnapshot=${PetRuntime.watchedApps.get().size}")
        // 198 取证：`mute` = 闸门此刻是关着的吗（1/0）；`muted` = 累计拦掉几条台词。
        // 两个都要：只有 mute 看不出"有没有真的拦到"，只有 muted 看不出当下状态。
        writer.println("mute=${if (petSpeechAllowed()) 0 else 1} muted=$speechMuted")
        writer.println("pets=${petMap.size} windows=${PetRuntime.windowCount.get()} draws=${PetRuntime.draws.get()} " +
            "skinIds=" + petMap.values.joinToString(",") { "${it.id}:${it.skinId ?: "builtin"}" })
        // 物理边界（世界像素的屏幕原点 + 尺寸）：真机验收要拿它把「引擎坐标」换成「屏幕坐标」，
        // 也是问题 1（边界死区）的直接证据——safe 必须等于整块屏幕，不许被 insets 缩进去。
        writer.println("safe=${safe.left},${safe.top},${safe.width()}x${safe.height()}")
        writer.println("windowOps=${PetRuntime.windowOps.get()} bubbles=${PetRuntime.bubbles.get()} " +
            "stale=${PetRuntime.staleFrames.get()} audio=${PetRuntime.audioPlays.get()}")
        // 拖拽跟手性打点（用户 2026-10-25）：系统排队 / 代码耗时 / 死区 / 视觉落后，四类分开。
        writer.println(TouchTrace.summary())
        // 阶段2 菜单取证：状态 / 层级 / 行数 / 尺寸上限 / 实测卡片尺寸 / 是否溢出（该滚了）。
        writer.println(menu?.debugSummary() ?: "menu=absent")
        writer.println("decoded=${decodedTotal + (active?.decoded?.get() ?: 0)} " +
            "reused=${reusedTotal + (active?.reused?.get() ?: 0)} " +
            "hits=${hitsTotal + (active?.cacheHits?.get() ?: 0)} " +
            "misses=${missesTotal + (active?.cacheMisses?.get() ?: 0)} " +
            "cached=${active?.cachedFrames() ?: 0} cacheKB=${(active?.cachedBytes() ?: 0) / 1024}")
        writer.println("modules=${registry?.activeIds() ?: emptySet()} " +
            "ticks=${registry?.ticksDispatched ?: 0} frames=${registry?.framesDispatched ?: 0} " +
            "customPhrases=${settings.phrases.size}")
        writer.println("moduleInfo=${registry?.diagnostics()}")
        writer.println("skin=${activeSkinId ?: "builtin"} swaps=$swapCount last=$lastSwap " +
            "voice=$lastVoice voiceStatus=$lastVoiceStatus " +
            "scale=$motherScale src=${frameSource?.label ?: "none"} " +
            "crop=${catalog.unionCrop.let {
                "${it.width.toInt()}x${it.height.toInt()}@${it.left.toInt()},${it.top.toInt()}"
            }} body=${catalog.body.let { "${it.width.toInt()}x${it.height.toInt()}" }} " +
            "anchor=${catalog.anchor.let { "${it.width.toInt()}x${it.height.toInt()}@${it.left.toInt()},${it.top.toInt()}" }} " +
            "canvas=${catalog.canvasWidth}x${catalog.canvasHeight} clips=${catalog.clips.size} " +
            // dsh230：**`clips` 与 `pubClips` 不是一回事，别把两个数当重复字段合并掉。**
            //
            // · `clips`     = 服务**内部**的 `catalog.clips`（当前形象手里的动作数）；
            // · `pubClips`  = **已发布给 UI** 的条数（`PetRuntime.actionClips.size`，
            //                 互动池「全部动作/全部喂食」读的就是它）。
            //
            // 两者只由 `publishActionClips()` 相连：它没跑过（`startPet` 在 publish 前
            // 就 `fail()` 早退、或换形象路径没走到），就会出现
            // **`clips=12` 而 `pubClips=0`** —— 那时界面上是「当前形象没有可用的动作」。
            // 没有这个字段，只有 `clips=12` 一行可看，会得出"有动作啊"的相反结论
            // （2026-11-21 排查真实踩过）。**`clips != pubClips` 等价于"publish 没跑"。**
            "pubClips=${PetRuntime.actionClips.value.size} " +
            // 218：把 UI 池的过滤结果也打进 dump，排查“clips 有、全部动作却空”。
            "pubAction=${PetRuntime.actionPool.value.size} " +
            "pubFood=${PetRuntime.actionFeeding.value.size} " +
            "pubActs=${PetRuntime.actionActs.value.size} " +
            "pubSynthetic=${PetRuntime.actionClips.value.count { it.synthetic }} " +
            // C4（`dsh292`）：**运行包登记表的对账字段**。验收"loader 到底释放了没有"就看这三个：
            // `runtimes=` = 已建 loader 的形象数（上限 5）、`inUse=` = 在场的都是谁、
            // `budgetMB=` = 这些 loader 一共占了 24MB × N 的帧预算。
            // 没有它们，只能靠"切走之后卡不卡"这种主观判断，而释放失败是**无声**的。
            "runtimes=${runtimes.skinCount()}/${SkinRuntimeRegistry.MAX_SKINS} " +
            "inUse=${runtimes.inUse()} budgetMB=${runtimes.budgetBytes() / (1024 * 1024)}")
        // P2.5 批 1 取证：每个图片事件的**真实**张数。选完文件夹后 n 必须 > 0，
        // 否则只可能是两种原因：枚举没生效（权限/SAF 查询失败），或目录里真的没有图片。
        // src 说明这一项吃的哪层目录：own=自己配的 / global=回退全局库 / none=都没有。
        writer.println(island?.debugSummary() ?: "island=off")
        // P4 取证（用户 2026-10-25 七问）：吸附边、阈值、顶部活动区、岛里关着谁、菜单冻着谁、
        // 开机自启结论。真机排查这六个数比翻 logcat 快得多。
        writer.println("edge=" + petMap.values.joinToString(" ") { handle ->
            "${handle.id}:${snappedEdges[handle.id] ?: EdgeSnap.Edge.NONE}"
        } + " threshold=${"%.1f".format(edgeThresholdPx)}" +
            " topBound=${safe.top + (if (settings.limitTopArea) statusBarPx() else 0.0)}" +
            " topLimit=${settings.limitTopArea}" +
            " islandPet=$islandPetId menuSession=${menuSession.size}" +
            " ramble=${PoolRepository.pool.value.ramble.auto} voiceOn=${PoolRepository.pool.value.ramble.voice}" +
            " clickOn=${PoolRepository.pool.value.phrasesOf(PhraseState.CLICK).enabled}" +
            " voice=${voicePlayer?.lastPath ?: "none"}" +
            " voiceKey=${PetRuntime.lastPhraseKey.get() ?: "none"}" +
            " import=${PetRuntime.lastImport.get()}" +
            " petState=${PetRuntime.petState.get()} stateOk=${PetRuntime.petStateOk.get()}" +
            " edgeCtl=${PhysicsFlags.modeLabel()} headGuard=${settings.headGuardEnabled}" +
            " overhangRatio=${settings.overhangRatio}" +
            " health=${healthLabel} remounts=${remountCount}" +
            " healL1=${healL1} healL2=${healL2} healL3=${healL3}" +
            " insetsCb=${PetRuntime.regionCallbacks.get()} ghosts=${attachments.ghosts()}" +
            " power=${ScreenPowerPolicy.label(powerState)} resume=${lastResumeNote} " +
            "gesture=${lastGestureNote} menuSessionCount=${menuSession.size}" +
            " boot=${PetRuntime.bootNote.get()}")
        writer.println("img=" + ImageEvent.settingsOrder.joinToString(" ") { ev ->
            val pool = PoolRepository.pool.value
            val cfg = pool.imagesOf(ev)
            val src = when {
                !cfg.folderUri.isNullOrBlank() -> "own"
                PoolRules.usesGlobal(pool, ev) -> "global"
                else -> "none"
            }
            "${ev.name.lowercase()}:${if (cfg.enabled) "on" else "off"}," +
                "src=$src,n=${cfg.fileCount},ign=${cfg.ignored.size}," +
                "files=${cfg.files.size},local=${cfg.local.size}," +
                "anim=${cfg.local.count { it.animated }},idx=${cfg.index}"
        })
        // P2.5 批 2 验收字段：触发次数、跳过次数、当前挂了几层图片窗口。
        writer.println(imageRunner?.debugSummary() ?: "imgRun=-")
        // 探针（临时）：反射挂载结果 + 回调次数。
        writer.println("regionProbe=${PetRuntime.regionProbe.get()} " +
            "regionCallbacks=${PetRuntime.regionCallbacks.get()}")
        // 固定外壳：验收时看它**是否全程恒定**（只该随 scale 变，绝不随 clip 变）。
        writer.println("shell=${shellCache?.let { "${it.width}x${it.height}" } ?: "-"} " +
            "shellScale=$shellCacheScale")
        // FR-03：`gravity=` 是**模式**，`tilt=` 是传感器原始读数，`dir=` 才是真正进物理的方向 ——
        // 验收三项时必须看 `dir=`（TILT 下应与 tilt 相同；DOWN/OFF 下与传感器读数无关）。
        val (dumpDirX, dumpDirY) = dirOf(settings.gravityMode, tiltX, tiltY)
        writer.println("rice=${rices.size} riceWindows=${riceWindows.size} " +
            "tilt=${"%.2f".format(tiltX)},${"%.2f".format(tiltY)} " +
            "gravity=${settings.gravityMode.key} " +
            "dir=${"%.2f".format(dumpDirX)},${"%.2f".format(dumpDirY)} " +
            "tiltSensor=${tiltSensor != null} screen=${activeRotation}")
        // 头一碗的现场：从 adb 就能看出「在掉 / 已停稳 / 被吃了多少」。
        rices.values.firstOrNull()?.let {
            writer.println("bowl0 id=${it.id} x=${"%.2f".format(it.x)} y=${"%.2f".format(it.y)} " +
                "vx=${"%.2f".format(it.vx)} vy=${"%.2f".format(it.vy)} settled=${it.settled} " +
                "dragging=${it.dragging} left=${"%.2f".format(it.remaining)}")
        }
        if (started) petMap[0]?.let {
            writer.println("mode=${it.engine.mode} speed=${it.engine.playbackSpeed} " +
            "x=${it.engine.x} y=${it.engine.y} clip=${it.engine.clip.id}")
        }
        // 每只宠物在**世界坐标**里的身体矩形与脚底线：本体与分身的世界必须同一条
        // 脚底线（feet），白饭也落在同一条线上——多窗口错位的现场证据。
        if (started) for (handle in petMap.values) {
            val engine = handle.engine
            val world = worldBody(handle)
            writer.println("pet id=${handle.id} mode=${engine.mode} " +
                "ratio=${"%.2f".format(scaleRatio(handle))} " +
                // 重力取证（用户 2026-11-01 要求「把 scale、gravity 实际计算值打印出来」）：
                // `scale` 是渲染尺、`mul` 是反算系数、`g` 是引擎里**真实生效**的重力（源像素/秒²）。
                // 三个数换算回屏幕口径后应当恒等于 `g*mul*scale` ≈ 内置那组值。
                "scale=${"%.4f".format(scaleOf(handle))} " +
                    "skin=${keyOf(handle.skinId)} runtime=${if (runtimes.peek(handle.skinId) != null) "hit" else "mother"} " +
                "mul=${"%.3f".format(engine.gravityMul)} " +
                "g=${"%.0f".format(RicePhysics.GRAVITY * engine.gravityMul)} " +
                "gVis=${"%.0f".format(RicePhysics.GRAVITY * engine.gravityMul * scaleOf(handle))} " +
                // 抛掷软上限（源像素/秒）：4800×mul。用户 2026-11-01 明确「不允许有写死的速度上限」，
                // 这行就是它随形象缩放的证据（内置 4800，包在 10000+）。
                "cap=${"%.0f".format(4800.0 * engine.gravityMul)} " +
                // 固定步长取证（宪法）：每帧步数、插值余量与丢弃时间。
                // 固定步长取证（宪法）：每帧步数、插值余量与丢弃时间。
                   // dsh113：挂起时**不打印** steps/alpha 残值（它们停在挂起前那一帧，
                   // 会被误读成"还在跑"），统一换成 idle=suspended:<原因>。
                   (if (idleSuspender.suspended) "clock=frozen idle=${idleSuspender.label()} "
                    else physicsClock.describe() + " idle=none ") +
                // dsh116 动作配置取证：配置套数 / 闲置槽位选中的动作数 / 最近一次预览结果。
                "act=${actionSettings.configs.size}/${actionSettings.activeClips(ActionConfig.KIND_IDLE).size}" +
                " drawn=${surfaces[handle.id]?.view?.drawnFrames ?: 0}" +
                " skipNoFrame=${surfaces[handle.id]?.view?.skippedNoFrame ?: 0}" +
                " fidx=${engine.frameIndex}" +
                " preview=$lastPreview " +
                // dsh126 进度球取证：球是 NOT_TOUCHABLE 覆盖窗，uiautomator dump 看不到，
                // 只能靠这个字段确认"现在挂着什么文案"。
                // 空格必须换成 `_`：dumpsys 行是按空白切字段的，带空格的文案会被截断
                // （dsh126 首次取证就踩到：`语音已生成 2/2` 只剩 `语音已生成`）。
                "ttsball=${ttsBallNote.ifBlank { "none" }.replace(' ', '_')} " +
                "x=${"%.2f".format(engine.x)} y=${"%.2f".format(engine.y)} " +
                "world=${"%.2f".format(world.left)},${"%.2f".format(world.top)} " +
                "${"%.2f".format(world.width)}x${"%.2f".format(world.height)} " +
                "feet=${"%.2f".format(world.bottom)} " +
                // 速度也打出来：验证「角落里卡死」时只看坐标不够，要看 vx/vy 有没有被磨成 0。
                "v=${"%.0f".format(engine.vx)},${"%.0f".format(engine.vy)} " +
                "floor=${"%.0f".format(engine.floorY)}/${"%.0f".format(engine.worldBottom)} " +
                // 需求 1/2：护头姿势也能从 adb 看（本 agent 看不了图）。
                // rot 已按用户红牌固定直立，所以这里只报朝向和护头。
                "rot=${"%.1f".format(surfaces[handle.id]?.view?.rotationDegrees ?: 0.0)} " +
                "face=${if (engine.facingRight) "right" else "left"} " +
                "curl=${"%.2f".format(surfaces[handle.id]?.view?.curl ?: 0.0)} " +
                "guard=${engine.guarding} airborne=${engine.airborne} " +
                "dizzy=${"%.2f".format(engine.dizzy)} " +
                // Bug-01/Bug-04 的现场证据：进食挂起物理、生气叠加态与收尾原因。
                "hold=${"%.2f".format(engine.angerLeft)} suspended=${engine.physicsSuspended} " +
                "pause=${pauseReasonOf(handle)} paused=${engine.paused} " +
                // dsh237：菜单姿态覆盖是否生效（替代了 dsh235 的 `menuHold`）。
                // 菜单不再冻结，所以这里看的是"有没有套着悬空反馈姿态"。
                "menuPose=${engine.menuPose != null} " +
                // 菜单窗口真的摘掉了吗（审计，dsh237）：`isAttached=false` 才算干净退场。
                // 采集点：亮屏后菜单消失那一刻，期望 0。
                "menuWindow=${if (menu?.isAttached == true) 1 else 0} " +
                "pinned=${engine.edgePinned} sim=${engine.simTicks} " +
                "tilt=${"%.2f".format(engine.tiltX)}/${"%.2f".format(engine.tiltY)} " +
                "end=${engine.lastEnd} " +
                "sway=${"%.1f".format(surfaces[handle.id]?.swayNow ?: 0.0)}/" +
                "${"%.1f".format(surfaces[handle.id]?.swayPeak ?: 0.0)} " +
                "win=" + surfaces[handle.id]?.let {
                    "${it.winX},${it.winY},${it.winW}x${it.winH}"
                }?.plus(" ") +
                // 渲染漂移（回炉问题 2 取证）：drift=当前错位，peak=本轮峰值。
                // 进食时物理坐标是死的，但窗口摆放落后于绘制就会在屏幕上「跳一下」。
                "drift=" + surfaces[handle.id]?.let {
                    "${it.driftX},${it.driftY}/${it.driftPeakX},${it.driftPeakY}"
                }?.plus(" ") + "clip=${engine.clip.id} " +
                // 触摸区内缩量（左,上,右,下，窗口本地坐标）：验收时对账「缩到哪了」。
                "insets=" + (surfaces[handle.id]?.view?.describeTouchInsets() ?: "-") +
                // View 的**实际**尺寸 = 画布大小，必须等于 shell（窗口矩形）。
                // 小于 shell 就说明窗口没跟上外壳：canvas 会裁掉精灵，
                // 而 contentInsets 仍按 shell 算 → 触摸区被推到窗口外，整窗点不到。
                " view=" + (surfaces[handle.id]?.view?.let { "${it.width}x${it.height}" } ?: "-"))
        }
        writer.println("phrase=${PetRuntime.lastPhrase.get()}")
        // 气泡 View 的真实可见性（0=VISIBLE 4=INVISIBLE 8=GONE）。
        // 与 `phrase` 配合才能证明「图片顶掉气泡」真的发生：图片 vis=0 且 bubbleVis=4。
        writer.println("bubbleVis=${surfaces[0]?.bubble?.visibility}")
        writer.println("gesture=${surfaces[0]?.view?.lastGesture}")
        // 精灵实际覆盖的矩形（视图坐标）：真机验收用它算「点在精灵身上」/「点在透明区」的屏幕点，
        // 不然只能靠猜窗口里哪一块是鱼。
        surfaces[0]?.view?.hitBounds()?.let {
            writer.println("hit=${"%.0f".format(it.left)},${"%.0f".format(it.top)}," +
                "${"%.0f".format(it.right)},${"%.0f".format(it.bottom)}")
        }
    }

    /**
     * dsh241：排下一次天气定时。**只在服务跑着时生效**（服务停 = 天气功能不运作）。
     *
     * 计时：间隔/每天一次从 `lastFireAt` 起算（`WeatherStateStore`，播报成功才写）；
     * 定点模式走墙钟 + 3 小时补偿窗口（见 `WeatherSchedule`）。唤醒不堆叠：每次只算"下一次"。
     */
    private fun scheduleWeatherNext() {
        handler.removeCallbacks(weatherScheduleRunnable)
        val o = preferences.options()
        if (!o.weatherEnabled) return
        val now = System.currentTimeMillis()
        val state = com.bigfish.dshpet.weather.WeatherStateStore.load(filesDir)
        val next = com.bigfish.dshpet.weather.WeatherSchedule.nextFireAt(
            o.weatherScheduleMode,
            o.weatherScheduleHours,
            o.weatherScheduleAt,
            state.lastFireAt,
            now,
        ) ?: return
        val delay = (next - now).coerceIn(1_000L, 24L * 60L * 60_000L)
        handler.postDelayed(weatherScheduleRunnable, delay)
    }

    private fun fireWeatherSchedule() {
        queryWeatherNow(active = false)
        scheduleWeatherNext()
    }

    /**
     * dsh241：统一管线的服务侧入口（菜单点击 / 定时 / 亮屏补偿都走这里）。
     *
     * 取数顺序与天气页一致：**系统天气优先，读不到才联网**（不额外加请求路径）。
     * 拿到结果交给 `WeatherPipeline`（选词 + 节流 + 发起播报）。
     */
    /**
     * dsh246：天气数据源路由（定时/菜单共用）。
     *
     * - `weatherOnlineFirst=true`（默认）⇒ 联网优先；失败**按失败台词播**（不静默回退系统）；
     * - `false` ⇒ 本地路线：只读系统天气；读不到**不播失败**（手机没给数据，不是失败）。
     * 日志统一 `WeatherQuery`，真机一眼看走到哪一步。
     */
    private fun queryWeatherNow(active: Boolean) {
        val o = preferences.options()
        if (!o.weatherEnabled) return
        // dsh249：主动路径冷却 ⇒ 用气泡说还要等多久（GT2 上后台 Toast 看不见，不许静默）。
        if (active) {
            val wait = com.bigfish.dshpet.weather.WeatherSpeechPolicy.activeCooldownRemainingMs(
                System.currentTimeMillis(),
            )
            if (wait > 0L) {
                val mother = petMap[0]
                if (mother != null) {
                    showBubbleOnly(
                        mother,
                        getString(R.string.weather_cooldown_bubble, ((wait + 999) / 1000).toInt()),
                        2_500,
                    )
                }
                return
            }
        }
        settingsScope.launch {
            val sys = com.bigfish.dshpet.weather.WeatherProbe.parse(
                com.bigfish.dshpet.weather.WeatherProbe.read(this@PetOverlayService),
            )
            Log.i(
                "WeatherQuery",
                "enter active=$active onlineFirst=${o.weatherOnlineFirst} " +
                    "sysUsable=${com.bigfish.dshpet.weather.WeatherProbe.isUsable(sys)} " +
                    "sysCity=${sys?.city ?: "null"} savedCity=${o.weatherCity}",
            )
            if (!o.weatherOnlineFirst) {
                // 本地路线：系统读不到不播失败（不是失败，是手机没给这个数据）。
                if (com.bigfish.dshpet.weather.WeatherProbe.isUsable(sys)) {
                    com.bigfish.dshpet.weather.WeatherPipeline.request(
                        context = this@PetOverlayService,
                        kind = null, text = sys?.text, tempC = sys?.temperatureC,
                        fail = null, active = active, options = o,
                    )
                }
                // else: 本地无数据 ⇒ 安静（页面会给提示）
                return@launch
            }
            // 联网优先：**最后一次操作赢** —— 当前位置模式用缓存坐标；否则手选城市 → 系统缓存城市名。
            val device = if (o.weatherDeviceMode) {
                com.bigfish.dshpet.weather.DevicePlaceStore.load(filesDir)
            } else {
                null
            }
            val cities = com.bigfish.dshpet.weather.WeatherCities.load(this@PetOverlayService)
            val city = device?.let {
                com.bigfish.dshpet.weather.WeatherCity(
                    id = com.bigfish.dshpet.weather.DevicePlaceStore.CITY_ID,
                    name = it.name.ifBlank { "当前位置" },
                    lat = it.lat, lon = it.lon,
                )
            } ?: com.bigfish.dshpet.weather.WeatherCities.find(cities, o.weatherCity)
                ?: sys?.city?.let { name ->
                    com.bigfish.dshpet.weather.PlaceResolver.fromTable(cities, name)?.let { place ->
                        com.bigfish.dshpet.weather.WeatherCity(
                            id = "sys:$name", name = place.displayName,
                            lat = place.lat, lon = place.lon,
                        )
                    }
                }
            if (city == null) {
                Log.i("WeatherQuery", "skip: no city (onlineFirst, city empty/unmatched)")
                return@launch
            }
            Log.i(
                "WeatherQuery",
                "city mode=${if (device != null) "device" else "manual/sys"} " +
                    "cityId=${city.id} name=${city.name}",
            )
            val result = withContext(Dispatchers.IO) {
                com.bigfish.dshpet.weather.NetworkClient.fetch(city.lat, city.lon)
            }
            Log.i("WeatherQuery", "network city=${city.name} result=$result")
            when (result) {
                is com.bigfish.dshpet.weather.NetworkClient.Result.Ok -> {
                    com.bigfish.dshpet.weather.WeatherCache.save(
                        filesDir,
                        com.bigfish.dshpet.weather.WeatherSnapshot(
                            cityId = city.id,
                            kind = result.kind,
                            temperatureC = result.temperatureC,
                            fetchedAt = System.currentTimeMillis(),
                        ),
                    )
                    com.bigfish.dshpet.weather.WeatherPipeline.request(
                        context = this@PetOverlayService,
                        kind = result.kind, text = null, tempC = result.temperatureC,
                        fail = null, active = active, options = o,
                    )
                }

                is com.bigfish.dshpet.weather.NetworkClient.Result.Failed -> {
                    val fail = if (result.reason == com.bigfish.dshpet.weather.NetworkClient.Reason.DATA) {
                        com.bigfish.dshpet.weather.WeatherSpeechPolicy.Fail.DATA
                    } else {
                        com.bigfish.dshpet.weather.WeatherSpeechPolicy.Fail.NETWORK
                    }
                    com.bigfish.dshpet.weather.WeatherPipeline.request(
                        context = this@PetOverlayService,
                        kind = null, text = null, tempC = null,
                        fail = fail, active = active, options = o,
                    )
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

/** dsh240：允许通过命令播报的天气台词白名单（key 与素材文件名一致）。 */
private val WEATHER_VOICE_KEYS: Set<String> = com.bigfish.dshpet.voice.VoiceLines.filesOf("weather").toSet()
