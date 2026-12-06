package com.bigfish.dshpet.ui.nav

import com.bigfish.dshpet.ui.Page
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh245：资源 Tab 的**三条形象路由**（内置 / 已导入 / 导入）的接线契约。
 *
 * 为什么是静态扫描：这条改动的交付点全在"路由怎么挂、外壳套了几层"，
 * 真机点一遍只能证明当下对，改天有人把三页又合并回一个 `Page.AVATAR` 也照样能跑。
 */
class ResourceRouteWiringTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录=${File(".").absolutePath}）")
        return file.readText()
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    /**
     * `Page.tab` 分派写错**编译不报**：`Page.entries.filter { it.tab == tab }` 会把它
     * 自动挂到错误的 Tab 路由表里，只有用户点进去才发现"形象页跑到别的 Tab 了"。
     */
    @Test
    fun theThreeSkinPagesAreRealRoutesUnderTheResourceTab() {
        listOf(
            Page.BUILTIN_SKINS to "tab/resource/builtin_skins",
            Page.IMPORTED_SKINS to "tab/resource/imported_skins",
            Page.SKIN_IMPORT to "tab/resource/skin_import",
        ).forEach { (page, route) ->
            assertEquals("$page 必须归资源 Tab", Tab.RESOURCE, page.tab)
            assertEquals("$page 的路由", route, routeOf(page))
            assertEquals("$page 的路由必须能反查出资源 Tab", Tab.RESOURCE, tabOfRoute(routeOf(page)))
        }
    }

    @Test
    fun theTabNoLongerKeepsBooleanSubScreens() {
        val tab = code(source("ui/tab/ResourceTab.kt"))

        // 状态 + BackHandler 与 NavHost 的返回栈会各退一次（按一下返回没反应、两下退两层）。
        assertFalse("不许再用 rememberSaveable 状态", tab.contains("rememberSaveable"))
        assertFalse("BackHandler 不许回来", tab.contains("BackHandler"))

        // 三页各自带外壳 ⇒ Tab 层直接渲染，不许再包一层 SubScreen。
        assertFalse("内置页不许被套 SubScreen", tab.contains("Page.BUILTIN_SKINS -> SubScreen("))
        assertFalse("已导入页不许被套 SubScreen", tab.contains("Page.IMPORTED_SKINS -> SubScreen("))
        assertFalse("导入页不许被套 SubScreen", tab.contains("Page.SKIN_IMPORT -> SubScreen("))
    }

    /** 三页的外壳形态各不相同：内置/导入是 `SubScreen`，已导入是 `SubScreenList`。 */
    @Test
    fun eachPageUsesTheRightShell() {
        val builtin = code(source("ui/skins/BuiltinSkinsScreen.kt"))
        assertEquals("内置页必须且只能用一次 SubScreen", 1, Regex("""\bSubScreen\(""").findAll(builtin).count())
        assertFalse("内置页不许用列表外壳", builtin.contains("SubScreenList("))

        val importPage = code(source("ui/skins/SkinImportScreen.kt"))
        assertEquals("导入页必须且只能用一次 SubScreen", 1, Regex("""\bSubScreen\(""").findAll(importPage).count())
        assertFalse("导入页不许用列表外壳", importPage.contains("SubScreenList("))

        val imported = code(source("ui/skins/ImportedSkinsScreen.kt"))
        assertEquals("已导入页必须且只能用一次 SubScreenList", 1, Regex("""\bSubScreenList\(""").findAll(imported).count())
        assertFalse("已导入页不许再套 SubScreen（双顶栏）", Regex("""\bSubScreen\(""").containsMatchIn(imported))
        assertTrue("列表必须是 LazyColumn 外壳（条目无上限）", imported.contains("items(rows.drop(1)"))
    }
}
