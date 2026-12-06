package com.bigfish.dshpet.plugin

import android.content.Context
import dalvik.system.DexClassLoader
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 插件系统的**进程内唯一入口**（与 `SkinStore` 同一个模式：页面写、服务读，共用一份 `StateFlow`）。
 *
 * ## 为什么要有这一层
 *
 * 上层（UI / 未来的服务消费方）需要的东西横跨四个对象：登记表、门面、宿主、安装器。
 * 让每个页面各 new 一份的后果是**同一个插件在两个页面里状态不一致**（本项目在形象包上已经踩过）。
 * 所以这里只暴露 `install(context)` 之后的单例，并且**所有写操作都经过它**。
 *
 * ## 唯一的 Android 依赖
 *
 * `DexClassLoader` 只在这里出现 —— 它是插件加载器唯一真实现。测试用的替身走 `ClassLoaderFactory`。
 */
object PluginStore {

    /** 安装 / 导入的即时状态（UI 用它显示进度与结论）。 */
    data class UiState(
        /** 正在干的事（null = 空闲）：「正在检查 xxx.zip」「正在安装…」。 */
        val busy: String? = null,
        /** 上一次操作的结果（成功/失败都在这，**带具体原因**）。 */
        val status: String? = null,
        /** 需要用户确认的冲突（null = 没有弹窗）。 */
        val confirm: PluginInstaller.Plan? = null,
    )

    private lateinit var appContext: Context

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var started = false

    lateinit var registry: PluginRegistry
        private set
    lateinit var installer: PluginInstaller
        private set
    lateinit var host: PluginHost
        private set
    lateinit var gate: PluginGate
        private set

    /** 幂等：进程内只真正初始化一次。 */
    fun install(context: Context): PluginStore {
        if (started) return this
        synchronized(this) {
            if (started) return this
            appContext = context.applicationContext
            val filesDir = appContext.filesDir
            registry = PluginRegistry(filesDir).also { it.load() }
            gate = PluginGate(registry)
            installer = PluginInstaller(filesDir, registry, hostVersionCode = hostVersionCode(appContext))
            host = PluginHost(
                registry = registry,
                gate = gate,
                loaderFactory = DexLoaderFactory(appContext),
                hostVersionCode = hostVersionCode(appContext),
                log = { line -> android.util.Log.i("DshPlugin", line) },
                httpFetch = PluginHttp::fetch,
            )
            started = true
            // 上次退出时处于启用态的插件，这次启动要重新加载（类的生命周期随进程）。
            reloadEnabled()
            return this
        }
    }

    /** 重新按登记表加载"启用"的插件（进程重启后必须调一次，否则 enabled=true 却不在运行）。 */
    fun reloadEnabled() {
        for (record in registry.load().entries.filter { it.enabled }) {
            val result = host.enable(record.id)
            if (result is PluginResult.Fail) {
                // 加载失败要把 enabled 归 false，否则界面显示"启用中"而它根本没在跑。
                registry.setEnabled(record.id, false)
            }
        }
    }

    /**
     * 导入一个插件包（回调里已经把"要不要确认"分好了）。
     *
     * 调用方在 IO 线程调它 —— 解包 + 校验都是磁盘活，**不要在 UI 线程调**。
     */
    fun import(
        zip: File,
        acceptUpgrade: Boolean = false,
        acceptReplace: Boolean = false,
    ): PluginInstaller.Result {
        _state.value = _state.value.copy(busy = "正在检查 ${zip.name}", status = null, confirm = null)
        val result = try {
            installer.install(zip, acceptUpgrade = acceptUpgrade, acceptReplace = acceptReplace)
        } finally {
            _state.value = _state.value.copy(busy = null)
        }
        when (result) {
            is PluginInstaller.Result.Done ->
                _state.value = _state.value.copy(
                    status = "装好了：${result.record.name} ${result.record.version}（去详情里授权后才会生效）",
                    confirm = null,
                )

            is PluginInstaller.Result.NeedConfirm ->
                _state.value = _state.value.copy(confirm = result.plan, status = null)

            is PluginInstaller.Result.Fail ->
                _state.value = _state.value.copy(status = result.message, confirm = null)
        }
        return result
    }

