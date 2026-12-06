package com.bigfish.dshpet

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 架构铁律 3 的守门测试（用户 2026-10-25 原话）：
 *
 * > 「**状态切换纪律**：当唤起 MainActivity 时，悬浮窗上的菜单必须立刻关闭销毁，
 * > 桌宠本体恢复待机。」
 *
 * 为什么扫源码而不是行为断言：菜单是 `WindowManager` 上的两层悬浮窗，由 Service 持有；
 * 而「Activity 进前台」这个时机在 JVM 单测里既没有真实 Activity 也没有真实窗口，
 * 拿不到任何可观察结果。这条规则的形状又极窄——`onResume()` 里必须发一条
 * `HIDE_MENU`、Service 收到后必须只关菜单而**不**把服务拉起来——扫源码足够精确，
 * 也能防止下一轮有人「顺手」删掉那行或把 `else stopSelf()` 去掉。
 */
class MenuDismissOnSettingsTest {

    private fun source(path: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$path",
            "app/src/main/java/com/bigfish/dshpet/$path",
        )
        val file = candidates.map(::File).firstOrNull { it.isFile }
            ?: error("找不到 $path（工作目录=${File(".").absolutePath}）")
        return file.readText()
    }

    private val service by lazy { source("PetOverlayService.kt") }
    private val activity by lazy { source("MainActivity.kt") }

    private fun onResumeBody(): String {
        val text = activity
        val start = text.indexOf("override fun onResume()")
        assertTrue("MainActivity 必须还有 onResume()", start >= 0)
        val rest = text.substring(start)
        // 函数体结束锚点：下一个顶层 `override fun` 之前。
        val end = rest.indexOf("\n    override fun ", 1).let { if (it < 0) rest.length else it }
        return rest.substring(0, end)
    }

    @Test
    fun everySettingsScreenEntryDismissesTheOverlayMenu() {
        val body = onResumeBody()
        assertTrue(
            "onResume() 里必须发 HIDE_MENU，否则从桌面唤起应用后悬浮窗菜单还盖在外面",
            body.contains("HIDE_MENU"),
        )
        assertTrue(
            "必须只在服务本来就在跑时发命令，否则会为了关一个不存在的菜单把服务拉起来",
            body.contains("running"),
        )
    }

    @Test
    fun hidingTheMenuClosesItWithoutWakingTheService() {
        assertTrue("服务必须导出 HIDE_MENU 命令", service.contains("const val HIDE_MENU"))

        val at = service.indexOf("HIDE_MENU ->")
        assertTrue("onStartCommand 必须处理 HIDE_MENU", at >= 0)
        val branch = service.substring(at, service.indexOf('\n', service.indexOf("closeMenu()", at)))
        assertTrue("收到 HIDE_MENU 要关菜单", branch.contains("closeMenu()"))
        assertTrue(
            "服务没起来时必须自己收摊，不能留一个空服务在后台",
            branch.contains("stopSelf"),
        )
    }

    @Test
    fun theCommandIsNotTheMenusOwnCloseChannel() {
        // `MenuCommand.CLOSE_MENU` 走菜单内部通道，前提是菜单已经开着；
        // 外部收摊必须是独立命令，否则「菜单没开」时那条路径什么也不做。
        assertTrue(
            "HIDE_MENU 不能复用 menu.close",
            service.contains("\"pet.HIDE_MENU\""),
        )
    }
}