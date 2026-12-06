package com.bigfish.dshpet.ui.nav

import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.isWired
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第 0 期导航表的钉子（JVM 单测，不依赖设备）。
 *
 * 为什么要测这些"看起来像常量"的东西：
 * 1. **图标单一来源**：以前底部 Tab 与页面入口各写一遍 `Icons.Outlined.X`，
 *    `Tune` 还被 GLASS 与 PHYSICS 各写了一遍 ⇒ 首页出现过两行完全相同的图标。
 *    把图标挪到 `Page.icon` 之后，唯一能防止它再漂回去的就是这条断言。
 * 2. **路由唯一**：Tab 根页（互动池 / 插件）不再生成第二条路由，但一旦有人给
 *    `Tab.rootPage` 填错，就会出现"同一页两条路由"，跨 Tab 跳转会压出两份页面，
 *    而且**不会编译报错**。
 * 3. **路由可反查**：底部栏高亮靠 `tabOfRoute(route)`，它一旦与 `routeOf(page)` 不互逆，
 *    高亮就会落在错的 Tab 上——这种 bug 只有真机才看得出来。
 */
class TabRoutingTest {

    @Test
    fun tabIconMatchesItsRepresentativePageEntry() {
        for (tab in Tab.entries) {
            val page = tab.representative ?: continue
            // 比 `name`（"Outlined.Tune" 这类唯一标识）而不是比对象：
            // material 图标是缓存过的 val，但单测不该依赖"恰好是同一个实例"。
            assertEquals(
                "$tab 的 Tab 图标必须与 $page 的页面入口图标一致（全应用单一来源）",
                page.icon.name,
                tab.icon.name,
            )
        }
    }

    /**
     * **会被显示的**页面图标必须互不相同（dsh243 收窄判据，dsh244 补第三组与边界说明）。
     *
     * 原判据是"全部页面图标唯一"。问题：有些页面**没有入口行**（`PLUGIN_GRANTS`、`THIRD_PARTY`），
     * 它们的 `icon` **哪儿都不显示**（Tab 图标取 `Tab.representative`，入口行读的是被指向页面的
     * `Page.icon`）⇒ 逼它唯一的结果只能是"为了满足断言加一个永不显示的图标"，即**死代码**。
     *
     * ⇒ 判据改成"**实际被读到的**图标才要求唯一"。三组来源：
     * 1. `ui/` 下任何 kt 里出现 `Page.名字.icon`（入口行、卡片按钮都这么读）；
     * 2. 5 个 Tab 的 `representative`（底部栏图标就是它的）；
     * 3. `Page.isWired` 为 true 的页面（"声明自己已经有入口"的页面）。
     *
     * 前两组（真会显示）之间必须唯一；第 3 组里**没有被显式引用**的那些，只在**组内**互相唯一。
     * 为什么分开：`Page.THIRD_PARTY` 这类页面图标不显示、且刻意复用 `Page.AVATAR` 的，
     * 塞进同一组就会逼人再造一个死图标 —— 那正是这次要消灭的东西。
     *
     * ## ⚠️ 判据的边界（宁可写清，也不要让它看起来全覆盖）
     * 它只覆盖"**显式**以 `Page.X.icon` 取图标"的页面。若将来有人给某页做入口行却从**别处**
     * 取图标（直接写 `Icons.Outlined.Foo`，或借用 `Page.Y.icon`），这里的"图标撞车"查不出来 ——
     * 那种情况要在 `EntryRow` 调用处查重（同一份列表里不许两次用同一个 icon），不在本用例范围内。
     *
     * 注：Kotlin 的块注释**可以嵌套**，所以 KDoc 正文里不要写出"斜杠+双星"那三个字符
     *（会开一个永不闭合的注释，症状是编译报 Unclosed comment）。
     *
     * ⚠️ **不要**为了让这条变绿去删测试：那会让"真加一个入口行时图标撞车"没人发现。
     */
    @Test
    fun everyDisplayedPageIconIsDistinct() {
        val uiSources = moduleUiSources()
        val representatives = Tab.entries.mapNotNull { it.representative }.toSet()
        val displayed = Page.entries.filter { page ->
            page in representatives || uiSources.any { it.contains("Page.${page.name}.icon") }
        }
        assertTrue("至少要能识别出几个会显示的图标（判据自身别写空了）：$displayed", displayed.size >= 5)
        val displayedDups = displayed.groupBy { it.icon.name }.filterValues { it.size > 1 }
        assertEquals(
            "会被显示的页面图标不得重复（用户会以为两个入口是同一功能）：$displayedDups",
            emptyMap<String, List<Page>>(),
            displayedDups,
        )

        // 第三组：声明 isWired（有入口）但图标没被显式引用 ⇒ 只在组内互查，避免逼出死图标。
        val declaredOnly = Page.entries.filter { it.isWired && it !in displayed }
        val declaredDups = declaredOnly.groupBy { it.icon.name }.filterValues { it.size > 1 }
        assertEquals(
            "isWired 页面之间图标也不得重复（同一入口图标出现在两页）：$declaredDups",
            emptyMap<String, List<Page>>(),
            declaredDups,
        )
    }

