package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.NotifyResult
import com.bigfish.dshpet.plugin.api.Permission
import com.bigfish.dshpet.plugin.api.PlayResult
import com.bigfish.dshpet.plugin.api.Plugin
import com.bigfish.dshpet.plugin.api.PluginContext
import com.bigfish.dshpet.plugin.api.SpeakResult
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 199 / 0.18.12：插件那**五条新通道**的行为。
 *
 * 每一组都对着交付要求里的一条机器判据：
 * - 旧插件安全（默认实现 ⇒ `Unavailable`，不抛 `AbstractMethodError`）；
 * - 未授权 = `Denied` **且零副作用**（不建目录、不叫桥）；
 * - 隐藏期间说话 = `Muted` 且**没叫桥**（用户试听不受影响，这条测试只管插件侧）；
 * - 五条通道各自的参数边界（空串 / 超长 / 循环播放）。
 */
class PluginChannelsTest {

    @get:Rule
    val temp = TemporaryFolder()

    /** 一个**什么新通道都不实现**的假 `PluginContext` —— 用它证明默认实现真的存在。 */
    private class BareContext : PluginContext {
        override val pluginId: String = "com.test.bare"
        override fun log(message: String) = Unit
    }

    /** 把 `onLoad` 拿到的 context 留给测试用（宿主每次 new 一个实例，只能走静态口）。 */
    class ChannelProbePlugin : Plugin {
        override fun onLoad(context: PluginContext) {
            captured = context
        }

        override fun onUnload() = Unit

        companion object {
            var captured: PluginContext? = null
        }
    }

    /** 记录所有调用的假桥（证明"零副作用"= 桥一次都没被叫）。 */
    private class RecordingBridge(
        private val allowed: Boolean = true,
        private val speakResult: SpeakResult = SpeakResult.Accepted,
    ) : PluginBridge {
        val speaks = mutableListOf<Triple<String, String, Long>>()
        val cancelled = mutableListOf<String>()
        val sounds = mutableListOf<String>()
        val animations = mutableListOf<String>()
        val notifications = mutableListOf<List<String>>()

        override fun speechAllowed(): Boolean = allowed

        override fun speak(pluginId: String, text: String, durationMs: Long): SpeakResult {
            speaks += Triple(pluginId, text, durationMs)
            return speakResult
        }

        override fun cancelSpeech(pluginId: String) {
            cancelled += pluginId
        }

        override fun playSound(pluginId: String, name: String): PlayResult {
            sounds += name
            return PlayResult.Ok
        }

        override fun playAnimation(pluginId: String, name: String, loop: Boolean): PlayResult {
            animations += name
            return PlayResult.Ok
        }

        override fun postNotification(pluginId: String, key: String, title: String, body: String): NotifyResult {
            notifications += listOf(pluginId, key, title, body)
            return NotifyResult.Ok
        }
    }

    private fun registryWith(id: String, granted: Set<String>): PluginRegistry {
        val filesDir = temp.newFolder("files-$id-${System.nanoTime()}")
        val registry = PluginRegistry(filesDir)
        val dexDir = registry.dexDir(id)
        dexDir.mkdirs()
        File(dexDir, "classes.dex").writeBytes(ByteArray(16))
        registry.upsert(
            PluginRecord(
                id = id,
                name = "通道测试",
                version = "1.0.0",
                versionCode = 1,
                entryClass = "com.bigfish.dshpet.plugin.PluginChannelsTest\$ChannelProbePlugin",
                capabilities = listOf("BALANCE"),
                permissions = listOf("SPEECH", "SOUND", "ANIMATION", "NOTIFY", "FILES"),
                granted = granted,
                enabled = false,
                installedAt = 1L,
                dexPath = dexDir.path,
                settingsCount = 0,
            ),
        )
        registry.load()
        return registry
    }

    private fun hostFor(registry: PluginRegistry, log: (String) -> Unit = {}): PluginHost {
        // 插件实例由宿主 new，context 只能走静态口；每个用例开始前清掉上一条，避免读到别的用例的。
        ChannelProbePlugin.captured = null
        return PluginHost(
            registry = registry,
            gate = PluginGate(registry),
            loaderFactory = ClassLoaderFactory { _, parent -> parent },
            hostVersionCode = 87,
            log = log,
        )
    }

    /** 用桥跑一段：结束一定注销全局桥，别污染同一进程里的其它测试。 */
    private fun <T> withBridge(bridge: PluginBridge, block: () -> T): T {
        PluginBridge.install(bridge)
        try {
            return block()
        } finally {
            PluginBridge.uninstall(bridge)
        }
    }

