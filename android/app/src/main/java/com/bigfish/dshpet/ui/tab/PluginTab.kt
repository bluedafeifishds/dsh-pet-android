package com.bigfish.dshpet.ui.tab

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.PluginGrantsScreen
import com.bigfish.dshpet.ui.PluginPage
import com.bigfish.dshpet.ui.PluginSettingsScreen
import com.bigfish.dshpet.ui.SubScreen
import com.bigfish.dshpet.ui.nav.AppDeps

/**
 * 插件 Tab。
 *
 * `Page.PLUGIN` 是 Tab 根（见 `Tab.rootPage`）⇒ 它不生成子路由，`page == null` 就是它。
 * 插件系统 v1 已封版（`dsh202` = 0.17.13 / 100）：列表 / 导入 / 冲突 / 详情 / 授权页都是真页面。
 *
 * **0.b 核对结论（2026-11-21 dsh218）**：HANDOFF §六·六 ③ 要的位置**已经就位**——
 * `PluginPage` 里「插件授权」是独立卡片且**在「导入插件包」上面**，授权页是一屏、
 * 左插件名右权限开关、无副行、不写域名（`dsh200~202` 定稿，**别再重排它**）。
 *
 * ## dsh240：授权页从"内部状态"提升成真路由
 *
 * 原来是 `PluginPage` 里一个 `showGrants` 布尔，于是那页**不是路由** ⇒ 底部 Tab 照画，
 * 结果一页同时有「← 返回」和底部 5 个 Tab。现在它是 `Page.PLUGIN_GRANTS`：
 * - 路由由 `TabContainer.tabGraph` 按 `Page.entries` 自动生成，不用在这里写路由表；
 * - 底部 Tab 由 `TabContainer` 的路由判据自动收起；
 * - 返回 `popBackStack()` ⇒ 回本 Tab 根（`tab/plugin/root`），不会回"上一个 Tab"。
 *
 * ⚠️ **授权页不许套 `SubScreen`**：它自己画顶栏（← + 标题），套一层就是两条顶栏；
 * 而且 `PluginPage` 已在 `Column(verticalScroll)` 里，再套一层 = 嵌套竖直滚动 ⇒ 真机闪退（dsh196）。
 * 这条在 `Page` 枚举的 KDoc「哪些页面自画顶栏」里也记着。
 */
@Composable
fun PluginTab(page: Page?, open: (Page) -> Unit, back: () -> Unit, deps: AppDeps) {
    when (page) {
        null -> SubScreen(
            title = stringResource(Page.PLUGIN.title),
            onBack = null,
        ) {
            PluginPage(
                onOpenGrants = { open(Page.PLUGIN_GRANTS) },
                onOpenSettings = { open(Page.PLUGIN_SETTINGS) },
            )
        }

        // 自己画顶栏 ⇒ 不套 SubScreen（理由见本函数 KDoc），但走它自己的页面壳
        // （`SubScreenScaffold` = 背景 + 安全区 + 一层滚动 + 页边距 + ← 顶栏，dsh299 抽出来的）。
        Page.PLUGIN_GRANTS -> PluginGrantsScreen(onBack = back)
        Page.PLUGIN_SETTINGS -> PluginSettingsScreen(onBack = back)

        else -> Unit
    }
}
