package com.bigfish.dshpet.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 阿拉伯数字逐位读（dsh171）。
 *
 * 用户实测反馈：台词里写「2026」，合成出来这一段**凭空消失** ——
 * 因为 `textToIds` 的字符表里没有 `0-9`，四个字符被 `?: continue` 静默跳过。
 * `TtsPipeline.textToIds` 原来的注释自己写着「丐版不做 normalize」，这就是那个缺口。
 *
 * 这里只做**最小集合**：逐位读数字。不做「10→十 / 100→一百」——
 * 按位读口语听得懂，而数值读法要处理「0 在中间」「十几」「两万」一堆特例，
 * 一次做进来极容易引入比缺口更糟的 bug（宁可少做一项，也不留半成品）。
 */
class TextNormalizerTest {

    @Test
    fun `plain Chinese text is returned unchanged`() {
        val text = "爸爸你看，我今天没有偷懒哦。"
        assertEquals(text, TextNormalizer.normalize(text))
    }

    @Test
    fun `digits are read one by one`() {
        assertEquals("二零二六", TextNormalizer.normalize("2026"))
        assertEquals("二零二六年", TextNormalizer.normalize("2026年"))
        assertEquals("第七次", TextNormalizer.normalize("第7次"))
        assertEquals("一零", TextNormalizer.normalize("10"))
    }

    @Test
    fun `zero and nine boundaries`() {
        assertEquals("零", TextNormalizer.normalize("0"))
        assertEquals("九", TextNormalizer.normalize("9"))
        assertEquals("零九零", TextNormalizer.normalize("090"))
    }

    @Test
    fun `full width digits are normalized too`() {
        // 中文输入法下很常见：全角数字 ２０２６
        assertEquals("二零二六", TextNormalizer.normalize("\uFF12\uFF10\uFF12\uFF16"))
    }

    @Test
    fun `mixed text keeps non-digit characters in place`() {
        assertEquals("我有三个 token 了", TextNormalizer.normalize("我有3个 token 了"))
        assertEquals("，二零二六！", TextNormalizer.normalize("，2026！"))
    }

    @Test
    fun `text without digits returns the same instance`() {
        // 绝大多数台词没有数字：不该白分配一个 StringBuilder。
        val text = "我游啊游，游过一百万个 token，一点都不喘！"
        assertSame(text, TextNormalizer.normalize(text))
    }

    @Test
    fun `empty and whitespace are safe`() {
        assertEquals("", TextNormalizer.normalize(""))
        assertEquals("   ", TextNormalizer.normalize("   "))
    }

    @Test
    fun `digits mixed with latin stay readable`() {
        // 英文本身仍会被 textToIds 跳过（这次不处理英文），这里只保证**数字**被读出来。
        // 小数点不转「点」：`点` 不在最小集合里，`.` 本身是标点会原样保留（交给 punctPhones）。
        assertEquals("版本二.零", TextNormalizer.normalize("版本2.0"))
    }
}
