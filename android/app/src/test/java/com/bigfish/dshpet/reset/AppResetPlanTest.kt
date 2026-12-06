package com.bigfish.dshpet.reset

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 清单本身（纯文件操作）：删哪些、界面上列哪些、哪些"不认识"。
 *
 * 红的方式：以后新增一类落盘目录却没加进 [ResetPlan.targets]，或者 rows 的合计
 * 与实际会释放的字节对不上（拆 `characters/shenshen` 时最容易算错）。
 */
class AppResetPlanTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(path: String, bytes: Int = 8): File {
        val f = File(tmp.root, path)
        f.parentFile?.mkdirs()
        f.writeBytes(ByteArray(bytes))
        return f
    }

    @Test
    fun targetsOnlyIncludeWhatExists() {
        file("settings/pet.json")
        file("characters/abc/frame.webp")
        file("characters/shenshen/manifest.json")
        file("config/__builtin__/PhrasePool.json")
        file("plugins/libs/p1/classes.dex")
        file("actions.json")
        File(tmp.root, "mystery").mkdirs()

        val keys = ResetPlan.targets(tmp.root).map { it.key }

        assertTrue("settings 要在", keys.contains("settings"))
        assertTrue("characters 要在", keys.contains("characters"))
        assertTrue("config 要在", keys.contains("config"))
        assertTrue("plugins 要在", keys.contains("plugins"))
        assertTrue("根上的遗留 actions.json 要在", keys.contains("actions.json"))
        assertFalse("不存在的目录不许进清单（否则 journal 会记一条假失败）", keys.contains("images"))
        assertFalse("不存在的目录不许进清单", keys.contains("dress"))
    }

    @Test
    fun rowsSplitTheOfficialActionPackFromImportedSkins() {
        file("characters/abc/frame.webp", 100)
        file("characters/def/frame.webp", 200)
        file("characters/shenshen/pack.bin", 1000)
        file("characters/registry.json", 40)

        val rows = ResetPlan.rows(tmp.root)
        val skins = rows.first { it.key == "characters" }
        val pack = rows.first { it.key == "action_pack" }

        assertEquals("第三方形象数 = 目录数（shenshen 不算形象）", 2, skins.count)
        assertEquals("形象行体积 = 总 − 动作包（含登记簿等零碎）", 340, skins.bytes)
        assertEquals("动作素材包单独一行", 1, pack.count)
        assertEquals(1000, pack.bytes)
        // 两行加起来必须等于 characters 整目录的体积，否则"合计"与实际释放量对不上。
        assertEquals(ResetPlan.bytesOf(File(tmp.root, "characters")), skins.bytes + pack.bytes)
    }

    @Test
    fun unknownTopLevelIsReportedButNeverTargeted() {
        file("settings/pet.json")
        file("future_thing/data.bin")
        file(ResetPlan.JOURNAL)

        assertEquals(listOf("future_thing"), ResetPlan.unknownTopLevel(tmp.root))
        assertFalse(
            "不认识的数据只报告、不删",
            ResetPlan.targets(tmp.root).any { it.file.name == "future_thing" },
        )
    }

    @Test
    fun bytesOfCountsNestedFiles() {
        file("images/click/a.webp", 10)
        file("images/idle/b.webp", 20)
        file("images/readme.txt", 5)
        assertEquals(35L, ResetPlan.bytesOf(File(tmp.root, "images")))
        assertEquals(0L, ResetPlan.bytesOf(File(tmp.root, "nope")))
    }

    /**
     * 真机 `files/` 里本来就有 4 项不是业务数据（profileInstaller 的标记 + 2026-11 调试残留）。
     * 它们若被报成「未识别」，用户重置完会看到「4 项没删掉」——功能对、界面撒谎。
     */
    @Test
    fun ignoredNoiseIsNeverReportedAsUnknown() {
        file("settings/pet.json")
        file("profileInstalled", 24)
        file("profileinstaller_profileWrittenFor_lastUpdateTime.dat", 8)
        // 同一库升级会换文件名 ⇒ 前缀整族都要吞掉，不能只认这几个字面量。
        file("profileinstaller_some_future_name.dat", 8)
        file("pad.txt", 8)
        File(tmp.root, "tts_off").mkdirs()

        assertTrue(
            "AndroidX/调试残留不归重置管，确认页不许报「未识别」",
            ResetPlan.unknownTopLevel(tmp.root).isEmpty(),
        )
        assertFalse(
            "忽略 ≠ 删除：来源不明的文件这一批只过滤、不删",
            ResetPlan.targets(tmp.root).any { it.file.name == "pad.txt" },
        )
    }

    /** 忽略清单不能把"真未知"一起吞掉（否则以后新增存储的漏删就再也看不见了）。 */
    @Test
    fun ignoredListDoesNotSwallowRealUnknownData() {
        file("profileInstalled", 24)
        file("pad.txt", 8)
        file("mystery/data.bin")

        assertEquals(listOf("mystery"), ResetPlan.unknownTopLevel(tmp.root))
    }

    @Test
    fun ignoredAndWhitelistNeverOverlap() {
        val overlap = ResetPlan.IGNORED_TOP_LEVEL.intersect(ResetPlan.KNOWN_TOP_LEVEL.toSet())
        assertTrue("同一个名字不能既删又忽略：$overlap", overlap.isEmpty())
    }

    /**
     * dsh339（2026-12-04 验收折中项）：**0 字节且计数为 0 的行不许出现在确认页**。
     *
     * 现场：`tts_models/` 目录存在、里面空 ⇒ 清单上多一行「音色包 0 B」，删了释放 0 字节。
     * 判据是"体积与计数都为 0"：0 字节但确实有 N 个文件的行仍要列（那是真东西）。
     */
    @Test
    fun emptyDirectoriesAreNotListedAsZeroByteRows() {
        file("settings/pet.json", 20)
        // 存在但完全空的目录：tts_models（用户报的那个）、builtin_voice、audio
        File(tmp.root, "tts_models").mkdirs()
        File(tmp.root, "builtin_voice").mkdirs()
        File(tmp.root, "audio").mkdirs()

        val rows = ResetPlan.rows(tmp.root)

        assertTrue(
            "空目录不许占一行（0 B 行让用户以为有东西可清）：${rows.map { it.key }}",
            rows.none { it.key == "tts_models" || it.key == "builtin_voice" || it.key == "audio" },
        )
        assertTrue("有内容的行照旧在", rows.any { it.key == "settings" })

        // 0 字节文件 + 计数 > 0：仍然列出（"存在但很小"不等于"没有"）。
        file("custom_voices/empty.voice", 0)
        val withZeroByteFile = ResetPlan.rows(tmp.root).firstOrNull { it.key == "custom_voices" }
        assertTrue("0 字节但确实有 1 个文件的行要列出", withZeroByteFile != null)
        assertEquals(1, withZeroByteFile!!.count)
        assertEquals(0L, withZeroByteFile.bytes)

        // 放一个真文件进去，行就在（并且体积对）。
        file("tts_models/fish/model.onnx", 64)
        val models = ResetPlan.rows(tmp.root).firstOrNull { it.key == "tts_models" }
        assertTrue("有内容的音色包要列", models != null)
        assertEquals(64L, models!!.bytes)
    }
}
