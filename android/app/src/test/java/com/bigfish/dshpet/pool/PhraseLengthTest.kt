package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `PhraseLength` 的口径锁（dsh175 / UB-30 事前信息层）。
 *
 * 这个对象的价值全在**口径统一**：一旦 UI 里另写一份「去空白」的实现，
 * 显示的秒数就会和实际合成的长度对不上。所以每个字符类别都要钉一条。
 */
class PhraseLengthTest {

    @Test
    fun `chinese chars counted including punctuation`() {
        // 标点也占 codes（gpt_zh.json 的 punct 把「，」映射成「,」），必须算进去。
        // 「你 好 呀 ， 我 是 大 肥 鱼 。」= 10 个字符（8 汉字 + 2 标点）。
        assertEquals(10, PhraseLength.chars("你好呀，我是大肥鱼。"))
    }

    @Test
    fun `whitespace is not counted`() {
        assertEquals(4, PhraseLength.chars(" 你好 世界 "))
        assertEquals(2, PhraseLength.chars("a\tb\n"))
    }

    @Test
    fun `latin letters and digits each count as one`() {
        assertEquals(5, PhraseLength.chars("token"))
        // 数字在应用层已被 TextNormalizer 逐位读成汉字，但**字数口径**仍按原字符算
        // （提示是给"写的人"看的，他看到的就是这几个字符）。
        assertEquals(4, PhraseLength.chars("2026"))
    }

    @Test
    fun `empty and blank strings are zero`() {
        assertEquals(0, PhraseLength.chars(""))
        assertEquals(0, PhraseLength.chars("   \t\n"))
        assertEquals(0.0, PhraseLength.seconds(""), 0.0)
    }

    @Test
    fun `seconds use the measured 0_17 per char`() {
        // 实测 16 字 → 2.7 秒 ⇒ 0.17 秒/字。16 × 0.17 = 2.72 → 舍入成 2.7。
        // 用**不含标点**的 16 字句，这样断言的字符数一眼可数。
        assertEquals(16, PhraseLength.chars("如果大肥鱼还存在的话我希望一万年"))
        assertEquals(2.7, PhraseLength.seconds("如果大肥鱼还存在的话我希望一万年"), 1e-9)
        assertEquals(0.2, PhraseLength.seconds("嗯"), 1e-9)
    }

    @Test
    fun `long suggestion line is 60 chars not 27`() {
        // 27 是"当前包打满 120"的字数，语速是包的问题、以后会变，不能拿它当提示线。
        val at27 = "字".repeat(27)
        assertFalse("27 字不该提示（那是包的当前语速，不是用户写的长度问题）", PhraseLength.isLong(at27))

        val at60 = "字".repeat(60)
        assertFalse("正好 60 不提示（边界是严格大于）", PhraseLength.isLong(at60))

        val at61 = "字".repeat(61)
        assertTrue("61 字应该提示", PhraseLength.isLong(at61))
    }
}
