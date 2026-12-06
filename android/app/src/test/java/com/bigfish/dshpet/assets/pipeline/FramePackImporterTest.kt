package com.bigfish.dshpet.assets.pipeline

import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.arrayField
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 素材包导入（P3.2 主路径）。
 *
 * 这些用例保护的是三条红线本身：
 * 1. 预算真的在**复制之前**生效（不是拷完再删）；
 * 2. 失败之后 `.staging` 与目标目录**都不存在**；
 * 3. 目录源与 zip 源的 `copyMode` 如实反映实际通道。
 *
 * 帧内容是随便写的字节——导入器**不解码**，所以不需要真 webp。这本身就是设计目标：
 * 一旦哪天有人偷偷加了 Bitmap 解码，这些测试会立刻变慢并暴露出来。
 */
class FramePackImporterTest {

    private lateinit var tmp: File
    private lateinit var filesDir: File

    @Before
    fun setUp() {
        tmp = File(System.getProperty("java.io.tmpdir"), "packimport-${UUID.randomUUID()}").also { it.mkdirs() }
        filesDir = File(tmp, "files").also { it.mkdirs() }
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    // ---- 造包 -----------------------------------------------------------------

    private fun partJson(clips: List<Triple<String, String, Int>>): String {
        val items = clips.joinToString(",") { (name, category, frames) ->
            """{"name":"$name","category":"$category","frames":$frames,"part":"core"}"""
        }
        return """{"schema":1,"id":"shenshen","canvas":[640,360],"fps":24.0,"clips":[$items]}"""
    }

    private fun manifestJson(
        body: String = "[212,60,428,330]",
        head: String = "[185,60,436,195]",
    ): String = """{"body_box":$body,"head_box":$head}"""

    private fun frameBytes(seed: Int): ByteArray =
        ByteArray(64) { (seed + it).toByte() }

    private fun makeDirPack(
        root: File,
        clips: List<Triple<String, String, Int>>,
        manifest: String = manifestJson(),
        skipFrame: Pair<String, Int>? = null,
    ): FramePackImporter.PackSource.Dir {
        root.mkdirs()
        File(root, "part.json").writeText(partJson(clips), Charsets.UTF_8)
        File(root, "manifest.json").writeText(manifest, Charsets.UTF_8)
        for ((name, category, frames) in clips) {
            val dir = File(root, "anim/$category/$name").also { it.mkdirs() }
            for (i in 1..frames) {
                if (skipFrame != null && skipFrame.first == name && skipFrame.second == i) continue
                File(dir, AssetLayout.frameName(i)).writeBytes(frameBytes(i))
            }
        }
        return FramePackImporter.PackSource.Dir(root)
    }

    private fun makeZipPack(
        file: File,
        clips: List<Triple<String, String, Int>>,
        manifest: String = manifestJson(),
        extraEntries: List<Pair<String, ByteArray>> = emptyList(),
    ): FramePackImporter.PackSource.Zip {
        ZipOutputStream(file.outputStream()).use { out ->
            fun put(name: String, bytes: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
            put("part.json", partJson(clips).toByteArray(Charsets.UTF_8))
            put("manifest.json", manifest.toByteArray(Charsets.UTF_8))
            for ((name, category, frames) in clips) {
                for (i in 1..frames) {
                    put("anim/$category/$name/${AssetLayout.frameName(i)}", frameBytes(i))
                }
            }
            for ((name, bytes) in extraEntries) put(name, bytes)
        }
        return FramePackImporter.PackSource.Zip(file)
    }

    // ---- 用例 -----------------------------------------------------------------

    @Test
    fun `dir import lays out frames and manifest`() {
        val source = makeDirPack(File(tmp, "pack"), listOf(Triple("待机呼吸休闲", "idle", 30)))
        val result = FramePackImporter(filesDir).import(listOf(source), "shenshen")

        assertEquals("shenshen", result.characterId)
        assertEquals(FramePackImporter.CopyMode.CHANNEL, result.copyMode)
        assertEquals(1, result.clips.size)
        assertEquals(30, result.clips[0].keptFrames)
        assertEquals(30, result.clips[0].sourceFrames)

        val clipDir = File(result.root, "frames/idle/待机呼吸休闲")
        assertTrue("帧目录必须存在", clipDir.isDirectory)
        assertEquals("30 帧落盘", 30, clipDir.listFiles()!!.size)
        assertEquals("f_0001.webp", AssetLayout.frameName(1))
        assertTrue(File(clipDir, "f_0001.webp").isFile)
        assertTrue(File(result.root, AssetLayout.MANIFEST).isFile)
    }

    @Test
    fun `zip import works and reports stream mode`() {
        val zip = File(tmp, "pack.zip")
        val source = makeZipPack(zip, listOf(Triple("click", "click", 12)))
        val result = FramePackImporter(filesDir).import(listOf(source), "shenshen")

        assertEquals(FramePackImporter.CopyMode.STREAM, result.copyMode)
        assertEquals(12, result.clips[0].keptFrames)
        assertTrue(File(result.root, "frames/click/click/f_0012.webp").isFile)
    }

    @Test
    fun `sequence clips are copied whole instead of being truncated`() {
        // 241 帧 @24fps 640x360 属于序列帧：按用户 2026-11-07 红线**一帧都不许截**，
        // 但"先算预算再落盘"的纪律不变：落盘数量必须等于最终数量，不是先写 241 再删。
        val source = makeDirPack(File(tmp, "pack"), listOf(Triple("长动画", "random", 241)))
        val result = FramePackImporter(filesDir).import(listOf(source), "shenshen")

        val clip = result.clips.single()
        assertEquals(241, clip.sourceFrames)
        assertEquals("序列帧必须完整保留", 241, clip.keptFrames)
        assertEquals(ImportFrameBudget.DropReason.NONE, clip.droppedBy)
        assertEquals(241, File(result.root, "frames/random/长动画").listFiles()!!.size)
        assertTrue("最后一帧必须在", File(result.root, "frames/random/长动画/f_0241.webp").exists())
        assertFalse("第 242 帧不该凭空出现", File(result.root, "frames/random/长动画/f_0242.webp").exists())
    }

    @Test
    fun `missing body box rejects the whole pack`() {
        val source = makeDirPack(
            File(tmp, "pack"),
            listOf(Triple("a", "idle", 8)),
            manifest = """{"head_box":[185,60,436,195]}""",
        )
        val error = runCatching { FramePackImporter(filesDir).import(listOf(source), "bad") }.exceptionOrNull()
        assertTrue("缺 body_box 必须拒绝", error is IllegalArgumentException)
        assertNoLeftovers("bad")
    }

    @Test
    fun `clip name traversal is rejected`() {
        val source = makeDirPack(File(tmp, "pack"), listOf(Triple("../../evil", "idle", 8)))
        val error = runCatching { FramePackImporter(filesDir).import(listOf(source), "bad") }.exceptionOrNull()
        assertTrue("路径穿越必须拒绝", error is IllegalArgumentException)
        assertNoLeftovers("bad")
    }

    @Test
    fun `missing frame rolls back completely`() {
        val source = makeDirPack(
            File(tmp, "pack"),
            listOf(Triple("缺帧", "idle", 10)),
            skipFrame = "缺帧" to 5,
        )
        val error = runCatching { FramePackImporter(filesDir).import(listOf(source), "bad") }.exceptionOrNull()
        assertTrue("缺帧必须失败而不是产出残缺包", error != null)
        assertNoLeftovers("bad")
    }

    @Test
    fun `multiple parts merge into one character`() {
        val core = makeDirPack(File(tmp, "core"), listOf(Triple("待机", "idle", 10)))
        val extra = makeDirPack(File(tmp, "extra1"), listOf(Triple("奔跑", "move", 10)))
        val result = FramePackImporter(filesDir).import(listOf(core, extra), "shenshen")

        assertEquals("两个分卷合并成 2 个 clip", 2, result.clips.size)
        assertEquals(setOf("待机", "奔跑"), result.clips.map { it.name }.toSet())
        assertTrue(File(result.root, "frames/idle/待机/f_0010.webp").isFile)
        assertTrue(File(result.root, "frames/move/奔跑/f_0010.webp").isFile)
    }

    @Test
    fun `reimport replaces the previous character atomically`() {
        val first = makeDirPack(File(tmp, "p1"), listOf(Triple("旧", "idle", 8)))
        FramePackImporter(filesDir).import(listOf(first), "shenshen")

        val second = makeDirPack(File(tmp, "p2"), listOf(Triple("新", "idle", 8)))
        val result = FramePackImporter(filesDir).import(listOf(second), "shenshen")

        assertTrue(File(result.root, "frames/idle/新/f_0008.webp").isFile)
        assertFalse("旧 clip 必须被整体替换掉", File(result.root, "frames/idle/旧").exists())
    }

    @Test
    fun `manifest records kept frames and source frames`() {
        val source = makeDirPack(File(tmp, "pack"), listOf(Triple("长动画", "random", 241)))
        val result = FramePackImporter(filesDir).import(listOf(source), "shenshen")

        val text = File(result.root, AssetLayout.MANIFEST).readText(Charsets.UTF_8)
        val root = Json.parse(text)
        assertEquals("shenshen", root.stringField("id"))
        val clip = root.arrayField("clips").single()
        assertEquals(241.0, clip.doubleField("frames", 0.0), 0.001)
        assertEquals(241.0, clip.doubleField("source_frames", 0.0), 0.001)
        assertEquals("frames/random/长动画", clip.stringField("dir"))
        assertEquals(4, root.arrayField("body_box").size)
    }

    @Test
    fun `no staging directory survives any path`() {
        val ok = makeDirPack(File(tmp, "ok"), listOf(Triple("a", "idle", 8)))
        FramePackImporter(filesDir).import(listOf(ok), "good")
        assertFalse(
            "成功路径也不许留 .staging",
            File(filesDir, "characters/.staging/good").exists(),
        )
    }

    private fun assertNoLeftovers(id: String) {
        assertFalse("失败后不许留 staging", File(filesDir, "characters/.staging/$id").exists())
        assertFalse("失败后不许留目标目录", File(filesDir, "characters/$id").exists())
    }
}
