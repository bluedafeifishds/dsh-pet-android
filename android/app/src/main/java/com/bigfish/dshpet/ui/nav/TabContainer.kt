package com.bigfish.dshpet.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.tab.AdvancedTab
import com.bigfish.dshpet.ui.tab.BasicTab
import com.bigfish.dshpet.ui.tab.PluginTab
import com.bigfish.dshpet.ui.tab.PoolTab
import com.bigfish.dshpet.ui.tab.ResourceTab

/**
 * 全屏界面的导航容器：**底部 5 Tab + 每个 Tab 自己的一条回退栈**。
 *
 * ## 为什么是嵌套图，不是"一个 NavHost + 平铺路由"
 * 平铺只能是全局一条栈：从「基础」点进「物理与互动」再切到「互动池」，返回键会先回物理页。
 * 用户要的是每个 Tab 记住自己走到哪了 ⇒ 一个 Tab 一张 `navigation()` 图，
 * 切 Tab 用 `popUpTo(起始页){ saveState }` + `restoreState` 存取各自那条栈（官方推荐写法）。
 *
 * ## 「当前是哪个 Tab」只有一份真相
 * 它**派生**自 `currentBackStackEntry`（[tabOfRoute]），这里**不额外存** `selectedTab`
 * 之类副本 —— 那是"三套导航状态"的第一步。模式切换只换材质，不碰导航。
 *
 * ## 硬约束（与 HANDOFF §八 一致，别改）
 * 1. **NavHost 绝不能放进 `verticalScroll`** —— `fillMaxSize` 会退化成 0 高度（dsh157 整屏黑）。
 *    这里的宿主是 `Column` 里的 `weight(1f)`，不是滚动容器；
 * 2. 内容区仍是 `SubScreen` / `SubScreenList` 两个外壳，NavHost 只回答「现在是哪个 Page」；
 * 3. `Page` 枚举名就是路由片段，**不许另写 route→标题映射**；
 * 4. `Page.IMPORTED_SKINS` 走 `SubScreenList`（自带 LazyColumn 外壳），**不要**套进 `SubScreen`
 *    —— 内置形象 / 导入形象包两页是单卡，各自在页面文件里用 `SubScreen`，Tab 层直接渲染。
 *
 * ## 本文件的写者
 * 第 0 期产出后**冻结**，**dsh239（②③ 批）解冻**：底部 Tab 需要按当前路由**条件渲染**
 * （进子页要收起，返回要重现，且选中的仍是原来那个 Tab）。改动只许动"要不要画 TabBar"
 * 与配套 insets，**不要顺手改选中态样式或跨 Tab 规则**（那会波及 5 个 Tab 的既有行为）。
 */
