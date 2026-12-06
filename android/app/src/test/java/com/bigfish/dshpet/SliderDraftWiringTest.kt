package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页滑块的「草稿态」接线契约（dsh112 / UB-24）。
 *
 * 用户要求：「设置页滑块改成草稿态（sliderTempValue），拖动时不写盘，松手才持久化。」
 *
 * 为什么用静态扫描：写盘发生在 `onChanged` → `SettingsRepository` → 原子 JSON
 * （整份序列化 + fsync + rename）这条链上，Compose 单测跑不到；而"拖动时到底有没有
 * 调 onChanged"在源码里是**一眼可判**的。所以这里盯的是接线形态：
 * `Slider.onValueChange` 只许改草稿，`onValueChangeFinished` 才许提交。
 */
class SliderDraftWiringTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录=${File(".").absolutePath}）")
        return file.readText()
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun theEdgeOverhangSliderOnlyCommitsOnRelease() {
        val text = code(source("ui/EdgeAttachSection.kt"))
        assertTrue("滑块值必须来自草稿态", text.contains("var draftPercent by remember("))
        val drag = text.substringAfter("onValueChange = { v ->").substringBefore("onValueChangeFinished")
        assertTrue("拖动时要改草稿", drag.contains("draftPercent = v.roundToInt()"))
        assertTrue("拖动时要发实时预览（只动内存）",
            drag.contains("preview(options.copy(edgeOutsetPercent = draftPercent))"))
        val finish = text.substringAfter("onValueChangeFinished = {").substringBefore("valueRange")
        assertTrue("松手才写盘", finish.contains("onChanged(options.copy(edgeOutsetPercent = draftPercent))"))
        assertFalse(
            "拖动回调里绝对不能直接落盘（原来就是这里每移一像素写一次设置）",
            drag.contains("onChanged("),
        )
        assertTrue("读数必须来自草稿", text.contains("draftPercent%"))
    }

    @Test
    fun theRambleIntervalSliderOnlyCommitsOnRelease() {
        val text = code(source("ui/RambleSection.kt"))
        assertTrue("间隔滑块也要草稿态", text.contains("var draftMinutes by remember(seconds)"))
        assertTrue("拖动只改草稿", text.contains("onValueChange = { draftMinutes = it }"))
        assertTrue("松手才提交", text.contains("onValueChangeFinished = { onValue(draftMinutes * 60f) }"))
        assertFalse("原来的每帧提交必须消失", text.contains("onValueChange = { onValue(it * 60f) }"))
    }

    @Test
    fun theSharedSliderOffersAFinishCallback() {
        val text = code(source("ui/SettingsComponents.kt"))
        assertTrue("共用组件必须暴露 onFinished，草稿态才有地方提交",
            text.contains("onFinished: () -> Unit"))
        assertTrue("真正接到 Compose 的 onValueChangeFinished",
            text.contains("onValueChangeFinished = onFinished"))
    }

    @Test
    fun noSliderWritesSettingsFromItsDragCallback() {
        // 全量扫描：任何 `onValueChange = { ... onChanged(` / `onValue(` 直接提交的写法都算违规。
        val uiDir = listOf("src/main/java/com/bigfish/dshpet/ui", "app/src/main/java/com/bigfish/dshpet/ui")
            .map { File(it) }.first { it.isDirectory }
        val offenders = uiDir.listFiles { f -> f.extension == "kt" }.orEmpty().filter { f ->
            val body = code(f.readText())
            Regex("""onValueChange\s*=\s*\{[^}]*\b(onChanged|onValue)\s*\(""").containsMatchIn(body)
        }.map { it.name }
        assertTrue("这些滑块仍在拖动时写盘：$offenders", offenders.isEmpty())
    }
}