    // ---- 1. 旧插件安全：默认实现是"不可用"，不是崩溃 --------------------------

    @Test
    fun anOldStyleContextGetsUnavailableFromAllFiveChannels() {
        // 这个对象**只**实现了 pluginId + log（199 之前插件能拿到的全部成员）。
        val context = BareContext()
        assertEquals(SpeakResult.Unavailable, context.speech.speak("你好"))
        context.speech.cancel()
        assertEquals(PlayResult.Unavailable, context.sound.play("click"))
        assertEquals(PlayResult.Unavailable, context.animation.play("idle"))
        assertEquals(NotifyResult.Unavailable, context.notify.post("k", "t", "b"))
        assertNull("旧插件读不到文件", context.files.read("a.txt"))
        assertFalse(context.files.write("a.txt", byteArrayOf(1)))
        assertTrue(context.files.list().isEmpty())
        assertFalse(context.files.delete("a.txt"))
    }

    // ---- 2. 未授权 = Denied + 零副作用 ---------------------------------------

    @Test
    fun withoutThePermissionEverythingIsDeniedAndNothingHappens() {
        val registry = registryWith("com.test.channels.denied", granted = emptySet())
        val bridge = RecordingBridge()
        val host = hostFor(registry)
        assertTrue(host.enable("com.test.channels.denied") is PluginResult.Ok)
        val context = requireNotNull(ChannelProbePlugin.captured)

        withBridge(bridge) {
            assertEquals(SpeakResult.Denied, context.speech.speak("不该说"))
            assertEquals(PlayResult.Denied, context.sound.play("click"))
            assertEquals(PlayResult.Denied, context.animation.play("idle"))
            assertEquals(NotifyResult.Denied, context.notify.post("k", "标题", "正文"))
            assertFalse("未授权不许写盘", context.files.write("leak.txt", byteArrayOf(9)))
        }

        assertTrue("未授权时桥一次都不许被叫（零副作用）", bridge.speaks.isEmpty())
        assertTrue(bridge.sounds.isEmpty())
        assertTrue(bridge.animations.isEmpty())
        assertTrue(bridge.notifications.isEmpty())
        val dataDir = File(registry.filesDir(), "plugins/data/com.test.channels.denied")
        assertFalse("未授权不许建目录", dataDir.exists())
    }

    // ---- 3. 静音闸门：插件语音是第五条自动发起方 ------------------------------

    @Test
    fun hidingThePetDropsPluginSpeechBeforeItReachesTheBridge() {
        val registry = registryWith("com.test.channels.muted", granted = setOf("SPEECH"))
        val bridge = RecordingBridge(allowed = false)
        val logs = mutableListOf<String>()
        val host = hostFor(registry) { logs += it }
        assertTrue(host.enable("com.test.channels.muted") is PluginResult.Ok)
        val context = requireNotNull(ChannelProbePlugin.captured)

        withBridge(bridge) {
            assertEquals(SpeakResult.Muted, context.speech.speak("隐藏时不该出声"))
        }

        assertTrue("被静音时不许走到桥（桥后面就是 VoicePlayer）", bridge.speaks.isEmpty())
        assertTrue(
            "要留下可查的一行日志（和 198 的 speech muted 同族）",
            logs.any { it.contains("speech muted") },
        )
    }

    @Test
    fun grantedSpeechGoesThroughWithTheTextAndADurationInsideTheBounds() {
        val registry = registryWith("com.test.channels.speech", granted = setOf("SPEECH"))
        val bridge = RecordingBridge()
        val host = hostFor(registry)
        assertTrue(host.enable("com.test.channels.speech") is PluginResult.Ok)
        val context = requireNotNull(ChannelProbePlugin.captured)

        withBridge(bridge) {
            assertEquals(SpeakResult.Accepted, context.speech.speak("  我来说一句  "))
            context.speech.speak("太长的时长要被夹住", durationMs = 999_999L)
            assertEquals(SpeakResult.Failed("要说的文本是空的"), context.speech.speak("   "))
            context.speech.cancel()
        }

        assertEquals(2, bridge.speaks.size)
        assertEquals("我来说一句", bridge.speaks[0].second) // trim 掉首尾空白
        assertEquals("com.test.channels.speech", bridge.speaks[0].first)
        assertTrue("时长上限 60s", bridge.speaks[1].third <= 60_000L)
        assertEquals("cancel 要带上自己的 id", listOf("com.test.channels.speech"), bridge.cancelled)
    }

    // ---- 4. 通知：同 key 原样交给桥（覆盖语义在服务侧 notify(tag,id)） --------

