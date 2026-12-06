package com.bigfish.dshpet.pool

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一键沿用另一个形象的台词（dsh257 / 155 起，156 收窄为**单状态**）。
 *
 * 用户原话：「建议可以一键沿用另一个形象的台词，图片（省的用户配置）」；
 * 「动作这玩意儿就不能一键沿用……1，动作的形象和当前形象不符。2，用户自己导入的形象与他自己导入的动作。」
 *
 * ## 为什么必须单状态
 * 入口在单状态编辑页（用户正在编辑"待机"），整池覆盖会**清空来源里没有的状态**（那是删除）
 * 并关掉编辑页 —— 一个"编辑某个状态"的页面里会清空其它状态的按钮，是最坏的破坏性操作。
 */
class PhraseCopyTest {

    private fun item(text: String) = PhraseItem.create(text)

    private fun source(
        name: String,
        vararg lines: Pair<PhraseState, List<String>>,
    ): PhraseCopy.Source = PhraseCopy.Source(
        skinId = "a",
        name = name,
        texts = lines.toMap().filterValues { it.isNotEmpty() },
    )

    private fun poolWith(vararg lines: Pair<PhraseState, List<String>>): InteractionPool {
        val phrases = lines.toMap().mapValues { (_, texts) ->
            PhraseConfig(items = texts.map { item(it) })
        }
        return InteractionPool(phrases = phrases)
    }

    /** ① 把 A 在**这个状态**的文本逐条抄到 B 的这个状态。 */
    @Test
    fun copiesTheCurrentStateLineByLine() {
        val a = source(
            "A",
            PhraseState.IDLE to listOf("甲", "乙"),
            PhraseState.CLICK to listOf("丙"),
        )
        val b = poolWith(PhraseState.IDLE to listOf("旧的"))
        val out = PhraseCopy.applyForState(a, PhraseState.IDLE, b, confirmed = true)
        assertNotNull(out)
        assertEquals(listOf("甲", "乙"), out!!.phrasesOf(PhraseState.IDLE).texts)
        // **别的状态一个字都不许动**（这是收窄的核心）。
        assertEquals(emptyList<String>(), out.phrasesOf(PhraseState.CLICK).texts)
    }

    /** ② 收窄后，来源里其它状态的台词**不会**被搬过来，也不会清空目标其它状态。 */
    @Test
    fun otherStatesAreUntouched() {
        val a = source("A", PhraseState.IDLE to listOf("甲"), PhraseState.CLICK to listOf("丙"))
        val b = poolWith(
            PhraseState.CLICK to listOf("目标自己的点击台词"),
            PhraseState.RAMBLE to listOf("目标自己的碎碎念"),
        )
        val out = PhraseCopy.applyForState(a, PhraseState.IDLE, b, confirmed = true)!!
        assertEquals(listOf("目标自己的点击台词"), out.phrasesOf(PhraseState.CLICK).texts)
        assertEquals(listOf("目标自己的碎碎念"), out.phrasesOf(PhraseState.RAMBLE).texts)
        assertEquals(listOf("甲"), out.phrasesOf(PhraseState.IDLE).texts)
    }

    /** ③ hiddenBuiltin 不被复制（目标保持原值，来源的屏蔽不会出现）。 */
    @Test
    fun hiddenBuiltinIsNeverCopied() {
        val a = InteractionPool(
            phrases = mapOf(
                PhraseState.IDLE to PhraseConfig(
                    items = listOf(item("甲")),
                    hiddenBuiltin = listOf("来源的屏蔽"),
                ),
            ),
        )
        val b = InteractionPool(
            phrases = mapOf(
                PhraseState.IDLE to PhraseConfig(
                    items = emptyList(),
                    hiddenBuiltin = listOf("目标自己的屏蔽"),
                ),
            ),
        )
        val out = PhraseCopy.applyForState(
            PhraseCopy.Source(null, "A", PhraseCopy.textsOf(a)),
            PhraseState.IDLE,
            b,
            confirmed = true,
        )!!
        assertEquals(listOf("目标自己的屏蔽"), out.phrasesOf(PhraseState.IDLE).hiddenBuiltin)
        assertFalse(out.phrasesOf(PhraseState.IDLE).hiddenBuiltin.contains("来源的屏蔽"))
    }