@Composable
fun TabContainer(
    deps: AppDeps,
    /** 从界面外（悬浮窗菜单 / `adb --es pet.PAGE`）要求落到的页面；消费后要置空。 */
    deepLink: Page?,
    onDeepLinkConsumed: () -> Unit,
) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val currentTab = tabOfRoute(route)
    val current = currentTab ?: Tab.BASIC
    // dsh239（用户 2026-11-22）：「进子页底部 Tab 要消失」。
    //
    // 判据用**路由**而不是某个页面自己上报的状态：底部栏的去留必须和"现在停在哪一屏"
    // 出自同一份真相（`currentBackStackEntry`），否则页面自报的开关迟早和返回栈打架。
    // - 停在某个 Tab 的根页（`tab/x/root`）⇒ 画；
    // - 停在任意子页（`tab/x/<page>`）⇒ 不画；
    // - 还没有 entry（首帧）或路由不在任何 Tab 图里 ⇒ 按"画"处理，
    //   宁可多画一帧，也不能让根屏莫名没了底部栏。
    val showTabBar = route == null || currentTab == null || route == currentTab.rootRoute

    LaunchedEffect(deepLink) {
        val target = deepLink ?: return@LaunchedEffect
        openPage(nav, target)
        onDeepLinkConsumed()
    }

    Column(Modifier.fillMaxSize().background(PetPalette.Background)) {
        Box(
            Modifier
                .weight(1f)
                // 底部导航栏自己会吃掉 `navigationBars` 那一段 insets；这里把它"消费"掉，
                // 免得每个页面里的 `windowInsetsPadding(safeDrawing)` 再补一份底部留白
                // （否则内容与导航条之间会凭空多出半指高的空白）。
                //
                // ★ dsh239：**只有 TabBar 真的画出来时才能消费**。子页里 TabBar 不画了，
                // 那段 inset 没人吃 ⇒ 必须留给页面的 `safeDrawing`，否则内容会被系统
                // 导航栏压住（这一条和"条件渲染 TabBar"必须同时成立，漏一个就是新 bug）。
                .then(
                    if (showTabBar) Modifier.consumeWindowInsets(WindowInsets.navigationBars)
                    else Modifier,
                ),
        ) {
            NavHost(
                navController = nav,
                startDestination = Tab.BASIC.route,
                modifier = Modifier.fillMaxSize(),
            ) {
                tabGraph(nav, Tab.BASIC) { page, open, back -> BasicTab(page, open, back, deps) }
                tabGraph(nav, Tab.POOL) { page, open, back -> PoolTab(page, open, back, deps) }
                tabGraph(nav, Tab.RESOURCE) { page, open, back -> ResourceTab(page, open, back, deps) }
                tabGraph(nav, Tab.PLUGIN) { page, open, back -> PluginTab(page, open, back, deps) }
                tabGraph(nav, Tab.ADVANCED) { page, open, back -> AdvancedTab(page, open, back, deps) }
            }
        }
        // 一个组件、三档共用；第 0 期固定 SOLID（玻璃材质的性能 A/B 在第 3 期）。
        // dsh239：子页不画 —— 用户要"进子页底部 5 个 Tab 消失"，返回时随路由变化自动重现，
        // 且选中态仍然派生自同一份 `currentBackStackEntry`，所以回到哪个 Tab 就亮哪个。
        if (showTabBar) TabBar(current = current, onSelect = { switchTab(nav, it) })
    }
}

/**
 * 给一个 Tab 铺它全部的页面：根屏（`page == null`）+ 归属它的每个 [Page]。
 *
 * 页面内容不在这里 `when` —— 而是回到各自 Tab 文件里分派（`tab/XxxTab.kt`）。
 * 这样第 1 期并行时，每个 agent 只碰自己那个文件，**导航表只在第 0 期写一次**。
 */
private fun NavGraphBuilder.tabGraph(
    nav: NavHostController,
    tab: Tab,
    screen: @Composable (Page?, (Page) -> Unit, () -> Unit) -> Unit,
) {
    navigation(route = tab.route, startDestination = tab.rootRoute) {
        composable(tab.rootRoute) {
            screen(null, { page -> openPage(nav, page) }, { nav.popBackStack() })
        }
        // 根页就是某个 Page 的 Tab（互动池 / 插件）不再为它生成第二条路由，见 [Tab.rootPage]。
        for (page in Page.entries.filter { it.tab == tab && it != tab.rootPage }) {
            composable(routeOf(page)) {
                screen(page, { target -> openPage(nav, target) }, { nav.popBackStack() })
            }
        }
    }
}

/**
 * 「去某一页」= 顺手把 Tab 也切过去。
 *
 * 同 Tab 内直接压栈；跨 Tab 时**先落到目标 Tab 的根、再压目标页**——
 * 只 `navigate(routeOf(page))` 的话返回键会回到跨 Tab 之前的那个页面，
 * 而底部栏这时亮的是新 Tab，用户会觉得返回键"走错门"。
 */
private fun openPage(nav: NavHostController, page: Page) {
    if (tabOfRoute(nav.currentBackStackEntry?.destination?.route) == page.tab) {
        nav.navigate(routeOf(page)) { launchSingleTop = true }
        return
    }
    nav.navigate(page.tab.route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = false
    }
    nav.navigate(routeOf(page)) { launchSingleTop = true }
}

/** 点底部栏切 Tab：各 Tab 的栈各自保存/恢复。 */
private fun switchTab(nav: NavHostController, tab: Tab) {
    if (tabOfRoute(nav.currentBackStackEntry?.destination?.route) == tab) return
    nav.navigate(tab.route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
