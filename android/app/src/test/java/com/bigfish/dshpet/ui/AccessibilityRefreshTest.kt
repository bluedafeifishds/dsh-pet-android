package com.bigfish.dshpet.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 无障碍状态的"回前台重查"接线（dsh252）。
 *
 * 用户反馈：「已经授予了无障碍权限桌宠内还是显示未开启（尽管灵动岛已经可以在状态栏中正常使用），
 * 产生原因是无障碍再次授权。」
 *
 * 根因：状态存在 `remember(tick, component)` 里，从系统设置授权回来时 ON_RESUME 不改变 tick；
 * 且自动重试只对 `ENABLED_NOT_BOUND`，`OFF` 永远不重试。
 *
 * ⚠️ GT2 当前无障碍是关的，**这条真机复现不了** —— 本节只能验接线，不能验真机表现。
 */
class AccessibilityRefreshTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun theStatusIsRecheckedWhenThePageComesBackToTheForeground() {
        // dsh339：判定/重查收口到共享函数后，这几条实现细节从 BootSection.kt 搬到了
        // AccessibilityState.kt —— 判据跟着实现走，但**只允许存在一份**（下面还有一条钉死这点）。
        val state = code(source("ui/AccessibilityState.kt"))
        assertTrue("必须注册生命周期观察者", state.contains("LifecycleEventObserver"))
        assertTrue("回到前台（ON_RESUME）要强制重算", state.contains("Lifecycle.Event.ON_RESUME"))
        assertTrue("观察者要能改变 tick（否则 remember 不会重算）", state.contains("tick++"))
        assertTrue("必须注销观察者（页面销毁后回调一个已死的作用域是泄漏）",
            state.contains("removeObserver(observer)"))
    }

    @Test
    fun bothUnboundStatesKeepPolling() {
        val state = code(source("ui/AccessibilityState.kt"))
        assertTrue(
            "轮询判据必须是 shouldPoll(state)，不许再写死只查 ENABLED_NOT_BOUND",
            state.contains("AccessibilityStatus.shouldPoll(state)"),
        )
        assertTrue("旧写法（只对 ENABLED_NOT_BOUND 轮询）必须消失",
            !state.contains("state == AccessibilityStatus.State.ENABLED_NOT_BOUND"))
    }

    /**
     * dsh339：状态行**只许**走共享函数。
     *
     * 200 抽了 `rememberAccessibilityState()`，但 `BootSection.IslandStatusBarRow()` 留了一份
     * 内联副本 —— 同一先决条件三处代码。这条钉死"内联副本不许回来"。
     */
    @Test
    fun theStatusRowUsesTheSharedReaderInsteadOfItsOwnInlineCopy() {
        val boot = code(source("ui/BootSection.kt"))
        assertTrue("状态行必须用共享函数", boot.contains("rememberAccessibilityState()"))
        assertTrue("内联观察者副本不许回来", !boot.contains("LifecycleEventObserver"))
        assertTrue("内联轮询副本不许回来", !boot.contains("AccessibilityStatus.shouldPoll"))
        assertTrue("「重新检查」必须走共享函数的 refresh()", boot.contains(".refresh()"))
    }
}
