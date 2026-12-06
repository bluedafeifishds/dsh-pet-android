package com.bigfish.dshpet.plugin.api

/**
 * 插件能向宿主索取的**五个动作通道**（199 / 0.18.12 新增）。
 *
 * ## 为什么是五个独立接口，而不是一个 `PluginCapabilities`
 *
 * 每一条对应一条 [Permission]：门面按通道逐项查权限，用户可以在授权页单独关掉其中一条
 * （"能说话"和"能发通知"是两种不同性质的事，合成一个开关就没法只给一半）。
 *
 * ## 五个都有 `Unavailable` 兜底，理由与 [PluginContext.net] 完全相同
 *
 * `PluginContext` 已经发布，**加成员必须带默认实现**：否则已编译的旧插件在它自己的
 * `PluginContext` 匿名实现里没有这个成员，运行到调用点会抛 `AbstractMethodError`
 * —— 那是栈落在插件里、宿主拦不住的一次崩溃。给 `Unavailable` 之后，
 * 旧插件拿到的是"这个能力现在不可用"这个**可见**结局。
 *
 * ## 结果类型全部是 `sealed`
 *
 * 照 [NetReply] 的形状：插件作者不该需要判断 `ok == true && error == null`。
 * 每个结局都必须能变成一句人话（项目文案红线）。
 */

/** 替插件说话（气泡 + 语音）。宿主**只作用于母宠**。 */
interface SpeechChannel {
    /**
     * 提交一句话。**同步返回"受理/被拒"，不等它播完**。
     *
     * 为什么不给 `on_finished` 回调：插件拿到回调就等于拿到"宿主什么时候回来找我"的控制权，
     * 一个烂插件能让宿主不停唤醒（`Plugin.kt` 的契约：全部阻塞普通方法、插件不持有回调）。
     *
     * @param durationMs 气泡最短停留时间；实际时长取它和真实音频时长的较大者。
     */
    fun speak(text: String, durationMs: Long = SPEECH_DEFAULT_MS): SpeakResult

    /**
     * 取消**本插件**还没说完的语音。
     *
     * 只掐插件来源的那一句：宿主的账本键是 `plugin:<id>`，用户自己在音色页点的试听
     * 与宠物自己的碎碎念**不会被误杀**（误杀的观感是"音频坏了"）。
     */
    fun cancel()

    /** 没接实现时的兜底：调 `speak` 得到 [SpeakResult.Unavailable]。 */
    object Unavailable : SpeechChannel {
        override fun speak(text: String, durationMs: Long): SpeakResult = SpeakResult.Unavailable
        override fun cancel() = Unit
    }

    companion object {
        /** 一句话的默认气泡时长（与 `PhraseBook` 里短句那一档同量级）。 */
        const val SPEECH_DEFAULT_MS = 4_000L
    }
}

/** 一次"替我说话"的结局。 */
sealed class SpeakResult {
    /** 宿主受理了（已排进主线程，不是说完了）。 */
    data object Accepted : SpeakResult()

    /** 用户没把这个权限授给这个插件。 */
    data object Denied : SpeakResult()

    /** 桌宠此刻不该出声（应用内隐藏 / 用户暂停）—— 宿主静音，不是错误。 */
    data object Muted : SpeakResult()

    /** 宿主没有可用的说话实现，或文本本身不合法。 */
    data class Failed(val reason: String) : SpeakResult()

    /** 没接实现（单测 / 服务没在跑）。 */
    data object Unavailable : SpeakResult()
}

/**
 * 播一段宿主**内置**音效。
 *
 * ⚠️ 只支持宿主自带的样本（目前是 `click`，即点击音效）。插件**不能**让它播自己的音频文件：
 * 那需要一套素材导入 / 体积上限 / 解码预算，属于另一件事（见 `SPEC` §五 的 `FILES` 边界）。
 * 名字不认识一律 [PlayResult.Failed]，**不静默**。
 */
interface SoundChannel {
    fun play(name: String): PlayResult

    object Unavailable : SoundChannel {
        override fun play(name: String): PlayResult = PlayResult.Unavailable
    }
}

