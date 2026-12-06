package com.bigfish.dshpet.pool

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置台词屏蔽/恢复（dsh248）的契约。
 *
 * 三条红线对应三组断言：
 * 1. **空清单必须逐条等价** —— 这是「允许在服务里加一层包裹」能被批准的前提，
 *    不是「不为空就算过」，而是与 `PhraseBook.builtinFor` 的输出**逐条相同**；
 * 2. **全屏蔽 ⇒ 空表（而不是 null）** —— null 表示「这个状态没有内置台词、请继续走兜底」，
 *    空表表示「用户把内置全关了、这个状态就是不说话」。两者混淆会让全屏蔽退回
 *    manifest 里那些没有录音的通用短语（气泡出来但一声不响）。
 * 3. **屏蔽是按状态的** —— `idle` 组同时供「闲置」和「碎碎念」使用，
 *    在碎碎念里屏蔽一句不该连带把闲置也屏蔽掉。
 */
class HiddenBuiltinTest {

    private val builtin = listOf("待机一", "待机二", "待机三")

    private fun poolWith(state: PhraseState, hidden: List<String>): InteractionPool =
        InteractionPool(phrases = mapOf(state to PhraseConfig(hiddenBuiltin = hidden)))

    // ---------------------------------------------------------------- 过滤语义

    @Test
    fun anEmptyHiddenListReturnsTheBuiltinLinesVerbatim() {
        val visible = InteractionPool().visibleBuiltin(PhraseState.IDLE, builtin)
        assertEquals("空清单必须逐条等价", builtin, visible)
    }

    @Test
    fun hidingOneLineDropsExactlyThatLine() {
        val visible = poolWith(PhraseState.IDLE, listOf("待机二"))
            .visibleBuiltin(PhraseState.IDLE, builtin)
        assertEquals(listOf("待机一", "待机三"), visible)
    }

    @Test
    fun hidingEveryLineReturnsAnEmptyListNotNull() {
        val visible = poolWith(PhraseState.IDLE, builtin)
            .visibleBuiltin(PhraseState.IDLE, builtin)
        assertEquals(emptyList<String>(), visible)
        assertTrue("必须是空表而不是 null：全屏蔽不等于没内置台词", visible != null)
    }

    @Test
    fun aStateWithoutBuiltinLinesReturnsNullSoTheCallerCanFallBack() {
        // 天气状态没有内置台词（PhraseBook 没有它的分组）⇒ null，调用方继续走 manifest 兜底。
        assertNull(InteractionPool().visibleBuiltin(PhraseState.WEATHER, emptyList()))
    }

    @Test
    fun hidingIsPerStateEvenWhenTwoStatesShareTheSameBuiltinGroup() {
        // idle 组同时是「闲置」和「碎碎念」的来源：碎碎念里屏蔽，不该影响闲置。
        val pool = poolWith(PhraseState.RAMBLE, listOf("待机二"))
        assertEquals(listOf("待机一", "待机三"), pool.visibleBuiltin(PhraseState.RAMBLE, builtin))
        assertEquals(builtin, pool.visibleBuiltin(PhraseState.IDLE, builtin))
    }

    @Test
    fun aStaleHiddenEntryThatIsNoLongerInThePoolIsIgnored() {
        val visible = poolWith(PhraseState.IDLE, listOf("已经被删掉的旧台词"))
            .visibleBuiltin(PhraseState.IDLE, builtin)
        assertEquals(builtin, visible)
    }

    // ---------------------------------------------------------------- 落盘

    @Test
    fun theHiddenListSurvivesASaveAndLoadRoundTrip() {
        val pool = InteractionPool(
            phrases = mapOf(
                PhraseState.CLICK to PhraseConfig(
                    items = listOf(PhraseItem(id = "u1", text = "自己写的")),
                    hiddenBuiltin = listOf("点我一下嘛", "嘿嘿"),
                ),
            ),
        )
        val json = pool.toPhrasesJson()
        val restored = InteractionPool.fromJson(Json.parse(json), null)
        val config = restored.phrasesOf(PhraseState.CLICK)
        assertEquals(listOf("点我一下嘛", "嘿嘿"), config.hiddenBuiltin)
        assertEquals("用户自定义台词不能因为这次改动丢失", listOf("自己写的"), config.texts)
    }

