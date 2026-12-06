package com.bigfish.dshpet.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 台词四级分流 + "没有自带台词"提示的接线（dsh253）。
 *
 * ⚠️ 源码结构断言，不是运行时行为测试；真机行为（第三方形象说话/沉默、提示出现）要装机验。
 */
class SkinPhrasesWiringTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    private fun res(relative: String): String {
        val candidates = listOf("src/main/res/$relative", "app/src/main/res/$relative")
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 res/$relative")
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun phrasesForHasFourLevelsInOrderAndThirdPartyNeverFallsBackToBuiltinText() {
        val service = code(source("PetOverlayService.kt"))
        val body = service.substringAfter("override fun phrasesFor(state: PhraseState, pet: PetHandle): List<String> {")
            .substringBefore("\n    }")
        val user = body.indexOf("config.texts.isNotEmpty()")
        val own = body.indexOf("ownPhrasesFor(skinId)")
        val builtin = body.indexOf("if (skinId == null)")
        val silent = body.indexOf("return emptyList()", builtin)
        assertTrue("① 用户台词最高", user >= 0)
        assertTrue("② 包自带在其后", own > user)
        assertTrue("③ 内置分支在包自带之后", builtin > own)
        assertTrue("④ 第三方必须明确沉默", silent > builtin)
        // 只有两处 return emptyList()：状态开关关着 + 第三方沉默。
        // 若第三方又回落内置，这里会变回一处或 catalog.phrases 出现两次。
        assertEquals(
            "第三方分支必须真的沉默（不许再回落内置）",
            2,
            Regex("return emptyList\\(\\)").findAll(body).count(),
        )
        assertEquals("catalog.phrases 只许出现在内置分支", 1, Regex("catalog\\.phrases\\b").findAll(body).count())
        assertEquals("visibleBuiltin 只许出现在内置分支", 1, Regex("visibleBuiltin").findAll(body).count())
    }

    /**
     * `dsh276` 3-2A：台词要按**这只自己的形象**取，而不是全家都用母宠那份。
     *
     * 这是纯源码扫描能钉住的接线：母宠仍走 `activeSkinId`（零变化），分身走 `handle.skinId`；
     * 配置从 `PoolRepository.forSkin(skinId)` 读；包自带台词从**该形象自己的 manifest** 读。
     */
    @Test
    fun everyCompanionReadsItsOwnSkinPhrases() {
        val service = code(source("PetOverlayService.kt"))
        val body = service.substringAfter("override fun phrasesFor(state: PhraseState, pet: PetHandle): List<String> {")
            .substringBefore("\n    }")
        assertTrue(
            "母宠必须仍用 activeSkinId、分身用自己的 skinId",
            body.contains("val skinId = if (pet.isCompanion) pet.skinId else activeSkinId"),
        )
        assertTrue("配置必须按形象取（不是全局 current）", body.contains("PoolRepository.forSkin(skinId)"))
        assertFalse("不许退回全员共用 current", body.contains("PoolRepository.current()"))

        val helper = service.substringAfter("private fun ownPhrasesFor(skinId: String?): Map<PhraseState, List<String>> {")
            .substringBefore("\n    }")
        assertTrue("当前形象走现成 catalog（零 IO）", helper.contains("return catalog.phrasesByState"))
        assertTrue("其它形象读它自己目录里的 manifest", helper.contains("SkinManifest.fromJson"))
        assertTrue("坏 manifest 不许崩，空表 + 留痕", helper.contains("Log.w(TAG"))
    }

    @Test
    fun theNoLinesHintIsSingleSourcedAndWired() {
        val pool = code(source("ui/page/PoolPage.kt"))
        assertTrue(
            "提示条件 = 第三方形象 + 没有自带台词 + 该状态还没写",
            pool.contains("phraseInfo.skinId != null") &&
                pool.contains("!phraseInfo.hasOwnPhrases") &&
                pool.contains("pool.phrasesOf(state).items.isEmpty()"),
        )
        assertTrue("要订阅服务发布的台词来源", pool.contains("PetRuntime.skinPhraseInfo"))
        val editor = code(source("ui/PhraseEditorPage.kt"))
        assertTrue("编辑器顶部显示提示", editor.contains("showNoOwnPhrasesHint && items.isEmpty()"))
        assertTrue(
            "文案只有一个 key",
            editor.contains("R.string.pool_phrase_no_skin_lines"),
        )
        val zh = res("values/strings_pool.xml")
        val en = res("values-en/strings_pool.xml")
        val zhLine = zh.lines().first { it.contains("name=\"pool_phrase_no_skin_lines\"") }
        val enLine = en.lines().first { it.contains("name=\"pool_phrase_no_skin_lines\"") }
        listOf(zhLine, enLine).forEach { line ->
            listOf("manifest", "phrases", "JSON", "字段", "目录").forEach { bad ->
                assertFalse("提示文案不许出现实现细节：$bad", line.contains(bad))
            }
        }
        assertTrue("中文说的是「没有自带台词」", zhLine.contains("没有自带台词"))
    }

    @Test
    fun theServicePublishesThePhraseInfo() {
        val service = code(source("PetOverlayService.kt"))
        assertTrue(
            "换形象时发布台词来源",
            service.contains("PetRuntime.skinPhraseInfo.value = PetRuntime.SkinPhraseInfo("),
        )
        assertTrue(
            "启动恢复形象时也要发布（那条路径不走 applySkin）",
            service.split("PetRuntime.skinPhraseInfo.value").size >= 3,
        )
    }

    @Test
    fun theInstallerWarnsAboutUnknownKeysInsteadOfDroppingSilently() {
        val installer = code(source("skin/SkinInstaller.kt"))
        assertTrue("必须 Log.w 留痕", installer.contains("manifest.phraseWarnings.forEach"))
        assertTrue("导入报告要能显示给用户", installer.contains("Log.w(TAG"))
        val screen = code(source("ui/skins/SkinImportScreen.kt"))
        assertTrue("装成功时也要把警告显示出来", screen.contains("phraseWarnings"))
    }

    @Test
    fun theFormatDocIsWritten() {
        // 单测的工作目录是 app 模块目录（repo/android/app）；本项目台账/文档在 D:\DSH-Test\docs，
        // 也就是 app 的三级上级，所以从近到远都试一遍。
        val candidates = listOf(
            File("../../../docs/06_动作素材/形象包台词格式.md"),
            File("../../docs/06_动作素材/形象包台词格式.md"),
            File("../docs/06_动作素材/形象包台词格式.md"),
            File("docs/06_动作素材/形象包台词格式.md"),
        )
        val doc = candidates.firstOrNull { it.isFile }
            ?: error("找不到包格式文档（试过 ${candidates.map { it.absolutePath }}）")
        val text = doc.readText(Charsets.UTF_8)
        assertTrue("文档要写 anger→angry 的坑", text.contains("anger") && text.contains("angry"))
        assertTrue("文档要写只出文字", text.contains("只出文字"))
        assertTrue("文档要写逐字复用会借录音", text.contains("逐字复用"))
        assertTrue("文档要写上限", text.contains("40") && text.contains("16 KB"))
    }
}