    /**
     * **第一级**：设备是否**真的能让应用用**这个权限。
     *
     * 判据是两眼：①清单里声明了 ②[SystemPermission.isGranted] 说能用。
     * 只看①会把危险权限骗成"有"（声明了 `MANAGE_EXTERNAL_STORAGE` ≠ 用户在系统页开了）——
     * 那正好绕回我们定的红线：「①没有」必须置灰 + 去系统设置。
     *
     * 具体怎么判由枚举自己回答（见 `SystemPermission.isGranted`），**这里不许再写一遍 `when`**。
     * 只有宿主查得到：插件拿不到 `Context`。
     */
    fun hasSystemPermission(permission: com.bigfish.dshpet.plugin.api.SystemPermission): Boolean {
        val declared = permission.manifest.isEmpty() || runCatching {
            val info = appContext.packageManager.getPackageInfo(
                appContext.packageName,
                android.content.pm.PackageManager.GET_PERMISSIONS,
            )
            info.requestedPermissions?.contains(permission.manifest) == true
        }.getOrDefault(false)
        if (!declared) return false
        return runCatching { permission.isGranted(appContext) }.getOrDefault(false)
    }

    fun dismissConfirm() {
        _state.value = _state.value.copy(confirm = null)
    }

    /** 启用（会真正加载 dex 并调用 `onLoad`）。返回给界面显示的错误文本，null = 成功。 */
    fun enable(id: String): String? {
        val result = host.enable(id)
        return if (result is PluginResult.Fail) {
            result.message
        } else {
            _state.value = _state.value.copy(status = null)
            null
        }
    }

    /** 停用。返回**残留线程数**：> 0 时界面必须如实标出「有残留线程在运行」。 */
    fun disable(id: String): Int = host.disable(id)

    fun uninstall(id: String): Int = host.uninstall(id)

    /**
     * 一个插件**声明的**设置项（界面画表单用）+ 当前值。
     *
     * 声明从安装目录里的 `manifest.json` 读（登记表只存个数，见 `PluginRecord.settingsCount`）。
     * 读不到 ⇒ 空，不抛：插件设置是可选功能，缺了不该让整页崩。
     */
    fun settingsOf(id: String): List<SettingSpec> {
        val record = registry.current().find(id) ?: return emptyList()
        if (record.settingsCount <= 0) return emptyList()
        val file = File(record.dexPath, PluginArchive.MANIFEST)
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return when (val parsed = PluginManifest.parse(text, hostVersionCode(appContext))) {
            is PluginResult.Ok -> parsed.value.settings
            is PluginResult.Fail -> emptyList()
        }
    }

    /** 用户当前填的值（没填的 key 不在表里；界面自己回落到 `spec.default`）。 */
    fun settingValuesOf(id: String): Map<String, String> = settingsStore.read(id)

    /**
     * 保存一个插件的设置值。返回给用户看的中文错误，null = 成功。
     *
     * ## 保存后为什么要**停用 + 启用**
     *
     * 设置值在 `enable()` 时读一次落成闭包（见 `PluginContext.setting` 的 KDoc）⇒ 不重建 session
     * 就还是旧值。这和 `setGrantedRaw` 对网络权限的处理是同一件事（超时档也是在启用时算好的）。
     *
     * 界面**不许**写"立即生效"：重建 session 会打断插件正在做的事，只在它启用着的时候做。
     */
    fun saveSettings(id: String, values: Map<String, String>): String? {
        val record = registry.current().find(id) ?: return "这个插件已经不在了"
        val specs = settingsOf(id)
        if (specs.isEmpty()) return "这个插件没有设置项"
        // 只存**声明过的 key**，并逐项校验（超长/开关/候选）—— 声明变了之后旧值不能再写回去。
        val clean = LinkedHashMap<String, String>()
        for (spec in specs) {
            val value = values[spec.key] ?: continue
            PluginSettingsSpec.checkValue(spec, value)?.let { return it }
            clean[spec.key] = value
        }
        settingsStore.write(id, clean)?.let { return it }
        if (record.enabled) {
            disable(id)
            return enable(id)
        }
        return null
    }

