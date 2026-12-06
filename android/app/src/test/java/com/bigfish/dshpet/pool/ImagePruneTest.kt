package com.bigfish.dshpet.pool

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * UB-05：导入/清空前"必须保留哪些 rel"的并集。
 *
 * 这是跨形象误删（P1）的**唯一**逻辑闸：`files/images/<事件>/` 所有形象共用，
 * keep 里少一个形象，那个形象的副本就会被 `pruneEvent` 删掉。
 */
class ImagePruneTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun config(skinId: String?, json: String) {
        val dir = if (skinId == null) {
            File(tmp.root, "config/__builtin__")
        } else {
            File(tmp.root, "config/$skinId")
        }
        dir.mkdirs()
        File(dir, ImageOrphans.IMAGE_CONFIG).writeText(json)
    }

    private fun poolJson(
        click: List<String> = emptyList(),
        drag: List<String> = emptyList(),
        global: List<String> = emptyList(),
    ): String {
        fun arr(rels: List<String>) = rels.joinToString(",") { "{\"rel\":\"$it\"}" }
        return """
            {
              "globalLocal": [${arr(global)}],
              "images": {
                "click": {"local": [${arr(click)}]},
                "drag": {"local": [${arr(drag)}]}
              }
            }
        """.trimIndent()
    }

    @Test
    fun keepExcludesTheSkinBeingRewrittenButIncludesEveryOtherSkin() {
        config(null, poolJson(click = listOf("images/click/a1"), global = listOf("images/global/g1")))
        config("abc", poolJson(click = listOf("images/click/b1"), global = listOf("images/global/g2")))

        assertEquals(
            "内置正在被重写 ⇒ keep 只剩第三方形象的点击图",
            setOf("images/click/b1"),
            ImagePrune.keepFor(tmp.root, "click", excludeSkinId = null),
        )
        assertEquals(
            "第三方正在被重写 ⇒ keep 只剩内置的点击图",
            setOf("images/click/a1"),
            ImagePrune.keepFor(tmp.root, "click", excludeSkinId = "abc"),
        )
        assertEquals(
            "全局库 prune（内置正在被重写）只保第三方配置里仍引用的全局图",
            setOf("images/global/g2"),
            ImagePrune.keepFor(tmp.root, ImagePrune.GLOBAL_KEY, excludeSkinId = null),
        )
    }

    @Test
    fun unreadableConfigRefusesInsteadOfLookingEmpty() {
        config(null, poolJson(click = listOf("images/click/a1")))
        config("abc", "{not json")

        assertNull(
            "参与的配置读不出来 ⇒ 必须拒绝（返回 null），不能当空集",
            ImagePrune.keepFor(tmp.root, "click", excludeSkinId = null),
        )
        assertEquals(
            "被重写的那份配置坏掉不影响 prune（它马上会被新列表覆盖）",
            setOf("images/click/a1"),
            ImagePrune.keepFor(tmp.root, "click", excludeSkinId = "abc"),
        )
    }

    @Test
    fun legacyConfigIsPartOfTheUnion() {
        config(null, poolJson(click = listOf("images/click/a1")))
        val legacy = File(tmp.root, "interaction")
        legacy.mkdirs()
        File(legacy, ImageOrphans.IMAGE_CONFIG).writeText(poolJson(click = listOf("images/click/old1")))

        assertEquals(
            setOf("images/click/a1", "images/click/old1"),
            ImagePrune.keepFor(tmp.root, "click", excludeSkinId = "abc"),
        )
    }

    @Test
    fun noConfigsMeansNothingToKeep() {
        val keep = ImagePrune.keepFor(tmp.root, "click", excludeSkinId = null)
        assertTrue("没有任何配置 ⇒ 空集（不是拒绝）", keep != null && keep.isEmpty())
    }
}
