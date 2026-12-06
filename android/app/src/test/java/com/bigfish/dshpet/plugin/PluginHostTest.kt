package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.Balance
import com.bigfish.dshpet.plugin.api.Capability
import com.bigfish.dshpet.plugin.api.BalanceProvider
import com.bigfish.dshpet.plugin.api.FeedController
import com.bigfish.dshpet.plugin.api.NetReply
import com.bigfish.dshpet.plugin.api.Plugin
import com.bigfish.dshpet.plugin.api.PluginContext
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 宿主的三条防线：加载 / 超时 / 停用后如实报告残留线程。
 *
 * 唯一的 Android 依赖被 [ClassLoaderFactory] 抽走了，所以这里用**测试类加载器**当插件加载器，
 * 跑的是 加载 → 调用 → 超时 → 自动停用 的真实线程流程（不是 mock）。
 */
class PluginHostTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ---- 测试用的"插件"（真的实现宿主接口） ------------------------------------

    /** 正常插件：报 12.5 CNY。 */
    class FastPlugin : Plugin, BalanceProvider, FeedController {
        override fun onLoad(context: PluginContext) = Unit
        override fun onUnload() = Unit
        override fun currentBalance(): Balance? = Balance(12.5, "CNY", System.currentTimeMillis(), "local-demo")
        override fun nextFood(): String = "白饭"
    }

    /** 卡死插件：3 秒不回（超过 2 秒硬超时）。 */
    class SlowPlugin : Plugin, BalanceProvider {
        override fun onLoad(context: PluginContext) = Unit
        override fun onUnload() = Unit
        override fun currentBalance(): Balance? {
            Thread.sleep(3_000)
            return Balance(1.0, "CNY", System.currentTimeMillis(), "slow")
        }
    }

    /** 抛异常插件。 */
    class ThrowingPlugin : Plugin, BalanceProvider {
        override fun onLoad(context: PluginContext) = Unit
        override fun onUnload() = Unit
        override fun currentBalance(): Balance? = throw IllegalStateException("boom")
    }

    /** 不检查中断的插件：`cancel(true)` 对它无效 —— 用来验证"停用后如实报告残留线程"。 */
    class StubbornPlugin : Plugin, BalanceProvider {
        override fun onLoad(context: PluginContext) = Unit
        override fun onUnload() = Unit
        override fun currentBalance(): Balance? {
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                // 故意不检查 Thread.interrupted()：这就是"写得烂但真实存在"的插件形状。
                try {
                    Thread.sleep(50)
                } catch (ignored: InterruptedException) {
                    // 真实世界里这种 catch 经常是空的；这里吞掉中断继续跑，正是要防的行为。
                }
            }
            return null
        }
    }

    private fun registryWith(
        id: String,
        entryClass: String,
        settingsCount: Int = 0,
        manifestText: String? = null,
    ): PluginRegistry {
        val filesDir = temp.newFolder("files-$id-${System.nanoTime()}")
        val registry = PluginRegistry(filesDir)
        val dexDir = registry.dexDir(id)
        dexDir.mkdirs()
        // 宿主要求目录里至少有一个 dex 文件（内容无关：测试加载器不读它）。
        File(dexDir, "classes.dex").writeBytes(ByteArray(16))
        // 设置项的**声明**在安装目录的 manifest.json 里（宿主启用时重读它）。
        if (manifestText != null) File(dexDir, PluginArchive.MANIFEST).writeText(manifestText, Charsets.UTF_8)
        registry.upsert(
            PluginRecord(
                id = id,
                name = "测试插件",
                version = "1.0.0",
                versionCode = 1,
                entryClass = entryClass,
                capabilities = listOf("BALANCE", "FEED"),
                permissions = listOf("NETWORK:example.com"),
                // 默认不预授权：授权只决定"能不能联网"，余额/喂食只看启用状态。
                // 预授权会让 session 走 15s 联网超时档，把"本地 2s 超时"测试变成假失败。
                granted = emptySet(),
                enabled = false,
                installedAt = 1L,
                dexPath = dexDir.path,
                settingsCount = settingsCount,
            ),
        )
        registry.load()
        return registry
    }

    private fun host(
        registry: PluginRegistry,
        log: (String) -> Unit = {},
    ): PluginHost = PluginHost(
        registry = registry,
        gate = PluginGate(registry),
        // 测试类加载器本身就是"宿主的类加载器"，插件类都在它里面。
        loaderFactory = ClassLoaderFactory { _, parent -> parent },
        hostVersionCode = 87,
        log = log,
    )

    // ---- 加载与调用 ----------------------------------------------------------

    @Test
    fun enableLoadsThePluginAndBalanceGoesThroughTheFacade() {
        val registry = registryWith("com.test.fast", "com.bigfish.dshpet.plugin.PluginHostTest\$FastPlugin")
        val host = host(registry)
        assertTrue(host.enable("com.test.fast") is PluginResult.Ok)
        assertTrue(host.isLoaded("com.test.fast"))
        assertTrue("启用要落盘", registry.current().find("com.test.fast")!!.enabled)

        val balance = host.balance("com.test.fast").get(3, TimeUnit.SECONDS)
        assertEquals(12.5, (balance as PluginResult.Ok).value!!.amount, 0.0001)

        val food = host.nextFood("com.test.fast").get(3, TimeUnit.SECONDS)
        assertEquals("白饭", (food as PluginResult.Ok).value)
    }

    @Test
    fun aPluginWhoseEntryIsNotAPluginIsRejectedWithTheClassName() {
        val registry = registryWith("com.test.bad", "java.lang.StringBuilder")
        val result = host(registry).enable("com.test.bad")
        assertTrue("$result", result is PluginResult.Fail)
        assertTrue((result as PluginResult.Fail).message.contains("实现 Plugin"))
    }

    // ---- 超时 ----------------------------------------------------------------

    @Test
    fun aPluginThatNeverReturnsIsReportedAsNotRespondingInsteadOfHangingTheCaller() {
        val registry = registryWith("com.test.slow", "com.bigfish.dshpet.plugin.PluginHostTest\$SlowPlugin")
        val host = host(registry)
        assertTrue(host.enable("com.test.slow") is PluginResult.Ok)
        val started = System.currentTimeMillis()
        val result = host.balance("com.test.slow").get(5, TimeUnit.SECONDS)
        val elapsed = System.currentTimeMillis() - started
        assertTrue("$result", result is PluginResult.Fail)
        assertTrue((result as PluginResult.Fail).message.contains("没有响应"))
        assertTrue("必须在超时上限附近返回（实际 ${elapsed}ms）", elapsed < PluginTimeouts.DEFAULT_CALL_TIMEOUT_MS + 1_500)
        assertNull("超时不写缓存", PluginGate(registry).cachedBalance("com.test.slow"))
    }

    @Test
    fun threeConsecutiveTimeoutsAutoDisableThePluginAndLeaveAReason() {
        val registry = registryWith("com.test.slow2", "com.bigfish.dshpet.plugin.PluginHostTest\$SlowPlugin")
        val host = host(registry)
        assertTrue(host.enable("com.test.slow2") is PluginResult.Ok)
        repeat(PluginTimeouts.MAX_CONSECUTIVE_FAILURES) {
            // 超时也会更新拉取时间戳，所以每次之前把门面时钟拨到未来（这里用新 gate 不方便，
            // 直接依赖 gate 的 MIN_PULL_INTERVAL 逻辑：超时不写 lastPullAt，所以能连着失败）。
            host.balance("com.test.slow2").get(5, TimeUnit.SECONDS)
        }
        assertTrue("连续超时后必须自动停用", !host.isLoaded("com.test.slow2"))
        assertTrue("停用要落盘", !registry.current().find("com.test.slow2")!!.enabled)
        val reason = host.autoDisabledReason("com.test.slow2")
        assertNotNull("界面要能说清为什么它自己停了", reason)
        assertTrue(reason!!.contains("自动停用"))
    }

    @Test
    fun aThrowingPluginIsCountedAsFailureNotSwallowed() {
        val registry = registryWith("com.test.throw", "com.bigfish.dshpet.plugin.PluginHostTest\$ThrowingPlugin")
        val host = host(registry)
        assertTrue(host.enable("com.test.throw") is PluginResult.Ok)
        val result = host.balance("com.test.throw").get(3, TimeUnit.SECONDS)
        assertTrue("$result", result is PluginResult.Fail)
        assertTrue((result as PluginResult.Fail).message.contains("IllegalStateException"))
    }

    // ---- 停用：cancel 不等于线程结束 ------------------------------------------

    @Test
    fun disablingAPluginThatIgnoresInterruptsReportsAResidualThread() {
        val registry = registryWith("com.test.stubborn", "com.bigfish.dshpet.plugin.PluginHostTest\$StubbornPlugin")
        val host = host(registry)
        assertTrue(host.enable("com.test.stubborn") is PluginResult.Ok)

        // 在别的线程上发起调用（它会在插件线程上卡 20 秒，我们 2 秒后放弃）。
        val started = CountDownLatch(1)
        val caller = Thread {
            started.countDown()
            host.balance("com.test.stubborn").get(10, TimeUnit.SECONDS)
        }
        caller.isDaemon = true
        caller.start()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        Thread.sleep(300) // 让插件线程真的跑起来

        val residual = host.disable("com.test.stubborn")
        assertEquals("cancel(true) 对不检查中断的插件无效 ⇒ 必须如实报 1 条残留线程", 1, residual)
        assertTrue(!host.isLoaded("com.test.stubborn"))
        assertTrue("停用要落盘", !registry.current().find("com.test.stubborn")!!.enabled)
    }

    @Test
    fun uninstallRemovesTheRecordAndTheCodeDirectory() {
        val registry = registryWith("com.test.gone", "com.bigfish.dshpet.plugin.PluginHostTest\$FastPlugin")
        val host = host(registry)
        assertTrue(host.enable("com.test.gone") is PluginResult.Ok)
        val dexDir = registry.dexDir("com.test.gone")
        assertEquals(0, host.uninstall("com.test.gone"))
        assertNull(registry.current().find("com.test.gone"))
        assertTrue("代码目录必须一起删掉，否则下次导入会残留旧 dex", !dexDir.exists())
    }

    @Test
    fun balanceReturnsImmediatelyInsteadOfBlockingTheCaller() {
        // 这条防的是"把判断写进文档、没写进代码"：同步方法会让 UI 线程等 2 秒 = 半个 ANR。
        val registry = registryWith("com.test.slow3", "com.bigfish.dshpet.plugin.PluginHostTest\$SlowPlugin")
        val host = host(registry)
        assertTrue(host.enable("com.test.slow3") is PluginResult.Ok)

        val started = System.currentTimeMillis()
        val future = host.balance("com.test.slow3")
        val returnedIn = System.currentTimeMillis() - started
        assertTrue("balance() 必须立刻返回（实际等了 ${returnedIn}ms）", returnedIn < 300)
        assertTrue("插件还在跑，future 不该已经完成", !future.isDone)

        val result = future.get(5, TimeUnit.SECONDS)
        assertTrue("$result", result is PluginResult.Fail)
        assertTrue((result as PluginResult.Fail).message.contains("没有响应"))
    }

    @Test
    fun aPluginCanOnlyReachTheHostsTheUserGrantedToIt() {
        // 门面按域名逐条查：授权了 api.a.com 不等于允许 api.b.com。
        val registry = registryWith("com.example.balance", "com.example.balance.BalancePlugin")
        registry.setEnabled("com.example.balance", true)
        registry.setGranted("com.example.balance", "NETWORK:api.a.com", true)
        val gate = PluginGate(registry)

        assertNull("已授权的域名必须放行", gate.checkNetwork("com.example.balance", "api.a.com"))
        assertEquals(
            "没授权的域名必须拒（同一台机器、同一个插件）",
            PluginDeny.PERMISSION_MISSING,
            gate.checkNetwork("com.example.balance", "api.b.com"),
        )
        // 撤销之后立刻失效，不用重启应用
        registry.setGranted("com.example.balance", "NETWORK:api.a.com", false)
        assertEquals(
            PluginDeny.PERMISSION_MISSING,
            gate.checkNetwork("com.example.balance", "api.a.com"),
        )
    }

    @Test
    fun aNetworkedPluginGetsTheLongerDeadlineBecauseLocalCallsWouldOtherwiseTimeOut() {
        // 全局 2 秒会把所有联网插件判成超时，而超时会累计到"连续 3 次自动停用"里。
        assertEquals(
            PluginTimeouts.NETWORK_CALL_TIMEOUT_MS,
            PluginTimeouts.timeoutFor(Capability.BALANCE, networked = true),
        )
        assertEquals(
            PluginTimeouts.DEFAULT_CALL_TIMEOUT_MS,
            PluginTimeouts.timeoutFor(Capability.BALANCE, networked = false),
        )
        assertTrue("联网档必须明显更宽", PluginTimeouts.NETWORK_CALL_TIMEOUT_MS > PluginTimeouts.DEFAULT_CALL_TIMEOUT_MS)
    }

    /** 会真的走 `ctx.net.get` 的插件：用它验证宿主代发的完整路径。 */
    class NetBalancePlugin : Plugin, BalanceProvider {
        private var ctx: PluginContext? = null
        override fun onLoad(context: PluginContext) { ctx = context }
        override fun onUnload() { ctx = null }
        override fun currentBalance(): Balance? {
            val reply = ctx?.net?.get("https://api.a.com/x")
            return if (reply is NetReply.Ok) Balance(7.0, "次", 1L, "fake") else null
        }
    }

    @Test
    fun theHostFetchesForThePluginButOnlyAfterTheHostIsGranted() {
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val registry = registryWith(
            "com.example.net",
            NetBalancePlugin::class.java.name,
        )
        registry.setEnabled("com.example.net", true)
        // 时间可推进的门面：一次"读不到"也会记 lastPullAt（这是有意的），
        // 所以验证"授权后立刻能读"必须把时钟推过 5 分钟的宿主节流窗口。
        var now = 1_000_000L
        val gate = PluginGate(registry) { now }
        val host = PluginHost(
            registry = registry,
            gate = gate,
            loaderFactory = ClassLoaderFactory { _, parent -> parent },
            hostVersionCode = 91,
            httpFetch = { url ->
                calls.incrementAndGet()
                assertEquals("https://api.a.com/x", url)
                NetReply.Ok(200, "{\"remaining\":7}")
            },
        )
        assertTrue("$registry", host.enable("com.example.net") is PluginResult.Ok)

        // 没授权域名：插件拿到 Denied，**一个字节都不会发出去**
        // 门面把"插件说自己读不到"翻译成 Fail(PLUGIN_RETURNED_NOTHING)，不是静默的 Ok(null)。
        val denied = host.balance("com.example.net").get(5, TimeUnit.SECONDS)
        assertTrue("没授权时必须是失败：$denied", denied is PluginResult.Fail)
        assertEquals("未授权时不许真的发请求", 0, calls.get())

        // 授权之后立刻能发（不重启）
        registry.setGranted("com.example.net", "NETWORK:api.a.com", true)
        now += PluginTimeouts.MIN_PULL_INTERVAL_MS + 1
        val ok = host.balance("com.example.net").get(5, TimeUnit.SECONDS)
        assertEquals(7.0, (ok as PluginResult.Ok).value?.amount ?: -1.0, 0.001)
        assertEquals(1, calls.get())
    }

    @Test
    fun theSamePermissionCanBeGrantedToTwoPluginsAndRevokingOneDoesNotTouchTheOther() {
        // 用户口径：「同一个权限可以同时给多个插件用，互不影响」（不是互斥）。
        // 两个插件都要访问同一个域名时，关掉 A 必须不影响 B。
        val registry = registryWith("com.example.a", "com.example.a.A")
        registry.setEnabled("com.example.a", true)
        val second = PluginRecord(
            id = "com.example.b",
            name = "另一个插件",
            version = "1.0.0",
            versionCode = 1,
            entryClass = "com.example.b.B",
            capabilities = listOf("BALANCE"),
            permissions = listOf("NETWORK:api.a.com"),
            granted = emptySet(),
            enabled = true,
            installedAt = 2L,
            dexPath = registry.dexDir("com.example.b").also { it.mkdirs() }.path,
        )
        registry.upsert(second)
        registry.setGranted("com.example.a", "NETWORK:api.a.com", true)
        registry.setGranted("com.example.b", "NETWORK:api.a.com", true)

        val gate = PluginGate(registry)
        assertNull(gate.checkNetwork("com.example.a", "api.a.com"))
        assertNull(gate.checkNetwork("com.example.b", "api.a.com"))

        registry.setGranted("com.example.a", "NETWORK:api.a.com", false)
        assertEquals(
            PluginDeny.PERMISSION_MISSING,
            gate.checkNetwork("com.example.a", "api.a.com"),
        )
        assertNull(
            "关掉 A 不能影响 B",
            gate.checkNetwork("com.example.b", "api.a.com"),
        )
    }

    @Test
    fun theManualReadSaysWhyItCannotReadInsteadOfShowingAStaleNumber() {
        // 5 分钟节流是宿主的，但"用户点了没反应/看到旧值"都是不能接受的：
        // 必须能说出"刚刚才读过，约 X 分钟后可以再读"。
        var now = 5_000_000L
        val registry = registryWith("com.test.cooldown", "com.bigfish.dshpet.plugin.PluginHostTest\$FastPlugin")
        val gate = PluginGate(registry) { now }
        assertEquals("没读过时不该有冷却", 0L, gate.pullCooldownRemainingMs("com.test.cooldown"))

        gate.recordBalance("com.test.cooldown", Balance(1.0, "CNY", now, "x"))
        assertTrue("刚读完必须有冷却", gate.pullCooldownRemainingMs("com.test.cooldown") > 0L)

        now += PluginTimeouts.MIN_PULL_INTERVAL_MS
        assertEquals("过了窗口就该放行", 0L, gate.pullCooldownRemainingMs("com.test.cooldown"))
    }

    // ---- 设置通道（dsh299 / 195）---------------------------------------------

    /** 在 `onLoad` 里把设置读出来留档的插件（真实插件也只能在 onLoad 读到，契约一致）。 */
    class SettingsPlugin : Plugin {
        override fun onLoad(context: PluginContext) {
            seen = mapOf(
                "user" to context.setting("user"),
                "withDefault" to context.setting("withDefault"),
                "noDefault" to context.setting("noDefault"),
                "undeclared" to context.setting("undeclared"),
            )
        }

        override fun onUnload() = Unit

        companion object {
            @Volatile
            var seen: Map<String, String?> = emptyMap()
        }
    }

    private fun settingsManifest(settings: String): String =
        """{"schema":1,"id":"com.test.settings","name":"设置插件","version":"1.0.0",""" +
            """"versionCode":1,"author":"x","description":"y","minHostVersion":87,""" +
            // 入口类只校验**形状**（不含 `$`）；真正加载用的是登记表里的 entryClass。
            // 这里不能写测试内部类（`PluginHostTest$SettingsPlugin` 带 `$`，会被判非法）。
            """"entryClass":"com.example.settings.SettingsPlugin",""" +
            """"capabilities":["BALANCE"],"permissions":[],"settings":$settings}"""

    @Test
    fun settingsResolveUserValueThenDeclaredDefaultThenNull() {
        val manifest = settingsManifest(
            """[
              {"key":"user","type":"text","label":"用户填的"},
              {"key":"withDefault","type":"text","label":"有默认值","default":"300"},
              {"key":"noDefault","type":"text","label":"没默认值"}
            ]""",
        )
        val registry = registryWith(
            id = "com.test.settings",
            entryClass = "com.bigfish.dshpet.plugin.PluginHostTest\$SettingsPlugin",
            settingsCount = 3,
            manifestText = manifest,
        )
        // 用户只填了 `user`。
        PluginSettingsStore(registry.filesDir()).write("com.test.settings", mapOf("user" to "sk-real"))
        SettingsPlugin.seen = emptyMap()

        val host = host(registry)
        assertTrue(host.enable("com.test.settings") is PluginResult.Ok)

        assertEquals("sk-real", SettingsPlugin.seen["user"])
        assertEquals("作者声明的默认值要顶上来", "300", SettingsPlugin.seen["withDefault"])
        assertNull("没填也没默认值 ⇒ null", SettingsPlugin.seen["noDefault"])
        assertNull("没声明的 key 不许凭空有值", SettingsPlugin.seen["undeclared"])
    }

    @Test
    fun aPluginThatDeclaresNothingGetsNullEvenWhenStrayValuesExist() {
        val registry = registryWith("com.test.nosettings", "com.bigfish.dshpet.plugin.PluginHostTest\$SettingsPlugin")
        // 历史遗留的值（比如上一版声明过、这一版删了）：不许被读到。
        PluginSettingsStore(registry.filesDir()).write("com.test.nosettings", mapOf("user" to "stale"))
        SettingsPlugin.seen = emptyMap()

        assertTrue(host(registry).enable("com.test.nosettings") is PluginResult.Ok)
        assertNull(SettingsPlugin.seen["user"])
    }

    @Test
    fun theInterfaceDefaultReturnsNullForImplementationsThatPredateIt() {
        // 已编译的旧插件里，它的 PluginContext 匿名实现没有 `setting`。靠接口默认实现拿到 null，
        // 而不是在插件内部的调用点上抛 AbstractMethodError（那不是"加载失败"，宿主拦不住）。
        val legacyLooking = object : PluginContext {
            override val pluginId: String = "com.test.legacy"
            override fun log(message: String) = Unit
        }
        assertNull(legacyLooking.setting("anything"))
    }

    @Test
    fun uninstallingDeletesTheStoredSettingsSoAReinstallStartsClean() {
        val registry = registryWith("com.test.settings", "com.bigfish.dshpet.plugin.PluginHostTest\$FastPlugin")
        val store = PluginSettingsStore(registry.filesDir())
        store.write("com.test.settings", mapOf("k" to "v"))
        assertTrue(store.fileFor("com.test.settings").isFile)

        host(registry).uninstall("com.test.settings")
        assertTrue("卸载后设置值不许留着", !store.fileFor("com.test.settings").exists())
    }
}
