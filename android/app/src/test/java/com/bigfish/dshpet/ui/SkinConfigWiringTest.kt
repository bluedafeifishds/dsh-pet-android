package com.bigfish.dshpet.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 切形象时"配置四步"的接线（dsh253）。
 *
 * 背景：本项目栽过"clips 与 pubClips 不一致 = publish 没跑"的坑。切形象时如果只换了池子
 * 和动作配置、漏了 `publishActionClips()`，现象是**动作配置变了、界面还是上一个形象的动作表**。
 *
 * ⚠️ 这是源码结构断言，不是运行时行为测试；真机行为要装机后点一遍"切换形象"。
 */
class SkinConfigWiringTest {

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
    fun switchingASkinRunsAllFourStepsInOrder() {
        val service = code(source("PetOverlayService.kt"))
        val body = service.substringAfter("private fun switchConfigTo(skinId: String?) {")
            .substringBefore("\n    }")
        val pool = body.indexOf("PoolRepository.switchTo(skinId)")
        val reload = body.indexOf("reloadActionSettings()")
        val publish = body.indexOf("publishActionClips()")
        val options = body.indexOf("reloadOptions()")
        assertTrue("① 先切池", pool >= 0)
        assertTrue("② 再重读动作配置", reload > pool)
        assertTrue("③ 必须 publishActionClips（漏了 UI 还显示上个形象的动作）", publish > reload)
        assertTrue("④ 最后 reloadOptions", options > publish)
    }

    @Test
    fun everySkinSwitchPathCallsTheFourStepSwitch() {
        val service = code(source("PetOverlayService.kt"))
        val onSelection = service.substringAfter("private fun onSkinSelection(activeId: String?) {")
            .substringBefore("private fun rescanAssetsAsync()")
        assertTrue("切回内置要换配置", onSelection.contains("switchConfigTo(activeSkinId)"))
        assertTrue("切到第三方也要换配置", onSelection.split("switchConfigTo(activeSkinId)").size >= 2)
        assertTrue(
            "启动恢复形象时也要换配置（否则开机读到的是内置配置）",
            service.contains("mark(\"activeSkinCatalog\")"),
        )
        val startup = service.substringAfter("mark(\"activeSkinCatalog\")").take(300)
        assertTrue("启动路径同样要 switchConfigTo", startup.contains("switchConfigTo(activeSkinId)"))
    }

    @Test
    fun actionConfigNoLongerLivesInOneGlobalDirectory() {
        val service = code(source("PetOverlayService.kt"))
        assertTrue(
            "动作配置目录必须按当前形象算（并经 ConfigMigrator 兜底老路径）",
            service.contains("ConfigMigrator.actionsDir(filesDir, activeSkinId)"),
        )
        assertFalse(
            "不许再用全局 filesDir 当动作配置目录（by lazy 会把第一个形象记一辈子）",
            service.contains("ActionConfigStore(filesDir)"),
        )
        val ui = code(source("ui/ActionSection.kt"))
        assertTrue(
            "配置页也必须读当前形象的目录（同一个解析器，避免界面与服务分裂）",
            ui.contains("ConfigMigrator.actionsDir(context.filesDir, skinState.activeId)"),
        )
        assertFalse("配置页不许再读全局目录", ui.contains("ActionConfigStore(context.filesDir)"))
    }

    @Test
    fun theUiRebuildsWhenTheActiveSkinChanges() {
        val actions = code(source("ui/ActionSection.kt"))
        assertTrue("必须订阅登记簿（remember 里存死 skinId 会一直显示旧配置）",
            actions.contains("SkinStore.install(context)") && actions.contains("skinFlow.collectAsState()"))
        assertTrue("配置目录按 activeId 记忆，换形象即重建",
            actions.contains("remember(skinState.activeId)"))
        assertTrue("页面级状态随目录重置（否则编辑中的旧配置会留在界面）",
            actions.contains("remember(configDir)") && actions.contains("var settings by remember(configDir)"))
        val tab = code(source("ui/tab/PoolTab.kt"))
        assertTrue("互动池整页按 skinId 重建", tab.contains("key(skinState.activeId)"))
    }

    @Test
    fun configPathsStayOutOfTheMaterialDirectory() {
        val paths = code(source("config/ConfigPaths.kt"))
        assertTrue("配置根目录是 config", paths.contains("ROOT = \"config\""))
        assertTrue("内置形象用保留名", paths.contains("BUILTIN_DIR = \"__builtin__\""))
        assertFalse("配置目录不许写进 files/skins", paths.contains("\"skins\""))
    }
}