    /** 把 `ui/` 下所有 kotlin 源码拼起来，供"这个页面的 icon 有没有被读"判定。 */
    private fun moduleUiSources(): List<String> {
        val root = listOf(File("src/main/java/com/bigfish/dshpet/ui"), File("app/src/main/java/com/bigfish/dshpet/ui"))
            .map { it.absoluteFile }
            .firstOrNull { it.isDirectory }
            ?: error("找不到 ui 源码目录，当前=${File(".").absolutePath}")
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.readText(Charsets.UTF_8) }
            .toList()
    }

    @Test
    fun onlyTabsWithoutAPageRootMayLeaveRepresentativeNull() {
        // 0.b 收尾：「资源管理」页删除后，资源 Tab 的 `representative` 变成 null。
        // 但只有"根屏不是某个 Page"的 Tab 才允许 null（基础和资源都是 Tab 内的入口列表）。
        // 没有这条，"以后谁都能填 null 绕过上面那条图标一致性检查" —— 换方向不放宽。
        val nullTabs = Tab.entries.filter { it.representative == null }
        assertEquals(
            "只有根屏不是 Page 的 Tab 才允许 representative == null：${nullTabs.map { it.name }}",
            listOf(Tab.BASIC, Tab.RESOURCE),
            nullTabs,
        )
    }

    @Test
    fun routesAreUniquePerPage() {
        val routes = Page.entries.map { routeOf(it) }
        assertEquals("同一串路由出现两次 = Tab 根页与某个 Page 撞了：$routes", routes.distinct().size, routes.size)
    }

    @Test
    fun tabRootPageUsesTabRootRoute() {
        for (tab in Tab.entries) {
            val root = tab.rootPage ?: continue
            assertEquals("$tab 的根页必须是 $root", tab, root.tab)
            assertEquals("$root 是 Tab 根页，不该有自己的子路由", tab.rootRoute, routeOf(root))
        }
    }

    @Test
    fun tabOfRouteRoundTripsEveryPage() {
        for (page in Page.entries) {
            assertEquals("$page 的路由 ${routeOf(page)} 反查不到它自己的 Tab", page.tab, tabOfRoute(routeOf(page)))
        }
    }

    @Test
    fun everyPageRouteLivesUnderItsTabRoute() {
        for (page in Page.entries) {
            val route = routeOf(page)
            assertTrue("$page 的路由 $route 不在 ${page.tab.route} 之下", route.startsWith("${page.tab.route}/"))
        }
    }

    @Test
    fun tabRootRoutesAreDistinct() {
        val roots = Tab.entries.map { it.rootRoute }
        assertEquals(roots.distinct().size, roots.size)
        assertTrue(roots.all { it.startsWith("tab/") })
    }
}
