package com.bigfish.dshpet.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动作选择器的接线契约（dsh251）：
 *
 * 1. 勾选**不许再静默截断**（旧代码 `next.take(MAX_CLIPS)` 把第 25 个直接吃掉）；
 * 2. 分类头的「全选」**不能**落在展开/折叠的点击区域里（否则点全选就把分类折起来）；
 * 3. 平时**不显示**上限 200（用户不需要知道一个他碰不到的数），只在被拒绝时说出来；
 * 4. 文案中英键集合一致。
 */
class ActionPickerWiringTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    private fun res(relative: String): String {
        val file = File("src/main/res/$relative")
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    private fun keys(xml: String): Set<String> =
        Regex("""<string name="([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toSet()

    @Test
    fun togglingGoesThroughThePureSelectionLogicInsteadOfTruncating() {
        val ui = code(source("ui/ActionSection.kt"))
        assertTrue("勾选必须走 ActionSelection.toggle", ui.contains("ActionSelection.toggle("))
        assertTrue("全选必须走 ActionSelection.selectGroup", ui.contains("ActionSelection.selectGroup("))
        assertTrue("全不选必须走 ActionSelection.clearGroup", ui.contains("ActionSelection.clearGroup("))
        assertFalse(
            "旧实现「take(MAX_CLIPS) 静默丢弃」必须消失",
            ui.contains("take(ActionConfig.MAX_CLIPS)"),
        )
        assertTrue("被拒绝时要记下原因", ui.contains("PickerNotice("))
    }

    @Test
    fun theGroupButtonSitsOutsideTheFoldClickable() {
        val ui = code(source("ui/ActionSection.kt"))
        // 折叠手势只绑左边（标题+计数）那一半；「全选」是兄弟节点。
        assertTrue(
            "折叠点击必须只包住标题那一侧",
            ui.contains(".clickable {") && ui.contains("folded[groupName] = !open"),
        )
        val foldAt = ui.indexOf("folded[groupName] = !open")
        val buttonAt = ui.indexOf("if (allPicked) onClearGroup(groupIds) else onSelectAll(groupIds)")
        assertTrue("全选按钮必须存在", buttonAt > 0)
        assertTrue("按钮要在折叠手势所属的 Row 之后（不是它的子节点）", buttonAt > foldAt)
        // 折叠那一行的 modifier 里不许出现按钮
        val foldRow = ui.substring(ui.lastIndexOf("Row(", foldAt), foldAt)
        assertFalse("折叠行里不许塞按钮", foldRow.contains("TextButton"))
        assertTrue("按钮要能区分全选/全不选", ui.contains("R.string.action_pick_group_none"))
        assertTrue("按钮要能区分全选/全不选", ui.contains("R.string.action_pick_group_all"))
    }

    @Test
    fun theCapIsOnlyMentionedWhenTheUserActuallyHitsIt() {
        val zh = res("values/strings_action.xml")
        val count = Regex("""<string name="action_pick_selected_count">([^<]*)""")
            .find(zh)?.groupValues?.get(1).orEmpty()
        assertTrue("平时显示已选几个", count.contains("%1\$d"))
        assertFalse("平时**不许**显示上限（不许出现 / 200）", count.contains("%2\$d"))
        assertFalse("平时不许出现斜杠式总数", count.contains("/"))
        assertTrue("只有撞上限的文案才带上限", zh.contains("action_pick_at_limit"))
        // 拒绝文案要带两个数字（还缺几个 / 还剩几个位置）
        val exceeds = Regex("""<string name="action_pick_group_exceeds">([^<]*)""")
            .find(zh)?.groupValues?.get(1).orEmpty()
        assertTrue(exceeds.contains("%1\$d") && exceeds.contains("%2\$d"))
    }

    @Test
    fun foldingAGroupAlsoClearsTheStaleNotice() {
        val ui = code(source("ui/ActionSection.kt"))
        assertTrue("折叠回调要能清提示", ui.contains("onFoldToggled = { notice = null }"))
        val fold = ui.substringAfter(".clickable {").substringBefore("}.padding")
        assertTrue("展开/折叠时必须清掉上一个分类留下的提示", fold.contains("onFoldToggled()"))
    }

    @Test
    fun anEmptyGroupRendersNoButton() {
        val ui = code(source("ui/ActionSection.kt"))
        assertTrue("空分类不许渲染全选按钮（点了没反应最容易被反复点）",
            ui.contains("if (items.isNotEmpty())"))
    }

    @Test
    fun bothTabsShareOnePickerSoFeedingGetsSelectAllToo() {
        // 动作 / 喂食是两个 Tab，但只有一个 ActionSection 组件、一个 ActionPicker。
        val section = code(source("ui/ActionSection.kt"))
        assertEquals(
            "ActionPicker 只许有一个实现（两份必然漂移）",
            1,
            Regex("""private fun ActionPicker\(""").findAll(section).count(),
        )
        val pool = code(source("ui/page/PoolPage.kt"))
        assertTrue(
            "两个 Tab 都走同一个组件，靠 purpose 分岔",
            pool.contains("ActionSection(") && pool.contains("ActionPurpose.FEEDING"),
        )
        assertTrue("同一个组件即自动带上全选，不需要第二份", section.contains("ActionSelection.selectGroup("))
    }

    @Test
    fun theNewStringsHaveMatchingEnglishKeys() {
        val zh = keys(res("values/strings_action.xml"))
        val en = keys(res("values-en/strings_action.xml"))
        assertEquals("中英键集合必须一致", zh, en)
        assertEquals(5, zh.size)
    }
}