/** 请宿主播一段动作（按动作名或 id 在当前形象的动作表里匹配）。 */
interface AnimationChannel {
    /**
     * @param loop 目前**只支持 false**。`true` 会返回 [PlayResult.Failed]：
     *   引擎的 `playClip` 是"按住姿势播到片长 + 0.25s 再回待机"，没有"无限循环"这个形状；
     *   假装支持（把 true 当 false 跑）就是让插件以为它拿到了循环播放。
     */
    fun play(name: String, loop: Boolean = false): PlayResult

    object Unavailable : AnimationChannel {
        override fun play(name: String, loop: Boolean): PlayResult = PlayResult.Unavailable
    }
}

/** 一次播放（音效 / 动作）的结局。 */
sealed class PlayResult {
    /**
     * 宿主**受理了**（已排进主线程去播；不是说一定播完了）。
     *
     * 与 [SpeakResult.Accepted] 同一语义：播放是异步的，宿主不会为它把插件线程挂住。
     * 真正失败（没这个样本、引擎此刻拒绝）看 `logcat`，插件不该等一个回调。
     */
    data object Ok : PlayResult()

    /** 用户没把这条权限授给这个插件。 */
    data object Denied : PlayResult()

    /** 名字不认识 / 引擎此刻拒绝（暂停、拖拽中、抛掷中）。`reason` 是给用户看的短句。 */
    data class Failed(val reason: String) : PlayResult()

    data object Unavailable : PlayResult()
}

/**
 * 发一条系统通知。
 *
 * ## `key` 是**去重键**，语义是"同一件事"
 *
 * 同一个 `key` 再发一次 = **覆盖**原来那条，不叠加。一条待办用一个 key；
 * 若所有提醒共用一个 key，用户只能看到最后一条 —— 这条契约必须写在插件侧文档里。
 */
interface NotifyChannel {
    fun post(key: String, title: String, body: String): NotifyResult

    object Unavailable : NotifyChannel {
        override fun post(key: String, title: String, body: String): NotifyResult = NotifyResult.Unavailable
    }
}

/** 一次通知投递的结局。 */
sealed class NotifyResult {
    data object Ok : NotifyResult()

    /** 用户没把「发送提醒」授给这个插件。 */
    data object Denied : NotifyResult()

    /** 系统那一级没有（Android 13+ 没授通知权限）：界面据此引导去授权，**不许静默丢**。 */
    data object NeedsSystem : NotifyResult()

    /** 宿主没有通知实现（服务没在跑）。 */
    data object Unavailable : NotifyResult()

    /** 参数不合法（空 key / 超长标题）。 */
    data class Failed(val reason: String) : NotifyResult()
}

/**
 * 插件**自己的一个目录**。
 *
 * ## 绝不给 `File` / `getFilesDir()` / SAF URI
 *
 * 给了任何一个，都等于把整个应用私有目录送出去 —— 权限门面当场作废。
 * 与 `PluginContext` 永远不加 `Context` 是同一条理由。
 *
 * ## `name` 只允许单层文件名
 *
 * 含 `/`、`\`、`..`、空串、`.` 一律**拒绝**（不是截断：截断会把 `../x` 悄悄变成 `x`，
 * 调用方还以为写成功了）。单文件 1 MB、单插件合计 4 MB，撞上限明确返回 false。
 */
interface PluginFiles {
    /** 不存在返回 null；名字不合法也返回 null。 */
    fun read(name: String): ByteArray?

    /** 写一个文件（覆盖）。名字不合法、超上限、落盘失败都返回 false。 */
    fun write(name: String, bytes: ByteArray): Boolean

    /** 这个插件目录下的文件名（不含子目录 —— 本来也不可能有）。 */
    fun list(): List<String>

    /** 删掉一个文件；删到了返回 true（不存在返回 false）。 */
    fun delete(name: String): Boolean

    object Unavailable : PluginFiles {
        override fun read(name: String): ByteArray? = null
        override fun write(name: String, bytes: ByteArray): Boolean = false
        override fun list(): List<String> = emptyList()
        override fun delete(name: String): Boolean = false
    }
}
