package com.bigfish.dshpet.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 音频覆盖自检（P3.1 清债指令第 1 条，用户原话）：
 * 「请写脚本比对文本与 assets 里的音频。有文字无音频则静默显示文字；
 *   有音频无文字则直接丢弃，确保音画 100% 匹配，绝不瞎配。」
 *
 * 这条测试就是那个「脚本」，只不过它跑在单测里、每次构建都跑，
 * 而不是靠我某次手工核对。三个断言覆盖三种不一致：
 *
 * 1. **有音频无文字** → 文件必须被移除或补上文本（测试直接红）。
 * 2. **有文字无音频** → 允许，但必须能静默降级（resolver 返回 null 而不是抛）。
 * 3. **路径表与实际文件** → 必须逐一对应，否则播放时全是 `miss`。
 *
 * 单测的工作目录是 `app/`，所以可以直接读 `src/main/assets`。
 */
class VoiceCoverageTest {

    private val assetsRoot = File("src/main/assets/voice")

    private fun bundledFiles(): List<String> {
        if (!assetsRoot.isDirectory) return emptyList()
        return assetsRoot.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() == "ogg" }
            .map { it.nameWithoutExtension }
            .sorted()
            .toList()
    }

    @Test
    fun `assets directory is present`() {
        assertTrue("assets/voice 缺失，测试目录=${File(".").absolutePath}", assetsRoot.isDirectory)
    }

    @Test
    fun `every bundled ogg has a text entry`() {
        val keys = VoiceLines.LINES.keys
        val orphans = bundledFiles().filter { it !in keys }
        assertEquals(
            "有音频却没有台词的文件必须删除，否则就是「有声音没字幕」",
            emptyList<String>(),
            orphans,
        )
    }

    @Test
    fun `every text entry has a bundled ogg`() {
        val files = bundledFiles().toSet()
        val silent = VoiceLines.LINES.keys.filter { it !in files }
        // 有文字没音频是**允许**的（会静默只出字），但当前这批素材是完整的，
        // 所以这里钉死为 0——将来真删了某个音频，这条会提醒同步改预期。
        assertEquals("有台词却没有录音：${silent}", emptyList<String>(), silent)
    }

    @Test
    fun `path table matches files on disk`() {
        for ((key, path) in VoiceLines.PATHS) {
            val file = File(assetsRoot, path)
            assertTrue("$key -> $path 不存在", file.isFile)
            assertTrue("$path 是空文件", file.length() > 0L)
        }
    }

    @Test
    fun `coverage count is consistent`() {
        val files = bundledFiles()
        assertEquals("音频数应等于台词数", VoiceLines.LINES.size, files.size)
        assertEquals("音频数应等于路径数", VoiceLines.PATHS.size, files.size)
        // 2026-12-06：**不再写死条数**。每加一条素材就改一次测试 = 等着漏（quick-raven 判据）。
        // 覆盖关系已由上面两条等式钉住；这里只保底"至少有内置语音"，防目录被整体删空。
        assertTrue("内置语音素材不该少于 49 条（原有语料）", files.size >= 49)
    }

    @Test
    fun `group members all exist as files`() {
        val files = bundledFiles().toSet()
        for ((group, keys) in VoiceLines.GROUPS) {
            for (key in keys) {
                assertTrue("$group 组的 $key 没有对应文件", key in files)
            }
        }
    }
}