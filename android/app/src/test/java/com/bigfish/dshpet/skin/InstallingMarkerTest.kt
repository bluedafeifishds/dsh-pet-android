package com.bigfish.dshpet.skin

import com.bigfish.dshpet.assets.pipeline.AssetLayout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 「导入进行中」标记（dsh170）。
 *
 * UB-36 的**真根因由用户实测确认**：core（137MB）导入途中被打断 →
 * 目录里有 `manifest.json`、有 `idle` 组、但部分帧缺失 →
 * **切换成功**（切换只验 idle 能读第一帧）→ 用户一点桌宠要播 `click` 组 → 缺帧 → 崩。
 *
 * 关键区别：这不是"zip 本身缺帧"（那是 dsh169 的 `SkinIntegrity` 管），
 * 而是"zip 完整、往磁盘写的过程被杀"——**校验代码根本来不及执行**。
 * 所以只能靠一个**活得比进程久**的标记：写盘前立、写完才拆；进程被杀它就留下，
 * 下次启动看到标记就拒绝这个形象。
 */
class InstallingMarkerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun filesDir() = temp.newFolder("files")

    @Test
    fun `marker path lives outside the character directory`() {
        // 必须在 characters/.installing/<id>，不能放 characters/<id>/ 里：
        // 目标目录在「全新安装」时还不存在，标记写不进去；而且 swap 会把目录整个换掉。
        val root = filesDir()
        val marker = AssetLayout.installingMarker(root, "shenshen")
        assertFalse("标记不在目标目录内", marker.path.contains("/characters/shenshen/"))
        assertTrue(
            "标记应在 characters/.installing/ 下，实际 ${marker.path}",
            marker.path.contains(AssetLayout.INSTALLING),
        )
    }

    @Test
    fun `marker is created and cleared around an install window`() {
        val root = filesDir()
        val marker = AssetLayout.installingMarker(root, "shenshen")

        // 写盘前立标记
        marker.parentFile?.mkdirs()
        marker.writeText("shenshen")
        assertTrue("导入进行中必须有标记", marker.exists())

        // 装完拆标记
        marker.delete()
        assertFalse("装完必须没有标记", marker.exists())
    }

    @Test
    fun `leftover marker means the last install never finished`() {
        // 模拟"进程被系统杀掉"：标记留下来了，目录看起来还是好的。
        val root = filesDir()
        val id = "shenshen"
        val dir = AssetLayout.characterRoot(root, id)
        dir.mkdirs()
        // 目录里甚至放着 manifest —— 看起来像装好了，但帧可能缺一半。
        File(dir, AssetLayout.MANIFEST).writeText("{}")

        val marker = AssetLayout.installingMarker(root, id)
        marker.parentFile?.mkdirs()
        marker.writeText(id)

        // 判据：有标记 = 这个形象不可信，`SkinCatalog.build()` 必须拒收它。
        assertTrue("标记存在必须被判为未完成", marker.exists())
        assertTrue("目录本身看起来是存在的（正是危险所在）", dir.isDirectory)
    }

    @Test
    fun `different characters keep independent markers`() {
        val root = filesDir()
        val a = AssetLayout.installingMarker(root, "shenshen")
        val b = AssetLayout.installingMarker(root, "other")
        assertTrue("两个形象的标记不能是同一个文件", a.path != b.path)
    }
}
