package com.bigfish.dshpet.pool

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * dsh243：多形象同屏第 3 步（图片按形象取）的**行为级判据**。
 *
 * 第 3 步的实现早于本批（242 里就有）；本文件补的是它一直缺的证据：
 * - `local` 按形象分、四个 global 字段固定读内置那份；
 * - `save()` 在第三方形象下把全局库镜像回内置（且**不许**把空值写回去）；
 * - `saveForSkin` 的游标写回图片**实际所属**的那一份；
 * - `ImagePrune.keepFor` 在"两个形象引用同一文件"时不误删。
 */
class ImageSkinScopeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val event = ImageEvent.CLICK

    @After
    fun tearDown() {
        PoolRepository.detachForTest()
    }

    private fun boot() {
        PoolRepository.bootstrap(tmp.root, emptyList())
    }

    private fun LocalImage.relOf() = rel

    @Test
    fun localFollowsTheSkinWhileTheGlobalLibraryAlwaysReadsBuiltin() {
        boot()
        val g = LocalImage("images/global/g1.gif")
        PoolRepository.save(
            PoolRepository.current().copy(
                globalFolderUri = "content://tree/g",
                globalFiles = listOf("content://g/1"),
                globalLocal = listOf(g),
                globalIndex = 3,
                images = PoolRepository.current().images + (
                    event to PoolRepository.current().imagesOf(event).copy(
                        local = listOf(LocalImage("images/click/a.gif")),
                        index = 4,
                    )
                    ),
            ),
        )

        // 第三方形象：只有自己的 local，没有全局库字段
        PoolRepository.switchTo("abc")
        val own = PoolRepository.current()
        PoolRepository.saveForSkin(
            "abc",
            own.copy(
                images = own.images + (event to own.imagesOf(event).copy(
                    local = listOf(LocalImage("images/click/b.gif")),
                    index = 1,
                )),
            ),
        )

        val merged = PoolRepository.imagesForSkin("abc")
        assertEquals(
            "local 必须按形象分（abc 自己的那张）",
            listOf("images/click/b.gif"),
            merged.imagesOf(event).local.map { it.relOf() },
        )
        assertFalse(
            "内置的 local 不许漏进第三方形象",
            merged.imagesOf(event).local.any { it.rel == "images/click/a.gif" },
        )
        assertEquals(
            "全局库固定读内置那份",
            listOf("images/global/g1.gif"),
            merged.globalLocal.map { it.relOf() },
        )
        assertEquals("全局游标也来自内置", 3, merged.globalIndex)
        assertEquals("content://tree/g", merged.globalFolderUri)
    }

    /**
     * 2026-12-06 写这条测试时抓到的**数据丢失级**缺陷：
     * UI 读的是 `PoolRepository.pool`（旧实现里 `_pool` = 当前形象的原始配置，
     * 全局字段为空）；在第三方形象下随手改个图片开关 → `save()` 把空全局库镜像回内置
     * ⇒ 用户的内置全局图库被清空。
     *
     * 修法：`switchTo()` 合并内置的全局库进 `_pool`（与 `imagesForSkin` 同口径）。
     */
    @Test
    fun editingImagesInAThirdPartySkinNeverWipesTheGlobalLibrary() {
        boot()
        PoolRepository.save(
            PoolRepository.current().copy(
                globalLocal = listOf(LocalImage("images/global/g1.gif")),
                globalFolderUri = "content://tree/g",
                globalIndex = 5,
            ),
        )

        PoolRepository.switchTo("abc")
        // 模拟 UI：读 current()，只改一个事件的开关，然后保存
        val ui = PoolRepository.current()
        PoolRepository.save(
            ui.copy(images = ui.images + (event to ui.imagesOf(event).copy(enabled = true))),
        )

        PoolRepository.switchTo(null)
        assertEquals(
            "第三方形象下改图片设置，不许把内置全局库清空",
            listOf("images/global/g1.gif"),
            PoolRepository.current().globalLocal.map { it.relOf() },
        )
        assertEquals("content://tree/g", PoolRepository.current().globalFolderUri)
        assertEquals(5, PoolRepository.current().globalIndex)
    }

    @Test
    fun savingInAThirdPartySkinWritesItsOwnLocalButKeepsBuiltinGlobalsAuthoritative() {
        boot()
        PoolRepository.switchTo("abc")
        val own = PoolRepository.current()
        PoolRepository.save(
            own.copy(
                images = own.images + (event to own.imagesOf(event).copy(
                    local = listOf(LocalImage("images/click/b.gif")),
                )),
            ),
        )
        // 切回内置：内置的 local 不受影响
        PoolRepository.switchTo(null)
        assertTrue(
            "内置不该出现第三方形象的 local",
            PoolRepository.current().imagesOf(event).local.none { it.rel == "images/click/b.gif" },
        )
        // 切回第三方：它自己的 local 还在
        PoolRepository.switchTo("abc")
        assertEquals(
            listOf("images/click/b.gif"),
            PoolRepository.current().imagesOf(event).local.map { it.relOf() },
        )
    }

    @Test
    fun cursorWriteBackGoesToThePoolThatOwnsTheImage() {
        boot()
        PoolRepository.switchTo("abc")
        // local 的游标写回第三方形象（只动这一份配置，模拟 fire() 的 cursorPool）
        val abc = PoolRepository.forSkin("abc")
        PoolRepository.saveForSkin(
            "abc",
            abc.copy(
                images = abc.images + (event to abc.imagesOf(event).copy(
                    local = listOf(LocalImage("images/click/b.gif")),
                    index = 2,
                )),
            ),
        )
        // 全局库的游标写回内置（cursorPool = forSkin(null)，不带第三方形象的 local）
        val builtin = PoolRepository.forSkin(null)
        PoolRepository.saveForSkin(
            null,
            builtin.copy(
                globalLocal = listOf(LocalImage("images/global/g.gif")),
                globalIndex = 7,
            ),
        )

        PoolRepository.switchTo(null)
        assertEquals("全局游标归内置", 7, PoolRepository.current().globalIndex)
        assertEquals(
            "内置的事件游标没被第三方形象污染",
            0,
            PoolRepository.current().imagesOf(event).index,
        )
        assertEquals(
            "内置的 local 没被第三方形象污染",
            emptyList<String>(),
            PoolRepository.current().imagesOf(event).local.map { it.relOf() },
        )
        // 第三方形象：自己的事件游标在，全局字段固定读内置（所以是 7，不是 0）
        PoolRepository.switchTo("abc")
        assertEquals("事件的游标归它自己的形象", 2, PoolRepository.current().imagesOf(event).index)
        assertEquals(
            "第三方形象看到的全局游标仍是内置那份",
            7,
            PoolRepository.imagesForSkin("abc").globalIndex,
        )
    }

    // ---- ImagePrune：多形象引用同一文件 ----

    private fun config(skinId: String?, click: List<String>) {
        val dir = if (skinId == null) {
            File(tmp.root, "config/__builtin__")
        } else {
            File(tmp.root, "config/$skinId")
        }
        dir.mkdirs()
        fun arr(rels: List<String>) = rels.joinToString(",") { "{\"rel\":\"$it\"}" }
        File(dir, ImageOrphans.IMAGE_CONFIG).writeText(
            """{"images":{"click":{"local":[${arr(click)}]}}}""",
        )
    }

    @Test
    fun theSamePrivateFileReferencedByTwoSkinsSurvivesRewritingOneOfThem() {
        config(null, click = listOf("images/click/shared"))
        config("abc", click = listOf("images/click/shared"))

        assertEquals(
            "内置在引用 ⇒ 重写第三方形象也不能删它",
            setOf("images/click/shared"),
            ImagePrune.keepFor(tmp.root, "click", excludeSkinId = "abc"),
        )
        assertEquals(
            "第三方在引用 ⇒ 重写内置也不能删它",
            setOf("images/click/shared"),
            ImagePrune.keepFor(tmp.root, "click", excludeSkinId = null),
        )
    }
}
