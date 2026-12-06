package com.bigfish.dshpet.skin

import com.bigfish.dshpet.SourceBox
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 真实 4.4 素材包的读取口径（用户 2026-11-07 给的一手结构）：
 *
 * - 帧名是 `f_0001.webp … f_0242.webp`，**数字不在开头**；
 * - `manifest.json` 用 `clips[]`（`name`/`category`/`dir`/`fps`/`key_every`）；
 * - 同一 `category` 可以有多段（真实包 click 有 5 段）。
 */
class SkinCatalogPackTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `numericPrefix finds the first digit run, not just the leading digits`() {
        // 旧实现 takeWhile{isDigit} 对 f_0242 返回 null → 全部排到最后 → 动作顺序全乱
        assertEquals(242, SkinCatalog.numericPrefix("f_0242.webp"))
        assertEquals(1, SkinCatalog.numericPrefix("f_0001.webp"))
        assertEquals(7, SkinCatalog.numericPrefix("0007.webp"))
        assertEquals(Int.MAX_VALUE, SkinCatalog.numericPrefix("cover.webp"))
    }

    @Test
    fun `manifest clips are read from their dir and sorted by frame number`() {
        val root = tmp.newFolder("shenshen")
        val clipDir = File(root, "frames/idle/待机呼吸休闲").apply { mkdirs() }
        listOf("f_0003.webp", "f_0001.webp", "f_0002.webp").forEach {
            File(clipDir, it).writeText("x")
        }
        writeManifest(
            root,
            """
            {"clips":[{"name":"待机呼吸休闲","category":"idle","dir":"frames/idle/待机呼吸休闲",
              "frames":3,"fps":24.0,"key_every":12}]}
            """.trimIndent(),
        )

        val actions = SkinCatalog.readManifestClips(root)
        assertNotNull(actions)
        // dsh152：动作按**目录**做键（唯一），分组只作标签。
        val idle = actions!!.getValue("frames/idle/待机呼吸休闲")
        assertEquals("idle", idle.group)
        assertEquals(24.0, idle.fps, 1e-9)
        assertEquals(12, idle.keyEvery)
        assertEquals(
            listOf("frames/idle/待机呼吸休闲/f_0001.webp", "frames/idle/待机呼吸休闲/f_0002.webp", "frames/idle/待机呼吸休闲/f_0003.webp"),
            idle.files,
        )
    }

    @Test
    fun `every clip in one category is registered`() {
        val root = tmp.newFolder("multi")
        for (name in listOf("点击回应-元气挥手", "点击回应-傲娇生气")) {
            val dir = File(root, "frames/click/$name").apply { mkdirs() }
            File(dir, "f_0001.webp").writeText("x")
        }
        writeManifest(
            root,
            """
            {"clips":[
              {"name":"点击回应-元气挥手","category":"click","dir":"frames/click/点击回应-元气挥手","fps":24.0},
              {"name":"点击回应-傲娇生气","category":"click","dir":"frames/click/点击回应-傲娇生气","fps":24.0}]}
            """.trimIndent(),
        )

        val actions = SkinCatalog.readManifestClips(root)!!
        // dsh152（用户 2026-11-18「剩下的动作素材没有装上去」）：同一分组的多段动作
        // 以前只留第一段，官方包里 90+ 段 random 动作因此全部消失。
        assertEquals("同组多段都要保留", 2, actions.size)
        assertEquals(
            listOf("点击回应-元气挥手", "点击回应-傲娇生气"),
            actions.values.map { it.name },
        )
        assertTrue(actions.values.all { it.group == "click" })
    }

    @Test
    fun `a missing dir is skipped instead of crashing`() {
        val root = tmp.newFolder("broken")
        writeManifest(
            root,
            """{"clips":[{"name":"x","category":"idle","dir":"frames/idle/x","fps":24.0}]}""",
        )
        assertNull(SkinCatalog.readManifestClips(root))
    }

    private fun writeManifest(root: File, json: String) {
        File(root, "manifest.json").writeText(json)
    }

    // ---- P4：外壳 = body_box ∪ head_box ∪ 最大动作盒 ----------------------

    @Test
    fun `union crop takes the smallest box that still contains both`() {
        val declared = SourceBox(212.0, 60.0, 428.0, 330.0)   // 真实包 body∪head 的外扩结果
        val action = SourceBox(180.0, 40.0, 470.0, 360.0)     // 挥手甩出身体的动作盒
        val crop = SkinCatalog.unionCropOf(declared, action, 640, 360)
        assertEquals(180.0, crop.left, 1e-9)
        assertEquals(40.0, crop.top, 1e-9)
        assertEquals(470.0, crop.right, 1e-9)
        assertEquals(360.0, crop.bottom, 1e-9)
    }

    @Test
    fun `union crop never shrinks below the declared body box`() {
        val declared = SourceBox(212.0, 60.0, 428.0, 330.0)
        val action = SourceBox(300.0, 100.0, 340.0, 200.0)    // 动作盒比身体小：不许把外壳缩回去
        val crop = SkinCatalog.unionCropOf(declared, action, 640, 360)
        assertEquals(212.0, crop.left, 1e-9)
        assertEquals(330.0, crop.bottom, 1e-9)
    }

    @Test
    fun `union crop falls back to an action box when the pack declares nothing`() {
        val crop = SkinCatalog.unionCropOf(null, SourceBox(10.0, 20.0, 110.0, 220.0), 640, 360)
        assertEquals(10.0, crop.left, 1e-9)
        assertEquals(220.0, crop.bottom, 1e-9)
    }

    @Test
    fun `union crop with nothing trustworthy is the whole canvas`() {
        // 声明无效 + alpha 不可信（整画布不透明）→ 整画布，绝不退化成 1x1
        val crop = SkinCatalog.unionCropOf(null, null, 640, 360)
        assertEquals(640.0, crop.width, 1e-9)
        assertEquals(360.0, crop.height, 1e-9)
    }

    @Test
    fun `union crop is clamped into the canvas`() {
        val crop = SkinCatalog.unionCropOf(SourceBox(-50.0, -20.0, 700.0, 400.0), null, 640, 360)
        assertEquals(0.0, crop.left, 1e-9)
        assertEquals(0.0, crop.top, 1e-9)
        assertEquals(640.0, crop.right, 1e-9)
        assertEquals(360.0, crop.bottom, 1e-9)
    }

    // ---- dsh108 Bug 3：每段动作画自己的框，不许共用整个外壳 ----------------

    @Test
    fun `a clip with no usable alpha falls back to the shell`() {
        val shell = SourceBox(0.0, 0.0, 640.0, 360.0)
        val crop = SkinCatalog.clipCropOf(null, null, 640, 360, shell)
        assertEquals("两条路都断了才用外壳", shell, crop)
    }

    @Test
    fun `a clip box never exceeds declared plus its own action box`() {
        val declared = SourceBox(212.0, 60.0, 428.0, 330.0)
        val action = SourceBox(180.0, 40.0, 470.0, 360.0)
        val shell = SourceBox(0.0, 0.0, 640.0, 360.0)
        val crop = SkinCatalog.clipCropOf(declared, action, 640, 360, shell)
        assertEquals("取这段动作与身体的并集，不能退回整个外壳", 180.0, crop.left, 1e-9)
        assertEquals(470.0, crop.right, 1e-9)
        assertTrue("必须严格小于外壳，否则触摸区根本不收缩",
            crop.width * crop.height < shell.width * shell.height)
    }

    @Test
    fun `a clip box stays at the declared body when alpha is unusable`() {
        val declared = SourceBox(212.0, 60.0, 428.0, 330.0)
        val shell = SourceBox(0.0, 0.0, 640.0, 360.0)
        val crop = SkinCatalog.clipCropOf(declared, null, 640, 360, shell)
        assertEquals("alpha 不可用时只剩声明 box", declared, crop)
    }

    @Test
    fun `frames index is written on first read and reused afterwards`() {
        val root = tmp.newFolder("sk")
        val clipDir = File(root, "frames/idle/a").apply { mkdirs() }
        listOf("f_0001.webp", "f_0002.webp").forEach { File(clipDir, it).writeText("x") }
        writeManifest(
            root,
            """{"clips":[{"name":"a","category":"idle","dir":"frames/idle/a","fps":24.0}]}""",
        )

        // 第一次：枚举 + 写索引
        val first = SkinCatalog.readManifestClips(root)!!.getValue("frames/idle/a")
        assertEquals(2, first.files.size)
        assertTrue("first read must persist the index", File(root, "frames_index.bin").isFile)

        // 第二次：索引命中（内容一致）
        val second = SkinCatalog.readManifestClips(root)!!.getValue("frames/idle/a")
        assertEquals(first.files, second.files)
    }

    @Test
    fun `a new frame in the same dir invalidates the index`() {
        val root = tmp.newFolder("sk2")
        val clipDir = File(root, "frames/idle/a").apply { mkdirs() }
        listOf("f_0001.webp", "f_0002.webp").forEach { File(clipDir, it).writeText("x") }
        writeManifest(
            root,
            """{"clips":[{"name":"a","category":"idle","dir":"frames/idle/a","fps":24.0}]}""",
        )
        assertEquals(2, SkinCatalog.readManifestClips(root)!!.getValue("frames/idle/a").files.size)

        // 增补卷合并 = 往同一个目录加帧。目录 mtime 一定会变。
        File(clipDir, "f_0003.webp").writeText("x")
        clipDir.setLastModified(clipDir.lastModified() + 2000L)

        val after = SkinCatalog.readManifestClips(root)!!.getValue("frames/idle/a")
        assertEquals(3, after.files.size)
        assertEquals("frames/idle/a/f_0003.webp", after.files.last())
    }

    @Test
    fun `the last frame disappearing also invalidates the index`() {
        val root = tmp.newFolder("sk3")
        val clipDir = File(root, "frames/idle/a").apply { mkdirs() }
        listOf("f_0001.webp", "f_0002.webp").forEach { File(clipDir, it).writeText("x") }
        writeManifest(
            root,
            """{"clips":[{"name":"a","category":"idle","dir":"frames/idle/a","fps":24.0}]}""",
        )
        assertEquals(2, SkinCatalog.readManifestClips(root)!!.getValue("frames/idle/a").files.size)

        // 目录 mtime 不动，但末帧被删了 —— 索引的第二个校验条件必须接住。
        File(clipDir, "f_0002.webp").delete()

        val after = SkinCatalog.readManifestClips(root)!!.getValue("frames/idle/a")
        assertEquals(1, after.files.size)
    }
}
