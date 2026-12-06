package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手写 JSON 编解码的往返测试。
 *
 * 台词是**用户随便打的字**，所以转义是这一层的核心风险：引号、反斜杠、换行、
 * emoji（非 BMP 字符）全部要能原样出来。这些用例比"能解析"更能证明它可用。
 */
class JsonTest {

    @Test
    fun roundTripsNestedObjectsAndArrays() {
        val text = """{"a":1,"b":[true,false,null],"c":{"d":"x"}}"""
        val parsed = Json.parse(text)
        assertEquals(text, Json.write(parsed))
    }

    @Test
    fun escapesQuotesBackslashesAndControlCharacters() {
        val original = "他说\"吃了吗\"，我回：C:\\桌面\\新\n第二行\t制表"
        val encoded = Json.write(JsonValue.Str(original))
        assertTrue("引号必须转义", encoded.contains("\\\""))
        assertEquals(original, (Json.parse(encoded) as JsonValue.Str).value)
    }

    @Test
    fun writesWholeNumbersWithoutADecimalPoint() {
        assertEquals("""{"v":3}""", Json.write(JsonValue.Obj(mapOf("v" to JsonValue.Num(3.0)))))
        assertEquals("""{"v":0.5}""", Json.write(JsonValue.Obj(mapOf("v" to JsonValue.Num(0.5)))))
    }

    @Test
    fun parsesUnicodeEscapes() {
        val parsed = Json.parse("""{"t":"\u80a5\u9c7c"}""") as JsonValue.Obj
        assertEquals("肥鱼", (parsed.fields["t"] as JsonValue.Str).value)
    }

    @Test
    fun keepsChineseAndEmojiIntact() {
        val original = "肥鱼百变盒 🐟 碎碎念"
        val encoded = Json.write(JsonValue.Str(original))
        assertEquals(original, (Json.parse(encoded) as JsonValue.Str).value)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTrailingGarbage() {
        Json.parse("""{"a":1} 多余的""")
    }

    @Test
    fun parseOrNullSwallowsBrokenJson() {
        assertNull(Json.parseOrNull("""{"a":"""))
        assertNull(Json.parseOrNull(""))
        assertNull(Json.parseOrNull("not json at all"))
    }

    @Test
    fun missingFieldsFallBackToTheGivenDefault() {
        val root = Json.parse("""{"a":"x"}""")
        assertEquals("x", root.stringField("a"))
        assertNull(root.stringField("b"))
        assertEquals(7, root.intField("b", 7))
        assertTrue(root.boolField("flag", true))
        assertEquals(emptyList<String>(), root.stringListField("list"))
    }
}