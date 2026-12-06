package com.bigfish.dshpet.ui.nav

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.isWired

/**
 * dsh239（用户 2026-11-22）②③ 的**接线契约**：
 *
 * ② 插件授权页的「返回」必须是 **← 图标**（不是文字按钮），但**不许**为了它在页面里再套一层
 *    `SubScreen` —— `PluginPage` 已被 `MainActivity` 套在 `Column(verticalScroll)` 里，
 *    再套一层竖直滚动 = 嵌套滚动 ⇒ 真机闪退（dsh196 首版踩过）。
 * ③ 进子页时底部 5 个 Tab **消失**，返回时重现，且选中的仍是原来那个 Tab。
 *
 * 为什么用静态扫描：这两条都是"壳子怎么画"的问题，JVM 单测里没有 Compose 运行时；
 * 而真机走查由人手过一遍（每个子页都要看）。这里钉住**形状**，防止有人后来又加回去。
 */
class NavShellWiringTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录=${File(".").absolutePath}）")
        return file.readText()
    }

    /** 剥掉注释再扫（注释里会提到 `verticalScroll`／`TextButton`，不该把测试逼红）。 */
    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun theGrantsPageShowsAnArrowBackWithoutANewScrollContainer() {
        // dsh299（195）：壳的三件事（背景 / insets / 一层滚动 / ← 顶栏）抽进了
        // `SubScreenScaffold`，所以"← 图标 + 无障碍描述"的断言搬去那边；
        // 这里守的是**页面仍然不自己造壳、也不套 SubScreen**。
        val scaffold = code(source("ui/SubScreenScaffold.kt"))
        assertTrue("必须用 IconButton 画返回", scaffold.contains("IconButton(onClick = onBack)"))
        assertTrue("必须是 ← 图标", scaffold.contains("Icons.AutoMirrored.Filled.ArrowBack"))
        assertTrue("必须带无障碍描述", scaffold.contains("contentDescription = stringResource(R.string.back)"))
        assertFalse("返回不许用文字按钮", scaffold.contains("TextButton"))

        val raw = source("ui/PluginGrantsScreen.kt")
        val text = code(raw)
        assertTrue("授权页必须走统一外壳", text.contains("SubScreenScaffold("))
        // ② 反面：不许套 `SubScreen`（嵌套竖直滚动会闪退）。
        assertFalse("插件授权页不许套 SubScreen", text.contains("SubScreen("))
        assertFalse("插件授权页不许套 SubScreen", text.contains("SubScreen("))

        // 判据（lead 原话）：这一页不许**因为返回按钮**而多出滚动容器。
        // dsh240 之后它是独立路由，自带一层壳（背景/安全区/滚动）——所以"零滚动"这条判据
        // 变成了"**只有壳那一层**"，具体由 theGrantsRouteIsNotWrappedInSubScreen 钉。
        assertFalse("这一页不许出现 LazyColumn", text.contains("LazyColumn"))
    }

    /**
     * dsh240：插件授权页是**真路由**，所以底部 Tab 判据才管得住它。
     *
     * 为什么这条要单独写：`TabRoutingTest` 验的是"路由能反查 Tab"（两边一致就过），
     * **它无法发现"新页面被分给了错误的 Tab"** —— 比如把 `PLUGIN_GRANTS` 写成 `BASIC`，
     * 它会自动出现在基础 Tab 的路由表里，**编译过、单测过、只有用户点进去才发现跑错 Tab**。
     */
    @Test
    fun theGrantsPageIsARealRouteUnderThePluginTab() {
        assertEquals("授权页必须归插件 Tab", Tab.PLUGIN, Page.PLUGIN_GRANTS.tab)
        assertEquals("路由必须是插件 Tab 下的子路由", "tab/plugin/plugin_grants", routeOf(Page.PLUGIN_GRANTS))
        assertEquals("路由必须能反查出插件 Tab", Tab.PLUGIN, tabOfRoute(routeOf(Page.PLUGIN_GRANTS)))
    }

    /** 授权页**自画顶栏** ⇒ `PluginTab` 必须直接渲染它，不许套 `SubScreen`（会双顶栏 + 嵌套滚动）。 */
    @Test
    fun theGrantsRouteIsNotWrappedInSubScreen() {
        val tab = code(source("ui/tab/PluginTab.kt"))
        assertTrue("必须走它自己的页面壳（背景+安全区+一层滚动），不是裸渲染",
            tab.contains("Page.PLUGIN_GRANTS -> PluginGrantsScreen(onBack = back)"))
        assertFalse("授权页不许套 SubScreen（会双顶栏 + 两层滚动）", tab.contains("Page.PLUGIN_GRANTS -> SubScreen"))

        // 壳只许有一层竖直滚动：滚动那一层现在在 `SubScreenScaffold` 里，
        // 两个页面（授权 / 设置）的 body 都只是**列内容**，不许再建容器。
        val scaffold = code(source("ui/SubScreenScaffold.kt"))
        assertTrue("壳里必须有背景", scaffold.contains("PetBackdropLayer()"))
        assertTrue("壳里必须吃安全区", scaffold.contains("windowInsetsPadding(WindowInsets.safeDrawing)"))
        assertTrue("壳里必须有一层滚动", scaffold.contains("verticalScroll(rememberScrollState())"))

        for (file in listOf("ui/PluginGrantsScreen.kt", "ui/PluginSettingsScreen.kt")) {
            val text = code(source(file))
            val bodyStart = text.indexOf("fun PluginGrantsBody(").let { if (it >= 0) it else text.indexOf("fun PluginSettingsBody(") }
            assertTrue("$file 必须有独立的页面壳（走 SubScreenScaffold）", text.contains("SubScreenScaffold("))
            assertTrue("$file 必须能定位到 body", bodyStart >= 0)
            val body = text.substring(bodyStart)
            assertFalse("$file 的列内容不许再建滚动容器（会两层滚动）", body.contains("verticalScroll"))
            assertFalse("$file 的列内容不许是 LazyColumn", body.contains("LazyColumn"))
        }

        // 页面内部不许再留"子页状态"（会造出路由之外的第二个真相）。
        val page = code(source("ui/PluginPage.kt"))
        assertFalse("PluginPage 不许再有 showGrants 状态", page.contains("showGrants"))
        assertTrue("入口改成回调", page.contains("onOpenGrants"))
        assertTrue("设置入口也是回调", page.contains("onOpenSettings"))
    }

    /** dsh299（195）：插件设置页同样必须是插件 Tab 下的真路由，而且不能套 `SubScreen`。 */
    @Test
    fun theSettingsPageIsARealRouteNextToTheGrantsPage() {
        assertEquals("设置页必须归插件 Tab", Tab.PLUGIN, Page.PLUGIN_SETTINGS.tab)
        assertEquals("路由必须是插件 Tab 下的子路由", "tab/plugin/plugin_settings", routeOf(Page.PLUGIN_SETTINGS))
        assertEquals("路由必须能反查出插件 Tab", Tab.PLUGIN, tabOfRoute(routeOf(Page.PLUGIN_SETTINGS)))
        assertTrue("必须声明成真页面（否则「关于」里的空壳清单会说它是空壳）", Page.PLUGIN_SETTINGS.isWired)

        val tab = code(source("ui/tab/PluginTab.kt"))
        assertTrue(
            "必须直接渲染它自己的页面壳",
            tab.contains("Page.PLUGIN_SETTINGS -> PluginSettingsScreen(onBack = back)"),
        )
        assertFalse("设置页不许套 SubScreen（会双顶栏 + 两层滚动）", tab.contains("Page.PLUGIN_SETTINGS -> SubScreen"))
    }

    /** `Page` 的 KDoc 必须写明"哪些页面自画顶栏"，否则下一个加页面的人还会踩。 */
    @Test
    fun theSelfDrawnTopBarRuleIsDocumentedWhereItBites() {
        val page = source("ui/Page.kt")
        assertTrue("Page KDoc 必须列出自画顶栏的页面", page.contains("哪些页面**自画顶栏**"))
        assertTrue("必须点名 IMPORTED_SKINS（自画顶栏的列表页）", page.contains("`Page.IMPORTED_SKINS`（`ImportedSkinsScreen`"))
        assertTrue("必须点名 PLUGIN_GRANTS", page.contains("`Page.PLUGIN_GRANTS`（`PluginGrantsBody`"))
    }

    /**
     * 页面壳的重叠职责现在是**两份实现**（`SubScreen` 与 `SubScreenScaffold`），这是已知欠账；
     * 现阶段唯一能防漂移的是**互相指向的注释**（lead 口径：判据要贴在会踩它的人看得到的地方）。
     * 一处写、一处不写，等于只防一半 ⇒ 两边都断言。
     */
    @Test
    fun theTwoPageShellsPointAtEachOther() {
        val sub = source("ui/SubPages.kt")
        val scaffold = source("ui/SubScreenScaffold.kt")
        assertTrue("SubScreen 的 KDoc 必须反向指向统一外壳",
            sub.contains("`SubScreenScaffold`"))
        assertTrue("SubScreen 必须写明改动要同步", sub.contains("那边必须同步改"))
        assertTrue("SubScreenScaffold 的 KDoc 必须指向 SubScreen",
            scaffold.contains("与 [SubScreen] 的分工"))
        assertTrue("SubScreenScaffold 必须写明改动要同步", scaffold.contains("必须同步改"))
    }

    @Test
    fun theTabBarOnlyRendersOnATabRoot() {
        val raw = source("ui/nav/TabContainer.kt")
        val text = code(raw)

        // ③ 判据：路由是唯一真相，不允许另存一份 selectedTab / showTabBar 状态。
        assertTrue(
            "TabBar 必须按路由条件渲染",
            text.contains("val showTabBar = route == null || currentTab == null || route == currentTab.rootRoute"),
        )
        assertTrue("条件渲染必须真的包住 TabBar", text.contains("if (showTabBar) TabBar("))
        assertFalse("不许引入 remember 出来的第二份真相",
            text.contains("remember { mutableStateOf(false) }"))

        // 配套 1：insets 必须跟着 TabBar 一起切换，否则子页内容会被系统导航栏压住。
        assertTrue("TabBar 在时才消费 navigationBars", text.contains("if (showTabBar) Modifier.consumeWindowInsets(WindowInsets.navigationBars)"))
        assertTrue("TabBar 不在时必须把 inset 留给页面", text.contains("else Modifier"))

        // 配套 2：文件头的"冻结"说明要更新成解冻理由，否则下一个人会绕着走。
        assertTrue("KDoc 必须写明本批解冻", raw.contains("dsh239（②③ 批）解冻"))
        assertFalse("KDoc 不许再写着'冻结'就完事", raw.contains("第 0 期产出后**冻结**。要加 Tab"))
    }
}