    @Test
    fun thesameNotificationKeyIsPassedThroughUnchangedSoAndroidCanOverwriteIt() {
        val registry = registryWith("com.test.channels.notify", granted = setOf("NOTIFY"))
        val bridge = RecordingBridge()
        val host = hostFor(registry)
        assertTrue(host.enable("com.test.channels.notify") is PluginResult.Ok)
        val context = requireNotNull(ChannelProbePlugin.captured)

        withBridge(bridge) {
            assertEquals(NotifyResult.Ok, context.notify.post("todo-1", "第一版", "a"))
            assertEquals(NotifyResult.Ok, context.notify.post("todo-1", "第二版", "b"))
            // 边界：空 key / 超长标题 / 超长正文都**明确失败**，不许静默截断
            assertEquals(
                NotifyResult.Failed("通知的 key 是空的（同 key 会覆盖，不能省）"),
                context.notify.post("  ", "t", "b"),
            )
            assertTrue(context.notify.post("k", "长".repeat(121), "b") is NotifyResult.Failed)
            assertTrue(context.notify.post("k", "t", "长".repeat(601)) is NotifyResult.Failed)
        }

        assertEquals("两次都要交给桥（覆盖由服务侧的 notify(tag,id) 完成）", 2, bridge.notifications.size)
        assertEquals("todo-1", bridge.notifications[0][1])
        assertEquals("todo-1", bridge.notifications[1][1])
        // 同一个 key ⇒ 服务侧算出同一个通知 id ⇒ 系统覆盖而不是新增。
        assertEquals(bridge.notifications[0][1].hashCode(), bridge.notifications[1][1].hashCode())
    }

    // ---- 5. 动作/音效的边界 --------------------------------------------------

    @Test
    fun loopingAnimationIsRefusedInsteadOfPretendingToWork() {
        val registry = registryWith("com.test.channels.anim", granted = setOf("ANIMATION", "SOUND"))
        val bridge = RecordingBridge()
        val host = hostFor(registry)
        assertTrue(host.enable("com.test.channels.anim") is PluginResult.Ok)
        val context = requireNotNull(ChannelProbePlugin.captured)

        withBridge(bridge) {
            assertEquals(
                PlayResult.Failed("暂不支持循环播放，只支持播一次"),
                context.animation.play("idle", loop = true),
            )
            assertTrue(context.animation.play("  ") is PlayResult.Failed)
            assertEquals(PlayResult.Ok, context.animation.play("idle"))
            assertEquals(PlayResult.Ok, context.sound.play("  Click "))
            assertTrue(context.sound.play(" ") is PlayResult.Failed)
        }

        assertEquals(listOf("idle"), bridge.animations)
        assertEquals("音效名要 trim + 小写", listOf("click"), bridge.sounds)
    }

    // ---- 6. 没有服务时：Unavailable，而不是静默什么都没发生 -------------------

    @Test
    fun withoutAServiceTheChannelsReportUnavailable() {
        val registry = registryWith("com.test.channels.nobridge", granted = setOf("SPEECH", "NOTIFY"))
        val host = hostFor(registry)
        assertTrue(host.enable("com.test.channels.nobridge") is PluginResult.Ok)
        val context = requireNotNull(ChannelProbePlugin.captured)

        // 故意不 install 任何桥：`PluginBridge.current()` 就是 Unavailable。
        assertEquals(SpeakResult.Unavailable, context.speech.speak("有人在吗"))
        assertEquals(NotifyResult.Unavailable, context.notify.post("k", "t", "b"))
    }

    // ---- 7. 权限枚举本身 ------------------------------------------------------

    @Test
    fun everyChannelHasAPermissionToGateIt() {
        val required = mapOf(
            "SPEECH" to Permission.SPEECH,
            "SOUND" to Permission.SOUND,
            "ANIMATION" to Permission.ANIMATION,
            "NOTIFY" to Permission.NOTIFY,
            "FILES" to Permission.FILES,
        )
        for ((id, permission) in required) {
            assertEquals("$id 的权限 id 必须是自己的名字", id, permission.id)
            assertTrue("$id 必须有人话 label", permission.label.isNotBlank())
        }
        // 两项要系统权限：联网（INTERNET，安装期即授）与发通知（13+ 运行时权限）；
        // 其余四项是宿主内部能力。
        assertEquals(
            listOf(Permission.NETWORK, Permission.NOTIFY),
            Permission.entries.filter { it.needs != com.bigfish.dshpet.plugin.api.SystemPermission.NONE },
        )
    }
}
