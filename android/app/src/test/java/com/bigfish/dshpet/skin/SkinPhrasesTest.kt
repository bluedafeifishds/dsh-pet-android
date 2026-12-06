package com.bigfish.dshpet.skin

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.PhraseState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 形象包自带台词（dsh253，方案 B）的解析与校验。
 *
 * 用户 2026-11-28 拍板：「B，而且第三方形象没有台词时提示一下，防止用户不知道。」
 *
 * 三条硬要求：
 * ① 上限超了**拒收**（不截断）；② 未知 key **只警告、不拒收**（并给纠错提示）；
 * ③ `parse → toJson → parse` **一个字都不许少**（安装时 manifest 会被重写）。
 */
class SkinPhrasesTest {

    private fun parse(json: String): SkinPhrases.Result =
        SkinPhrases.parse(Json.parseOrNull(json))

    private fun ok(json: String): SkinPhrases.Result.Ok =
        parse(json) as SkinPhrases.Result.Ok

    @Test
    fun absentPhrasesIsLegalAndEmpty() {
        val result = ok("{}")
        assertTrue(result.byState.isEmpty())
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun validPhrasesAreParsedTrimmedAndDeduped() {
        val result = ok(
            """{"idle":["  发呆  ","发呆",""],"drag":["放我下来"]}""",
        )
        assertEquals(listOf("发呆"), result.byState[PhraseState.IDLE])
        assertEquals(listOf("放我下来"), result.byState[PhraseState.DRAG])
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun unknownKeysAreWarningsNotFailures() {
        val result = ok("""{"anger":["哼"],"nonsense":["x"],"idle":["好"]}""")
        assertEquals("能认的照常收下", listOf("好"), result.byState[PhraseState.IDLE])
        assertEquals("anger 要给出正确的名字", 2, result.warnings.size)
        assertTrue(
            "纠错提示要告诉人应该写什么",
            result.warnings.any { it.contains("anger") && it.contains("angry") },
        )
        assertTrue("表外的只说\"不是台词状态名\"", result.warnings.any { it.contains("nonsense") })
        assertTrue("提示里要列出可用 key", result.warnings.all { it.contains("companion") })
    }

    @Test
    fun notWritableStatesGetTheirOwnMessage() {
        val result = ok("""{"app":["x"],"unlock":["y"]}""")
        assertTrue(result.byState.isEmpty())
        assertEquals(2, result.warnings.size)
        assertTrue(result.warnings.all { it.contains("不能写台词") })
    }

    @Test
    fun perStateLimitIsRejectedNotTruncated() {
        val tooMany = (1..(SkinPhrases.MAX_LINES_PER_STATE + 1)).joinToString(",") { "\"第${it}句\"" }
        val result = parse("""{"idle":[$tooMany]}""")
        assertTrue(result is SkinPhrases.Result.Fail)
        assertTrue(
            (result as SkinPhrases.Result.Fail).message.contains(
                "${SkinPhrases.MAX_LINES_PER_STATE}",
            ),
        )
    }

    @Test
    fun aTooLongLineIsRejected() {
        val long = "字".repeat(SkinPhrases.MAX_LINE_LENGTH + 1)
        val result = parse("""{"idle":["$long"]}""")
        assertTrue(result is SkinPhrases.Result.Fail)
        assertTrue(
            (result as SkinPhrases.Result.Fail).message.contains("${SkinPhrases.MAX_LINE_LENGTH}"),
        )
    }

    @Test
    fun totalLineAndByteLimitsAreRejected() {
        // 200 条上限：用"每状态 40 条 × 6 状态"超出去
        val perState = (1..SkinPhrases.MAX_LINES_PER_STATE).joinToString(",") { "\"句子$it\"" }
        val states = listOf("idle", "walk", "eat", "angry", "drag", "click")
        val tooMany = "{" + states.joinToString(",") { "\"$it\":[$perState]" } + "}"
        assertTrue("总条数超限要拒收", parse(tooMany) is SkinPhrases.Result.Fail)

        // 字节上限：100 字符 × 40 条 × 3 组 ≈ 36KB（总条数仍在 200 内）
        val wide = "好".repeat(100)
        val per = (1..SkinPhrases.MAX_LINES_PER_STATE).joinToString(",") { "\"$wide$it\"" }
        val tooHeavy = "{" + listOf("idle", "walk", "eat").joinToString(",") { "\"$it\":[$per]" } + "}"
        val result = parse(tooHeavy)
        assertTrue("总字节超限要拒收", result is SkinPhrases.Result.Fail)
        assertTrue((result as SkinPhrases.Result.Fail).message.contains("字节"))
    }

    @Test
    fun wrongTypesAreRejected() {
        assertTrue(parse("""{"idle":"不是数组"}""") is SkinPhrases.Result.Fail)
        assertTrue(parse("""{"idle":[1,2]}""") is SkinPhrases.Result.Fail)
        assertTrue(parse("""{"idle":{}}""") is SkinPhrases.Result.Fail)
    }

    @Test
    fun parseToJsonRoundTripKeepsEveryLine() {
        val source = ok(
            """{"idle":["一"],"walk":["二"],"ramble":["三"],"click":["四"],"drag":["五"]}""",
        )
        val text = Json.write(SkinPhrases.toJson(source.byState))
        val again = ok(text)
        assertEquals("往返不许丢任何一句", source.byState, again.byState)
        assertTrue("写回后仍然没有警告", again.warnings.isEmpty())
    }

    @Test
    fun hasAnySeesAtLeastOneLine() {
        val result = ok("""{"drag":["放我下来"]}""")
        assertTrue(SkinPhrases.hasAny(result.byState))
        assertTrue(!SkinPhrases.hasAny(emptyMap()))
    }
}
