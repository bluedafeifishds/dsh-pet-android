package com.bigfish.dshpet

import android.content.Context
import com.bigfish.dshpet.actions.ActionWeights
import kotlin.random.Random

/** Phone-side preferences. Every optional capability has exactly one enable bit
 *  here, and that bit is what the module registry reads.
 *
 *  ⚠️ release 包不可调试（`package not debuggable`）⇒ `run-as` 不可用，发布后真机验收
 *  只能靠 logcat / `dumpsys`，读不到 `files/settings/pet.json`；这不是异常。 */
data class PetOptions(
    val size: Float = 1f,
    val wander: Boolean = true,
    val speech: Boolean = true,
    val phrases: List<String> = emptyList(),
    val speechMinSeconds: Float = DEFAULT_MIN_SECONDS,
    val speechMaxSeconds: Float = DEFAULT_MAX_SECONDS,
    val speechSeconds: Float = DEFAULT_SPEECH_SECONDS,
    val clickSound: Boolean = true,
    val clickSoundVolume: Float = .7f,
    val clickSoundUri: String? = null,
    /**
     * 应用背景图的**私有副本相对路径**（`background/bg-xxxxxxxx.png`）。
     *
     * 用户 2026-10-25 的架构要求：「请确保现在的背景代码是通过统一状态读取的，方便以后接入」。
     * 所以它是 `PetOptions` 的一个字段 —— 与 `clickSoundUri` 同口径：**绝不存 SAF URI**
     * （`content://` 会被系统收回），只存 `filesDir` 下的相对路径。
     * null = 纯色底 = 升级前的行为。
     */
    val backgroundPath: String? = null,
    val companions: Boolean = true,
    val collision: Boolean = true,
    val collisionRestitution: Float = DEFAULT_RESTITUTION,
    /** 喂食（需求 5）：白饭会掉下来、能拖、宠物会走过去吃。 */
    val feeding: Boolean = true,
    /** 长时间闲置会生气（改进-02）：180 秒没任何互动就自己生 4 秒气。 */
    val idleAnger: Boolean = true,
    /**
     * 精确触摸（固定外壳 + 局部穿透）。
     *
     * 开（默认）：窗口固定为所有贴图的并集外壳，只改 x/y；触摸区每帧收缩到当前贴图，
     * 外侧透明区穿透给桌面 —— 换贴图不再 resize。
     * 关：退回 0.2.1 的动态窗口（窗口贴在当前贴图上，触摸区 = 整窗，每次换贴图 resize）。
     *
     * 这是降级梯子的 L2：万一某台机器/某个系统 UI 版本上反射摸不到
     * `OnComputeInternalInsetsListener`，用户能自己一键退回旧版行为，不用等发版。
     * 关掉后必须是**逐字节等价**的旧行为，不能只是"关了个开关"。
     */
    val preciseTouch: Boolean = true,
    /** 重力系数（需求 5 的自定义）：白饭掉落快慢，1.0 = 桌面原值。 */
    val gravity: Float = 1f,
    /** 开机自动启动（需求 6）。默认关闭：系统级行为必须由用户明确打开。 */
    val bootStart: Boolean = false,
    /**
     * 灵动岛（P4 模块 3）。
     *
     * 默认关：一条常驻屏幕顶部的胶囊属于「会一直占地方」的改动，必须由用户明确打开。
     * 关掉时窗口根本不会被创建 —— 不是创建了再藏起来。
     *
     * ⚠️ **打开后不会立刻出现**：窗口是在服务侧按这个键建的，切换开关要等服务重建
     * （退出重进应用，或开关触发一次 `onOptionsChanged` 里的 rebuild 路径）才有 `island=`。
     * 2026-12-05 quick-raven 验收 237 时就先误判成"开关没生效"，其实是没重建 —— 下一个人别再踩。
     */
    val islandEnabled: Boolean = false,
    /**
     * 限制顶部活动区域（用户 2026-10-25 三号问题）。
     *
     * 默认**开**：宠物不许飞进状态栏/挖孔区——飞进去就拖不出来了。
     * 状态栏高度一律**动态测量**，源码里不出现任何像素常量（项目红线）。
     */
    val limitTopArea: Boolean = true,

    /**
     * 【头部完整度保护】（P4 阶段 E，项目三期第 1 条）。
     *
     * 开 = 出界被 head_box 算出的安全底线夹住；关 = 无视 head_box，完全按滑块出界。
     */
    val headGuardEnabled: Boolean = true,

    /** 出界比例（10%–40%，默认 20%）。只在贴边吸附时生效。 */
    val overhangRatio: Float = 0.20f,
    /** 欢迎语开关与其内容；空内容等同于不说。 */
    val welcomeEnabled: Boolean = true,
    val welcomeText: String = "",
    /**
     * C7「上滑解锁后打招呼」（用户需求；原「锁屏播放」改口径，2026-11-21）。
     *
     * **默认关 = 升级前行为**：解锁后一句话都不说；欢迎语只在桌宠**启动**时播一次
     * （`welcomePending` 是"开机一次性"语义，与这里"每次解锁都可播"不是同一件事）。
     */
    val welcomeOnUnlock: Boolean = false,
    /**
     * C8「边缘吸附总开关」（用户需求「边缘吸附开关（新增）」，2026-11-21）。
     *
     * **默认开 = 升级前行为**：吸附一直是硬编码常开的。
     * 关掉后：已吸附的**当场解吸并夹回屏幕内**，拖到边缘也不再吸；重新打开即恢复（可逆）。
     */
    val edgeSnapEnabled: Boolean = true,
    /**
     * 全局重力模式（FR-03，2026-12-02 由 `gravityEnabled` 升级为三选一）。
     *
     * 旧字段是**双重假开关**：引擎侧零消费（真正的病根）+ 键不在 `WATCHED_KEYS`（改了连
 * `reloadOptions()` 都不触发；顺带说：那个集合今天整体恒放行，见 `WATCHED_KEYS` 的注释 ——
 * 所以它当年坏在"没人消费"，不是坏在登记表）。
     * 现在方向由 [dirOf] 唯一决定，`PetOverlayService.doFrame` 每帧读它。
     *
     * `OFF` 的可见后果（**正确物理，不是 bug**）：宠物停在半空 ⇒ `airborne=true` ⇒
     * `atRest` 永远 false ⇒ 不漫游、不播走路，只循环待机；切回另两项立刻落下。
     */
    /** 229：贴边倾斜角（0–45°；默认25=现状；0=直立贴边）。 */
    val edgeTiltDegrees: Float = 25f,

    /** 229：贴边出界比例（1–100%；默认20=现状；100=身体最多探出一半）。 */
    val edgeOutsetPercent: Int = 20,

    /** 224：摸头手势开关（基础→互动偏好；默认开）。 */
    val headPatEnabled: Boolean = true,

    val gravityMode: GravityMode = GravityMode.TILT,

    /**
     * 手感（220）：点击 Q 弹的时长/回弹次数/强度。
     *
     * 安卓本来就有硬编码 Q 弹（`Squash`/`PetView`），这里只是把它配置化；
     * 渲染只在 `PetView.onDraw` 的绘制矩形上做，不动物理/窗口/触摸命中。
     */
    val clickSquashEnabled: Boolean = true,
    /** Q 弹整段时长（ms）；桌面硬编码 220，这里允许 100..500。 */
    val clickSquashMs: Int = 220,
    /** 回弹次数；1 = 现状单次 pulse。 */
    val clickSquashBounces: Int = 1,
    /** 强度倍率；1.0 = 桌面硬编码的 10% 宽/15% 高。上限 1.0，避免超出窗口外壳。 */
    val clickSquashStrength: Float = 1f,
    /** 甩出力度档位；默认标准 = 桌面 4800 px/s。 */
    val throwStrength: ThrowStrength = ThrowStrength.STANDARD,
    /** 动画播放速率；默认 1x。 */
    val playbackSpeed: Float = 1f,
    /**
     * 天气联网开关（P2.8 预备 UI）。默认关：联网属于需要用户明确打开的行为。
     * 本轮**没有任何网络代码**，这个位只负责被记住。
     */
    val weatherOnline: Boolean = false,
    /**
     * dsh246：**联网搜索优先**（用户 2026-12-06：「有网络的时候优先联网」「联网搜索自定义开关，
     * 默认开，开启之后优先以网络搜索为主，无网络环境播那两个天气查询失败语音；关闭时走本地路线」）。
     *
     * - `true`（默认）⇒ 联网优先、失败按 fail 台词播报；
     * - `false` ⇒ **只走本地路线**（手机天气缓存 / 手动天气），**不发请求**；
     * - 老键 [weatherOnline] 语义不变（系统读不到时是否允许降级联网），被本键覆盖。
     * - ⚠️ 行为变更：升级后老用户会**自动开始联网**（用户要的"默认开"），发布说明必须写。
     */
    val weatherOnlineFirst: Boolean = true,
    /**
     * dsh247：**"当前位置"模式**（用户 2026-12-06：「最后一次操作赢」）。
     *
     * - `true` ⇒ 页面/定时都按 `weather/device.json` 里**缓存过的定位坐标**发请求，
     *   **不重新定位、不弹权限**；只有再点「更新定位」才重新定位；
     * - `false`（默认/缺键）⇒ 手动城市逻辑（老用户 `weatherCity` 存真实城市 id，照旧）。
     * - ⚠️ 不用 `weatherCity="__device__"` 这种 sentinel：会污染"城市 id"字段，
     *   日志/调试/导出/测试夹具都得知道特殊值；独立布尔键没有这个问题。
     */
    val weatherDeviceMode: Boolean = false,
    /** 联网关闭时用的手动天气。 */
    val weather: WeatherKind = WeatherKind.CLEAR,
    /** 联网天气使用的城市 id（对应 `R.array.weather_cities`；空 = 还没选）。 */
    val weatherCity: String = "",
    /**
     * dsh241 天气功能**总开关**（默认关，用户原话「默认关」）。
     *
     * 关掉后：不查、不缓存、不显示天气数据；销毁定时器；菜单里「天气预报」消失；
     * **但保留全部子开关与定时配置**，重开直接恢复。
     */
    val weatherEnabled: Boolean = false,
    /** dsh241 在桌宠菜单里显示「天气预报」（默认开：总开关一开就该有入口，不该再让用户开第二个）。 */
    val weatherMenuEntry: Boolean = true,
    /** dsh241 语音开关（默认开）；关掉 = **只出文字气泡**、不播声（气泡仍 4.5s、仍 HIGH 打断碎碎念）。 */
    val weatherVoice: Boolean = true,
    /** dsh241 定时模式：`off` / `daily`（每 24h，从上次播报完成算）/ `interval`（每 N 小时）/ `dailyAt`（每天几点）。 */
    val weatherScheduleMode: String = "off",
    /** dsh241 间隔模式的小时数（1–12）。 */
    val weatherScheduleHours: Int = 6,
    /** dsh241 定点模式的时刻（`HH:mm`，墙钟）。 */
    val weatherScheduleAt: String = "08:00",

    /**
     * dsh244 **文图共放**（用户 2026-12-06：「触发后会同时出现文字和图片……气泡里台词在上、图片在下」；
     * 旧「混合播放/以图代字」方案已作废）。
     *
     * - **默认关** = 现状：气泡只有文字；
     * - 开 = 有可用配图时，**同一个气泡**里文字照说、图贴在下面；
     * - 没有配图（事件池与全局库都空）⇒ 只显示文字，不是不出气泡。
     */
    val poolMixedPlay: Boolean = false,

    /**
     * 状态自定义动作（dsh115 起始，用户 2026-11-07）：「可以给不同状态自定义动作
     * （比如闲置默认生气等动作，玩家比如说想要桌宠长时间闲置加个自动喂食功能，
     * 随后就在闲置那里加个长时间待机吃白饭，又或者是素材包中的其他喂食等）」。
     *
     * 本轮先落**闲置态**这一个槽位的完整数据通路（策略 + 引擎 + 持久化）；
     * 其余状态（点击/进食/生气）与 UI 选择器留到下一批，避免半成品界面。
     */
    val idleActionClipId: String = "",
    /** 闲置多少秒后播那个动作；0 = 关闭。 */
    val idleActionAfterSeconds: Float = 45f,

    /**
     * 自主动作四类权重（216）：待机/漫游/转向/动作。
     *
     * 全局偏好，不进按形象的 `actions.json`；默认与桌面版一致 30/20/10/40。
     * 使用侧只通过 [com.bigfish.dshpet.actions.ActionTempoPolicy] 归一化，不在这里算概率。
     */
    val actionWeights: ActionWeights = ActionWeights(),

    /**
     * 自主动作之间的休息秒数（216）。0 = 连续；默认 0 与桌面版一致。
     * **不是** `PetEngine.hold`（那是姿势保持余量）。
     */
    val animationGapSeconds: Float = 0f,

    /**
     * 应用内隐藏桌宠（196，用户 2026-12-03 裁决）。
     *
     * 用户原话：「**我们自己的应用在前台时，桌宠隐藏**」；我追问「隐藏期间还要不要保留
     * 边调滑杆边看宠物」，他答「**保留**」⇒ 所以这必须是一个**开关**，而不是硬编码行为。
     *
     * **默认关**：新用户点启动后要能看见桌宠（默认开会让他在应用里找不到宠物，以为坏了）。
     * 代价是宠物可能挡住应用内按钮——需要时用户可在高级 Tab 自己打开。
     *
     * ⚠️ 这是**唯一**决定"要不要在应用内藏"的位；`MainActivity` 的前后台状态是另一个
     * 输入。两者在 `PetOverlayService.applyInAppHidden()` 里合成**一次**最终态
     * （`hideInApp && appForeground`），不许写成两条各算一半的分支。
     */
    val hideInApp: Boolean = false,

    /**
     * 前台应用感知（200，用户 2026-12-03 点名）：**别人**在前台时隐藏。
     *
     * 用户原话：「检测到某个应用（用户自己筛选）在前台对应的运行时，桌宠不显示。」
     *
     * ⚠️ 与 [hideInApp] 是**两个独立信号**，不许合并成一个判断：
     * - [hideInApp] 回答「我们自己的应用此刻是不是在前台」（信号源 `MainActivity.onResume/onPause`）；
     * - 这一项回答「用户筛的**第三方**应用此刻是不是在前台」（信号源无障碍服务的事件）。
     *
     * 合并会让两条一起失效：GT8 上实测过系统把无障碍关掉（`DIAG_GT8无障碍被系统关闭.md`），
     * 那一次如果两条是同一个判断，用户会连"应用内隐藏"一起丢。
     * 两者只在 `PetOverlayService.applyInAppHidden()` 里合成**一次**最终态。
     *
     * 默认关：这是需要用户主动挑应用的能力，默认开等于替用户做决定。
     */
    val watchApps: Boolean = false,

    /**
     * 用户挑的包名集合（[watchApps] 打开时才生效）。
     *
     * 存包名不存应用名/图标：名字与图标随系统语言、主题、应用更新而变，包名是唯一稳定标识。
     * 编码见 [WatchedAppsCodec]（分号分隔、排序去重、上限 32、坏条目跳过）。
     */
    val watchedApps: Set<String> = emptySet(),
) {
    companion object {
        const val DEFAULT_MIN_SECONDS = 180f
        const val DEFAULT_MAX_SECONDS = 600f
        const val DEFAULT_SPEECH_SECONDS = 3.2f

        /** 间隔下限：5 秒。用户滑块只暴露 1 分钟起步，但**存值层保留更细的下界**，
         *  否则测试与调试没法用短间隔验证定时器（会被静默夹到 60 秒）。 */
        const val MIN_SECONDS = 5f

        /** 间隔上限：30 分钟（滑块右端）。 */
        const val MAX_SECONDS = 1800f
        const val MIN_SPEECH_SECONDS = 1f
        const val MAX_SPEECH_SECONDS = 30f

        /** 欢迎语上限：气泡只有 220dp 宽，再长就不是一句话了。 */
        const val MAX_WELCOME_CHARS = 120

        /** The desktop's `collision_restitution` default. */
        const val DEFAULT_RESTITUTION = Collision.RESTITUTION.toFloat()

        /** 重力系数的默认值与范围（与 RicePhysics 的滑动条范围同一处口径）。 */
        const val DEFAULT_GRAVITY = 1f

        /** 闲置自定义动作的等待区间：10 秒 ~ 30 分钟（0 表示关闭，单独允许）。 */
        const val MIN_IDLE_ACTION_SECONDS = 10f
        const val MAX_IDLE_ACTION_SECONDS = 1800f
        const val DEFAULT_IDLE_ACTION_SECONDS = 45f
    }

    /** A configured interval can never invert: min ≤ max, both inside range. */
    fun normalized(): PetOptions {
        val min = finite(speechMinSeconds, DEFAULT_MIN_SECONDS).coerceIn(MIN_SECONDS, MAX_SECONDS)
        val max = finite(speechMaxSeconds, DEFAULT_MAX_SECONDS).coerceIn(MIN_SECONDS, MAX_SECONDS)
        return copy(
            size = finite(size, 1f).coerceIn(.6f, 1.6f),
            clickSoundVolume = finite(clickSoundVolume, .7f).coerceIn(0f, 1f),
            speechMinSeconds = minOf(min, max),
            speechMaxSeconds = maxOf(min, max),
            speechSeconds = finite(speechSeconds, DEFAULT_SPEECH_SECONDS)
                .coerceIn(MIN_SPEECH_SECONDS, MAX_SPEECH_SECONDS),
            collisionRestitution = finite(collisionRestitution, DEFAULT_RESTITUTION)
                .coerceIn(0f, 1f),
            gravity = finite(gravity, DEFAULT_GRAVITY)
                .coerceIn(RicePhysics.GRAVITY_MIN.toFloat(), RicePhysics.GRAVITY_MAX.toFloat()),
            welcomeText = welcomeText.trim().take(MAX_WELCOME_CHARS),
            // 闲置动作：0 保留为"关闭"，非零一律夹进 [MIN, MAX]。
            idleActionAfterSeconds = finite(idleActionAfterSeconds, DEFAULT_IDLE_ACTION_SECONDS)
                .let { if (it <= 0f) 0f else it.coerceIn(MIN_IDLE_ACTION_SECONDS, MAX_IDLE_ACTION_SECONDS) },
            idleActionClipId = idleActionClipId.trim().take(120),
            actionWeights = actionWeights.sanitized(),
            animationGapSeconds = finite(animationGapSeconds, 0f).coerceIn(0f, 3600f),
            clickSquashMs = clickSquashMs.coerceIn(100, 500),
            clickSquashBounces = clickSquashBounces.coerceIn(1, 5),
            clickSquashStrength = finite(clickSquashStrength, 1f).coerceIn(0.5f, 1f),
            playbackSpeed = finite(playbackSpeed, 1f).coerceIn(0.5f, 2f),
            edgeTiltDegrees = finite(edgeTiltDegrees, 25f).coerceIn(0f, 45f),
            edgeOutsetPercent = edgeOutsetPercent.coerceIn(1, 100),
            // 背景只允许 `background/<文件名>` 这一种形状（设置是持久化数据，不能信任：
            // 手改成 `../../` 就是在诱导路径穿越）。非法值一律当"没设置"。
            backgroundPath = backgroundPath?.trim()
                ?.takeIf { it.startsWith("background/") && it.length <= 96 }
                ?.takeUnless { it.contains("..") || it.contains('\\') },
        )
    }

    fun speechDelayMs(random: Random = Random.Default): Long {
        val normalized = normalized()
        val low = (normalized.speechMinSeconds * 1000).toLong()
        val high = (normalized.speechMaxSeconds * 1000).toLong()
        return if (high <= low) low else low + random.nextLong(high - low + 1)
    }

    fun speechDurationMs(): Long = (normalized().speechSeconds * 1000).toLong()

    /** The single enable bit for each module; the module list and the user
     *  switches cannot disagree because both read this. */
    fun enables(moduleId: String): Boolean = when (moduleId) {
        ModuleIds.WANDER -> wander
        ModuleIds.SPEECH -> speech
        ModuleIds.CLICK_SOUND -> clickSound
        ModuleIds.COMPANION -> companions
        ModuleIds.COLLISION -> collision
        ModuleIds.FEEDING -> feeding
        ModuleIds.IDLE -> idleAnger
        else -> false
    }

    private fun finite(value: Float, fallback: Float) = if (value.isFinite()) value else fallback
}

