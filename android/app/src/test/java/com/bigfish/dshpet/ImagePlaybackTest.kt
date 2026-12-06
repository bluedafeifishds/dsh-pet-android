package com.bigfish.dshpet

import com.bigfish.dshpet.modules.PetEvent
import com.bigfish.dshpet.pool.ImageCatalog
import com.bigfish.dshpet.pool.ImageConfig
import com.bigfish.dshpet.pool.ImageEvent
import com.bigfish.dshpet.pool.ImageMedia
import com.bigfish.dshpet.pool.ImageMode
import com.bigfish.dshpet.pool.ImageOrder
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.LocalImage
import com.bigfish.dshpet.pool.PoolRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * P2.5 批 2 的契约测试：挑图策略、触发决策、播放源回退链、游标写回。
 *
 * 这些全是纯函数（随机源注入、不碰 Android），所以能在这里钉死
 * 「第一帧不出图」「AFTER_RELEASE 在松手时出图」「全局库真的能兜底」这些
 * 真机上极难复现的时序/回退行为。
 */
class ImagePlaybackTest {

    private fun pool(
        files: List<String> = listOf("u1", "u2", "u3"),
        index: Int = 0,
        order: ImageOrder = ImageOrder.SEQUENCE,
        drag: ImageMode = ImageMode.AFTER_RELEASE,
        move: ImageMode = ImageMode.ONCE_ON_START,
    ): InteractionPool {
        val base = InteractionPool.defaults()
        return base.copy(
            images = base.images + mapOf(
                ImageEvent.DRAG to ImageConfig(
                    enabled = true, folderUri = "tree/x", files = files, index = index, order = order, mode = drag,
                ),
                ImageEvent.MOVE to ImageConfig(
                    enabled = true, folderUri = "tree/x", files = files, index = index, order = order, mode = move,
                ),
                ImageEvent.CLICK to ImageConfig(
                    enabled = true, folderUri = "tree/x", files = files, index = index, order = order,
                ),
            ),
        )
    }

    // ---- 挑图 -------------------------------------------------------------

    @Test
    fun sequenceWalksForwardAndWrapsAround() {
        val files = listOf("a", "b", "c")
        val random = Random(1)
        assertEquals("a", ImageCatalog.pick(files, 0, ImageOrder.SEQUENCE, random).uri)
        assertEquals(1, ImageCatalog.pick(files, 0, ImageOrder.SEQUENCE, random).nextIndex)
        assertEquals("c", ImageCatalog.pick(files, 2, ImageOrder.SEQUENCE, random).uri)
        // 走到底再从头，用户可预期。
        assertEquals(0, ImageCatalog.pick(files, 2, ImageOrder.SEQUENCE, random).nextIndex)
    }

    @Test
    fun outOfRangeCursorIsClampedInsteadOfCrashing() {
        val files = listOf("a", "b")
        val pick = ImageCatalog.pick(files, 999, ImageOrder.SEQUENCE, Random(1))
        assertEquals("b", pick.uri) // 999 % 2 == 1
        val negative = ImageCatalog.pick(files, -5, ImageOrder.SEQUENCE, Random(1))
        assertEquals("a", negative.uri)
    }

    @Test
    fun shuffleStaysInsideTheList() {
        val files = listOf("a", "b", "c")
        repeat(50) { seed ->
            val pick = ImageCatalog.pick(files, 0, ImageOrder.SHUFFLE, Random(seed))
            assertTrue("seed=$seed", pick.uri in files)
        }
    }

    @Test
    fun emptyListNeverProducesAUri() {
        assertNull(ImageCatalog.pick(emptyList(), 0, ImageOrder.SEQUENCE, Random(1)).uri)
        assertNull(ImageCatalog.pick(emptyList(), 3, ImageOrder.SHUFFLE, Random(1)).uri)
    }

    // ---- 触发决策 ---------------------------------------------------------

