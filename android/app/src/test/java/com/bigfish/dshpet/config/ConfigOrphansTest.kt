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
 * 无主配置的判定与清理（dsh253）。
 *
 * 最关键的一条：**`__builtin__` 永远不算无主** —— 它在登记簿里本来就没有条目，
 * 漏了这条就等于把用户的内置台词/图片当垃圾删掉。
 */
class ConfigOrphansTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("orphans").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun configDir(id: String, content: String = "{}"): File =
        ConfigPaths.dirFor(root, id).also {
            it.mkdirs()
            File(it, "PhrasePool.json").writeText(content)
        }

    @Test
    fun builtinIsNeverAnOrphan() {
        configDir(ConfigPaths.BUILTIN_DIR)

        val orphans = ConfigOrphans.orphans(root, knownIds = emptyList())

        assertTrue("内置配置不是垃圾（它在登记簿里本来就没有条目）", orphans.isEmpty())
    }

    @Test
    fun aConfigWhoseSkinIsGoneIsAnOrphanWithItsRealSize() {
        configDir("gone.skin", "1234567890")
        val sub = File(ConfigPaths.dirFor(root, "gone.skin"), "nested")
        sub.mkdirs()
        File(sub, "extra.json").writeText("12345")

        val orphans = ConfigOrphans.orphans(root, knownIds = listOf("still.here"))

        assertEquals(1, orphans.size)
        assertEquals("gone.skin", orphans[0].id)
        assertEquals("体积要递归真实求和，不许糊", 15L, orphans[0].bytes)
    }

    @Test
    fun installedSkinsAreNotOrphans() {
        configDir("still.here")
        assertTrue(ConfigOrphans.orphans(root, knownIds = listOf("still.here")).isEmpty())
    }

    @Test
    fun deleteOnlyTouchesUnusedConfigAndNothingElse() {
        configDir("gone.skin", "1234")
        configDir("still.here", "1")
        configDir(ConfigPaths.BUILTIN_DIR, "1")
        // 用户的其他数据：一个文件都不许少
        val keep = mapOf(
            "skins/some.skin/manifest.json" to "{}",
            "characters/some.skin/manifest.json" to "{}",
            "images/click/a.png" to "png",
            "audio/a.wav" to "wav",
        )
        keep.forEach { (path, content) ->
            File(root, path).also { it.parentFile.mkdirs() }.writeText(content)
        }

        val freed = ConfigOrphans.delete(root, knownIds = listOf("still.here"))

        assertEquals("释放字节数 = 被删目录的真实体积", 4L, freed)
        assertFalse("无主的被删掉", ConfigPaths.dirFor(root, "gone.skin").exists())
        assertTrue("已装形象的配置要留", ConfigPaths.dirFor(root, "still.here").exists())
        assertTrue("内置配置绝不删", ConfigPaths.dirFor(root, ConfigPaths.BUILTIN_DIR).exists())
        keep.forEach { (path, _) -> assertTrue("$path 不许被碰", File(root, path).isFile) }
    }

    @Test
    fun onlyTheConfigRootIsEverConsidered() {
        // 指向 ConfigOrphans 自己的源码：它不许出现别的数据目录名。
        val file = listOf(
            File("src/main/java/com/bigfish/dshpet/config/ConfigOrphans.kt"),
            File("app/src/main/java/com/bigfish/dshpet/config/ConfigOrphans.kt"),
        ).first { it.isFile }
        val code = file.readText(Charsets.UTF_8)
            .lines()
            .map { it.substringBefore("//") }
            .joinToString("\n")
        listOf("\"skins\"", "\"characters\"", "\"images\"", "\"audio\"").forEach { dir ->
            assertFalse("清理器不许引用 $dir", code.contains(dir))
        }
        assertTrue("它只认 config 根目录", code.contains("ConfigPaths.ROOT"))
    }

    @Test
    fun humanBytesReadsLikeASize() {
        assertEquals("0 B", ConfigOrphans.humanBytes(0))
        assertEquals("800 B", ConfigOrphans.humanBytes(800))
        assertEquals("36 KB", ConfigOrphans.humanBytes(36L * 1024))
        assertEquals("1.5 MB", ConfigOrphans.humanBytes((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.3 GB", ConfigOrphans.humanBytes((2.3 * 1024 * 1024 * 1024).toLong()))
    }
}