    private val settingsStore: PluginSettingsStore
        get() = PluginSettingsStore(appContext.filesDir)

    /**
     * 按**原始权限 id** 授权/撤销（网络权限是 `NETWORK:<host>`）。
     *
     * ⚠️ 联网授权变化后要**重建 session**：超时档（2s vs 15s）是在启用时算好存进 session 的，
     * 不重建的话"刚给插件开了网络权限，它还是按 2 秒超时"——症状是永远超时，且看不出原因。
     */
    fun setGrantedRaw(id: String, permissionId: String, granted: Boolean): String? {
        val isNetwork = permissionId.startsWith(com.bigfish.dshpet.plugin.api.NetworkPermission.PREFIX)
        val error = if (granted) {
            (installer.grantId(id, permissionId) as? PluginResult.Fail)?.message
        } else {
            if (installer.revokeId(id, permissionId)) null else "这个插件已经不在了"
        }
        if (error == null && isNetwork && registry.current().find(id)?.enabled == true) {
            disable(id)
            return enable(id)
        }
        return error
    }

    fun reload() {
        registry.load()
    }


    /**
     * 读一次余额（界面上的「读一次余额」按钮）。
     *
     * 这条路径的价值不是"显示一个数字"，而是**证明整条能力门面是通的**：
     * 用户授权 → 门面查表 → 宿主把调用放到插件的专属线程 → 超时兜住 → 结果回来再 sanitize。
     * 所以它必须**同步等结果**（在 IO 线程上等，界面线程只管显示），否则界面会先显示"读不到"再跳数。
     *
     * ⚠️ **将来「查询余额」菜单项会被这里的节流挡住**（见 `PluginGate.MIN_PULL_INTERVAL_MS`
     * 的 KDoc）：用户连点第二下只会得到「约 N 分钟后可以再读」，不会立刻出泡泡。
     * 要么为手动查询开口子，要么界面提前说清 —— 做那批时先定，别到实现才发现。
     */
    fun readBalance(id: String): PluginResult<com.bigfish.dshpet.plugin.api.Balance?> {
        // 手动读取也要守宿主的节流。
        // 被拦住时只告诉用户"何时能再读"：为什么限制是我们自己的事（见本函数 KDoc），
        // 不该写在界面上；**更不能拿上一次的值冒充新值**。
        val cooldown = host.pullCooldownMs(id)
        if (cooldown > 0L) {
            val minutes = (cooldown + 59_999L) / 60_000L
            return PluginResult.Fail(
                PluginError.LOAD_FAILED,
                "刚刚才读过，约 $minutes 分钟后可以再读",
            )
        }
        val future = host.balance(id)
        return try {
            future.get(PLUGIN_CALL_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (timeout: java.util.concurrent.TimeoutException) {
            PluginResult.Fail(PluginError.LOAD_FAILED, "插件没有在时限内回应（可能卡住了）")
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            PluginResult.Fail(PluginError.LOAD_FAILED, "这次读取被中断了")
        } catch (error: Exception) {
            // 宿主内部已经把握手异常翻译成 PluginResult；走到这里只有"执行器关了"这类意外。
            PluginResult.Fail(PluginError.LOAD_FAILED, "读不到余额（${error.javaClass.simpleName}）")
        }
    }

    /** 界面上"读一次余额"最多等多久：宿主内部超时是 2s，这里多留 2s 给线程调度。 */
    private const val PLUGIN_CALL_WAIT_MS = 4_000L

    private fun hostVersionCode(context: Context): Int = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).let {
            @Suppress("DEPRECATION")
            it.versionCode
        }
    }.getOrDefault(0)

