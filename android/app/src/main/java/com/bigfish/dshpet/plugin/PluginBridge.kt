package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.NotifyResult
import com.bigfish.dshpet.plugin.api.PlayResult
import com.bigfish.dshpet.plugin.api.SpeakResult

/**
 * **宿主 → 应用侧**的桥：插件那五个通道真正干活的那一端。
 *
 * ## 为什么需要这一层
 *
 * `PluginHost` 是纯 JVM 的（`DexClassLoader` 都被抽成了工厂，单测能整条跑）；
 * 而"说话/播音效/播动作/发通知"全部落在 `PetOverlayService` 与 Android API 上。
 * 直接让 `PluginHost` 依赖 `Context` 会把插件宿主从"可单测"变成"只能在设备上验"。
 *
 * ## 谁注册它
 *
 * `PetOverlayService.onCreate` 注册、`onDestroy` 注销，**现读不缓存**
 * （[current] 每次取值）：服务停掉之后插件必须立刻退化成 [Unavailable]，
 * 缓存一份就是把"服务已经没了"藏起来。
 *
 * ## 这不是"第三份状态"
 *
 * 这里只存**一个引用**，没有任何从别处派生出来的状态：
 * 谁在说话、`inAppHidden` 是真是假、通知发了几条，统统还在它们原来的唯一主人那里。
 *
 * ## 实现方（服务）必须遵守的两条
 *
 * 1. **不能阻塞主线程**：这些方法可能被插件线程直接调用，凡是要碰引擎/视图的一律
 *    `handler.post` 到主线程，然后立刻返回"受理"（`SpeakResult.Accepted` / `PlayResult.Ok`）。
 *    真结果进日志，**不许谎报到结果类型里**。
 * 2. **必须在内部再查一次"此刻能不能"**：桥被调用时状态可能已经变了（比如正在隐藏），
 *    它返回 `Muted` 之类的结局，宿主原样转给插件。
 */
interface PluginBridge {

    /**
     * 桌宠此刻**能不能说话**（服务侧 = `!inAppHidden`，即 `ModuleHost.petSpeechAllowed()`）。
     *
     * 它是插件语音的闸门：插件语音不经过 `SpeechModule.speakState`（198 的闸门只管那四条
     * 自动发起方），是**第五条**。闸门必须在这里问，不能在执行方（`showPhrase`）拦 ——
     * 那会连用户自己在音色页点的试听一起砍，观感是"音频坏了"。
     *
     * 没有服务（[Unavailable]）时返回 true：那种情况下 `speak` 已经返回 `Unavailable` 了，
     * 再谎报"被静音"会让插件去查一个不存在的静音开关。
     */
    fun speechAllowed(): Boolean

    /** 替插件说话（宿主侧会落到母宠的气泡 + 语音）。 */
    fun speak(pluginId: String, text: String, durationMs: Long): SpeakResult

    /** 只取消**这个插件来源**的那一句；用户试听与宠物自己的碎碎念不受影响。 */
    fun cancelSpeech(pluginId: String)

    /** 播宿主内置音效。 */
    fun playSound(pluginId: String, name: String): PlayResult

    /** 请宿主播动作。 */
    fun playAnimation(pluginId: String, name: String, loop: Boolean): PlayResult

    /** 发系统通知（Android 13+ 未授通知权限时返回 [NotifyResult.NeedsSystem]）。 */
    fun postNotification(pluginId: String, key: String, title: String, body: String): NotifyResult

    /** 没有服务时的兜底：一切都"不可用"，且**零副作用**。 */
    object Unavailable : PluginBridge {
        // 没有服务时"能不能说话"这个问题没有意义（`speak` 会返回 Unavailable），
        // 报 true 而不是 false：false 会让插件以为它撞上了一道真实的静音闸门。
        override fun speechAllowed(): Boolean = true

        override fun speak(pluginId: String, text: String, durationMs: Long): SpeakResult =
            SpeakResult.Unavailable

        override fun cancelSpeech(pluginId: String) = Unit

        override fun playSound(pluginId: String, name: String): PlayResult = PlayResult.Unavailable

        override fun playAnimation(pluginId: String, name: String, loop: Boolean): PlayResult =
            PlayResult.Unavailable

        override fun postNotification(
            pluginId: String,
            key: String,
            title: String,
            body: String,
        ): NotifyResult = NotifyResult.Unavailable
    }

    companion object {
        @Volatile
        private var installed: PluginBridge? = null

        /** 服务起来时注册（后注册的覆盖之前的：服务只可能有一个实例）。 */
        fun install(bridge: PluginBridge) {
            installed = bridge
        }

        /** 服务销毁时注销；只清自己装的那一份（避免把别人刚装上的抹掉）。 */
        fun uninstall(bridge: PluginBridge) {
            if (installed === bridge) installed = null
        }

        /** **现读**：没装时返回 [Unavailable]。 */
        fun current(): PluginBridge = installed ?: Unavailable
    }
}
