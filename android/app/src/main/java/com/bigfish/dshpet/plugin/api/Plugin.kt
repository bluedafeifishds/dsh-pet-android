package com.bigfish.dshpet.plugin.api

/**
 * 插件主类必须实现的接口（`manifest.json` 的 `entryClass` 指向它）。
 *
 * ## 生命周期（宿主保证的顺序）
 *
 * ```
 * 新实例 → onLoad(context) → （宿主按需调用扩展点方法）… → onUnload() → 丢弃实例
 * ```
 *
 * - **`onLoad` 里不许做耗时的事**（读文件、开线程、算余额都别放这里）：它跑在宿主的插件线程上，
 *   有硬超时（见 `PluginHost` 的调用隔离），超时会被判"无响应"。
 * - **`onUnload` 可能不被调用**：进程被杀、插件被强制停用时不会走它。所以插件**不许依赖**
 *   `onUnload` 做落盘之类的关键清理 —— 需要持久化的东西要在写入那一刻就写完。
 * - **同一时刻只有一个实例**。宿主不做热更新，重载 = 卸载 + 重新 new。
 *
 * ## 为什么没有 `suspend`
 *
 * 这些方法**全部是阻塞的普通方法**。理由：`suspend` 的 `Continuation` ABI 在 Kotlin 小版本之间
 * 并不稳定，而插件作者用哪个 Kotlin 版本编译我们控制不了 —— 一旦对不上，症状是"装上了、一调就崩"，
 * 排查成本极高。异步需求由宿主承担（宿主在自己线程上调它，并加超时），插件实现只要一个普通函数。
 */
interface Plugin {
    /** 插件被启用后调用一次。**不许抛异常**（抛了会被归类上报并判加载失败）。 */
    fun onLoad(context: PluginContext)

    /** 插件被停用/卸载前调用（不保证一定被调用，见类注释）。 */
    fun onUnload()
}

/**
 * 插件能看到的全部宿主接口。
 *
 * ## ⚠️ 这里**故意没有 `android.content.Context`**，而且永远不许加
 *
 * 给了 `Context` 就等于把 `getFilesDir` / `SharedPreferences` / `startActivity` / `getSystemService`
 * 全送出去 —— 权限门面瞬间变成摆设（插件绕开门面直接用 Android API 就行）。
 *
 * 插件需要什么，只能**在这里加一个方法**，由宿主代为执行、并由门面查权限。
 * 「加一个方法」这件事本身就是审查点：它会被所有插件看到，且发布后不许改签名。
 *
 * ## 199 / 0.18.12 新增的五条**动作通道**（全部是加法，签名一个没动）
 *
 * | 成员 | 要的权限 | 一句话 |
 * | --- | --- | --- |
 * | [speech] | `SPEECH` | 让母宠说一句（气泡 + 语音；隐藏期间会被静音 ⇒ `Muted`） |
 * | [sound] | `SOUND` | 播宿主内置音效（目前只有 `click`） |
 * | [animation] | `ANIMATION` | 播当前形象的一个动作（只支持播一次） |
 * | [notify] | `NOTIFY` | 发系统通知（同 `key` 覆盖；13+ 没授通知权限 ⇒ `NeedsSystem`） |
 * | [files] | `FILES` | 插件自己的私有目录（单层文件名、单文件 1 MB、合计 4 MB） |
 *
 * 五项都给"不可用"的默认实现，理由与 [net] 完全相同：**加成员不许让已编译的插件崩**。
 */
interface PluginContext {
    /** 插件 id（等于 manifest 里的 `id`），给日志与自述用。 */
    val pluginId: String

    /** 写一行日志（宿主会统一加前缀并限流；插件写多了不会刷爆 logcat）。 */
    fun log(message: String)

    /**
     * 网络入口（**宿主代发**）。默认是 [PluginNet.Unavailable]，宿主启用插件时才会换成真的实现。
     *
     * 为什么给默认值：接口一旦加成员，所有已存的假实现（含单测里的匿名对象）都会编译不过；
     * 给一个"永远不可用"的默认实现，既保住二进制兼容的语义，又**失败是可见的**（拿到 Unavailable 而不是抛异常）。
     */
    val net: PluginNet
        get() = PluginNet.Unavailable

    /**
     * 读一个**插件设置项**的值（作者在 `manifest.json` 的 `settings` 里声明，用户在应用里填）。
     *
     * 返回值 = 用户填的 ?: 作者写的默认值 ?: `null`（没声明这个 key 也是 `null`）。
     *
     * ## 为什么必须带默认实现：`AbstractMethodError`
     *
     * 已编译的旧插件里，它的 `PluginContext` 匿名实现**没有这个方法**。接口加成员后，
     * 运行到插件内部调 `context.setting(...)` 时才会在**调用点**抛 `AbstractMethodError` ——
     * 那不是"加载失败"（宿主拦得住），而是栈落在插件里的一次崩溃。给一个返回 `null` 的默认实现，
     * 旧插件的行为是"读不到设置"，可见且可解释。
     *
     * ## 只在 `onLoad` 里读
     *
     * 宿主在**启用时读一次**落成闭包（保存设置后靠"停用 + 启用"重建 session）。理由：
     * 每次调用都读盘 = 插件线程上的同步 IO，而 `onLoad` 之后的值变化对插件不可见是**已知且写清**的契约
     * —— 界面不许写"立即生效"。
     */
    fun setting(key: String): String? = null

    /**
     * 替插件说话（[Permission.SPEECH]）。默认 [SpeechChannel.Unavailable]。
     *
     * 只在母宠身上生效，且桌宠被「应用内隐藏」或暂停时会被**静音**（拿到 `SpeakResult.Muted`）——
     * 那不是错误，是宿主在保护"隐藏期间不出声"这条用户要求。
     */
    val speech: SpeechChannel
        get() = SpeechChannel.Unavailable

    /** 播宿主内置音效（[Permission.SOUND]）。默认 [SoundChannel.Unavailable]。 */
    val sound: SoundChannel
        get() = SoundChannel.Unavailable

    /** 请宿主播动作（[Permission.ANIMATION]）。默认 [AnimationChannel.Unavailable]。 */
    val animation: AnimationChannel
        get() = AnimationChannel.Unavailable

    /** 发系统通知（[Permission.NOTIFY]，Android 13+ 还要系统通知权限）。默认 [NotifyChannel.Unavailable]。 */
    val notify: NotifyChannel
        get() = NotifyChannel.Unavailable

    /** 插件自己的私有目录（[Permission.FILES]）。默认 [PluginFiles.Unavailable]。 */
    val files: PluginFiles
        get() = PluginFiles.Unavailable
}