    @Test
    fun theFirstObservedFrameNeverShowsAnImage() {
        assertNull(ImageTrigger.forMode(PetMode.DRAG, null, pool()))
        assertNull(ImageTrigger.forMode(PetMode.MOVE, null, pool()))
    }

    @Test
    fun afterReleaseFiresWhenLeavingDragNotWhenEnteringIt() {
        val afterRelease = pool(drag = ImageMode.AFTER_RELEASE)
        // 按下开始拖：还不出图（用户要求松手才出）。
        assertNull(ImageTrigger.forMode(PetMode.DRAG, PetMode.IDLE, afterRelease))
        // 松手：这一刻出图。
        assertEquals(ImageEvent.DRAG, ImageTrigger.forMode(PetMode.IDLE, PetMode.DRAG, afterRelease))
    }

    @Test
    fun duringDragFiresOnEnterAndNotOnRelease() {
        val during = pool(drag = ImageMode.DURING_DRAG)
        assertEquals(ImageEvent.DRAG, ImageTrigger.forMode(PetMode.DRAG, PetMode.IDLE, during))
        assertNull(ImageTrigger.forMode(PetMode.IDLE, PetMode.DRAG, during))
    }

    @Test
    fun modeNoneReallyDoesNothing() {
        val off = pool(drag = ImageMode.NONE, move = ImageMode.NONE)
        assertNull(ImageTrigger.forMode(PetMode.DRAG, PetMode.IDLE, off))
        assertNull(ImageTrigger.forMode(PetMode.IDLE, PetMode.DRAG, off))
        assertNull(ImageTrigger.forMode(PetMode.MOVE, PetMode.IDLE, off))
    }

    @Test
    fun moveFiresOnBothStartedModes() {
        assertEquals(ImageEvent.MOVE, ImageTrigger.forMode(PetMode.MOVE, PetMode.IDLE, pool(move = ImageMode.ONCE_ON_START)))
        assertEquals(ImageEvent.MOVE, ImageTrigger.forMode(PetMode.MOVE, PetMode.IDLE, pool(move = ImageMode.WHOLE_MOVE)))
    }

    @Test
    fun stayingInTheSameModeDoesNotRefire() {
        assertNull(ImageTrigger.forMode(PetMode.MOVE, PetMode.MOVE, pool()))
    }

