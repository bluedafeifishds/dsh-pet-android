package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Test

class PhraseBookTest {
    private val builtin = listOf("好女孩……", "好模型……")

    @Test
    fun cleaningMatchesTheDesktopRules() {
        val cleaned = PhraseBook.clean(listOf("  今天也要认真工作呀。 ", "", "   ", "欧鲸鲸……", "欧鲸鲸……"))
        assertEquals(listOf("今天也要认真工作呀。", "欧鲸鲸……"), cleaned)
    }

    @Test
    fun longLinesAreTruncatedNotDropped() {
        val long = "深".repeat(200)
        val cleaned = PhraseBook.clean(listOf(long))
        assertEquals(1, cleaned.size)
        assertEquals(PhraseBook.MAX_LENGTH, cleaned.first().length)
    }

    @Test
    fun textRoundTripsThroughTheEditorForm() {
        val pool = listOf("再陪你一会儿。", "好女孩……")
        assertEquals(pool, PhraseBook.fromText(PhraseBook.asText(pool)))
    }

    /**
     * Bug-03：回车换行后每行要变成**一条**台词。
     *
     * 真机输入法回来的是 `\r\n`（有的机型是单个 `\r`），旧实现只按 `\n` 切，
     * 于是「第一行」会带着一个看不见的 `\r` 尾巴、甚至整段挤成一条。
     */
    @Test
    fun everyLineEndingBecomesItsOwnLine() {
        assertEquals(listOf("第一句", "第二句"), PhraseBook.fromText("第一句\r\n第二句"))
        assertEquals(listOf("第一句", "第二句"), PhraseBook.fromText("第一句\r第二句"))
        assertEquals(listOf("第一句", "第二句"), PhraseBook.fromText("第一句\n第二句"))
        // 混合换行 + 空行也不能漏：空行照样被清掉，不产生空台词。
        assertEquals(listOf("甲", "乙", "丙"), PhraseBook.fromText("甲\r\n\n乙\r丙\r\n"))
    }

    @Test
    fun emptyUserPoolFallsBackToTheBuiltInLines() {
        assertEquals(builtin, PhraseBook.resolve(emptyList(), builtin))
        assertEquals(listOf("mine"), PhraseBook.resolve(listOf("mine"), builtin))
    }

    @Test
    fun pickingFromAnEmptyPoolYieldsNothing() {
        assertEquals(null, PhraseBook.pick(emptyList()))
        assertEquals("only", PhraseBook.pick(listOf("only")))
    }
}
