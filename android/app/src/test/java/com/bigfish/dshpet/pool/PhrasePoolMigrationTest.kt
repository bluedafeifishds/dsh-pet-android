package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 台词池 **schema** 迁移（P4.5 第 6 条 + 审查文档 §3.6）。
 *
 * 注意与同包的 `PoolMigrationTest` 区分：那个测的是 P2 阶段"pet.xml 三池搬迁"，
 * 本文件测的是 `List<String>` → `List<PhraseItem>` 的 **v0→v1→v2 结构升级**。
 *
 * 迁移写错的代价是**用户台词全丢**，所以四条契约逐条钉死。
 */
class PhrasePoolMigrationTest {

    private val noCopy = PoolMigration.AudioCopier { _, _ -> null }

    @Test
    fun `empty input yields empty pool`() {
        val r = PoolMigration.migrate(null)
        assertEquals(PoolMigration.CURRENT, r.schema)
        assertTrue(r.items.isEmpty())
        assertFalse("空输入不算迁移", r.migrated)
    }

    @Test
    fun `v0 bare array is upgraded`() {
        val raw = """["早安","今天也要加油"]"""
        val r = PoolMigration.migrate(raw, noCopy)
        assertEquals(PoolMigration.SCHEMA_V2, r.schema)
        assertTrue("结构变了就算迁移", r.migrated)
        assertEquals(2, r.items.size)
        assertEquals("早安", r.items[0].text)
        assertTrue("每条都必须有 id", r.items.all { it.id.isNotBlank() })
        assertEquals(PhraseItem.DEFAULT_CATEGORY, r.items[0].category)
    }

    @Test
    fun `v1 object is upgraded`() {
        val raw = """{"version":1,"items":["第一句","第二句"]}"""
        val r = PoolMigration.migrate(raw, noCopy)
        assertTrue(r.migrated)
        assertEquals(2, r.items.size)
    }

    @Test
    fun `v2 is left alone and reported as not migrated`() {
        val original = PoolMigration.encode(
            listOf(PhraseItem("id-a", "已迁移过", "audio/a.wav")),
        )
        val r = PoolMigration.migrate(original, noCopy)
        assertEquals(PoolMigration.SCHEMA_V2, r.schema)
        assertFalse("重复迁移必须零副作用", r.migrated)
        assertEquals(1, r.items.size)
        assertEquals("id-a", r.items[0].id)
        assertEquals("audio/a.wav", r.items[0].audioUri)
    }

    @Test
    fun `migration is idempotent`() {
        val raw = """["同一句","同一句"]"""
        val first = PoolMigration.migrate(raw, noCopy)
        val second = PoolMigration.migrate(PoolMigration.encode(first.items), noCopy)
        assertEquals("再迁一次条目数不变", first.items.size, second.items.size)
        assertEquals("id 也不许变", first.items.map { it.id }, second.items.map { it.id })
        assertFalse(second.migrated)
    }

    @Test
    fun `duplicate texts get distinct ids`() {
        // 用户可能有两句一模一样的台词；只用 text 做种子会撞 id
        val r = PoolMigration.migrate("""["嗯","嗯"]""", noCopy)
        assertEquals(2, r.items.size)
        assertEquals("重复文本必须得到不同 id", 2, r.items.map { it.id }.toSet().size)
    }

    @Test
    fun `deterministic id is stable across calls`() {
        val a = PoolMigration.deterministicId("早安", 0)
        val b = PoolMigration.deterministicId("早安", 0)
        assertEquals(a, b)
        assertNotNull(java.util.UUID.fromString(a))
    }

    @Test
    fun `broken json does not throw and reports parse error`() {
        val r = PoolMigration.migrate("{这不是 json", noCopy)
        assertTrue(r.warnings.contains("parse-error"))
        assertTrue(r.items.isEmpty())
        assertFalse(r.migrated)
    }

    @Test
    fun `external audio uri is copied into private path`() {
        val item = PhraseItem("id-b", "带音频", "content://media/audio/1")
        val warnings = mutableListOf<String>()
        val relocated = PoolMigration.relocateAudio(
            item,
            PoolMigration.AudioCopier { _, id -> "audio/$id.wav" },
            warnings,
        )
        assertEquals("audio/id-b.wav", relocated.audioUri)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `failed audio copy clears the uri but keeps the item`() {
        val item = PhraseItem("id-c", "音频丢了", "content://gone/1")
        val warnings = mutableListOf<String>()
        val relocated = PoolMigration.relocateAudio(item, noCopy, warnings)
        assertNull("复制失败置 null，绝不阻断", relocated.audioUri)
        assertEquals("条目本身必须留下", "音频丢了", relocated.text)
        assertTrue(warnings.any { it.startsWith(PoolMigration.AUDIO_MISSING_PREFIX) })
    }

    @Test
    fun `copier throwing is treated as missing not crash`() {
        val item = PhraseItem("id-d", "x", "file:///sdcard/a.wav")
        val warnings = mutableListOf<String>()
        val relocated = PoolMigration.relocateAudio(
            item,
            PoolMigration.AudioCopier { _, _ -> throw java.io.IOException("boom") },
            warnings,
        )
        assertNull(relocated.audioUri)
        assertTrue(warnings.any { it.startsWith(PoolMigration.AUDIO_MISSING_PREFIX) })
    }

    @Test
    fun `local relative audio is not touched`() {
        val item = PhraseItem("id-e", "x", "audio/already.wav")
        val warnings = mutableListOf<String>()
        val relocated = PoolMigration.relocateAudio(item, noCopy, warnings)
        assertEquals("audio/already.wav", relocated.audioUri)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `encode round trips through migrate`() {
        val items = listOf(
            PhraseItem("a", "一", "audio/a.wav", enabled = true, category = "greet", createdAt = 5L),
            PhraseItem("b", "二", null, enabled = false),
        )
        val r = PoolMigration.migrate(PoolMigration.encode(items), noCopy)
        assertEquals(2, r.items.size)
        assertEquals("greet", r.items[0].category)
        assertEquals(5L, r.items[0].createdAt)
        assertFalse(r.items[1].enabled)
        assertNull(r.items[1].audioUri)
    }

    @Test
    fun `audio uri policy classifies schemes`() {
        assertTrue(AudioUriPolicy.needsCopy("content://x/y"))
        assertTrue(AudioUriPolicy.needsCopy("file:///sdcard/a.wav"))
        assertTrue(AudioUriPolicy.needsCopy("https://example.com/a.wav"))
        assertFalse("已经是私有相对路径", AudioUriPolicy.needsCopy("audio/x.wav"))
        assertFalse("空值不需要复制", AudioUriPolicy.needsCopy(null))
        assertFalse(AudioUriPolicy.needsCopy(""))
    }

    @Test
    fun `audio uri policy keeps extension`() {
        assertEquals(".mp3", AudioUriPolicy.extensionOf("content://x/y.mp3"))
        assertEquals(".wav", AudioUriPolicy.extensionOf("content://x/y"))
    }
}