    /** 引擎至少要有一组 idle clip（`PetEngine` 构造里 `groups.getValue("idle")`）。 */
    private val clips = listOf(
        ClipSpec("idle", "idle", 24.0, 4, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
    )

    private fun pet() = PetHandle(0, PetEngine(clips))

    @Test
    fun clickEatAndAngerMapToTheirOwnEventsAndNothingElseDoes() {
        val pet = pet()
        assertEquals(ImageEvent.CLICK, ImageTrigger.forEvent(PetEvent.Clicked(pet)))
        assertEquals(ImageEvent.EAT, ImageTrigger.forEvent(PetEvent.AteStarted(pet)))
        assertEquals(ImageEvent.ANGRY, ImageTrigger.forEvent(PetEvent.AngerStarted(pet)))
        // 菜单/暂停这类事件不该冒图。
        assertNull(ImageTrigger.forEvent(PetEvent.MenuOpened(pet)))
    }

    // ---- 播放源回退链 -----------------------------------------------------

    @Test
    fun ownFolderWinsWhenItHasFiles() {
        val source = PoolRules.playSource(pool(files = listOf("own1", "own2")), ImageEvent.CLICK)
        assertFalse(source.global)
        assertEquals(listOf("own1", "own2"), source.files)
    }

    @Test
    fun fallsBackToGlobalLibraryWhenTheEventHasNoFolder() {
        val base = InteractionPool.defaults().copy(
            globalFolderUri = "tree/global",
            globalFiles = listOf("g1", "g2"),
            globalIndex = 1,
        )
        val source = PoolRules.playSource(base, ImageEvent.CLICK)
        assertTrue(source.global)
        assertEquals(listOf("g1", "g2"), source.files)
        // 全局库有自己的游标，不能借用某个事件的 index。
        assertEquals(1, source.index)
        // 全局库固定顺序播放（它没有自己的顺序 UI）。
        assertEquals(ImageOrder.SEQUENCE, source.order)
    }

    @Test
    fun fallsBackToGlobalLibraryEvenWhenTheOwnFolderScannedToNothing() {
        // 用户选了独立目录但里面一张图都没有（或被删/权限失效）：此时应回退全局库，
        // 只按 folderUri 判会让这张卡片永远不出图。
        val base = InteractionPool.defaults().copy(
            globalFiles = listOf("g1"),
            images = InteractionPool.defaults().images + (
                ImageEvent.CLICK to ImageConfig(
                    enabled = true, folderUri = "tree/empty", files = emptyList(),
                )
                ),
        )
        val source = PoolRules.playSource(base, ImageEvent.CLICK)
        assertTrue(source.global)
        assertEquals(listOf("g1"), source.files)
    }

    // ---- dsh278：私有副本不依赖 folderUri ----

    @Test
    fun localCopiesPlayEvenWhenTheOwnFolderUriIsNull() {
        // 「一键沿用」只复制 local、不复制 folderUri（ImageCopy KDoc）。旧判定要求
        // folderUri 非空才看 local ⇒ 复制成功的图永远不播。local 的意义就是不依赖外部授权。
        val base = InteractionPool.defaults().copy(
            images = InteractionPool.defaults().images + (
                ImageEvent.CLICK to ImageConfig(
                    enabled = true,
                    folderUri = null,
                    local = listOf(LocalImage("images/click/copied.webp")),
                )
                ),
            // 全局库也有图：local 必须赢，不能被兜底抢走。
            globalFiles = listOf("g1"),
            globalFolderUri = "tree/global",
        )
        val source = PoolRules.playSource(base, ImageEvent.CLICK)
        assertFalse("私有副本必须赢过全局库", source.global)
        assertTrue("播放层要按相对路径还原成 File", source.local)
        assertEquals(listOf("images/click/copied.webp"), source.files)
    }

    @Test
    fun usesGlobalIsFalseWhenOnlyLocalCopiesExist() {
        // 判定必须和 playSource 一致：有 local 就不算"走全局"，否则卡片会写
        // 「将使用全局图片库」却播本地副本。
        val base = InteractionPool.defaults().copy(
            globalFolderUri = "tree/global",
            images = InteractionPool.defaults().images + (
                ImageEvent.CLICK to ImageConfig(
                    enabled = true,
                    folderUri = null,
                    local = listOf(LocalImage("images/click/copied.webp")),
                )
                ),
        )
        assertFalse(PoolRules.usesGlobal(base, ImageEvent.CLICK))
        // 没有 local、自己也没配 ⇒ 才是真的走全局。
        assertTrue(PoolRules.usesGlobal(InteractionPool.defaults().copy(globalFolderUri = "tree/global"), ImageEvent.CLICK))
    }

    @Test
    fun aConfiguredFolderWithoutListsStillFallsBackAndLeavesTheFilesGateClosed() {
        // 不在本次范围、但要钉住"没有引入第二处放开"：folderUri=null 时 files 仍然不出图。
        val base = InteractionPool.defaults().copy(
            images = InteractionPool.defaults().images + (
                ImageEvent.CLICK to ImageConfig(
                    enabled = true,
                    folderUri = null,
                    files = listOf("content://legacy/1"),
                )
                ),
        )
        val source = PoolRules.playSource(base, ImageEvent.CLICK)
        assertTrue(source.files.isEmpty())
    }

    @Test
    fun nothingConfiguredMeansAnEmptySource() {
        val source = PoolRules.playSource(InteractionPool.defaults(), ImageEvent.CLICK)
        assertTrue(source.files.isEmpty())
    }

    // ---- 游标写回 ---------------------------------------------------------

    @Test
    fun cursorGoesToTheEventWhenPlayingItsOwnList() {
        val p = pool(index = 0)
        val source = PoolRules.playSource(p, ImageEvent.CLICK)
        val updated = PoolRules.withCursor(p, ImageEvent.CLICK, source, 2)
        assertEquals(2, updated.imagesOf(ImageEvent.CLICK).index)
        // 全局游标不该被动。
        assertEquals(0, updated.globalIndex)
        // 其它事件不该被动。
        assertEquals(0, updated.imagesOf(ImageEvent.DRAG).index)
    }

    @Test
    fun cursorGoesToTheGlobalIndexWhenTheListCameFromTheGlobalLibrary() {
        val p = InteractionPool.defaults().copy(globalFiles = listOf("g1", "g2"))
        val source = PoolRules.playSource(p, ImageEvent.ANGRY)
        val updated = PoolRules.withCursor(p, ImageEvent.ANGRY, source, 1)
        assertEquals(1, updated.globalIndex)
        assertEquals(0, updated.imagesOf(ImageEvent.ANGRY).index)
    }

    // ---- 私有副本优先（P3 第 11 条）-----------------------------------------

    @Test
    fun localCopiesWinOverTheLegacySafList() {
        val local = listOf(
            LocalImage("images/click/aaaa1111.webp"),
            LocalImage("images/click/bbbb2222.gif", animated = true, frames = 10, durationMs = 900),
        )
        val base = InteractionPool.defaults().copy(
            images = InteractionPool.defaults().images + (
                ImageEvent.CLICK to ImageConfig(
                    enabled = true,
                    folderUri = "tree/x",
                    files = listOf("content://old-1", "content://old-2"),
                    local = local,
                )
                ),
        )
        val source = PoolRules.playSource(base, ImageEvent.CLICK)
        assertTrue("有副本就必须走副本", source.local)
        assertFalse(source.global)
        assertEquals(listOf("images/click/aaaa1111.webp", "images/click/bbbb2222.gif"), source.files)
    }

    @Test
    fun legacySafListStillPlaysWhenNothingWasCopiedYet() {
        // 老存档（UI 上标「需重新导入」）：收藏的目录还能读时照旧能播，不强制重选。
        val base = InteractionPool.defaults().copy(
            images = InteractionPool.defaults().images + (
                ImageEvent.CLICK to ImageConfig(
                    enabled = true, folderUri = "tree/x", files = listOf("content://old-1"),
                )
                ),
        )
        val source = PoolRules.playSource(base, ImageEvent.CLICK)
        assertFalse(source.local)
        assertEquals(listOf("content://old-1"), source.files)
    }

    @Test
    fun globalLocalCopiesArePreferredOverGlobalSafUris() {
        val base = InteractionPool.defaults().copy(
            globalFolderUri = "tree/global",
            globalFiles = listOf("content://g1"),
            globalLocal = listOf(LocalImage("images/global/cccc3333.gif", animated = true, frames = 8)),
        )
        val source = PoolRules.playSource(base, ImageEvent.MOVE)
        assertTrue(source.global)
        assertTrue(source.local)
        assertEquals(listOf("images/global/cccc3333.gif"), source.files)
    }

    @Test
    fun localMetadataIsFoundByRelativePathSoPlaybackCanCapTheDuration() {
        val animated = LocalImage(
            "images/global/x.gif",
            animated = true,
            frames = 12,
            durationMs = 3000,
        )
        val base = InteractionPool.defaults().copy(globalLocal = listOf(animated))
        assertEquals(animated, PoolRules.localImageOf(base, ImageEvent.CLICK, "images/global/x.gif"))
        assertNull(PoolRules.localImageOf(base, ImageEvent.CLICK, "images/global/nope.gif"))
        // 动图 ≤10 秒上限；静态图没有播放上限（0 = 交给用户的 displayMs）。
        assertEquals(3000L, animated.playMs)
        assertEquals(
            ImageMedia.MAX_ANIMATED_MS,
            LocalImage("images/global/y.gif", animated = true, durationMs = 30_000).playMs,
        )
        assertEquals(0L, LocalImage("images/click/z.png").playMs)
    }
}