    @Test
    fun anOldPoolWithoutTheFieldLoadsAsNothingHidden() {
        val old = """
            {"version":1,"phrases":{"click":{"enabled":true,"items":[],"texts":[]}}}
        """.trimIndent()
        val restored = InteractionPool.fromJson(Json.parse(old), null)
        assertEquals(emptyList<String>(), restored.phrasesOf(PhraseState.CLICK).hiddenBuiltin)
        assertEquals(builtin, restored.visibleBuiltin(PhraseState.IDLE, builtin))
    }

    // ---------------------------------------------------------------- 接线与文案

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    private fun res(relative: String): String {
        val file = File("src/main/res/$relative")
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun theCardAlwaysShowsWhatIsHiddenAndOffersOneTapRestore() {
        val ui = code(source("ui/PoolPhraseSection.kt"))
        assertTrue("摘要行要常显屏蔽条数", ui.contains("R.string.pool_builtin_hidden_count"))
        assertTrue("要有一键恢复", ui.contains("R.string.pool_builtin_restore_all"))
        assertTrue("全屏蔽要写明白（否则用户以为坏了）", ui.contains("R.string.pool_builtin_all_hidden"))
        assertTrue("逐条屏蔽的入口", ui.contains("R.string.pool_builtin_manage"))
        assertTrue("走池层的过滤，不许自己再写一份", ui.contains("pool.visibleBuiltin("))
        assertTrue("只改这一个状态的配置", ui.contains("config.copy(hiddenBuiltin = emptyList())"))
        assertTrue(
            "屏蔽/恢复入口只在用内置时有意义",
            ui.contains("config.items.isEmpty() && builtin.isNotEmpty()"),
        )
    }

    @Test
    fun bothLocalesCarryTheSamePoolKeys() {
        val keys = Regex("""name="([a-z0-9_]+)"""")
        val zh = keys.findAll(res("values/strings_pool.xml")).map { it.groupValues[1] }.toSet()
        val en = keys.findAll(res("values-en/strings_pool.xml")).map { it.groupValues[1] }.toSet()
        assertTrue("中文有、英文缺：${zh - en}", (zh - en).isEmpty())
        assertTrue("英文有、中文缺：${en - zh}", (en - zh).isEmpty())
        listOf(
            "pool_builtin_manage",
            "pool_builtin_hidden_count",
            "pool_builtin_restore_all",
            "pool_builtin_dialog_title",
            "pool_builtin_hide",
            "pool_builtin_show",
            "pool_builtin_hint",
            "pool_builtin_all_hidden",
            "pool_builtin_close",
        ).forEach { assertTrue("缺键 $it", it in zh) }
    }

    /** 服务那 2 行：只做一层包裹，空清单时走同一个 return；null 判据写死在池层。 */
    @Test
    fun theServiceWrapsTheBuiltinSourceWithoutChangingControlFlow() {
        val service = code(source("PetOverlayService.kt"))
        assertTrue(
            "服务必须走池层过滤，而不是直接用 builtinFor",
            service.contains("pool.visibleBuiltin(state, PhraseBook.builtinFor(state))"),
        )
        assertTrue(
            "null 才往下兜底（空表 = 全屏蔽 = 不说话）",
            service.contains("if (voiced != null) return voiced"),
        )
        assertTrue(
            "旧的 isNotEmpty 判空必须消失，否则全屏蔽会退回 manifest 短语",
            !service.contains("if (voiced.isNotEmpty()) return voiced"),
        )
    }

    /** 过滤只能有一处定义：池层；UI 与服务都只是取用方。 */
    @Test
    fun theFilterLivesInThePoolLayerOnly() {
        val poolRaw = source("pool/InteractionPool.kt")
        val pool = code(poolRaw)
        assertTrue("池层要有 visibleBuiltin", pool.contains("fun visibleBuiltin("))
        assertTrue("KDoc 要写清真源在 PhraseBook", poolRaw.contains("PhraseBook.builtinFor"))
        assertTrue("落盘字段", pool.contains("\"hiddenBuiltin\""))
        // UI 不许自己 filterNot：那样屏蔽清单就出现了第二份真源。
        val ui = code(source("ui/PoolPhraseSection.kt"))
        assertTrue("UI 不许自己过滤内置台词", !ui.contains("builtin.filterNot"))
    }
}
