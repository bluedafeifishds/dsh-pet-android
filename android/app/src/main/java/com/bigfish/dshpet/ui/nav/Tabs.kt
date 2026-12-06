package com.bigfish.dshpet.ui.nav

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import com.bigfish.dshpet.R
import com.bigfish.dshpet.ui.Page

/**
 * 底部 5 个一级入口（用户 2026-11-18 需求）。
 *
 * 图标口径来自 `docs\05_方案与对账\SPEC_图标规范.txt`（修订版，覆盖此前 Lucide 方案）：
 * 基础 `Home` / 互动池 `Chat` / 资源 `FolderOpen` / 插件 `Extension` / 高级 `Tune`。
 *
 * - [rootPage]：**该 Tab 的第一屏就是某个 [Page]** 时才非空（互动池 → `Page.POOL`、
 *   插件 → `Page.PLUGIN`）。非空时这个 Page 不再生成独立 route，`routeOf()` 直接指向 Tab 根，
 *   否则同内容会有两条路由、跨 Tab 跳转会压出两份。
 * - [representative]：只给「Tab 图标 == 代表页面图标」那条断言用 —— 它回答「这个 Tab 的图标应该等于哪个页面入口的图标」。
 *   只有**根屏不是某个 [Page]** 的 Tab 才允许为 `null`（当前是 [BASIC] 和 [RESOURCE]：它们的根屏是 Tab 内的入口列表，
 *   不是某一个 Page），`TabRoutingTest` 钉住"除这两个之外不许为 null"，否则谁都能填 null 绕过图标检查。
 */
enum class Tab(
    @StringRes val label: Int,
    val icon: ImageVector,
    val rootPage: Page?,
    val representative: Page?,
) {
    BASIC(R.string.tab_basic, Icons.Outlined.Home, null, null),
    POOL(R.string.tab_pool, Icons.Outlined.Chat, Page.POOL, Page.POOL),
    RESOURCE(R.string.tab_resource, Icons.Outlined.FolderOpen, null, null),
    PLUGIN(R.string.tab_plugin, Icons.Outlined.Extension, Page.PLUGIN, Page.PLUGIN),
    ADVANCED(R.string.tab_advanced, Icons.Outlined.Tune, null, Page.PHYSICS),
}

/** 每个页面归属哪个 Tab。**唯一一份**分派表，别在别处再写一遍。 */
val Page.tab: Tab
    get() = when (this) {
        Page.POOL, Page.PHRASE_PICK -> Tab.POOL
        Page.BUILTIN_SKINS, Page.IMPORTED_SKINS, Page.SKIN_IMPORT,
        Page.ACTION_PACKS -> Tab.RESOURCE
        Page.PLUGIN, Page.PLUGIN_GRANTS, Page.PLUGIN_SETTINGS -> Tab.PLUGIN
        Page.PHYSICS, Page.VOICE, Page.COMPAT, Page.ABOUT, Page.PRIVACY, Page.APP_RESET,
        Page.WEATHER, Page.APPEARANCE, Page.UNLOCK, Page.ISLAND, Page.WATCH_APPS -> Tab.ADVANCED
    }

/** 嵌套导航图的路由名，如 `tab/advanced`。 */
val Tab.route: String get() = "tab/${name.lowercase()}"

/** Tab 的第一屏，如 `tab/advanced/root`。 */
val Tab.rootRoute: String get() = "${route}/root"

/**
 * 页面路由：`tab/<tab>/<page>`，如 `tab/advanced/physics`。
 *
 * Tab 根页（`rootPage`）不走这里 —— 它直接返回 [Tab.rootRoute]。
 */
fun routeOf(page: Page): String {
    val tab = page.tab
    return if (tab.rootPage == page) tab.rootRoute else "${tab.route}/${page.name.lowercase()}"
}

/** 从当前路由反推是哪个 Tab（底部栏高亮 + 跨 Tab 判断都用它）。 */
fun tabOfRoute(route: String?): Tab? {
    if (route == null) return null
    return Tab.entries.firstOrNull { route.startsWith("${it.route}/") }
}