    /** ④ 这一栏已有台词 ⇒ 未确认必须返回 null 且**什么都不写**。 */
    @Test
    fun unconfirmedOverwriteIsRefused() {
        val a = source("A", PhraseState.IDLE to listOf("新的一句"))
        val b = poolWith(PhraseState.IDLE to listOf("旧的一句"), PhraseState.CLICK to listOf("别动我"))
        val before = b
        assertTrue(PhraseCopy.needsConfirm(b, PhraseState.IDLE))
        assertNull("未确认时不许写", PhraseCopy.applyForState(a, PhraseState.IDLE, b, confirmed = false))
        assertEquals("目标池不许被动过", before, b)
        // 别的状态有台词**不**触发确认（只问当前这一栏）
        val empty = poolWith(PhraseState.CLICK to listOf("其它栏有"))
        assertFalse(PhraseCopy.needsConfirm(empty, PhraseState.IDLE))
        assertNotNull(PhraseCopy.applyForState(a, PhraseState.IDLE, empty, confirmed = false))
    }

    /** ⑤ 复制是单向读：来源 A 一个字都不许变。 */
    @Test
    fun sourceIsNeverMutated() {
        val a = poolWith(PhraseState.IDLE to listOf("甲", "乙"), PhraseState.CLICK to listOf("丙"))
        val snapshot = a
        val out = PhraseCopy.applyForState(
            PhraseCopy.Source("a", "A", PhraseCopy.textsOf(a)),
            PhraseState.IDLE,
            poolWith(PhraseState.IDLE to listOf("目标旧句")),
            confirmed = true,
        )
        assertNotNull(out)
        assertEquals("来源池必须原样", snapshot, a)
        assertEquals(listOf("甲", "乙"), a.phrasesOf(PhraseState.IDLE).texts)
    }

    /**
     * ⑥ **写完能读回来**（lead 2026-11-28 点名的唯一"看起来成功但没效果"风险点）。
     *
     * 只写 `texts` 字段是不行的：读路径认 `items`（`PhraseConfig.texts` 是 items 的派生属性，
     * `toPhrasesJson` 里的 `texts` 也是由 items 派生）。这条测试走真实序列化→反序列化。
     */
    @Test
    fun copiedLinesSurviveAJsonRoundTrip() {
        val a = source("A", PhraseState.IDLE to listOf("甲", "乙"))
        val out = PhraseCopy.applyForState(a, PhraseState.IDLE, InteractionPool(), confirmed = true)!!
        val restored = InteractionPool.fromJson(
            com.bigfish.dshpet.pool.Json.parseOrNull(out.toPhrasesJson()),
            null,
        )
        assertEquals("落盘再读回，这一栏必须真的能说", listOf("甲", "乙"), restored.phrasesOf(PhraseState.IDLE).texts)
        assertEquals(listOf("甲", "乙"), restored.phrasesOf(PhraseState.IDLE).items.map { it.text })
        // 磁盘上 items 与 texts 两个字段都要有（texts 是给老版本的前向兼容冗余）。
        val json = out.toPhrasesJson()
        assertTrue("items 必须写盘", json.contains("\"items\""))
        assertTrue("texts 冗余字段也要写", json.contains("\"texts\""))
    }

    /** ⑦ 来源列表：只列"这一栏确实有台词"的其它形象。 */
    @Test
    fun sourcesSkipActiveAndEmptySkins() {
        val dir = File(System.getProperty("java.io.tmpdir"), "phrase-copy-${System.nanoTime()}")
        try {
            InteractionPoolStore(com.bigfish.dshpet.config.ConfigPaths.dirFor(dir, "a")).write(
                poolWith(PhraseState.IDLE to listOf("甲", "乙")),
            )
            InteractionPoolStore(com.bigfish.dshpet.config.ConfigPaths.dirFor(dir, "b")).write(
                InteractionPool(),
            )
            val sources = PhraseCopy.sources(
                filesDir = dir,
                activeSkinId = "b",
                skins = listOf("a" to "甲形象", "b" to "乙形象"),
                builtinName = "内置形象",
            )
            val a = sources.firstOrNull { it.skinId == "a" }
            assertNotNull("有台词的其它形象必须在列表里", a)
            assertEquals(2, a!!.texts[PhraseState.IDLE].orEmpty().size)
            assertNull("当前形象不许出现在来源里", sources.firstOrNull { it.skinId == "b" })
        } finally {
            dir.deleteRecursively()
        }
    }

    /** ⑧ 内置形象作为来源：用它的**可见**内置语料（不是空）。 */
    @Test
    fun builtinIsAnOfferableSource() {
        val dir = File(System.getProperty("java.io.tmpdir"), "phrase-copy-builtin-${System.nanoTime()}")
        try {
            val sources = PhraseCopy.sources(
                filesDir = dir,
                activeSkinId = "third-party",
                skins = emptyList(),
                builtinName = "内置形象",
            )
            val builtin = sources.firstOrNull { it.skinId == null }
            assertNotNull("切到第三方形象时，内置形象应当是可复制的来源", builtin)
            assertTrue(builtin!!.texts[PhraseState.IDLE].orEmpty().isNotEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
