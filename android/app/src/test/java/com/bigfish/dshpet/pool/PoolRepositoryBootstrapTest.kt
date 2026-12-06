package com.bigfish.dshpet.pool

import com.bigfish.dshpet.config.ConfigPaths
import com.bigfish.dshpet.pool.ImageEvent
import com.bigfish.dshpet.pool.LocalImage
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 每形象配置的加载与切换（dsh253）。
 *
 * 核心两条：
 * ① `bootstrap()` **返回后立刻**就能读到老配置（迁移必须先于任何读取，否则 UI 会有一瞬间读到空池）；
 * ② 切形象只换"读哪份文件"，不写盘（没配置过的形象保持默认，第一次保存才落盘）。
 */
class PoolRepositoryBootstrapTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("pool-repo").toFile()
    }

    @After
    fun tearDown() {
        PoolRepository.detachForTest()
        root.deleteRecursively()
    }

    private fun poolWithIdle(text: String): InteractionPool {
        val base = InteractionPool.defaults()
        val idle = base.phrasesOf(PhraseState.IDLE)
        return base.copy(
            phrases = base.phrases + mapOf(
                PhraseState.IDLE to idle.copy(items = listOf(PhraseItem("migrated", text))),
            ),
        )
    }

    /** 老位置：`files/interaction/…`。 */
    private fun writeLegacyPool(pool: InteractionPool) {
        InteractionPoolStore(File(root, "interaction")).write(pool)
    }

    @Test
    fun legacyConfigIsReadableImmediatelyAfterBootstrap() {
        writeLegacyPool(poolWithIdle("迁移印记"))

        PoolRepository.bootstrap(root, emptyList())

        assertTrue(
            "迁移必须先于读取：bootstrap 返回后 current() 就该是老配置",
            PoolRepository.current().phrasesOf(PhraseState.IDLE).items.any { it.text == "迁移印记" },
        )
        assertTrue("老文件仍然在", File(root, "interaction/PhrasePool.json").isFile)
        assertNull("老配置归内置形象", PoolRepository.activeSkinId())
    }

    @Test
    fun bootstrappingTwiceDoesNotDuplicateTheMigration() {
        writeLegacyPool(poolWithIdle("只搬一次"))
        PoolRepository.bootstrap(root, emptyList())
        PoolRepository.detachForTest()

        PoolRepository.bootstrap(root, emptyList())

        val hits = PoolRepository.current().phrasesOf(PhraseState.IDLE).items
            .count { it.text == "只搬一次" }
        assertEquals("第二次启动不许再搬一遍", 1, hits)
    }

    @Test
    fun aFailedMigrationFallsBackToTheLegacyPoolInsteadOfAnEmptyOne() {
        writeLegacyPool(poolWithIdle("迁移失败也要能读"))
        // 造一个"写不进去"的目标：把 files/config 做成**文件**，mkdirs 必然失败。
        File(root, "config").writeText("not a directory")

        PoolRepository.bootstrap(root, emptyList())

        assertTrue(
            "迁移失败必须退回老路径；空池 = 用户所有台词消失，是最坏形态",
            PoolRepository.current().phrasesOf(PhraseState.IDLE).items.any { it.text == "迁移失败也要能读" },
        )
        assertTrue("老文件当然还在", File(root, "interaction/PhrasePool.json").isFile)
    }

    @Test
    fun switchingSkinsSwitchesThePoolAndDoesNotCreateFiles() {        writeLegacyPool(poolWithIdle("内置的台词"))
        PoolRepository.bootstrap(root, emptyList())

        PoolRepository.switchTo("self.baie.q")

        assertFalse(
            "第三方形象没配置过 ⇒ 默认池",
            PoolRepository.current().phrasesOf(PhraseState.IDLE).items.any { it.text == "内置的台词" },
        )
        assertEquals("self.baie.q", PoolRepository.activeSkinId())
        assertFalse(
            "切到没配置过的形象不许凭空造文件",
            File(root, "config/self.baie.q/PhrasePool.json").exists(),
        )

        PoolRepository.switchTo(null)
        assertTrue(
            "切回内置要读回内置那份",
            PoolRepository.current().phrasesOf(PhraseState.IDLE).items.any { it.text == "内置的台词" },
        )
    }

    // ---- dsh276 3-2A：每只按自己的形象读池 ----

    @Test
    fun forSkinReadsThatSkinsOwnPoolWithoutTouchingCurrent() {
        writeLegacyPool(poolWithIdle("内置的台词"))
        PoolRepository.bootstrap(root, emptyList())
        InteractionPoolStore(File(root, "config/self.baie.q")).write(poolWithIdle("白厄的台词"))

        val baie = PoolRepository.forSkin("self.baie.q")
        assertTrue("分身要读到自己形象那份", baie.phrasesOf(PhraseState.IDLE).items.any { it.text == "白厄的台词" })
        assertTrue(
            "读别人的池不许改变 current",
            PoolRepository.current().phrasesOf(PhraseState.IDLE).items.any { it.text == "内置的台词" },
        )
        assertNull("也不许改变 activeSkinId", PoolRepository.activeSkinId())
        assertSame("同一形象第二次读走缓存", baie, PoolRepository.forSkin("self.baie.q"))
    }

    @Test
    fun forSkinOfTheActiveSkinIsTheCurrentPool() {
        writeLegacyPool(poolWithIdle("内置的台词"))
        PoolRepository.bootstrap(root, emptyList())

        assertSame(
            "当前形象必须零成本拿 current（单形象时这里是唯一会走的路径）",
            PoolRepository.current(),
            PoolRepository.forSkin(null),
        )
    }

    @Test
    fun writingAConfigInvalidatesThePerSkinCache() {
        writeLegacyPool(poolWithIdle("第一版"))
        PoolRepository.bootstrap(root, emptyList())
        val dir = File(root, "config/self.baie.q")
        InteractionPoolStore(dir).write(poolWithIdle("第一版"))
        assertTrue(PoolRepository.forSkin("self.baie.q").phrasesOf(PhraseState.IDLE).items.any { it.text == "第一版" })

        // 切过去、改池（save 是唯一写入口）⇒ 别的形象缓存必须失效，否则会读到旧台词。
        PoolRepository.switchTo("self.baie.q")
        PoolRepository.save(poolWithIdle("第二版"))
        PoolRepository.switchTo(null)

        assertTrue(
            "save 之后旧缓存必须作废",
            PoolRepository.forSkin("self.baie.q").phrasesOf(PhraseState.IDLE).items.any { it.text == "第二版" },
        )
    }

    // ---- dsh277 3-2B：local 按形象、全局库固定一份 ----

    private fun poolWithGlobals(text: String): InteractionPool = InteractionPool.defaults().copy(
        globalFolderUri = "content://$text",
        globalFiles = listOf("content://g/$text"),
        globalLocal = listOf(LocalImage(rel = "images/global/$text.jpg", name = text)),
        globalIndex = 7,
    )

    @Test
    fun imagesForSkinTakesLocalFromTheSkinButGlobalsFromBuiltin() {
        InteractionPoolStore(ConfigPaths.dirFor(root, null)).write(poolWithGlobals("内置全局库"))
        PoolRepository.bootstrap(root, emptyList())
        InteractionPoolStore(ConfigPaths.dirFor(root, "self.baie.q")).write(
            InteractionPool.defaults().copy(
                globalFolderUri = "content://白厄自己的全局",
                images = InteractionPool.defaults().images + mapOf(
                    ImageEvent.CLICK to InteractionPool.defaults().imagesOf(ImageEvent.CLICK).copy(
                        enabled = true,
                        local = listOf(LocalImage(rel = "images/click/白厄.jpg", name = "白厄的图")),
                    ),
                ),
            ),
        )

        val merged = PoolRepository.imagesForSkin("self.baie.q")

        assertEquals(
            "local 必须来自那只自己的形象",
            "白厄的图",
            merged.imagesOf(ImageEvent.CLICK).local.single().name,
        )
        assertEquals(
            "全局库固定读内置那份，不许按形象分",
            "content://内置全局库",
            merged.globalFolderUri,
        )
        assertEquals(1, merged.globalLocal.size)
        assertEquals(7, merged.globalIndex)

        assertEquals(
            "内置形象的合并结果就是它自己",
            "content://内置全局库",
            PoolRepository.imagesForSkin(null).globalFolderUri,
        )
    }

    @Test
    fun saveForSkinWritesThatSkinsFileAndLeavesCurrentAlone() {
        PoolRepository.bootstrap(root, emptyList())
        val other = poolWithIdle("白厄的游标")

        PoolRepository.saveForSkin("self.baie.q", other)

        assertTrue(
            "必须真的落到那个形象的目录",
            InteractionPoolStore(ConfigPaths.dirFor(root, "self.baie.q")).read()
                .phrasesOf(PhraseState.IDLE).items.any { it.text == "白厄的游标" },
        )
        assertFalse(
            "不许污染 current 的文件",
            InteractionPoolStore(ConfigPaths.dirFor(root, null)).read()
                .phrasesOf(PhraseState.IDLE).items.any { it.text == "白厄的游标" },
        )
        assertNull("也不许改变 activeSkinId", PoolRepository.activeSkinId())
    }

    @Test
    fun savingWhileOnAThirdPartySkinMirrorsTheGlobalLibraryIntoBuiltin() {
        InteractionPoolStore(ConfigPaths.dirFor(root, null)).write(poolWithGlobals("旧全局"))
        PoolRepository.bootstrap(root, emptyList())
        PoolRepository.switchTo("self.baie.q")

        // 用户在第三方形象下加全局图 ⇒ 全局库只有一份，必须写回内置那份。
        PoolRepository.save(InteractionPool.defaults().copy(globalFolderUri = "content://新全局"))

        val builtin = InteractionPoolStore(ConfigPaths.dirFor(root, null)).read()
        assertEquals(
            "切回内置/换形象后全局库不能'明明加过却没了'",
            "content://新全局",
            builtin.globalFolderUri,
        )
    }
}
