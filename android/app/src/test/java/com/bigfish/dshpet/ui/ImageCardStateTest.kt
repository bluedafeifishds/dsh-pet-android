package com.bigfish.dshpet.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图片事件卡片的**三态显示**（`dsh279`）。
 *
 * 判据只有一条：**卡片说「还没选文件夹」时如果实际有图，那句话就是错话**。
 *
 * | 状态 | 显示 |
 * |---|---|
 * | 有 folderUri | 已选目录 + N 张（原样不动） |
 * | 无 folderUri 但有 local | **只报张数**（`image_local_count`），不写「还没选文件夹」/「将使用全局图片库」 |
 * | 两样都空 | 「还没选文件夹」+「将使用全局图片库」 |
 *
 * ⚠️ 源码结构断言，不是运行时行为测试；真机表现要装机验。
 */
class ImageCardStateTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun aCardWithPrivateCopiesButNoFolderReportsTheCountInsteadOfMissingFolder() {
        val section = code(source("ui/ImageEventSection.kt"))
        assertTrue(
            "必须识别「无目录但有私有副本」这个状态",
            section.contains("val localOnly = own == null && config.local.isNotEmpty()"),
        )
        val status = section.substringAfter("text = when {").substringBefore("},")
        val countAt = status.indexOf("R.string.image_local_count")
        val missingAt = status.indexOf("R.string.image_not_picked")
        val globalAt = status.indexOf("R.string.image_uses_global")
        assertTrue("localOnly 要显示张数", countAt >= 0)
        assertTrue("张数分支必须在「还没选文件夹」之前", missingAt < 0 || countAt < missingAt)
        assertTrue("张数分支必须在「将使用全局图片库」之前", globalAt < 0 || countAt < globalAt)

        assertTrue(
            "有私有副本时不许再说「开关已打开但还没选文件夹」",
            section.contains("if (config.enabled && own == null && !localOnly && !fromGlobal)"),
        )
        assertFalse(
            "「选完文件夹会自动统计」在有私有副本时也不该出现",
            section.contains("Text(\n            text = stringResource(R.string.image_pending_hint)"),
        )
    }

    @Test
    fun theCountTextDoesNotExplainWhereTheImagesCameFrom() {
        // 用户不关心来源，他只知道"我这栏有图"。文案只用既有的 image_local_count。
        val zh = File(
            listOf("src/main/res/values/strings.xml", "app/src/main/res/values/strings.xml")
                .first { File(it).isFile },
        ).readText(Charsets.UTF_8)
        val line = zh.lines().first { it.contains("name=\"image_local_count\"") }
        listOf("复制", "沿用", "来源", "其它形象").forEach { bad ->
            assertFalse("张数文案不许解释来源：$bad", line.contains(bad))
        }
    }

    @Test
    fun theCountIsRenderedExactlyOnceForTheLocalOnlyState() {
        // dsh259 有旧的一行、dsh279 又并进状态行 ⇒ 条件等价，必须只剩一处渲染，
        // 否则真机上同一张卡会出现两行"已存进 App 3 张"（实测过）。
        val section = code(source("ui/ImageEventSection.kt"))
        val renders = Regex("R\\.string\\.image_local_count").findAll(section).count()
        assertEquals(
            "image_local_count 只许三处渲染：① 全局库统计 ② 事件卡统计块（有目录） ③ 状态行 localOnly 分支；" +
                "事件卡这一态绝不能再多一处（dsh279 实测出现过两行重复）",
            3,
            renders,
        )
    }
}
