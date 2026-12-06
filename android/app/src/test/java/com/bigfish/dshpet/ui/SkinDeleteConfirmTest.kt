package com.bigfish.dshpet.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 删除第三方形象的确认框接线（dsh253）。
 *
 * 现状（改前）：`SkinParts.kt` 的删除按钮直接回调，`ImportedSkinsScreen` 立刻
 * `removeWithFiles` —— 一点即删，可能连带 1.4GB 素材目录，而**卸载动作包反倒有确认框**。
 *
 * ⚠️ 源码结构断言，不是 Compose UI 测试；真机交互（勾选/取消/删除）要装机后验。
 */
class SkinDeleteConfirmTest {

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
    fun deletionGoesThroughAConfirmDialogWithAnOptInPurge() {
        val ui = code(source("ui/skins/ImportedSkinsScreen.kt"))
        assertTrue("删除必须弹确认框", ui.contains("AlertDialog("))
        assertTrue("必须能勾选\"同时清理台词和图片\"", ui.contains("Checkbox("))
        assertTrue(
            "勾选默认关闭（不勾 = 保留配置）",
            ui.contains("var purgeConfig by remember { mutableStateOf(false) }"),
        )
        // 勾选行必须紧跟"会保留"那句话（lead 指定，逻辑才连得上）
        val hint = ui.indexOf("resource_delete_skin_keep_hint")
        val purge = ui.indexOf("resource_delete_skin_purge")
        assertTrue("提示与勾选行都存在", hint >= 0 && purge > hint)
    }

    @Test
    fun theDeleteStepsRunInTheSafeOrder() {
        val ui = code(source("ui/skins/ImportedSkinsScreen.kt"))
        val remove = ui.indexOf("SkinStore.removeWithFiles(id)")
        val purge = ui.indexOf("SkinConfigRetention.afterSkinRemoved(")
        val rescan = ui.indexOf("PetOverlayService.RESCAN_ASSETS", purge)
        assertTrue("① 先删素材", remove >= 0)
        assertTrue("② 再决定配置去留", purge > remove)
        assertTrue("③ 最后才通知重扫（反过来会留下半个状态）", rescan > purge)
    }

    @Test
    fun theRetentionDecisionHasExactlyOneCallSite() {
        val root = listOf(File("src/main/java/com/bigfish/dshpet"), File("app/src/main/java/com/bigfish/dshpet"))
            .first { it.isDirectory }
        val callSites = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .count { file ->
                file.readText(Charsets.UTF_8).lines()
                    .map { it.substringBefore("//") }
                    .any { it.contains("SkinConfigRetention.afterSkinRemoved(") }
            }
        assertEquals("删除后配置去留只许一个决策入口（不许散在多处）", 1, callSites)
    }

    private fun res(relative: String): String {
        val candidates = listOf("src/main/res/$relative", "app/src/main/res/$relative")
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 res/$relative（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun orphanCleanupIsConditionalAndDoesADryRunFirst() {
        val ui = code(source("ui/skins/ImportedSkinsScreen.kt"))
        assertTrue("没有残留时这一行必须完全不出现", ui.contains("if (orphans.isNotEmpty())"))
        assertTrue("列表来自纯函数的 dry-run", ui.contains("ConfigOrphans.orphans("))
        assertTrue("确认框里要列出具体是哪些 + 合计体积", ui.contains("resource_orphan_clean_body"))
        assertTrue("确认后才真删", ui.contains("ConfigOrphans.delete("))
        assertTrue("删完同屏刷新（这一行要消失）", ui.contains("orphanVersion++"))
    }

    @Test
    fun theDialogCopyExistsInBothLanguages() {
        val zh = res("values/strings_resource.xml")
        val en = res("values-en/strings_resource.xml")
        listOf(
            "resource_delete_skin_title",
            "resource_delete_skin_keep_hint",
            "resource_delete_skin_purge",
            "resource_delete_skin_confirm",
            "resource_orphan_clean_row",
            "resource_orphan_clean_title",
            "resource_orphan_clean_body",
            "resource_orphan_clean_confirm",
        ).forEach { key ->
            assertTrue("中文缺 $key", zh.contains("name=\"$key\""))
            assertTrue("英文缺 $key", en.contains("name=\"$key\""))
        }
        assertTrue(
            "用户可见文案不许出现实现细节",
            !zh.contains("files/config") && !zh.contains("JSON") && !zh.contains("目录"),
        )
    }
}
