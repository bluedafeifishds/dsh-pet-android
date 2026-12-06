package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.BalanceProvider
import com.bigfish.dshpet.plugin.api.Capability
import com.bigfish.dshpet.plugin.api.FeedController
import com.bigfish.dshpet.plugin.api.NotifyResult
import com.bigfish.dshpet.plugin.api.Permission
import com.bigfish.dshpet.plugin.api.PlayResult
import com.bigfish.dshpet.plugin.api.Plugin
import com.bigfish.dshpet.plugin.api.PluginContext
import com.bigfish.dshpet.plugin.api.SpeakResult
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 造类加载器的方式（默认是 Android 的 `DexClassLoader`；单测注入普通 ClassLoader）。 */
fun interface ClassLoaderFactory {
    fun create(dexPath: String, parent: ClassLoader): ClassLoader
}

/**
 * 插件**宿主**：加载、调用、停用。
 *
 * ## 三条防线（缺一条这个系统就是"看着安全"）
 *
 * 1. **父加载器必须是宿主**：插件要能实现 `Plugin` / `BalanceProvider`，就必须看得见宿主的接口类。
 *    代价是插件理论上能反射到宿主任何 public 类 —— 所以隔离靠门面（[PluginGate]），**不靠类加载器**。
 * 2. **调用有硬超时**：非 `suspend` = 调用是阻塞的，一个 `while(true)` 会把线程占死。
 *    每次调用都在**宿主自留的**单线程 executor 上跑，`Future.get(timeout)` 兜住。
 *    ⚠️ **绝不允许在主线程上 `get()`**：2 秒已是 ANR 阈值（5 秒）的 40%，主线程等一次就是半个 ANR。
 * 3. **停用要说实话**：`Future.cancel(true)` 只是设中断标志，插件不检查就继续跑，而 Android **无法强杀线程**。
 *    所以停用时若线程仍存活，只能**弃掉这条 session 的线程**（新建一条），并且 UI 上标
 *    「已停用（有残留线程在运行）」—— **不能显示一个干净的"已停用"**。
 *
 * ## 纯 JVM 可测
 *
 * 唯一 Android 依赖（`DexClassLoader`）被 [ClassLoaderFactory] 抽走了，所以本类能在单测里
 * 用普通 `ClassLoader` 跑完整的 加载 → 调用 → 超时 → 停用 流程。
 */
