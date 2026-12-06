package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C7 / C8 两个新设置键的「升级等价」钉子（JVM 单测，不依赖设备）。
 *
 * ## 为什么这里用源码扫描，而不是构造一个 `PetPreferences`
 *
 * `PetPreferences` 的构造需要 `Context`（`fallbackWelcome` 走 `context.getString`），
 * 而本项目**没有 Robolectric**（`testImplementation` 只有 junit）。
 * 所以这里钉两件**能钉死**的事：
 *
 * 1. `PetOptions` 的默认值 === 升级前行为（老用户没存过这两个键时看到的行为）；
 * 2. 读盘时**`bag.bool(KEY_*, 默认值)` 的那个字面量**与 1 一致 —— 真正决定"键缺失时怎么办"
 *    的是这一行，写成反的就会让升级后的用户觉得"设置自己变了"。
 *
 * 局限（说清楚，免得被当成全覆盖）：这不是运行时读取验证，读盘路径本身仍只有真机能证。
 * 但"默认值写反"这类回归**只有它挡得住**，而且成本几乎为零。
 */
class PetPreferencesKeysTest {

    private val module = findModuleRoot()

    private fun findModuleRoot(): File {
        val candidates = listOf(File("src"), File("app/src"), File("android/app/src"))
        return candidates.map { it.absoluteFile }.firstOrNull { it.isDirectory }
            ?: error("找不到源码根目录，当前目录=${File(".").absolutePath}")
    }

    private fun source(relative: String): String {
        val file = File(module, relative)
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun defaultsEqualPreUpgradeBehaviour() {
        val options = PetOptions()
        assertTrue(
            "C8 边缘吸附总开关默认必须是【开】——吸附一直是硬编码常开的，关掉才是新东西",
            options.edgeSnapEnabled,
        )
        assertFalse(
            "C7 解锁打招呼默认必须是【关】——升级前解锁后一声不吭",
            options.welcomeOnUnlock,
        )
        assertFalse(
            "196 应用内隐藏默认必须是【关】——新用户点启动要能看见桌宠，"
                + "默认开会让他在应用里找不到宠物、以为坏了",
            options.hideInApp,
        )
    }

    @Test
    fun missingKeyFallsBackToTheSameBehaviour() {
        val prefs = source("main/java/com/bigfish/dshpet/PetPreferences.kt")
        // 这两行就是"键缺失时怎么办"的唯一真源。
        assertTrue(
            "C8 读盘 fallback 必须是 true（键缺失 ⇒ 仍吸附）",
            prefs.contains("edgeSnapEnabled = bag.bool(KEY_EDGE_SNAP_ENABLED, true)"),
        )
        assertTrue(
            "C7 读盘 fallback 必须是 false（键缺失 ⇒ 解锁不说话）",
            prefs.contains("welcomeOnUnlock = bag.bool(KEY_WELCOME_ON_UNLOCK, false)"),
        )
        assertTrue(
            "196 读盘 fallback 必须是 false（键缺失 ⇒ 新用户先看见宠物）",
            prefs.contains("hideInApp = bag.bool(KEY_HIDE_IN_APP, false)"),
        )
    }

    @Test
    fun bothKeysAreWatchedOtherwiseTheSwitchIsFake() {
        val prefs = source("main/java/com/bigfish/dshpet/PetPreferences.kt")
        // ⚠️ 先把整行注释去掉再切块：`WATCHED_KEYS` 的 `setOf(` 里带注释，
        // 而注释里出现过 `reloadOptions()` —— 直接 `substringBefore(")")` 会切在
        // 那个注释的右括号上，于是"键没进集合"的假红（本轮真实踩到）。
        val noComment = prefs.lines()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        val watched = noComment.substringAfter("val WATCHED_KEYS").substringBefore(")")
        // 不在 WATCHED_KEYS ⇒ 改了设置不会触发 reloadOptions()，开关拨了也"没反应"。
        // 这是假开关最常见的成因之一，钉住它比事后查日志便宜得多。
        assertTrue("C7 键必须进 WATCHED_KEYS", watched.contains("KEY_WELCOME_ON_UNLOCK"))
        assertTrue("C8 键必须进 WATCHED_KEYS", watched.contains("KEY_EDGE_SNAP_ENABLED"))
        assertTrue("196 键必须进 WATCHED_KEYS（否则拨完开关要等重启才生效）",
            watched.contains("KEY_HIDE_IN_APP"))
    }

    @Test
    fun serviceConsumesBothKeys() {
        val service = source("main/java/com/bigfish/dshpet/PetOverlayService.kt")
        // C8 的消费端：关掉时解吸 + 夹回屏内。
        assertTrue("C8 必须在 reloadOptions 里关掉吸附",
            service.contains("if (!settings.edgeSnapEnabled)"))
        assertTrue("C8 解吸后必须夹回屏内（复用引擎 placeAt）",
            service.contains("engine.placeAt(engine.x.coerceIn(0.0, engine.rightEdge), engine.y)"))
        // C7 的消费端：只在 USER_PRESENT 那一段置位。
        assertTrue("C7 必须按解锁广播置位欢迎语",
            service.contains("settings.welcomeOnUnlock && settings.welcomeEnabled"))
    }
}
