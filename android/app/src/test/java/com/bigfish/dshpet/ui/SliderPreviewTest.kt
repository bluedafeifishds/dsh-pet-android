package com.bigfish.dshpet.ui

import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.SettingsRepository
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 滑块实时预览的契约（dsh250）。
 *
 * 用户两句话是这一批的验收：
 * 1. 「桌宠大小调整…没办法实时看到了」→ 拖动时宠物要跟着变；
 * 2. 但**不能**回到"每像素写一次原子 JSON"（dsh112 的老坑）→ 预览只动内存，落盘在松手。
 *
 * 另外钉住一条**静默数据丢失**的防线：`preview()` 先把值写进内存后，`save()` 若仍按
 * "和内存相等就早退"，松手那次根本不会写盘（用户看到生效、切页面回来就没了）。
 */
class SliderPreviewTest {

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

    @After
    fun restoreDefaults() {
        SettingsRepository.replaceForTest(PetOptions())
    }

    // ---------------------------------------------------------------- 节流

    @Test
    fun theGateAllowsThirtyHertzAndNoMore() {
        val gate = PreviewGate()
        assertTrue("第一次必须放行", gate.shouldEmit(1_000L))
        assertFalse("同一毫秒的第二次不许放行", gate.shouldEmit(1_000L))
        assertFalse("10ms 后仍在窗口内", gate.shouldEmit(1_010L))
        assertTrue("33ms 后放行", gate.shouldEmit(1_033L))
        assertFalse("刚放行后紧跟的一帧必须被挡", gate.shouldEmit(1_034L))
    }

    @Test
    fun theGateIsSharedNotPerSection() {
        // 两个滑块必须共用同一份实现（本项目老毛病：同一件事两条路必然漂移）。
        listOf("ui/AppearanceSection.kt", "ui/EdgeAttachSection.kt").forEach { path ->
            val ui = code(source(path))
            assertTrue("$path 必须走统一预览通道", ui.contains("rememberLivePreview()"))
            assertTrue("$path 必须处理离开页面时的提交", ui.contains("SliderCommitOnDispose("))
            assertFalse("$path 不许自己再写一套节流", ui.contains("PreviewGate("))
        }
    }

    // ---------------------------------------------------------------- 预览不落盘

    @Test
    fun previewNeverTouchesTheStore() {
        val repo = source("SettingsRepository.kt")
        val previewBody = repo.substringAfter("fun preview(next: PetOptions) {")
            .substringBefore("\n    }")
        assertFalse("预览路径绝不许碰 store", previewBody.contains("store"))
        assertFalse("预览路径不许写盘", previewBody.contains(".save("))
        assertTrue("预览只更新内存", previewBody.contains("_options.value"))
    }

    @Test
    fun savePersistsEvenAfterPreviewUpdatedMemory() {
        // 先预览（内存变了），再保存同一个值：save 必须仍然算"需要写盘"。
        SettingsRepository.replaceForTest(PetOptions(size = 1.0f))
        SettingsRepository.preview(PetOptions(size = 1.4f))
        assertEquals("预览要立刻改内存", 1.4f, SettingsRepository.current().size, 1e-6f)
        // 没有 store 时 save 不会崩；这里只钉"save 不早退"的源码契约（真落盘在真机上验）。
        val repo = source("SettingsRepository.kt")
        assertTrue("save 的判据必须是磁盘真值", repo.contains("normalized == persisted"))
        assertFalse("save 不许再按内存判等早退", repo.contains("if (normalized == _options.value) return"))
        SettingsRepository.save(PetOptions(size = 1.4f))
    }

    @Test
    fun resetAlsoForgetsThePersistedValue() {
        val repo = source("SettingsRepository.kt")
        val resetBody = repo.substringAfter("fun reset() {").substringBefore("\n    }")
        assertTrue("reset 必须同步 persisted，否则重置后第一次保存会早退", resetBody.contains("persisted = fresh"))
    }

    // ---------------------------------------------------------------- 两个滑块都接线了

    @Test
    fun theSizeSliderPreviewsWhileDraggingAndSavesOnRelease() {
        val ui = code(source("ui/AppearanceSection.kt"))
        val changed = ui.substringAfter("changed = { v ->").substringBefore("onFinished")
        assertTrue("拖动中必须发预览", changed.contains("preview(options.copy(size = v))"))
        assertFalse("拖动中不许落盘", changed.contains("onChanged("))
        val finish = ui.substringAfter("onFinished = {").substringBefore("})")
        assertTrue("松手才落盘", finish.contains("onChanged(options.copy(size = draft))"))
    }

    @Test
    fun theOverhangSliderPreviewsWhileDraggingAndSavesOnRelease() {
        val ui = code(source("ui/EdgeAttachSection.kt"))
        val changed = ui.substringAfter("onValueChange = { v ->").substringBefore("onValueChangeFinished")
        assertTrue("拖动中必须发预览", changed.contains("preview(options.copy(edgeOutsetPercent = draftPercent))"))
        assertFalse("拖动中不许落盘", changed.contains("onChanged("))
        val finish = ui.substringAfter("onValueChangeFinished = {").substringBefore("valueRange")
        assertTrue("松手才落盘", finish.contains("onChanged(options.copy(edgeOutsetPercent = draftPercent))"))
    }
}
