package com.bigfish.dshpet.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语音包导入规则（P3.1 清债指令第 4 条）。
 *
 * 这些规则是**契约**：单文件 5 MB、总量 20 MB、只收三种格式、文件名必须对上 key。
 * 改任何一条都必须先改这里。
 */
class VoiceRulesTest {

    @Test
    fun `ogg is accepted and maps to its key`() {
        val plan = VoiceRules.planFiles(listOf("lore1.ogg" to 1024L))
        assertEquals(1, plan.accepted.size)
        assertEquals("lore1", plan.accepted[0].key)
        assertTrue(plan.rejected.isEmpty())
    }

    @Test
    fun `unsupported format is rejected`() {
        val plan = VoiceRules.planFiles(listOf("lore1.flac" to 1024L, "lore2.m4a" to 1024L))
        assertEquals(0, plan.accepted.size)
        assertEquals(
            listOf(VoiceRules.Reason.UNSUPPORTED_FORMAT, VoiceRules.Reason.UNSUPPORTED_FORMAT),
            plan.rejected.map { it.reason },
        )
    }

    @Test
    fun `file above five megabytes is rejected`() {
        val plan = VoiceRules.planFiles(listOf("lore1.ogg" to (VoiceRules.MAX_FILE_BYTES + 1)))
        assertEquals(0, plan.accepted.size)
        assertEquals(VoiceRules.Reason.FILE_TOO_LARGE, plan.rejected[0].reason)
    }

    @Test
    fun `file exactly at the limit passes`() {
        val plan = VoiceRules.planFiles(listOf("lore1.ogg" to VoiceRules.MAX_FILE_BYTES))
        assertEquals(1, plan.accepted.size)
    }

    @Test
    fun `name that matches no known key is rejected`() {
        // 导进去也永远不会被播到，属于垃圾数据，不如当场说清楚。
        val plan = VoiceRules.planFiles(listOf("my_custom_voice.ogg" to 1024L))
        assertEquals(VoiceRules.Reason.UNKNOWN_KEY, plan.rejected[0].reason)
    }

    @Test
    fun `empty file is rejected`() {
        val plan = VoiceRules.planFiles(listOf("lore1.ogg" to 0L))
        assertEquals(VoiceRules.Reason.EMPTY, plan.rejected[0].reason)
    }

    @Test
    fun `total over twenty megabytes stops accepting further files`() {
        // 4 个 5 MB（正好 20 MB）能进，第 5 个必须被拒。
        val entries = (1..4).map { "idle$it.ogg" to VoiceRules.MAX_FILE_BYTES } +
            ("click1.ogg" to VoiceRules.MAX_FILE_BYTES)
        val plan = VoiceRules.planFiles(entries)
        assertEquals(4, plan.accepted.size)
        assertEquals(1, plan.rejected.size)
        assertEquals("click1.ogg", plan.rejected[0].name)
        assertTrue(plan.totalBytes <= VoiceRules.MAX_TOTAL_BYTES)
    }

    @Test
    fun `keyOf strips only the last extension`() {
        assertEquals("lore1", VoiceRules.keyOf("lore1.ogg"))
        assertEquals("lore.1", VoiceRules.keyOf("lore.1.mp3"))
        assertEquals("noext", VoiceRules.keyOf("noext"))
        assertEquals("", VoiceRules.keyOf(""))
    }

    @Test
    fun `unknown extension yields empty string`() {
        assertEquals("", VoiceRules.extensionOf("noext"))
        assertEquals("ogg", VoiceRules.extensionOf("lore1.OGG"))
    }

    @Test
    fun `every bundled key is addressable by a custom file name`() {
        // 用户要覆盖内置录音，文件名就必须能写出来；这里确认 49 个 key 都可作文件名。
        for (key in VoiceLines.LINES.keys) {
            assertTrue("$key must be a valid file stem", key.none { it in "/\\:*?\"<>|" })
        }
        assertNull(VoiceLines.textOf("definitely_not_a_key"))
    }
}