    /**
     * 真实的插件加载器：`DexClassLoader`。
     *
     * ⚠️ **parent 必须是宿主 ClassLoader**：插件要能实现 `Plugin` / `BalanceProvider`，就必须看得见宿主的接口类。
     * 代价是插件理论上能反射到宿主任何 public 类 —— 这是 Android 上的已知边界，
     * 真正的隔离靠能力门面（`PluginGate`），不是靠类加载器。**别为了"更安全"把 parent 设成 null，
     * 那样插件连接口都看不到，直接加载失败。**
     *
     * 优化产物目录放在应用私有目录（`codeCacheDir/plugin-dex`）：不要放外部存储，也不要用 null
     * （部分 ROM 用 null 会把 dex 解到不可写的位置）。
     */
    private class DexLoaderFactory(private val context: Context) : ClassLoaderFactory {
        override fun create(dexPath: String, parent: ClassLoader): ClassLoader {
            val optimized = File(context.codeCacheDir, "plugin-dex").apply { mkdirs() }
            return DexClassLoader(dexPath, optimized.path, null, parent)
        }
    }
}

/**
 * 宿主代发的 HTTP（插件自己拿不到 socket）。
 *
 * 只做 `GET`：插件系统不是下载器，下载素材走 `SkinPackDownloader`。
 * 超时固定 15 秒（= 网络类调用上限），所以插件**不可能**比宿主允许的时间活得更久。
 */
internal object PluginHttp {

    private const val TIMEOUT_MS = 15_000

    /**
     * 响应体上限 2 MB。
     *
     * 为什么必须有：这里是插件唯一能触发的网络读取，而插件**不可信**。旧实现是
     * `readBytes()` 一把梭 —— 一个返回 800 MB 的地址就能把宿主进程顶到 OOM，
     * 而它花的只是 15 秒超时内的那点带宽。同一份 KDoc 在 `AudioStore` 里早就写着
     * 「绝不 `readBytes()` 一把梭」，这条是补上同一族里漏掉的一处。
     *
     * 与桌面版内核的 2 MB 一致：插件协议在对端是同一套语义。
     */
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024

    fun fetch(url: String): com.bigfish.dshpet.plugin.api.NetReply {
        var conn: java.net.HttpURLConnection? = null
        return try {
            conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = true
                // 插件不该伪装成浏览器；用我们自己的 UA，便于将来在服务端识别。
                setRequestProperty("User-Agent", "DshPet-Plugin/1")
            }
            val status = conn.responseCode
            if (status !in 200..299) {
                return com.bigfish.dshpet.plugin.api.NetReply.Failed("服务器返回 $status")
            }
            val bytes = conn.inputStream.use { readLimited(it, MAX_BODY_BYTES) }
                // 超限**明确失败**，不截断、不返回半截 body：截断会让插件把半截 JSON
                // 当完整的解析，症状是"插件时不时出错"，比直接失败难查得多。
                ?: return com.bigfish.dshpet.plugin.api.NetReply.Failed("响应太大（超过 2 MB）")
            com.bigfish.dshpet.plugin.api.NetReply.Ok(status, bytes.toString(Charsets.UTF_8))
        } catch (error: java.net.SocketTimeoutException) {
            com.bigfish.dshpet.plugin.api.NetReply.Failed("连不上（超时）")
        } catch (error: java.net.UnknownHostException) {
            com.bigfish.dshpet.plugin.api.NetReply.Failed("域名解析不了")
        } catch (error: Throwable) {
            com.bigfish.dshpet.plugin.api.NetReply.Failed(error.javaClass.simpleName)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /** 有界读：超过 [limit] 返回 null（**不是截断**）。 */
    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 64 * 1024))
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
