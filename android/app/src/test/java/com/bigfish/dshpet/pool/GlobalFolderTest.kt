package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全局图片库的兜底优先级（用户 2026-10-25 第二部分）。
 *
 * 用户原话定死三条：
 * 「先看该事件是否有独立文件夹。如果有，用独立的；如果没有（或为空），自动回退去读取
 * 【全局图片库】。如果全局也没有，则静默不显示。」
 *
 * 这三条正是 `PoolRules.folderFor` 的全部语义，所以每条单独钉一个用例。
 * 另外把「空串等于没设」也钉住——SAF 取消、老版本数据、手改 JSON 都可能留下 `""`，
 * 它绝不能挡住兜底。
 */
class GlobalFolderTest {

    private val GLOBAL = "content://tree/primary%3ADCIM%2F形象"
    private val OWN = "content://tree/primary%3ADCIM%2F点击专用"

    private fun pool(own: String? = null, global: String? = null) = InteractionPool(
        images = InteractionPool.emptyImages() +
            (ImageEvent.CLICK to ImageConfig(folderUri = own)),
        globalFolderUri = global,
    )

    @Test
    fun ownFolderWinsOverGlobal() {
        assertEquals(OWN, PoolRules.folderFor(pool(own = OWN, global = GLOBAL), ImageEvent.CLICK))
    }

    @Test
    fun fallsBackToGlobalWhenEventHasNoFolder() {
        assertEquals(GLOBAL, PoolRules.folderFor(pool(own = null, global = GLOBAL), ImageEvent.CLICK))
    }

    @Test
    fun blankOwnFolderStillFallsBackToGlobal() {
        // 「或者为空」——用户原话点名了这一种。
        assertEquals(GLOBAL, PoolRules.folderFor(pool(own = "   ", global = GLOBAL), ImageEvent.CLICK))
    }

    @Test
    fun nothingConfiguredMeansNullSoCallerStaysSilent() {
        assertNull(PoolRules.folderFor(pool(own = null, global = null), ImageEvent.CLICK))
        // 全局是空串也算没设，不能返回一个空字符串让调用方去猜。
        assertNull(PoolRules.folderFor(pool(own = null, global = ""), ImageEvent.CLICK))
    }

    @Test
    fun eventsWithoutTheirOwnConfigAllShareTheLibrary() {
        val shared = InteractionPool(globalFolderUri = GLOBAL)
        for (event in ImageEvent.entries) {
            assertEquals("$event 应回退到全局库", GLOBAL, PoolRules.folderFor(shared, event))
        }
    }

    @Test
    fun usesGlobalIsExactlyTheFallbackCase() {
        assertTrue(PoolRules.usesGlobal(pool(own = null, global = GLOBAL), ImageEvent.CLICK))
        assertTrue(PoolRules.usesGlobal(pool(own = "", global = GLOBAL), ImageEvent.CLICK))
        // 自己有配置就不算"用全局"，哪怕全局也有值。
        assertFalse(PoolRules.usesGlobal(pool(own = OWN, global = GLOBAL), ImageEvent.CLICK))
        // 全局也没有：这不是"将使用全局库"，而是"什么都没有"。
        assertFalse(PoolRules.usesGlobal(pool(own = null, global = null), ImageEvent.CLICK))
    }

    @Test
    fun clearingTheLibraryNormalizesEmptyToNull() {
        val set = PoolRules.applyGlobalFolder(pool(), GLOBAL)
        assertEquals(GLOBAL, set.globalFolderUri)
        assertNull(PoolRules.applyGlobalFolder(set, null).globalFolderUri)
        assertNull(PoolRules.applyGlobalFolder(set, "").globalFolderUri)
        assertNull(PoolRules.applyGlobalFolder(set, "  ").globalFolderUri)
    }

    @Test
    fun clearingTheLibraryLeavesEventFoldersAlone() {
        // 清全局库不该顺手把各事件自己的选择抹掉——那是两件事。
        val before = pool(own = OWN, global = GLOBAL)
        val after = PoolRules.applyGlobalFolder(before, null)
        assertEquals(OWN, after.imagesOf(ImageEvent.CLICK).folderUri)
    }

    @Test
    fun globalFolderSurvivesTheJsonRoundTrip() {
        val original = pool(own = OWN, global = GLOBAL)
        val restored = InteractionPool.fromJson(
            Json.parseOrNull(original.toPhrasesJson()),
            Json.parseOrNull(original.toImagesJson()),
        )
        assertEquals(GLOBAL, restored.globalFolderUri)
        assertEquals(OWN, restored.imagesOf(ImageEvent.CLICK).folderUri)
    }

    @Test
    fun missingGlobalFieldReadsAsNullNotAsEmptyString() {
        // 老版本文件里没有这个字段，读出来必须是 null（"没设"），不能是 ""（"设了个空"）。
        val legacy = Json.parse("""{"version":1,"images":{}}""")
        val restored = InteractionPool.fromJson(null, legacy)
        assertNull(restored.globalFolderUri)
    }
}