class PluginHost(
    private val registry: PluginRegistry,
    private val gate: PluginGate,
    private val loaderFactory: ClassLoaderFactory,
    private val hostVersionCode: Int,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * 宿主代发的网络实现（`HttpURLConnection`）。**注入**而不是直接 new：
     * ①单测里不能真联网；②将来换实现只改一处；③"没配"时插件拿到的是 Unavailable 而不是异常。
     */
    private val httpFetch: (String) -> com.bigfish.dshpet.plugin.api.NetReply = {
        com.bigfish.dshpet.plugin.api.NetReply.Unavailable
    },
    /**
     * 设置值仓库。`enable()` 时**读一次**落成闭包给 `PluginContext.setting(key)`；
     * 卸载时删掉这个插件的文件。默认值只为单测省事（不落盘 ⇒ 永远是默认值）。
     */
    private val settingsStore: PluginSettingsStore = PluginSettingsStore(registry.filesDir()),
    /**
     * 插件私有目录（`files/plugins/data/<id>/`）。与 [settingsStore] 同源 `filesDir`，
     * 卸载时一起删 —— 两套目录各删各的就会留孤儿。
     */
    private val dataStore: PluginDataStore = PluginDataStore(registry.filesDir()),
) {

    /** 一次成功加载的会话：插件实例 + 它的类加载器 + 用的那条线程。 */
    private class Session(
        val id: String,
        val plugin: Plugin,
        val loader: ClassLoader,
        val executor: java.util.concurrent.ExecutorService,
        /** 这个插件的调用超时（联网插件 15s、其余 2s）。**每个 session 记一份**，别在调用时现查登记表。 */
        val callTimeoutMs: Long,
    ) {
        /** 停用后是否还有线程活着（线程名带 session 序号，用于如实上报）。 */
        var residualThreads: Int = 0
    }

    private val sessions = mutableMapOf<String, Session>()

    /** 连续失败次数（超时/抛异常）。达到 [PluginTimeouts.MAX_CONSECUTIVE_FAILURES] 自动停用。 */
    private val failures = mutableMapOf<String, Int>()

    /** 被自动停用的插件 → 原因（给界面显示"为什么它自己停了"）。 */
    private val autoDisabled = mutableMapOf<String, String>()

    private var sessionSeq = 0

    /**
     * 调度线程池：只用来等（`future.get(timeout)` 跑在这里），不执行插件代码。
     * 插件代码永远在各自 session 的单线程上跑，这样一个插件卡死不会拖住别的插件。
     */
    private val supervisor = Executors.newCachedThreadPool(daemonFactory("dsh-plugin-call"))

    fun autoDisabledReason(id: String): String? = autoDisabled[id]

    /** 手动读余额还要等多久（0 = 可以读）；界面用它把"被节流"讲清楚。 */
    fun pullCooldownMs(id: String): Long = gate.pullCooldownRemainingMs(id)

    fun isLoaded(id: String): Boolean = sessions.containsKey(id)

    fun loadedIds(): Set<String> = sessions.keys.toSet()

    /** 加载并启用（幂等：已加载就返回成功）。 */
    fun enable(id: String): PluginResult<Unit> {
        sessions[id]?.let { return PluginResult.Ok(Unit) }
        val record = registry.current().find(id)
            ?: return PluginResult.Fail(PluginError.LOAD_FAILED, "这个插件已经不在了")
        val dexDir = File(record.dexPath.takeIf { it.isNotEmpty() } ?: registry.dexDir(id).path)
        if (!dexDir.isDirectory) {
            return PluginResult.Fail(PluginError.LOAD_FAILED, "插件代码不见了（${record.name}），请重新导入")
        }
        // 多 dex（dsh339）：**递归**扫安装目录。包格式允许 `libs/classes2.dex`，只扫顶层会
        // 把子目录里的 dex 当不存在（只放一个 ⇒ LOAD_FAILED；根目录 + 子目录并存 ⇒ 静默丢第二个）。
        // 顺序：顶层优先，再按目录深度、文件名 —— 多 dex 的同名类以先出现的为准。
        val dexFiles = dexDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".dex", true) }
            .sortedWith(
                compareBy(
                    { it.relativeTo(dexDir).path.count { ch -> ch == File.separatorChar } },
                    { it.name },
                ),
            )
            .toList()
        if (dexFiles.isEmpty()) {
            return PluginResult.Fail(PluginError.LOAD_FAILED, "插件包里没有代码（缺 classes.dex）")
        }

        val seq = ++sessionSeq
        val executor = Executors.newSingleThreadExecutor(daemonFactory("dsh-plugin-$id-$seq"))
        // ⚠️ Android 14+ 的**硬限制**：`DexClassLoader` 拒绝加载「可写」的 dex 文件，报
        // `SecurityException: Writable dex file '…' is not allowed.`（防运行时代码注入）。
        // 我们的安装器解包出来的文件默认是 600（属主可写），所以**每次加载前都要清掉写权限**。
        // 放在这里而不是只放在安装器：升级包会重新解出一份新的可写 dex，而已经装在设备上的旧插件
        // 不会再走一次安装 —— 两道都做才自愈。
        for (dex in dexFiles) {
            if (dex.canWrite()) {
                // 清不掉也不能不加载：真机上 vendor 分区的 owner 可能就是不给改，那时让它去撞
                // 上面那条 SecurityException，界面会把原文显示出来（比静默失败好）。
                dex.setWritable(false, false)
            }
        }
        // 多 dex：DexClassLoader 认 `pathSeparator` 分隔的列表，不是只认第一个。
        // （spec 第二章承诺了 `libs/classes2.dex` 可选，实现必须跟上，否则文档骗人。）
        val dexPath = dexFiles.joinToString(File.pathSeparator) { it.path }
        val loader: ClassLoader
        try {
            loader = loaderFactory.create(dexPath, PluginHost::class.java.classLoader!!)
        } catch (error: Throwable) {
            executor.shutdownNow()
            return PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "插件代码加载失败（${error.javaClass.simpleName}：${error.message.orEmpty().take(120)}）",
            )
        }
        // 注意这里是 try/catch 而不是 `runCatching { ... ?: return ... }`：
        // `runCatching` 是 inline，里面的 `return` 会变成**非局部返回**，直接从 enable() 退出，
        // 于是 `executor.shutdownNow()` 一次都不会执行 —— 每写错一个入口类就泄漏一条常驻线程。
        val plugin: Plugin
        try {
            val instance = loader.loadClass(record.entryClass).getDeclaredConstructor().newInstance()
            plugin = instance as? Plugin
                ?: run {
                    executor.shutdownNow()
                    return PluginResult.Fail(
                        PluginError.LOAD_FAILED,
                        "插件入口 ${record.entryClass} 没有实现 Plugin 接口",
                    )
                }
        } catch (error: Throwable) {
            executor.shutdownNow()
            return PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "插件入口加载失败（${error.javaClass.simpleName}：${error.message.orEmpty().take(60)}）",
            )
        }

        // 联网插件给 15s：一个全局 2 秒会把它们在"用户什么都没做错"的情况下判成超时，
        // 而超时会累计到"连续 3 次自动停用"里 —— 那等于把联网插件写死成不可用。
        val networked = record.granted.any { it.startsWith(com.bigfish.dshpet.plugin.api.NetworkPermission.PREFIX) }
        val session = Session(
            id = id,
            plugin = plugin,
            loader = loader,
            executor = executor,
            callTimeoutMs = PluginTimeouts.timeoutFor(Capability.BALANCE, networked),
        )
        sessions[id] = session
        // dsh339：**先标已启用、再跑 onLoad**（失败在下面 Fail 分支回滚）。
        // 199 版及以前是"onLoad 成功后才 setEnabled(true)"，于是插件在自己的 onLoad 里调任何
        // 通道都会被门卫判成 `DISABLED` —— 作者连自己的权限都探不出来，文档还得专门教人绕开。
        // 改成"提前标记 + 失败回滚"后，onLoad 期间的调用按授权如实回答；代价是 onLoad 失败时
        // 必须确保回滚（见 Fail 分支），否则会留下"登记表说已启用、却没有 session"的假状态。
        registry.setEnabled(id, true)
        // 设置值**启用时读一次**：用户填的 ?: 作者声明的默认值 ?: null。
        // 读盘放在这里（而不是每次 setting() 都读）⇒ 插件线程上没有同步 IO；
        // 代价是"改了值要停用再启用"，这条契约写在 PluginContext.setting 的 KDoc 里。
        val settings = resolveSettings(record)
        // onLoad 同样要超时：插件在这里同步做重活是最常见的写法。
        val context = object : PluginContext {
            override val pluginId: String = id
            override fun setting(key: String): String? = settings[key]
            // 显式指向宿主那个 sink：不写 this@ 的话 `log` 会解析到插件自己的 log 方法（自我递归，编译期就报类型循环）。
            override fun log(message: String) {
                this@PluginHost.log("[$id] ${message.take(200)}")
            }

            /**
             * 联网门面。**三道检查在真正发请求之前做完**：域名没授权 ⇒ 一个字节都不发。
             *
             * 日志要能回答"哪个插件、请求哪个域名、被拒还是超时"（用户口径：出问题要能查）。
             */
            override val net: com.bigfish.dshpet.plugin.api.PluginNet =
                object : com.bigfish.dshpet.plugin.api.PluginNet {
                    override fun get(url: String): com.bigfish.dshpet.plugin.api.NetReply {
                        val host = runCatching { java.net.URI(url).host }.getOrNull()
                            ?: return com.bigfish.dshpet.plugin.api.NetReply.Failed("这个网址不合法")
                        val deny = gate.checkNetwork(id, host)
                        if (deny != null) {
                            this@PluginHost.log("[$id] net denied host=$host reason=${deny.name}")
                            return com.bigfish.dshpet.plugin.api.NetReply.Denied
                        }
                        val reply = try {
                            httpFetch(url)
                        } catch (error: Throwable) {
                            com.bigfish.dshpet.plugin.api.NetReply.Failed(
                                "${error.javaClass.simpleName}：${error.message.orEmpty().take(80)}",
                            )
                        }
                        val verdict = when (reply) {
                            is com.bigfish.dshpet.plugin.api.NetReply.Ok -> "ok ${reply.status} ${reply.body.length}B"
                            is com.bigfish.dshpet.plugin.api.NetReply.Denied -> "denied"
                            is com.bigfish.dshpet.plugin.api.NetReply.Failed -> "failed ${reply.reason}"
                            com.bigfish.dshpet.plugin.api.NetReply.Unavailable -> "unavailable"
                        }
                        this@PluginHost.log("[$id] net host=$host -> $verdict")
                        return reply
                    }
                }

            // ---- 199 / 0.18.12：五条新通道。全库只有这一处 PluginContext 实现，
            // 所以"漏查权限"这种错只可能在这里发生一次；五个通道统一走 `channelDeny`。

            override val speech: com.bigfish.dshpet.plugin.api.SpeechChannel =
                object : com.bigfish.dshpet.plugin.api.SpeechChannel {
                    override fun speak(text: String, durationMs: Long): SpeakResult {
                        if (channelDeny(id, Permission.SPEECH, "speech")) return SpeakResult.Denied
                        val clean = text.trim()
                        if (clean.isEmpty()) return SpeakResult.Failed("要说的文本是空的")
                        val bridge = PluginBridge.current()
                        if (bridge === PluginBridge.Unavailable) return SpeakResult.Unavailable
                        // 闸门在这里、不在执行方：插件语音是**第五条自动发起方**（198 只管那四条），
                        // 而且放在 `showPhrase` 里会连用户自己的试听一起砍。
                        if (!bridge.speechAllowed()) {
                            this@PluginHost.log("[$id] speech muted: pet is not allowed to speak now")
                            return SpeakResult.Muted
                        }
                        val duration = durationMs.coerceIn(SPEECH_MIN_MS, SPEECH_MAX_MS)
                        return bridge.speak(id, clean.take(SPEECH_MAX_CHARS), duration)
                    }

                    override fun cancel() {
                        val bridge = PluginBridge.current()
                        if (bridge !== PluginBridge.Unavailable) bridge.cancelSpeech(id)
                    }
                }

            override val sound: com.bigfish.dshpet.plugin.api.SoundChannel =
                object : com.bigfish.dshpet.plugin.api.SoundChannel {
                    override fun play(name: String): PlayResult {
                        if (channelDeny(id, Permission.SOUND, "sound")) return PlayResult.Denied
                        if (name.isBlank()) return PlayResult.Failed("音效名是空的")
                        val bridge = PluginBridge.current()
                        if (bridge === PluginBridge.Unavailable) return PlayResult.Unavailable
                        return bridge.playSound(id, name.trim().lowercase())
                    }
                }

            override val animation: com.bigfish.dshpet.plugin.api.AnimationChannel =
                object : com.bigfish.dshpet.plugin.api.AnimationChannel {
                    override fun play(name: String, loop: Boolean): PlayResult {
                        if (channelDeny(id, Permission.ANIMATION, "animation")) return PlayResult.Denied
                        if (name.isBlank()) return PlayResult.Failed("动作名是空的")
                        // 引擎没有"无限循环"这个形状（`playClip` = 播到片长 + 0.25s 再回待机）。
                        // 把 true 当 false 跑＝让插件以为它拿到了循环播放 ⇒ 明确拒绝，别假装。
                        if (loop) return PlayResult.Failed("暂不支持循环播放，只支持播一次")
                        val bridge = PluginBridge.current()
                        if (bridge === PluginBridge.Unavailable) return PlayResult.Unavailable
                        return bridge.playAnimation(id, name.trim(), loop = false)
                    }
                }

            override val notify: com.bigfish.dshpet.plugin.api.NotifyChannel =
                object : com.bigfish.dshpet.plugin.api.NotifyChannel {
                    override fun post(key: String, title: String, body: String): NotifyResult {
                        if (channelDeny(id, Permission.NOTIFY, "notify")) return NotifyResult.Denied
                        val cleanKey = key.trim()
                        if (cleanKey.isEmpty()) {
                            return NotifyResult.Failed("通知的 key 是空的（同 key 会覆盖，不能省）")
                        }
                        if (title.isBlank()) return NotifyResult.Failed("通知标题是空的")
                        // 超长**拒绝**而不是截断：截断会让插件以为它发的是一整段。
                        if (cleanKey.length > NOTIFY_MAX_KEY) {
                            return NotifyResult.Failed("key 太长（最多 $NOTIFY_MAX_KEY 个字符）")
                        }
                        if (title.length > NOTIFY_MAX_TITLE) {
                            return NotifyResult.Failed("标题太长（最多 $NOTIFY_MAX_TITLE 个字符）")
                        }
                        if (body.length > NOTIFY_MAX_BODY) {
                            return NotifyResult.Failed("正文太长（最多 $NOTIFY_MAX_BODY 个字符）")
                        }
                        val bridge = PluginBridge.current()
                        if (bridge === PluginBridge.Unavailable) return NotifyResult.Unavailable
                        return bridge.postNotification(id, cleanKey, title.trim(), body.trim())
                    }
                }

            override val files: com.bigfish.dshpet.plugin.api.PluginFiles
                // FILES 没有"结局类型"可以报 Denied（读/写/列/删的返回值就是内容本身），
                // 所以未授权时给一个**永远不碰磁盘**的视图：一切都返回空/false。
                // 这是刻意的取舍（`PluginFiles` 的 KDoc 里写明了）：插件不该靠返回值猜授权状态。
                //
                // ⚠️ 必须是 `get()` 而不是一次性赋值：用户关掉「自己的存储空间」之后必须
                // **下一次调用就拒**（"秒切断"），赋值一次等于把授权结果缓存在闭包里。
                get() = if (gate.check(id, Permission.FILES) == null) {
                    dataStore.filesFor(id)
                } else {
                    com.bigfish.dshpet.plugin.api.PluginFiles.Unavailable
                }
        }
        // onLoad 有自己的常数：它跟"余额多久超时"是两件事，别共用（共用会在给 BALANCE 调超时时
        // 悄悄改掉加载的超时）。
        val result = callOnSession(session, PluginTimeouts.LOAD_TIMEOUT_MS) { plugin.onLoad(context) }
        when (result) {
            is PluginResult.Ok -> {
                failures.remove(id)
                autoDisabled.remove(id)
                return PluginResult.Ok(Unit)
            }

            is PluginResult.Fail -> {
                sessions.remove(id)
                runCatching { executor.shutdownNow() }
                // 回滚「提前标记」（dsh339）：成功路径不再 setEnabled，所以失败路径这一句就是
                // 唯一的回滚点 —— 删掉它等于把插件永久留在"已启用但没 session"的假状态。
                registry.setEnabled(id, false)
                return result
            }
        }
    }

    /**
     * 停用。
     *
     * 返回**残留线程数**：> 0 时界面必须写「已停用（有残留线程在运行）」。
     * 这不是洁癖 —— `cancel(true)` 对不检查中断的插件无效，而 Android 无法强杀线程，
     * 所以"停用成功"和"线程结束"是两件事，把它们混为一谈就是假防护。
     */
    fun disable(id: String): Int {
        val session = sessions.remove(id) ?: run {
            registry.setEnabled(id, false)
            return 0
        }
        // onUnload 给更短的超时：用户点了「停用」，按钮不该卡 2 秒。
        // 而且 disable() 会被 noteFailure() 调用 —— 插件已经连续失败 3 次了，不该在最该快的地方最慢。
        runCatching { callOnSession(session, PluginTimeouts.UNLOAD_TIMEOUT_MS) { session.plugin.onUnload() } }
        session.executor.shutdownNow()
        val drained = runCatching { session.executor.awaitTermination(300, TimeUnit.MILLISECONDS) }
            .getOrDefault(false)
        registry.setEnabled(id, false)
        if (!drained) {
            // 线程还在跑：弃掉这条 session 的 executor（不再登记），下次启用会新建一条。
            session.residualThreads = 1
            log("[$id] 停用后仍有残留线程（插件不检查中断），已弃用该线程")
            return 1
        }
        return 0
    }

    /**
     * 这个插件**此刻**能读到的设置值 = 用户填的 ?: 作者声明的默认值（没有默认值就不放进表）。
     *
     * ## 默认值从哪来：重读安装目录里的 `manifest.json`
     *
     * 登记表只存 `settingsCount`（给界面判"这行要不要画"用），**不存声明本身** ——
     * 存一份就等于同一件事有两个真相（包里的清单 vs 登记表里的快照），升级后必然漂移。
     * 安装目录里那份 `manifest.json` 是作者原样交付的东西，读它最诚实。
     *
     * 读不到/解析失败 ⇒ **空表**（插件拿到 null，按"没设置"处理）。不因此拒载：
     * 设置项缺失是功能降级，插件的其它能力还能用。
     */
    private fun resolveSettings(record: PluginRecord): Map<String, String> {
        if (record.settingsCount <= 0) return emptyMap()
        val manifestFile = File(record.dexPath, PluginArchive.MANIFEST)
        val text = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull()
        if (text == null) {
            log("[${record.id}] settings: `manifest.json` 不在安装目录，按没有设置处理")
            return emptyMap()
        }
        val specs = when (val parsed = PluginManifest.parse(text, hostVersionCode)) {
            is PluginResult.Ok -> parsed.value.settings
            is PluginResult.Fail -> {
                log("[${record.id}] settings: 清单读不出设置项（${parsed.error}），按没有设置处理")
                return emptyMap()
            }
        }
        val stored = settingsStore.read(record.id)
        val resolved = LinkedHashMap<String, String>()
        for (spec in specs) {
            val value = stored[spec.key] ?: spec.default ?: continue
            resolved[spec.key] = value
        }
        return resolved
    }

    /** 卸载：先停用再删登记和代码目录。 */
    fun uninstall(id: String): Int {
        val residual = disable(id)
        registry.remove(id)
        registry.dexDir(id).deleteRecursively()
        // 设置值跟着插件一起走：留着就是孤儿文件，而且同 id 重装会"继承"上一个版本的设置。
        settingsStore.delete(id)
        // 插件自己的数据同理（199）：目录一起删，别留孤儿。
        dataStore.delete(id)
        failures.remove(id)
        autoDisabled.remove(id)
        return residual
    }

    /**
     * 五条新通道共用的门面检查：被拒时打一行原因（`log`），返回"是否被拒"。
     *
     * 收成一处的理由与 `catalogReady()` 相同：**同一个先决条件写五遍就是等着漂移**。
     */
    private fun channelDeny(pluginId: String, permission: Permission, channel: String): Boolean {
        val deny = gate.check(pluginId, permission) ?: return false
        log("[$pluginId] $channel denied reason=${deny.name}")
        return true
    }

    private companion object {
        /** 一句话最长 200 字（气泡放不下更多；截断而不是拒绝，因为说话是可选的装饰）。 */
        const val SPEECH_MAX_CHARS = 200

        /** 气泡最短 0.5 秒（再短用户看不见）。 */
        const val SPEECH_MIN_MS = 500L

        /** 最长 60 秒（超过这个长度一定是插件算错了单位）。 */
        const val SPEECH_MAX_MS = 60_000L

        const val NOTIFY_MAX_KEY = 64
        const val NOTIFY_MAX_TITLE = 120
        const val NOTIFY_MAX_BODY = 600
    }

    /**
     * 拉一次余额（宿主侧入口）—— **异步**。
     *
     * 为什么不是同步方法：同步方法意味着"谁调谁等"，而 `future.get(2s)` 阻塞的是调用方线程。
     * 一句 `host.balance(id)` 写在 UI 层就是半个 ANR（2 秒 = ANR 阈值 5 秒的 40%）。
     * **结构上让主线程拿不到同步结果，比任何"请在后台调用"的注释都可靠。**
     *
     * 返回的 future 在**宿主自己的调度线程**上完成；调用方拿它做
     * `whenComplete { … }` 或 `thenAccept { … }`，永远不用 `get()`。
     */
    fun balance(id: String): CompletableFuture<PluginResult<com.bigfish.dshpet.plugin.api.Balance?>> {
        if (!gate.shouldPullBalance(id)) {
            // 频率没到：直接把上一次的值给界面，**不算失败**（也不占失败计数）。
            return CompletableFuture.completedFuture(PluginResult.Ok(gate.cachedBalance(id)))
        }
        val session = sessions[id]
            ?: return CompletableFuture.completedFuture(
                PluginResult.Fail(PluginError.LOAD_FAILED, "插件没在运行（先启用它）"),
            )
        val provider = session.plugin as? BalanceProvider
            ?: return CompletableFuture.completedFuture(
                PluginResult.Fail(PluginError.LOAD_FAILED, "这个插件说能报余额，但没有实现余额接口"),
            )
        // 结果用 box 带回来：超时之后我们拿不到 block 的返回值（它还在插件线程里跑）。
        val box = arrayOfNulls<PluginResult<com.bigfish.dshpet.plugin.api.Balance?>>(1)
        return callAsync(session, Capability.BALANCE) {
            box[0] = gate.pullBalance(id, provider)
            null
        }.thenApply { outer ->
            val inner = when (outer) {
                is PluginResult.Fail -> {
                    noteFailure(id, outer.message)
                    outer
                }

                is PluginResult.Ok -> box[0]
                    ?: PluginResult.Fail(PluginError.LOAD_FAILED, "插件没有返回结果")
            }
            if (inner is PluginResult.Fail) noteFailure(id, inner.message) else failures.remove(id)
            inner
        }
    }

    /** 问插件"该喂什么"（宿主侧入口）—— 同样异步，理由见 [balance]。 */
    fun nextFood(id: String): CompletableFuture<PluginResult<String?>> {
        val session = sessions[id]
            ?: return CompletableFuture.completedFuture(
                PluginResult.Fail(PluginError.LOAD_FAILED, "插件没在运行（先启用它）"),
            )
        val controller = session.plugin as? FeedController
            ?: return CompletableFuture.completedFuture(
                PluginResult.Fail(PluginError.LOAD_FAILED, "这个插件说能决定喂什么，但没有实现喂食接口"),
            )
        val box = arrayOfNulls<PluginResult<String?>>(1)
        return callAsync(session, Capability.FEED) {
            box[0] = gate.nextFood(id, controller)
            null
        }.thenApply { outer ->
            val inner = when (outer) {
                is PluginResult.Fail -> {
                    noteFailure(id, outer.message)
                    outer
                }

                is PluginResult.Ok -> box[0] ?: PluginResult.Fail(PluginError.LOAD_FAILED, "插件没有返回结果")
            }
            if (inner is PluginResult.Fail) noteFailure(id, inner.message) else failures.remove(id)
            inner
        }
    }

    // ---- 线程与超时 ----------------------------------------------------------

    /**
     * 在**该会话自己的**线程上跑 [block]，带硬超时。
     *
     * 返回 [PluginResult.Fail] 的三种情况都要能被界面区分：
     * 超时（"没有响应"）、抛异常（"执行时出错"）、被中断。
     */
    private fun <T> callOnSession(
        session: Session,
        capability: Capability,
        block: () -> T?,
    ): PluginResult<T?> = callOnSession(session, session.callTimeoutMs, block)

    /**
     * 把"调用 + 等超时"整体丢到**宿主的调度线程**上，立即返回 future。
     *
     * 这样任何一个调用方（尤其 UI 层）都不需要在自己的线程上等，也就不存在"主线程 get 出 ANR"。
     */
    private fun <T> callAsync(
        session: Session,
        capability: Capability,
        block: () -> T?,
    ): CompletableFuture<PluginResult<T?>> {
        val promise = CompletableFuture<PluginResult<T?>>()
        supervisor.execute {
            promise.complete(callOnSession(session, capability, block))
        }
        return promise
    }

    private fun <T> callOnSession(session: Session, timeout: Long, block: () -> T?): PluginResult<T?> {
        val future: Future<T?> = session.executor.submit(Callable { block() })
        return try {
            PluginResult.Ok(future.get(timeout, TimeUnit.MILLISECONDS))
        } catch (timeoutEx: TimeoutException) {
            // 中断它，但**不要假定它会停** —— 停不停是插件的事，我们只负责不再等。
            future.cancel(true)
            PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "插件没有响应（超过 ${timeout} 毫秒没返回）",
            )
        } catch (execEx: ExecutionException) {
            val cause = execEx.cause
            PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "插件执行时出错（${cause?.javaClass?.simpleName ?: "未知"}）",
            )
        } catch (interrupted: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            PluginResult.Fail(PluginError.LOAD_FAILED, "插件调用被中断")
        }
    }

    /** 记一次失败；连续 [PluginTimeouts.MAX_CONSECUTIVE_FAILURES] 次就自动停用（并留下原因给界面）。 */
    private fun noteFailure(id: String, message: String) {
        val count = (failures[id] ?: 0) + 1
        failures[id] = count
        if (count >= PluginTimeouts.MAX_CONSECUTIVE_FAILURES) {
            val residual = disable(id)
            autoDisabled[id] = if (residual > 0) {
                "$message（连续 $count 次，已自动停用；有残留线程在运行）"
            } else {
                "$message（连续 $count 次，已自动停用）"
            }
            log("[$id] 自动停用：$message")
        }
    }

    private fun daemonFactory(name: String): ThreadFactory = ThreadFactory { runnable ->
        Thread(runnable, name).apply { isDaemon = true }
    }
}
