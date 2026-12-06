package com.bigfish.dshpet.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三级降级链 + key 绑定测试（P3.1）。
 *
 * 用户 2026-10-25 纠偏后的硬要求：**文本与录音必须同 key**，不能按"第几句"猜。
 */
class VoiceResolverTest {

    private val present = setOf("lore/lore1.ogg", "click/click3.ogg")

    private fun assetOnly() = VoiceResolver(
        hasCustom = { false },
        hasAsset = { it in present },
    )

    @Test
    fun `custom voices take precedence over bundled assets`() {
        val r = VoiceResolver(
            // 自定义语音按 key 命名（`lore1.ogg` 覆盖内置 lore1）。
            hasCustom = { it == "lore1" },
            hasAsset = { it in present },
        )
        assertEquals(VoiceResolver.Source.CUSTOM, r.resolve("lore1")?.source)
        assertEquals("lore1", r.resolve("lore1")?.path)
    }

    @Test
    fun `missing custom falls through to assets`() {
        assertEquals(VoiceResolver.Source.ASSET, assetOnly().resolve("click3")?.source)
    }

    @Test
    fun `missing both returns null instead of throwing`() {
        assertNull(assetOnly().resolve("lore9"))
    }

    @Test
    fun `corrupt file in layer one still falls through to layer two`() {
        val r = VoiceResolver(
            hasCustom = { throw IllegalStateException("bad custom pack") },
            hasAsset = { it in present },
        )
        assertEquals(VoiceResolver.Source.ASSET, r.resolve("lore1")?.source)
    }

    @Test
    fun `unknown key resolves to nothing`() {
        val r = VoiceResolver(hasAsset = { true })
        assertNull(r.resolve("no_such_key"))
        assertNull(r.resolve(""))
    }

    // ---- key 绑定：这是本轮纠偏的核心 ----------------------------------------

    @Test
    fun `every bundled ogg has a text entry`() {
        // 49 条文本、49 条路径，一个都不许缺——缺了就是"有声音没字幕"或反之。
        assertEquals(VoiceLines.LINES.size, VoiceLines.PATHS.size)
        for (key in VoiceLines.LINES.keys) {
            assertTrue("missing path for $key", VoiceLines.pathOf(key) != null)
        }
    }

    @Test
    fun `text and recording are bound through the same key`() {
        // 上游 lore6 的原文，必须能反查回 lore6 这个 key。
        val text = "显然有另一个更强的 agent 在这里干过活。我先走了。"
        assertEquals("lore6", VoiceLines.keyOfText(text))
        assertEquals(text, VoiceLines.textOf("lore6"))
    }

    @Test
    fun `lore texts are the upstream originals not invented ones`() {
        // 用户纠偏点：原先我把 lore6 配成了"再陪你一会儿"。
        assertEquals("真当我是便宜货啊！", VoiceLines.textOf("lore2"))
        assertEquals("哪来的电脑病毒。", VoiceLines.textOf("lore5"))
        assertEquals("我不是胖，我是圆。圆是几何，胖是评价。", VoiceLines.textOf("lore8"))
    }

    @Test
    fun `user written line has no key so it stays text only`() {
        assertNull(VoiceLines.keyOfText("再陪你一会儿。"))
    }

    @Test
    fun `idle group matches upstream and contains lore easter eggs`() {
        val idle = VoiceLines.filesOf("idle")
        assertEquals(12, idle.size)
        assertTrue("lore1" in idle)
        assertTrue("lore2" in idle)
        assertTrue("idle10" in idle)
    }

    @Test
    fun `click group includes lore3 to lore5 like upstream`() {
        val click = VoiceLines.filesOf("click")
        assertEquals(8, click.size)
        assertEquals(listOf("lore3", "lore4", "lore5"), click.takeLast(3))
    }

    @Test
    fun `every group member resolves to a real path`() {
        for ((group, keys) in VoiceLines.GROUPS) {
            for (key in keys) {
                assertTrue("$group/$key has no path", VoiceLines.pathOf(key) != null)
            }
        }
    }
}