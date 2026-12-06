package com.bigfish.dshpet.skin

import com.bigfish.dshpet.assets.pipeline.AssetLayout
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P3.2 第 3 步：两态登记簿（`enabled` 启用 / `activeId` 使用）。
 *
 * 用**真文件**而不是内存 mock：这个类的价值全在"落盘后重读还对不对"，
 * 换成 mock 就只剩一堆赋值语句可以测了。
 */
class SkinRegistryTest {

    private lateinit var filesDir: File

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("skinreg").toFile()
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
    }

    private fun registry() = SkinRegistry(filesDir).also { it.load() }

    private fun entry(id: String, version: String = "1.0.0", enabled: Boolean = true) = SkinEntry(
        id = id,
        name = "形象 $id",
        version = version,
        enabled = enabled,
        bytes = 1024,
        fileCount = 3,
        installedAt = 1_700_000_000_000,
        bodyBox = SkinBox(1, 2, 11, 22),
        headBox = SkinBox(3, 2, 9, 8),
        canvas = SkinCanvas(240, 320),
    )

    /** 登记簿会 prunes 目录不存在的条目，所以测试里先把目录造出来。 */
    private fun withDir(id: String): File =
        AssetLayout.characterRoot(filesDir, id).apply { mkdirs() }

    @Test
    fun anEmptyStateIsTheDefault() {
        val state = registry().current()
        assertTrue(state.entries.isEmpty())
        assertNull(state.activeId)
    }

    @Test
    fun entriesSurviveAReload() {
        withDir("a.skin")
        registry().upsert(entry("a.skin", version = "2.3.1"))

        val reloaded = registry().current()
        assertEquals(1, reloaded.entries.size)
        val e = reloaded.entries[0]
        assertEquals("a.skin", e.id)
        assertEquals("2.3.1", e.version)
        assertEquals(1024L, e.bytes)
        assertEquals(3, e.fileCount)
        // 几何跟着一起存：列表页和渲染侧都要用，不该每次再从包里读。
        assertEquals(SkinBox(1, 2, 11, 22), e.bodyBox)
        assertEquals(SkinCanvas(240, 320), e.canvas)
    }

    @Test
    fun upsertReplacesTheSameIdInsteadOfDuplicating() {
        withDir("a.skin")
        val registry = registry()
        registry.upsert(entry("a.skin", version = "1.0.0"))
        registry.upsert(entry("a.skin", version = "1.1.0"))
        val state = registry.current()
        assertEquals(1, state.entries.size)
        assertEquals("1.1.0", state.entries[0].version)
    }

    // ---- 两态解耦 ---------------------------------------------------------------

    @Test
    fun activatingASkinDoesNotTouchItsEnabledFlag() {
        withDir("a.skin")
        val registry = registry()
        registry.upsert(entry("a.skin"))
        registry.activate("a.skin")
        val state = registry.current()
        assertEquals("a.skin", state.activeId)
        assertTrue("启用态与使用态是两个维度", state.entries[0].enabled)
    }

    @Test
    fun disablingTheActiveSkinIsRefused() {
        withDir("a.skin")
        val registry = registry()
        registry.upsert(entry("a.skin"))
        registry.activate("a.skin")

        val result = registry.setEnabled("a.skin", false)
        assertEquals(SkinError.IN_USE, (result as SkinResult.Fail).issue.error)
        assertTrue("拒绝之后启用态不能变", registry.current().entries[0].enabled)
    }

    @Test
    fun disablingAnInactiveSkinLeavesTheActiveOneAlone() {
        withDir("a.skin")
        withDir("b.skin")
        val registry = registry()
        registry.upsert(entry("a.skin"))
        registry.upsert(entry("b.skin"))
        registry.activate("a.skin")

        val result = registry.setEnabled("b.skin", false)
        assertTrue(result is SkinResult.Ok)
        val state = registry.current()
        assertEquals("a.skin", state.activeId)
        assertEquals(listOf("a.skin"), state.selectable.map { it.id })
    }

    @Test
    fun activatingADisabledSkinAutoEnablesIt() {
        withDir("a.skin")
        val registry = registry()
        registry.upsert(entry("a.skin", enabled = false))
        assertEquals(emptyList<String>(), registry.current().selectable.map { it.id })

        assertTrue(registry.activate("a.skin") is SkinResult.Ok)
        val state = registry.current()
        assertEquals("a.skin", state.activeId)
        assertTrue("用户明确要点它，就不该再拦一道", state.find("a.skin")!!.enabled)
    }

    @Test
    fun activatingNullGoesBackToTheBuiltinSkin() {
        withDir("a.skin")
        val registry = registry()
        registry.upsert(entry("a.skin"))
        registry.activate("a.skin")
        registry.activate(null)
        assertNull(registry.current().activeId)
    }

    @Test
    fun activatingAnUnknownIdFails() {
        val registry = registry()
        val result = registry.activate("ghost")
        assertEquals(SkinError.IO, (result as SkinResult.Fail).issue.error)
    }

    @Test
    fun removingTheActiveSkinFallsBackToTheBuiltinOne() {
        withDir("a.skin")
        val registry = registry()
        registry.upsert(entry("a.skin"))
        registry.activate("a.skin")

        registry.remove("a.skin")
        assertNull("删掉正在用的，必须回落内置，不能留一个悬空 activeId", registry.current().activeId)
        assertTrue(registry.current().entries.isEmpty())
    }

    // ---- 容错 -------------------------------------------------------------------

    @Test
    fun aBrokenRegistryFileDegradesToEmptyInsteadOfCrashing() {
        val file = AssetLayout.characterRegistry(filesDir)
        file.parentFile?.mkdirs()
        file.writeText("{ not json", Charsets.UTF_8)
        assertTrue(registry().current().entries.isEmpty())
    }

    @Test
    fun entriesWhoseDirectoryVanishedArePruned() {
        withDir("alive.skin")
        val registry = registry()
        registry.upsert(entry("alive.skin"))
        registry.upsert(entry("ghost.skin")) // 没有建目录

        val reloaded = registry().current()
        assertEquals(listOf("alive.skin"), reloaded.entries.map { it.id })
    }

    @Test
    fun aDanglingActiveIdIsDroppedOnLoad() {
        withDir("a.skin")
        registry().upsert(entry("a.skin"))
        // 手写一个指向不存在条目的 activeId（模拟旧版本残留/手工改文件）
        val file = AssetLayout.characterRegistry(filesDir)
        file.writeText(
            file.readText(Charsets.UTF_8).replace("\"activeId\":null", "\"activeId\":\"ghost\""),
            Charsets.UTF_8,
        )
        assertNull(registry().current().activeId)
    }

    @Test
    fun theRegistryFileIsWrittenAtomicallyWithoutLeavingTemps() {
        withDir("a.skin")
        registry().upsert(entry("a.skin"))
        val root = AssetLayout.charactersRoot(filesDir)
        val leftovers = root.listFiles()?.filter { it.name.endsWith(".tmp") } ?: emptyList()
        assertTrue("不该留下 .tmp 残骸：$leftovers", leftovers.isEmpty())
        assertNotNull(AssetLayout.characterRegistry(filesDir).takeIf { it.isFile })
    }
}
