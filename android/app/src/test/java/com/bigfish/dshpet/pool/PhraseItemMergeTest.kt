package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 条目合并的 **id 稳定性**（用户 2026-10-31 点名必须现在改）。
 *
 * 原话：「如果因为用户删了中间一条，导致后面所有条目的 ID 错位（连带着音频映射错乱），
 * 这是灾难性的……必须保证：用户在任何位置增删改，已有条目的 UUID 绝对不能变！」
 *
 * 这里把四种编辑方式逐个钉死：删中间、改文本、增中间、混合。
 */
class PhraseItemMergeTest {

    private fun item(id: String, text: String) = PhraseItem(id, text)

    private fun ids(items: List<PhraseItem>) = items.map { it.id }

    @Test
    fun `deleting the middle row keeps the rest intact`() {
        val old = listOf(item("a", "第一"), item("b", "第二"), item("c", "第三"))
        val merged = PhraseItem.mergeTexts(old, listOf("第一", "第三"))
        assertEquals("删掉中间一条后不能错位", listOf("a", "c"), ids(merged))
        assertEquals(listOf("第一", "第三"), merged.map { it.text })
    }

    @Test
    fun `deleting the first row keeps the rest intact`() {
        val old = listOf(item("a", "一"), item("b", "二"), item("c", "三"))
        val merged = PhraseItem.mergeTexts(old, listOf("二", "三"))
        assertEquals(listOf("b", "c"), ids(merged))
    }

    @Test
    fun `editing text in place keeps the same id`() {
        val old = listOf(item("a", "第一"), item("b", "第二"), item("c", "第三"))
        val merged = PhraseItem.mergeTexts(old, listOf("第一", "第二改", "第三"))
        assertEquals("改错别字不该换 id（否则录音成孤儿）", listOf("a", "b", "c"), ids(merged))
        assertEquals("第二改", merged[1].text)
    }

    @Test
    fun `inserting in the middle keeps existing ids`() {
        val old = listOf(item("a", "第一"), item("c", "第三"))
        val merged = PhraseItem.mergeTexts(old, listOf("第一", "新的", "第三"))
        assertEquals("a", merged[0].id)
        assertEquals("c", merged[2].id)
        assertTrue("中间那条必须是新 id", merged[1].id !in setOf("a", "c"))
    }

    @Test
    fun `appending keeps existing ids`() {
        val old = listOf(item("a", "一"), item("b", "二"))
        val merged = PhraseItem.mergeTexts(old, listOf("一", "二", "三"))
        assertEquals(listOf("a", "b"), ids(merged).take(2))
        assertNotEquals("b", merged[2].id)
    }

    @Test
    fun `deleting and editing at once`() {
        val old = listOf(item("a", "一"), item("b", "二"), item("c", "三"), item("d", "四"))
        val merged = PhraseItem.mergeTexts(old, listOf("一", "三改", "四"))
        assertEquals("a", merged[0].id)
        assertEquals("c", merged[1].id)   // 三改 = 原三条目，位置 1 兜底命中
        assertEquals("d", merged[2].id)
    }

    @Test
    fun `duplicate texts are matched in order`() {
        val old = listOf(item("a", "嗯"), item("b", "嗯"))
        val merged = PhraseItem.mergeTexts(old, listOf("嗯", "嗯"))
        assertEquals("重复文本按出现顺序配对", listOf("a", "b"), ids(merged))
    }

    @Test
    fun `removing one duplicate keeps the other`() {
        val old = listOf(item("a", "嗯"), item("b", "嗯"))
        val merged = PhraseItem.mergeTexts(old, listOf("嗯"))
        assertEquals(1, merged.size)
        assertEquals("a", merged[0].id)
    }

    @Test
    fun `reordering keeps ids attached to their text`() {
        val old = listOf(item("a", "一"), item("b", "二"), item("c", "三"))
        val merged = PhraseItem.mergeTexts(old, listOf("三", "一", "二"))
        assertEquals("id 必须跟着文本走", setOf("a", "b", "c"), ids(merged).toSet())
        assertEquals("c", merged[0].id)
        assertEquals("a", merged[1].id)
        assertEquals("b", merged[2].id)
    }

    @Test
    fun `empty old list creates fresh ids`() {
        val merged = PhraseItem.mergeTexts(emptyList(), listOf("甲", "乙"))
        assertEquals(2, merged.size)
        assertEquals(2, ids(merged).toSet().size)
    }

    @Test
    fun `clearing all rows yields empty list`() {
        val old = listOf(item("a", "一"))
        assertTrue(PhraseItem.mergeTexts(old, emptyList()).isEmpty())
    }

    @Test
    fun `ids are never reused across new rows`() {
        val old = listOf(item("a", "一"))
        val merged = PhraseItem.mergeTexts(old, listOf("一", "新1", "新2"))
        assertEquals("三条 id 必须互不相同", 3, ids(merged).toSet().size)
    }
}