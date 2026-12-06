package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 台词池**旧数据无损升级**（P4.5 第 6 条验收）。
 *
 * 用户要求「迁移做完后，先测一次旧数据无损升级」。这里钉死三件事：
 * ①v2 的 `texts` 能读出来；②升级后条目有稳定 id；③再写再读不丢内容、不重复。
 */
class PhrasePoolUpgradeTest {

    private fun read(raw: String): InteractionPool =
        InteractionPool.fromJson(Json.parseOrNull(raw), null)

    @Test
    fun `legacy texts survive the upgrade`() {
        val raw = """
            {"version":2,"phrases":{
              "click":{"enabled":true,"texts":["戳我干嘛","别戳了"]},
              "idle":{"enabled":false,"texts":["发呆中"]}
            }}
        """.trimIndent()
        val pool = read(raw)
        val click = pool.phrasesOf(PhraseState.CLICK)
        assertEquals("两条台词都要在", 2, click.items.size)
        assertEquals("戳我干嘛", click.items[0].text)
        assertEquals(listOf("戳我干嘛", "别戳了"), click.texts)
        assertFalse("idle 池的开关要保持 false", pool.phrasesOf(PhraseState.IDLE).enabled)
    }

    @Test
    fun `upgraded items have stable ids across reads`() {
        val raw = """{"version":2,"phrases":{"click":{"enabled":true,"texts":["甲","乙"]}}}"""
        val first = read(raw).phrasesOf(PhraseState.CLICK).items.map { it.id }
        val second = read(raw).phrasesOf(PhraseState.CLICK).items.map { it.id }
        assertEquals("同一份旧数据读两次必须得到同一组 id", first, second)
        assertEquals("两条不同文本不能撞 id", 2, first.toSet().size)
    }

    @Test
    fun `disabled items are filtered out of texts`() {
        val raw = """{"version":2,"phrases":{"click":{"enabled":true,"texts":["会的"]}}}"""
        val pool = read(raw)
        val item = pool.phrasesOf(PhraseState.CLICK).items.first()
        val disabled = pool.copy(
            phrases = pool.phrases + (PhraseState.CLICK to PhraseConfig(
                enabled = true,
                items = listOf(item.copy(enabled = false)),
            )),
        )
        assertTrue("禁用后不该出现在可播报文本里", disabled.phrasesOf(PhraseState.CLICK).texts.isEmpty())
        assertEquals("但条目本身还在", 1, disabled.phrasesOf(PhraseState.CLICK).items.size)
    }

    @Test
    fun `v3 round trip keeps items and ids`() {
        val pool = read(
            """{"version":3,"phrases":{"click":{"enabled":true,
               "items":[{"id":"fixed-1","text":"升级后","audioUri":"audio/fixed-1.wav",
                         "enabled":true,"category":"greet","createdAt":7}]}}}""",
        )
        val again = read(pool.toPhrasesJson())
        val item = again.phrasesOf(PhraseState.CLICK).items.single()
        assertEquals("fixed-1", item.id)
        assertEquals("audio/fixed-1.wav", item.audioUri)
        assertEquals("greet", item.category)
        assertEquals(7L, item.createdAt)
    }

    @Test
    fun `written v3 file still carries legacy texts for older versions`() {
        val pool = read("""{"version":2,"phrases":{"click":{"enabled":true,"texts":["给老版本读"]}}}""")
        val text = pool.toPhrasesJson()
        assertTrue("items 必须写", text.contains("\"items\""))
        assertTrue("texts 也要继续写，让老版本读得动", text.contains("给老版本读"))
    }

    @Test
    fun `mergeTexts preserves ids when text is unchanged`() {
        val old = listOf(
            PhraseItem("keep-1", "没改"),
            PhraseItem("keep-2", "要改"),
        )
        val merged = PhraseItem.mergeTexts(old, listOf("没改", "改过了"))
        assertEquals("没改的 id 必须原样保留", "keep-1", merged[0].id)
        assertEquals("改文本不换 id（否则配套录音成孤儿）", "keep-2", merged[1].id)
        assertEquals("改过了", merged[1].text)
    }

    @Test
    fun `mergeTexts appends new rows with fresh ids`() {
        val old = listOf(PhraseItem("keep-1", "第一条"))
        val merged = PhraseItem.mergeTexts(old, listOf("第一条", "第二条"))
        assertEquals(2, merged.size)
        assertEquals("keep-1", merged[0].id)
        assertTrue("新增行要有自己的 id", merged[1].id.isNotBlank() && merged[1].id != "keep-1")
    }
}