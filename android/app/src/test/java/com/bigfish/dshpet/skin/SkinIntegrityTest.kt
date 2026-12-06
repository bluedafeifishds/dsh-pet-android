package com.bigfish.dshpet.skin

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 导入后自检（dsh169）。
 *
 * 守住的是 UB-36 那一类事故的形状：**包里声明的动作与实际帧数对不上**。
 * 这种包装的时候不报错，用户切过去点一下才崩，而崩溃点离"导入"隔了好几层，
 * 表现出来就是"点桌宠秒崩，查不到原因"。
 */
class SkinIntegrityTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun clip(dir: String, frames: Int) = ClipDecl(
        name = dir.substringAfterLast('/'),
        category = "random",
        dir = dir,
        fps = 24.0,
        keyEvery = 12,
        frames = frames,
    )

    private fun writeFrames(root: File, dir: String, count: Int) {
        val d = File(root, dir)
        d.mkdirs()
        repeat(count) { i -> File(d, "f_%04d.webp".format(i + 1)).writeBytes(byteArrayOf(0)) }
    }

    @Test
    fun `declared 241 frames but only 10 on disk is rejected`() {
        val root = temp.newFolder("skin")
        writeFrames(root, "anim/random/骑木马", 10)
        val problem = SkinIntegrity.firstProblem(root, listOf(clip("anim/random/骑木马", 241)))
        assertNotNull("声明 241 帧实际 10 帧必须被拒", problem)
        assertTrue("文案要说清差多少：$problem", problem!!.contains("241") && problem.contains("10"))
    }

    @Test
    fun `exactly declared frames passes`() {
        val root = temp.newFolder("skin")
        writeFrames(root, "anim/random/骑木马", 241)
        assertNull(SkinIntegrity.firstProblem(root, listOf(clip("anim/random/骑木马", 241))))
    }

    @Test
    fun `extra frames are not an error`() {
        // 有些包会多带预览图/关键帧，多不算缺。
        val root = temp.newFolder("skin")
        writeFrames(root, "anim/random/骑木马", 245)
        assertNull(SkinIntegrity.firstProblem(root, listOf(clip("anim/random/骑木马", 241))))
    }

    @Test
    fun `missing directory is rejected`() {
        val root = temp.newFolder("skin")
        val problem = SkinIntegrity.firstProblem(root, listOf(clip("anim/random/不存在", 241)))
        assertNotNull("目录不存在必须被拒", problem)
        assertTrue("文案要指出目录：$problem", problem!!.contains("不存在"))
    }

    @Test
    fun `empty directory is rejected`() {
        val root = temp.newFolder("skin")
        File(root, "anim/random/空气").mkdirs()
        assertNotNull(SkinIntegrity.firstProblem(root, listOf(clip("anim/random/空气", 0))))
    }

    @Test
    fun `undeclared frame count only requires non-empty`() {
        // 老包没有 frames 字段（0）：只要求目录非空，不做数量比对，不能误杀。
        val root = temp.newFolder("skin")
        writeFrames(root, "anim/idle/待机", 3)
        assertNull(SkinIntegrity.firstProblem(root, listOf(clip("anim/idle/待机", 0))))
    }

    @Test
    fun `zip entry check catches the same defect before anything is written`() {
        // mergeAddon 走这条：先验完再拷，失败时磁盘零改动。
        val names = (1..10).map { "anim/random/骑木马/f_%04d.webp".format(it) }
        val problem = SkinIntegrity.firstProblemInZip(names, listOf(clip("anim/random/骑木马", 241)))
        assertNotNull("zip 里只有 10 帧、声明 241 帧必须被拒", problem)
        assertTrue("文案要说清差多少：$problem", problem!!.contains("241") && problem.contains("10"))
    }

    @Test
    fun `zip entry check passes when the volume really carries its frames`() {
        val names = (1..241).map { "anim/random/骑木马/f_%04d.webp".format(it) } +
            listOf("manifest.json", "part.json")
        assertNull(SkinIntegrity.firstProblemInZip(names, listOf(clip("anim/random/骑木马", 241))))
    }

    @Test
    fun `the real extra6 volume passes its own check`() {
        // 用工作区里那个真实卷的声明值演一遍：2 个 clip、各 241 帧、484 个 webp。
        // 这条是"自检不会误杀官方卷"的活证据（extra6 是 31.97MB 那个卷）。
        val names = (1..241).map { "anim/random/骑木马/f_%04d.webp".format(it) } +
            (1..241).map { "anim/random/鲸鱼吐泡泡特效/f_%04d.webp".format(it) } +
            listOf("manifest.json", "part.json")
        val clips = listOf(clip("anim/random/骑木马", 241), clip("anim/random/鲸鱼吐泡泡特效", 241))
        assertNull(SkinIntegrity.firstProblemInZip(names, clips))
    }
}
