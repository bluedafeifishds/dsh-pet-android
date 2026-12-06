package com.bigfish.dshpet.skin

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.PhraseState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `manifest.json` 里 `phrases` 的**往返**（dsh253）。
 *
 * 这是本批最重要的一条单测：安装时 `SkinInstaller` 会用 `manifest.toJson()` **重写** manifest，
 * 只改 `fromObject` 不改 `toJson` 的话，装完台词就没了 —— 而且这次连日志都不会有
 * （丢发生在写回时，不是解析时）。
 */
class SkinManifestPhrasesTest {

    private fun manifestJson(phrases: String): String = """
        {
          "id": "self.test.skin",
          "name": "测试形象",
          "version": "1.0.0",
          "body_box": [10, 20, 110, 220],
          "head_box": [30, 20, 90, 80],
          "canvas": [240, 320],
          "phrases": $phrases
        }
    """.trimIndent()

    private fun parse(text: String): SkinManifest {
        val result = SkinManifest.fromJson(text)
        assertTrue("期望 Ok，实际 $result", result is SkinResult.Ok)
        return (result as SkinResult.Ok).value
    }

    @Test
    fun phrasesSurviveAParseWriteParseRoundTrip() {
        val first = parse(manifestJson("""{"idle":["发呆"],"drag":["放我下来"]}"""))
        assertEquals(listOf("发呆"), first.phrases[PhraseState.IDLE])

        val written = Json.write(first.toJson())
        assertTrue("写回的 manifest 必须还带着 phrases", written.contains("\"phrases\""))

        val second = parse(written)
        assertEquals("安装重写后台词一字不许少", first.phrases, second.phrases)
    }

    @Test
    fun aManifestWithoutPhrasesHasNoneAndNoWarnings() {
        val manifest = parse(manifestJson("null").replace("\"phrases\": null", "\"unused\": 0"))
        assertTrue(manifest.phrases.isEmpty())
        assertTrue(manifest.phraseWarnings.isEmpty())
    }

    @Test
    fun unknownKeysWarnButDoNotBreakTheManifest() {
        val manifest = parse(manifestJson("""{"anger":["哼"],"idle":["好"]}"""))
        assertEquals(listOf("好"), manifest.phrases[PhraseState.IDLE])
        assertTrue("要能告诉做包人该写 angry", manifest.phraseWarnings.any { it.contains("angry") })
        // 未知 key 不写回（不做"未知字段保真"），但已认识的必须保留
        val roundTrip = parse(Json.write(manifest.toJson()))
        assertEquals(manifest.phrases, roundTrip.phrases)
    }

    @Test
    fun aBrokenPhrasesBlockRejectsTheManifest() {
        val result = SkinManifest.fromJson(manifestJson("""{"idle":"不是数组"}"""))
        assertTrue(result is SkinResult.Fail)
        val issue = (result as SkinResult.Fail).issue
        assertTrue(issue.message.contains("phrases"))
    }
}