/**
 * 设置的持久层门面。
 *
 * **它不知道底层是 SharedPreferences 还是 DataStore**：读写全部走 [SettingsBackend]，
 * 这也是宪法「全面废弃 SharedPreferences」的落地路径 —— 换存储时只要换构造参数里的
 * backend 实现（[SharedPrefsBackend] → 将来的 `DataStoreBackend`），本类一行不改。
 *
 * @param backend 默认走 [SettingsBackendFactory]（`files/settings/pet.json`，方案 B 原子 JSON 存储；
 *   首次启动会从旧的 `shared_prefs/pet.xml` 迁一次），单测可注入内存实现。
 */
class PetPreferences(
    context: Context,
    private val backend: SettingsBackend = SettingsBackendFactory.create(context),
) {
    companion object {
        // Module enable bits reuse the feature keys that already existed.
        const val KEY_WANDER = "wander"
        const val KEY_SPEECH = "speech"
        const val KEY_SIZE = "size"
        private const val KEY_PHRASES = "phrases"
        private const val KEY_SPEECH_MIN = "speechMin"
        private const val KEY_SPEECH_MAX = "speechMax"
        private const val KEY_SPEECH_SECONDS = "speechSeconds"
        private const val KEY_CLICK_SOUND = "clickSound"
        private const val KEY_CLICK_VOLUME = "clickVolume"
        private const val KEY_CLICK_URI = "clickUri"
        private const val KEY_BACKGROUND = "backgroundPath"
        private const val KEY_COMPANIONS = "companions"
        private const val KEY_COMPANION_LAYOUT = "companionLayout"
    private const val KEY_COMPANION_SKINS = "companionSkins"
        private const val KEY_COLLISION = "collision"
        private const val KEY_COLLISION_RESTITUTION = "collisionRestitution"
        private const val KEY_FEEDING = "feeding"
        private const val KEY_IDLE_ANGER = "idleAnger"
        private const val KEY_PRECISE_TOUCH = "preciseTouch"
        private const val KEY_GRAVITY = "gravity"
        private const val KEY_POSITION_X = "x"
        private const val KEY_POSITION_Y = "y"
        const val KEY_BOOT_START = "bootStart"
        const val KEY_ISLAND_ENABLED = "islandEnabled"
            const val KEY_LIMIT_TOP_AREA = "limitTopArea"
    const val KEY_HEAD_GUARD = "headGuardEnabled"
    const val KEY_OVERHANG_RATIO = "overhangRatio"
        const val KEY_WELCOME_ENABLED = "welcomeEnabled"
        const val KEY_WELCOME_TEXT = "welcomeText"
        /** C7：上滑解锁后打招呼（默认关 = 升级前行为）。 */
        const val KEY_WELCOME_ON_UNLOCK = "welcomeOnUnlock"
        /** C8：边缘吸附总开关（默认开 = 升级前行为）。 */
        const val KEY_EDGE_SNAP_ENABLED = "edgeSnapEnabled"
        /** 旧键：`gravityEnabled` 时代留下的。**只读不写**，留给迁移与回滚（见 `options()`）。 */
        private const val KEY_GRAVITY_ENABLED = "gravityEnabled"
        /** 新键：重力三选一。登记进 `WATCHED_KEYS` 只是**契约**（今天那集合恒放行）；
         *  真正让物理立刻换向的是 StateFlow → `reloadOptions()`，见该集合注释。 */
        const val KEY_GRAVITY_MODE = "gravityMode"
        const val KEY_HEAD_PAT_ENABLED = "headPatEnabled"
        const val KEY_EDGE_TILT_DEGREES = "edgeTiltDegrees"
        const val KEY_EDGE_OUTSET_PERCENT = "edgeOutsetRatio"
        const val KEY_WEATHER_ONLINE = "weatherOnline"
        /** dsh246：联网搜索优先（默认开）。 */
        const val KEY_WEATHER_ONLINE_FIRST = "weatherOnlineFirst"
        /** dsh247："当前位置"模式（默认关）。 */
        const val KEY_WEATHER_DEVICE_MODE = "weatherDeviceMode"
        private const val KEY_WEATHER = "weather"
        const val KEY_WEATHER_CITY = "weatherCity"
        // dsh241 天气四开关 + 定时配置（总开关默认关）。
        const val KEY_WEATHER_ENABLED = "weatherEnabled"
        const val KEY_WEATHER_MENU_ENTRY = "weatherMenuEntry"
        const val KEY_WEATHER_VOICE = "weatherVoice"
        const val KEY_WEATHER_SCHEDULE_MODE = "weatherScheduleMode"
        const val KEY_WEATHER_SCHEDULE_HOURS = "weatherScheduleHours"
        const val KEY_WEATHER_SCHEDULE_AT = "weatherScheduleAt"
        /** dsh244：文字/图片混合播放（默认关）。 */
        const val KEY_POOL_MIXED_PLAY = "poolMixedPlay"
        const val KEY_IDLE_ACTION_CLIP = "idleActionClipId"
        const val KEY_IDLE_ACTION_AFTER = "idleActionAfterSeconds"
        const val KEY_ACTION_WEIGHT_IDLE = "actionWeightIdle"
        const val KEY_ACTION_WEIGHT_MOVE = "actionWeightMove"
        const val KEY_ACTION_WEIGHT_TURN = "actionWeightTurn"
        const val KEY_ACTION_WEIGHT_ACTION = "actionWeightAction"
        const val KEY_ANIMATION_GAP = "animationGapSeconds"
        const val KEY_CLICK_SQUASH_ENABLED = "clickSquashEnabled"
        const val KEY_CLICK_SQUASH_MS = "clickSquashMs"
        const val KEY_CLICK_SQUASH_BOUNCES = "clickSquashBounces"
        const val KEY_CLICK_SQUASH_STRENGTH = "clickSquashStrength"
        const val KEY_THROW_STRENGTH = "throwStrength"
        const val KEY_PLAYBACK_SPEED = "playbackSpeed"
        /**
         * 应用内隐藏桌宠（196）。用户是在应用里拨这个开关，拨完必须**立刻**看到宠物消失/出现。
         * "立刻"由 StateFlow → 服务 `reloadOptions()` 保证；`WATCHED_KEYS` 只是登记契约
         * （199~338 版这里写的是"不在集合里 = 要等重启 = 假开关"，那是**反话**，别照抄）。
         */
        const val KEY_HIDE_IN_APP = "hideInApp"

        /**
         * 前台应用感知（200）：两个键都登记进 `WATCHED_KEYS`（契约），
         * 即时生效同样靠 StateFlow → `reloadOptions()`，与 196 一个机制。
         */
        const val KEY_WATCH_APPS = "watchApps"
        const val KEY_WATCHED_APPS = "watchedApps"

        /**
         * **登记契约，不是生效机制**（dsh339 起注释改说真话）。
         *
         * 消费方 `SettingsRepository` 的判据是 `key == null || key in WATCHED_KEYS`，而后端
         * `AtomicJsonBackend.notifyChanged` **恒传 `key = null`** ⇒ 这个集合今天永远放行。
         * 真正让设置立刻生效的是 StateFlow：服务侧 `options.drop(1).collect { reloadOptions() }`。
         *
         * 所以：新键照旧登记（给将来留契约），但**不要**再写"不进集合 = 假开关" ——
         * 那句话在 199~338 版之间被抄进四处注释，读代码的人会以为这里有机制、于是放心不接线。
         */
        val WATCHED_KEYS = setOf(KEY_SIZE, KEY_WANDER, KEY_SPEECH, KEY_PHRASES, KEY_SPEECH_MIN,
            KEY_SPEECH_MAX, KEY_SPEECH_SECONDS, KEY_CLICK_SOUND, KEY_CLICK_VOLUME, KEY_CLICK_URI,
            KEY_COMPANIONS, KEY_COLLISION, KEY_COLLISION_RESTITUTION, KEY_FEEDING,
            KEY_IDLE_ANGER, KEY_GRAVITY, KEY_PRECISE_TOUCH,
            // C7 / C8
            KEY_WELCOME_ON_UNLOCK, KEY_EDGE_SNAP_ENABLED,
            // FR-03 重力三选一（即时生效靠 StateFlow，见上）
            KEY_GRAVITY_MODE,
            // 224 摸头开关
            KEY_HEAD_PAT_ENABLED,
            // 229 贴边倾斜角/出界
            KEY_EDGE_TILT_DEGREES, KEY_EDGE_OUTSET_PERCENT,
            // 196 应用内隐藏
            KEY_HIDE_IN_APP,
            // dsh241 天气四开关 + 定时配置（登记契约，见上）
            KEY_WEATHER_ENABLED, KEY_WEATHER_MENU_ENTRY, KEY_WEATHER_VOICE,
            KEY_WEATHER_ONLINE_FIRST,
            KEY_WEATHER_DEVICE_MODE,
            KEY_WEATHER_SCHEDULE_MODE, KEY_WEATHER_SCHEDULE_HOURS, KEY_WEATHER_SCHEDULE_AT,
            // dsh244 文字/图片混合播放
            KEY_POOL_MIXED_PLAY,
            // 200 前台应用感知两个键
            KEY_WATCH_APPS, KEY_WATCHED_APPS,
            // 216 四类权重与动作间隔
            KEY_ACTION_WEIGHT_IDLE, KEY_ACTION_WEIGHT_MOVE, KEY_ACTION_WEIGHT_TURN,
            KEY_ACTION_WEIGHT_ACTION, KEY_ANIMATION_GAP,
            // 220 手感三件
            KEY_CLICK_SQUASH_ENABLED, KEY_CLICK_SQUASH_MS, KEY_CLICK_SQUASH_BOUNCES,
            KEY_CLICK_SQUASH_STRENGTH, KEY_THROW_STRENGTH, KEY_PLAYBACK_SPEED)
    }

    /** 每次读取都拿一份新的快照：调用方要看到"磁盘现在是怎样"，不是缓存。 */
    private class Bag(private val raw: Map<String, Any?>) {
        fun bool(key: String, fallback: Boolean): Boolean = raw[key] as? Boolean ?: fallback
        fun float(key: String, fallback: Float): Float =
            (raw[key] as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: fallback
        fun string(key: String, fallback: String?): String? = raw[key] as? String ?: fallback
    }

    /** 没存过欢迎语时用本地化的默认句（中文「你回来了？（高兴）」）。 */
    private val fallbackWelcome = context.getString(R.string.welcome_default)

    fun options(): PetOptions {
        val bag = Bag(backend.read())
        // FR-03 迁移（幂等）：优先新键；**只有新键缺失时**才看旧键 `gravityEnabled`
        // （true / 缺失 → TILT，false → OFF）。新键一旦写下来，旧键怎样都不再影响结果。
        // 规则本体在 `GravityMode.resolve`（纯函数，有 JVM 单测），这里只负责取两个原始值。
        val gravityMode = GravityMode.resolve(
            newKey = bag.string(KEY_GRAVITY_MODE, null),
            legacyEnabled = if (bag.bool(KEY_GRAVITY_ENABLED, true)) true else false,
        )
        val normalized = PetOptions(
            size = bag.float(KEY_SIZE, 1f),
            wander = bag.bool(KEY_WANDER, true),
            speech = bag.bool(KEY_SPEECH, true),
            // 存下来的台词池可能带 \r\n（Bug-03），统一走 PhraseBook.fromText 的三种换行口径。
            phrases = PhraseBook.fromText(bag.string(KEY_PHRASES, "").orEmpty()),
            speechMinSeconds = bag.float(KEY_SPEECH_MIN, PetOptions.DEFAULT_MIN_SECONDS),
            speechMaxSeconds = bag.float(KEY_SPEECH_MAX, PetOptions.DEFAULT_MAX_SECONDS),
            speechSeconds = bag.float(KEY_SPEECH_SECONDS, PetOptions.DEFAULT_SPEECH_SECONDS),
            clickSound = bag.bool(KEY_CLICK_SOUND, true),
            clickSoundVolume = bag.float(KEY_CLICK_VOLUME, .7f),
            clickSoundUri = bag.string(KEY_CLICK_URI, null),
            backgroundPath = bag.string(KEY_BACKGROUND, null),
            companions = bag.bool(KEY_COMPANIONS, true),
            collision = bag.bool(KEY_COLLISION, true),
            collisionRestitution = bag.float(KEY_COLLISION_RESTITUTION,
                PetOptions.DEFAULT_RESTITUTION),
            feeding = bag.bool(KEY_FEEDING, true),
            idleAnger = bag.bool(KEY_IDLE_ANGER, true),
            preciseTouch = bag.bool(KEY_PRECISE_TOUCH, true),
            gravity = bag.float(KEY_GRAVITY, PetOptions.DEFAULT_GRAVITY),
            bootStart = bag.bool(KEY_BOOT_START, false),
            islandEnabled = bag.bool(KEY_ISLAND_ENABLED, false),
            limitTopArea = bag.bool(KEY_LIMIT_TOP_AREA, true),
            headGuardEnabled = bag.bool(KEY_HEAD_GUARD, true),
            overhangRatio = bag.float(KEY_OVERHANG_RATIO, 0.20f),
            welcomeEnabled = bag.bool(KEY_WELCOME_ENABLED, true),
            // 默认值用 null：「没存过」与「用户清空了」必须能分开。
            welcomeText = bag.string(KEY_WELCOME_TEXT, null) ?: fallbackWelcome,
            // C7：键缺失 ⇒ false（＝升级前"解锁不说话"）。C8：键缺失 ⇒ true（＝吸附一直开着）。
            welcomeOnUnlock = bag.bool(KEY_WELCOME_ON_UNLOCK, false),
            edgeSnapEnabled = bag.bool(KEY_EDGE_SNAP_ENABLED, true),
            headPatEnabled = bag.bool(KEY_HEAD_PAT_ENABLED, true),
            edgeTiltDegrees = bag.float(KEY_EDGE_TILT_DEGREES, 25f),
            edgeOutsetPercent = bag.float(KEY_EDGE_OUTSET_PERCENT,
                (bag.float(KEY_OVERHANG_RATIO, 0.20f) * 100f)).toInt(),
            gravityMode = gravityMode,
            clickSquashEnabled = bag.bool(KEY_CLICK_SQUASH_ENABLED, true),
            clickSquashMs = bag.float(KEY_CLICK_SQUASH_MS, 220f).toInt(),
            clickSquashBounces = bag.float(KEY_CLICK_SQUASH_BOUNCES, 1f).toInt(),
            clickSquashStrength = bag.float(KEY_CLICK_SQUASH_STRENGTH, 1f),
            throwStrength = ThrowStrength.fromKey(bag.string(KEY_THROW_STRENGTH, "standard")),
            playbackSpeed = bag.float(KEY_PLAYBACK_SPEED, 1f),
            weatherOnline = bag.bool(KEY_WEATHER_ONLINE, false),
            weatherOnlineFirst = bag.bool(KEY_WEATHER_ONLINE_FIRST, true),
            weatherDeviceMode = bag.bool(KEY_WEATHER_DEVICE_MODE, false),
            weather = WeatherKind.fromKey(bag.string(KEY_WEATHER, null)),
            // dsh255：**不变量**：当前位置模式下手选城市必须为空（否则旧 city 会在重开/定时时被拿去查）。
            // 读取侧也强制为空，兼容历史数据里 deviceMode=true 但 city 仍有值的情况。
            weatherCity = if (bag.bool(KEY_WEATHER_DEVICE_MODE, false)) {
                ""
            } else {
                bag.string(KEY_WEATHER_CITY, "").orEmpty().trim()
            },
            // dsh241：默认关（用户原话「默认关」）；子开关默认开，定时默认不定。
            weatherEnabled = bag.bool(KEY_WEATHER_ENABLED, false),
            weatherMenuEntry = bag.bool(KEY_WEATHER_MENU_ENTRY, true),
            weatherVoice = bag.bool(KEY_WEATHER_VOICE, true),
            weatherScheduleMode = bag.string(KEY_WEATHER_SCHEDULE_MODE, "off").orEmpty()
                .takeIf { it in setOf("off", "daily", "interval", "dailyAt") } ?: "off",
            weatherScheduleHours = bag.float(KEY_WEATHER_SCHEDULE_HOURS, 6f).toInt().coerceIn(1, 12),
            // dsh244：默认关 = 不改变现状。
            poolMixedPlay = bag.bool(KEY_POOL_MIXED_PLAY, false),
            weatherScheduleAt = bag.string(KEY_WEATHER_SCHEDULE_AT, "08:00").orEmpty()
                .takeIf { Regex("""^\d{2}:\d{2}$""").matches(it) } ?: "08:00",
            idleActionClipId = bag.string(KEY_IDLE_ACTION_CLIP, "").orEmpty().trim(),
            idleActionAfterSeconds = bag.float(KEY_IDLE_ACTION_AFTER,
                PetOptions.DEFAULT_IDLE_ACTION_SECONDS),
            actionWeights = ActionWeights(
                idle = bag.float(KEY_ACTION_WEIGHT_IDLE, ActionWeights.DEFAULT_IDLE.toFloat()).toInt(),
                move = bag.float(KEY_ACTION_WEIGHT_MOVE, ActionWeights.DEFAULT_MOVE.toFloat()).toInt(),
                turn = bag.float(KEY_ACTION_WEIGHT_TURN, ActionWeights.DEFAULT_TURN.toFloat()).toInt(),
                action = bag.float(KEY_ACTION_WEIGHT_ACTION, ActionWeights.DEFAULT_ACTION.toFloat()).toInt(),
            ).sanitized(),
            animationGapSeconds = bag.float(KEY_ANIMATION_GAP, 0f).coerceIn(0f, 3600f),
            // 196：键缺失 ⇒ true（＝新装的机器默认就在应用内隐藏；老机器升级后同样 true，
            // 因为"宠物挡住按钮"是缺陷，修掉它才是升级该有的方向）。
            hideInApp = bag.bool(KEY_HIDE_IN_APP, false),
            // 200：默认关（需要用户主动挑应用）；集合坏值一律降级成空集，不抛异常。
            watchApps = bag.bool(KEY_WATCH_APPS, false),
            watchedApps = WatchedAppsCodec.decode(bag.string(KEY_WATCHED_APPS, null)),
        ).normalized()
        // 223：旧版可能存过 3x/4x；读侧 clamp 到 2x 后**就地写回一次**，
        // 否则 UI 没有对应档位、引擎却继续用 3x。
        val rawSpeed = bag.float(KEY_PLAYBACK_SPEED, 1f)
        if (rawSpeed != normalized.playbackSpeed) {
            backend.write(mapOf(KEY_PLAYBACK_SPEED to normalized.playbackSpeed))
        }
        return normalized
    }

    fun save(options: PetOptions) {
        val normalized = options.normalized()
        // 一次事务提交整份设置（不是逐 key apply 三十次）。
        backend.write(
            linkedMapOf(
                KEY_SIZE to normalized.size,
                KEY_WANDER to normalized.wander,
                KEY_SPEECH to normalized.speech,
                KEY_PHRASES to PhraseBook.asText(PhraseBook.clean(normalized.phrases)),
                KEY_SPEECH_MIN to normalized.speechMinSeconds,
                KEY_SPEECH_MAX to normalized.speechMaxSeconds,
                KEY_SPEECH_SECONDS to normalized.speechSeconds,
                KEY_CLICK_SOUND to normalized.clickSound,
                KEY_CLICK_VOLUME to normalized.clickSoundVolume,
                KEY_CLICK_URI to normalized.clickSoundUri,
                KEY_BACKGROUND to normalized.backgroundPath,
                KEY_COMPANIONS to normalized.companions,
                KEY_COLLISION to normalized.collision,
                KEY_COLLISION_RESTITUTION to normalized.collisionRestitution,
                KEY_FEEDING to normalized.feeding,
                KEY_IDLE_ANGER to normalized.idleAnger,
                KEY_PRECISE_TOUCH to normalized.preciseTouch,
                KEY_GRAVITY to normalized.gravity,
                KEY_BOOT_START to normalized.bootStart,
                KEY_ISLAND_ENABLED to normalized.islandEnabled,
                    KEY_LIMIT_TOP_AREA to normalized.limitTopArea,
                KEY_HEAD_GUARD to normalized.headGuardEnabled,
                KEY_OVERHANG_RATIO to normalized.overhangRatio,
                KEY_WELCOME_ENABLED to normalized.welcomeEnabled,
                KEY_WELCOME_TEXT to normalized.welcomeText,
                KEY_WELCOME_ON_UNLOCK to normalized.welcomeOnUnlock,
                KEY_EDGE_SNAP_ENABLED to normalized.edgeSnapEnabled,
                // FR-03：写盘只写新键；旧 `gravityEnabled` 不再写（迁移是单向的，见 `options()`）。
                KEY_GRAVITY_MODE to normalized.gravityMode.key,
                KEY_HEAD_PAT_ENABLED to normalized.headPatEnabled,
                KEY_EDGE_TILT_DEGREES to normalized.edgeTiltDegrees,
                KEY_EDGE_OUTSET_PERCENT to normalized.edgeOutsetPercent,
                KEY_WEATHER_ONLINE to normalized.weatherOnline,
                KEY_WEATHER_ONLINE_FIRST to normalized.weatherOnlineFirst,
                KEY_WEATHER_DEVICE_MODE to normalized.weatherDeviceMode,
                KEY_WEATHER to normalized.weather.key,
                KEY_WEATHER_CITY to if (normalized.weatherDeviceMode) "" else normalized.weatherCity,
                KEY_WEATHER_ENABLED to normalized.weatherEnabled,
                KEY_WEATHER_MENU_ENTRY to normalized.weatherMenuEntry,
                KEY_WEATHER_VOICE to normalized.weatherVoice,
                KEY_WEATHER_SCHEDULE_MODE to normalized.weatherScheduleMode,
                KEY_WEATHER_SCHEDULE_HOURS to normalized.weatherScheduleHours,
                KEY_WEATHER_SCHEDULE_AT to normalized.weatherScheduleAt,
                KEY_POOL_MIXED_PLAY to normalized.poolMixedPlay,
                KEY_IDLE_ACTION_CLIP to normalized.idleActionClipId,
                KEY_IDLE_ACTION_AFTER to normalized.idleActionAfterSeconds,
                KEY_ACTION_WEIGHT_IDLE to normalized.actionWeights.idle,
                KEY_ACTION_WEIGHT_MOVE to normalized.actionWeights.move,
                KEY_ACTION_WEIGHT_TURN to normalized.actionWeights.turn,
                KEY_ACTION_WEIGHT_ACTION to normalized.actionWeights.action,
                KEY_ANIMATION_GAP to normalized.animationGapSeconds,
                KEY_CLICK_SQUASH_ENABLED to normalized.clickSquashEnabled,
                KEY_CLICK_SQUASH_MS to normalized.clickSquashMs,
                KEY_CLICK_SQUASH_BOUNCES to normalized.clickSquashBounces,
                KEY_CLICK_SQUASH_STRENGTH to normalized.clickSquashStrength,
                KEY_THROW_STRENGTH to normalized.throwStrength.key,
                KEY_PLAYBACK_SPEED to normalized.playbackSpeed,
                KEY_HIDE_IN_APP to normalized.hideInApp,
                // 200：集合编码成单个 String 键（项目没有 JSON 数组先例，见 WatchedAppsCodec）。
                KEY_WATCH_APPS to normalized.watchApps,
                KEY_WATCHED_APPS to WatchedAppsCodec.encode(normalized.watchedApps),
            ),
        )
    }

    fun position(): Pair<Double, Double> {
        val bag = Bag(backend.read())
        fun coordinate(key: String, fallback: Float) =
            bag.float(key, fallback).coerceIn(0f, 1f).toDouble()
        return coordinate(KEY_POSITION_X, .7f) to coordinate(KEY_POSITION_Y, 1f)
    }

    fun savePosition(x: Double, y: Double) {
        if (x.isFinite() && y.isFinite()) {
            backend.write(
                mapOf(
                    KEY_POSITION_X to x.coerceIn(0.0, 1.0).toFloat(),
                    KEY_POSITION_Y to y.coerceIn(0.0, 1.0).toFloat(),
                ),
            )
        }
    }

    fun companionLayout(): List<Pair<Double, Double>> =
        CompanionCodec.decode(Bag(backend.read()).string(KEY_COMPANION_LAYOUT, null))

    fun saveCompanionLayout(layout: List<Pair<Double, Double>>) {
        backend.write(mapOf(KEY_COMPANION_LAYOUT to CompanionCodec.encode(layout)))
    }

    /**
     * 每只分身用的形象（`dsh274` 3-1）。没有存档 / 存档坏了 ⇒ 空表，
     * 上层按 M2 从母宠继承（升级前后画面不变）。
     */
    fun companionSkins(): Map<Int, String?> =
        CompanionSkins.decode(Bag(backend.read()).string(KEY_COMPANION_SKINS, null))

    fun saveCompanionSkins(byId: Map<Int, String?>) {
        backend.write(mapOf(KEY_COMPANION_SKINS to CompanionSkins.encode(byId)))
    }

    fun reset() = backend.clear()

    /**
     * 监听磁盘变更。[onChange] 的 key 为 `null` = 整份变了。
     *
     * 返回句柄：调用方（`SettingsRepository`）在进程生命周期里持有它即可，
     * 需要热重装时 close 掉，避免监听器叠加。
     */
    fun watch(onChange: (String?) -> Unit): AutoCloseable = backend.watch(onChange)
}
