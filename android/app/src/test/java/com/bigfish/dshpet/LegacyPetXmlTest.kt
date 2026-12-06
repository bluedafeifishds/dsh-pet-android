package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 旧配置 XML 解析（迁 DataStore 时必须先读老用户的值）。
 *
 * 这组断言的目标不是"能解析正常文件"，而是**坏文件不许把启动带崩、不许丢掉还能救的键**：
 * 断电写坏、手改错值、跨版本残留都是真机上会遇到的。
 */
class LegacyPetXmlTest {

    private val sample = """
        <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
        <map>
            <float name="size" value="1.25" />
            <boolean name="wander" value="true" />
            <boolean name="speech" value="false" />
            <string name="phrases">你好&#10;再见</string>
            <int name="gravityEnabled" value="1" />
            <long name="lastSeen" value="1700000000000" />
            <float name="x" value="0.5" />
        </map>
    """.trimIndent()

    @Test
    fun parsesEverySupportedType() {
        val result = LegacyPetXml.parse(sample)
        assertEquals(1.25f, result.values["size"])
        assertEquals(true, result.values["wander"])
        assertEquals(false, result.values["speech"])
        assertEquals(1, result.values["gravityEnabled"])
        assertEquals(1_700_000_000_000L, result.values["lastSeen"])
        assertEquals(0.5f, result.values["x"])
        assertEquals(0, result.skipped)
    }

    @Test
    fun emptyTextIsAnEmptyResultNotNullAnException() {
        assertTrue(LegacyPetXml.parse("").isEmpty)
        assertTrue(LegacyPetXml.parse("   \n  ").isEmpty)
    }

    @Test
    fun oneBrokenValueDoesNotPoisonTheOthers() {
        val text = """
            <map>
                <boolean name="wander" value="maybe" />
                <float name="size" value="1.5" />
            </map>
        """.trimIndent()
        val result = LegacyPetXml.parse(text)
        assertEquals("坏值必须被丢掉", null, result.values["wander"])
        assertEquals("好值必须留下", 1.5f, result.values["size"])
        assertTrue("坏值要记账：${result.skipped}", result.skipped >= 1)
    }

    @Test
    fun garbageIsTolerated() {
        val result = LegacyPetXml.parse("this is not xml at all\n<map>\n<boolean value=\"true\"/>\n")
        // 没有 name 的条目跳过，绝不抛异常。
        assertTrue(result.values.isEmpty())
        assertTrue(result.skipped >= 1)
    }
}