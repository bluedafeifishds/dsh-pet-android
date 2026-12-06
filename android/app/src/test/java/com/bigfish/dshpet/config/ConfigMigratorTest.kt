package com.bigfish.dshpet.config

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 老配置 → `files/config/__builtin__/` 的迁移（dsh253）。
 *
 * 三条硬要求（lead 指定）：
 * ① 连跑两次只搬一次；② 老文件仍在（copy 不 move）；③ 目标文件"存在但内容为空"时不许被覆盖。
 */
class ConfigMigratorTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("config-migrator").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun legacy(name: String, content: String) {
        val dir = File(root, "interaction")
        dir.mkdirs()
        File(dir, name).writeText(content)
    }

    private fun target(name: String) = File(ConfigPaths.builtinDir(root), name)

    @Test
    fun copiesLegacyFilesIntoBuiltinAndKeepsOriginals() {
        legacy("PhrasePool.json", """{"version":4}""")
        legacy("InteractionImages.json", """{"click":{}}""")
        File(root, "actions.json").writeText("""{"idle":{}}""")

        val result = ConfigMigrator.migrate(root)

        assertTrue(result.didCopy)
        assertEquals("""{"version":4}""", target("PhrasePool.json").readText())
        assertEquals("""{"click":{}}""", target("InteractionImages.json").readText())
        assertEquals("""{"idle":{}}""", target("actions.json").readText())
        assertTrue("老文件必须留在原地（后悔药）", File(root, "interaction/PhrasePool.json").isFile)
        assertTrue("老动作配置也要留", File(root, "actions.json").isFile)
    }

    @Test
    fun runningTwiceCopiesOnlyOnce() {
        legacy("PhrasePool.json", "legacy")
        ConfigMigrator.migrate(root)

        val result = ConfigMigrator.migrate(root)

        assertFalse("第二次没有可搬的东西", result.didCopy)
        assertEquals("legacy", target("PhrasePool.json").readText())
        assertEquals("legacy", File(root, "interaction/PhrasePool.json").readText())
    }

    @Test
    fun anExistingTargetIsNeverOverwrittenEvenWhenItIsEmpty() {
        legacy("PhrasePool.json", "legacy")
        // 用户把配置清空了：文件在、内容为空 —— 下次启动不许被老文件盖回去。
        target("PhrasePool.json").parentFile.mkdirs()
        target("PhrasePool.json").writeText("")

        val result = ConfigMigrator.migrate(root)

        assertFalse(result.didCopy)
        assertEquals("空文件就是用户的最终状态，不许覆盖", "", target("PhrasePool.json").readText())
    }

    @Test
    fun missingLegacyFilesAreNotAnError() {
        val result = ConfigMigrator.migrate(root)
        assertFalse(result.didCopy)
        assertFalse("没有老配置就不该凭空造目录", ConfigPaths.builtinDir(root).exists())
    }

    // ── 迁移失败时的「退回老路径」（lead 判据：宁可用老的，不许崩、不许空池）──────

    @Test
    fun theLegacyPoolDirIsUsedWhileTheTargetIsStillMissing() {
        legacy("PhrasePool.json", "legacy")
        // 还没迁（等价于迁移失败）：目标不存在、老文件在 ⇒ 继续读老位置。
        assertEquals(File(root, "interaction"), ConfigMigrator.builtinPoolDir(root))
    }

    @Test
    fun theConfigDirWinsAsSoonAsTheTargetExists() {
        legacy("PhrasePool.json", "legacy")
        ConfigMigrator.migrate(root)
        assertEquals(ConfigPaths.builtinDir(root), ConfigMigrator.builtinPoolDir(root))
    }

    @Test
    fun actionsFallBackToTheLegacyFileOnlyForTheBuiltinSkin() {
        File(root, "actions.json").writeText("{}")
        assertEquals("内置形象迁移没成功时读老位置", root, ConfigMigrator.actionsDir(root, null))
        assertEquals(
            "第三方形象永远读自己的目录，不许串到内置的老文件",
            ConfigPaths.dirFor(root, "self.baie.q"),
            ConfigMigrator.actionsDir(root, "self.baie.q"),
        )
        ConfigMigrator.migrate(root)
        assertEquals(
            "迁移成功后读新位置",
            ConfigPaths.builtinDir(root),
            ConfigMigrator.actionsDir(root, null),
        )
    }
}
