package com.bigfish.dshpet.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Checkroom
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PictureInPicture
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.ui.graphics.vector.ImageVector
import com.bigfish.dshpet.R

/**
 * 应用内全部页面清单（底部 5 Tab 的第 0/1 层）。
 *
 * ## 路由
 * 2026-11-21 起改用 `navigation-compose`：`Page` 的枚举名就是路由片段，
 * 完整 route 由 `nav/Tabs.kt` 的 `routeOf(page)` 拼成「`tab/<tab>/<page>`」。
 * **不要另写一份 route→标题 / route→图标 的映射** —— 标题与图标都从这里取，
 * 两处定义必然漂移。
 *
 * 历史（已作废，留作背景）：旧骨架是一层深的 `Page?` 单栈——「null = 首页 / 非空 = 某个子页」，
 * 靠 `BackHandler` 返回。`Page.kt` 当时的注释写「为一组设置向导加一条依赖不值得」；
 * 现在要 5 Tab + 每 Tab 自己的回退栈 + 跨 Tab 定向跳转，那条判断**正式作废**
 * （见 `PROJECT_STATUS.md` §九 9.2）。
 *
 * ## ★ 哪些页面**自画顶栏**（新加页面必读，别在这里踩第二次）
 *
 * 大多数页面由 `tab/XxxTab.kt` 套 `SubScreen(title, onBack)` 渲染，顶栏（标题 + ←）由外壳画。
 * **但下面这些页面自己画顶栏，套了 `SubScreen` 就会出现两条顶栏：**
 *
 * - `Page.IMPORTED_SKINS`（`ImportedSkinsScreen`，用 `SubScreenList` —— 它自己画顶栏 + 列表）
 * - `Page.ACTION_PACKS`（`ActionPacksScreen`，同上：`SubScreenList` 自画顶栏 + 列表）
 * - `Page.PLUGIN_GRANTS`（`PluginGrantsBody`，它不能套 `SubScreen` 还有第二个原因：
 *   `PluginPage` 已在 `Column(verticalScroll)` 里，再套一层 = 嵌套滚动 ⇒ 真机闪退，dsh196）
 * - `Page.APP_RESET`（`AppResetPage`，用 `SubScreenList` 自画顶栏 + 唯一 LazyColumn；
 *   "滚到底才能按"要读同一个滚动状态 ⇒ 滚动必须归它。2026-12-04 套了 `SubScreen`
 *   导致双层竖直滚动，点进页面 100% 闪退）
 *
 * ⇒ **新页面若要自画顶栏，必须在 `XxxTab.kt` 里直接渲染、不套 `SubScreen`，
 * 并补一条和 `NavShellWiringTest` 同形的断言**（这种错编译不报、单测不报，只有肉眼看得见）。
 * 这个"靠人和测试记忆"的机制本身是欠账，等哪天页面多了再统一（记录在案，不在这批做）。
 *
 * ## 图标
 * `icon` 是**全应用唯一的页面图标来源**：底部 Tab、页面入口行、以后任何地方都读它，
 * 别在调用点再写字面量（曾经 `HomeScreen` 里 14 个 `EntryRow(Icons.Outlined.X)` 字面量，
 * 其中 `Tune` 还被 GLASS 和 PHYSICS 各写了一遍）。`PageIconTest` 钉住
 * 「Tab 图标 == 它代表页面的图标」。
 */
enum class Page(
    @StringRes val title: Int,
    @StringRes val entryHint: Int,
    val icon: ImageVector,
) {
    PHYSICS(R.string.page_physics, R.string.entry_physics_desc, Icons.Outlined.Tune),
    POOL(R.string.page_pool, R.string.entry_pool_desc, Icons.Outlined.Chat),
    UNLOCK(R.string.page_unlock, R.string.entry_unlock_desc, Icons.Outlined.Lock),
    WEATHER(R.string.page_weather, R.string.entry_weather_desc, Icons.Outlined.WbSunny),
    VOICE(R.string.page_voice, R.string.entry_voice_desc, Icons.Outlined.VolumeUp),
    /** 「选择台词」：互动池的子页，没有独立入口行，图标只给 Tab 内导航用。 */
    PHRASE_PICK(R.string.page_phrase_pick, R.string.entry_phrase_pick_desc, Icons.Outlined.Subtitles),
    /**
     * 「内置形象」页（dsh245）：**只有内置形象一张卡**（当前标记 + 使用 + 音色绑定）。
     *
     * 用户 2026-11-22 的原话是抱怨"点内置形象却能看见第三方"：这一页以前和导入卡、第三方列表
     * 挤在同一个 `Page.AVATAR` 里。拆页后本页**不许出现任何第三方元素**。
     */
    BUILTIN_SKINS(R.string.resource_builtin_page_title, R.string.resource_builtin_hint, Icons.Outlined.Palette),
    /**
     * 「已导入的第三方形象」页（dsh245）：只有 `rows.drop(1)` 的第三方卡片。
     *
     * 它是**自画顶栏**的（用 `SubScreenList`，自带 LazyColumn 与顶栏）⇒ `ResourceTab` 里
     * 直接渲染它，不许再套 `SubScreen`（双顶栏 + 无限高约束里塞列表 = 闪退，dsh117/dsh120）。
     */
    IMPORTED_SKINS(R.string.resource_avatar_imported_section, R.string.resource_thirdparty_hint, Icons.Outlined.Collections),
    /**
     * 「导入形象包」页（dsh245）：只做导入一件事（选文件 / 进度 / 失败原因 / 升降级确认）。
     *
     * 装成功后由调用方把它**从返回栈摘掉**再跳到 [IMPORTED_SKINS]（用户 ①：
     * 「返回直接回第三方形象、不回导入页」）。
     */
    SKIN_IMPORT(R.string.resource_import_row_title, R.string.resource_import_row_hint, Icons.Outlined.UploadFile),
    /**
     * 「动作包补充」页（dsh246）：官方动作素材包（下载 / 已完成）+ 导入动作素材包 + 动作包资源。
     *
     * 用户 2026-11-22 原话：「需要再建一个卡片：动作包补充（也可以直接放在"形象与皮肤"中，
     * "装扮"的下面。）里面分别有"官方动作素材包"，"导入动作素材包"，"动作包资源管理界面"。」
     * 动作包是**动作**的补充、不是形象 ⇒ 从"第三方形象"的位置独立出来，但仍归资源 Tab。
     *
     * 它也是**自画顶栏**的（`SubScreenList`）⇒ 在 `ResourceTab` 里直接渲染，不许套 `SubScreen`。
     */
    ACTION_PACKS(R.string.action_packs_title, R.string.action_packs_hint, Icons.Outlined.VideoLibrary),
    /** 个性化外观（dsh154）：应用背景图（jpg/png/webp/gif），入口只在这个全屏界面里。 */
    APPEARANCE(R.string.page_appearance, R.string.entry_appearance_desc, Icons.Outlined.Wallpaper),
    /**
     * 灵动岛（0.b 前置）：一条常驻屏幕顶部的胶囊。
     *
     * 从「权限与兼容性」里**独立成页**（用户口径：高级 Tab 的六块之一），
     * 进页先检测无障碍权限并给防呆跳转（`IslandSection` 里的三态状态行）。
     */
    ISLAND(R.string.page_island, R.string.entry_island_desc, Icons.Outlined.PictureInPicture),
    /**
     * 「前台应用感知」的选择应用页（200，用户 2026-12-03 点名）。
     *
     * 从高级 Tab 的「这些应用在前台时隐藏」开关下方进入，不放进任何子页 ——
     * 用户把这类开关归到「怎么跟别的应用相处」，与 196 的「在本应用里隐藏桌宠」同一张卡
     * （`AdvancedTab` 里那段注释是这条归属的出处）。
     */
    WATCH_APPS(R.string.page_watch_apps, R.string.entry_watch_apps_desc, Icons.Outlined.Visibility),
    PLUGIN(R.string.page_plugin, R.string.entry_plugin_desc, Icons.Outlined.Extension),
    /**
     * 插件授权页（dsh240）：从 `PluginPage` 的「插件授权」卡片进入。
     *
     * 为什么要给它一条**真路由**（而不是 `PluginPage` 里一个 `showGrants` 状态）：
     * 底部 Tab 的去留判据是"当前路由是不是 Tab 根"（见 `TabContainer`）。那页原来不是路由，
     * 于是它既画了「← 返回」又画着底部 5 个 Tab —— 两个返回入口。
     * 状态上浮给 `TabContainer` 是更轻的做法，但会造出**两个真源**（路由 + 状态上报），必然漂移。
     *
     * ⚠️ `entryHint` 复用了卡片副标题 `plugin_grants_card_hint`：这个字段**只被入口卡片读**
     * （`hint = stringResource(Page.X.entryHint)`），而本页**没有入口行**（只从卡片按钮进），
     * 所以那句卡片语气永远不会出现在页面顶部。**若将来 entryHint 上了页面，这里要换文案。**
     */
    PLUGIN_GRANTS(R.string.plugin_grants_title, R.string.plugin_grants_card_hint, Icons.Outlined.Key),
    /**
     * 「插件设置」页（dsh299 / 195）：**一屏平铺所有插件的设置卡**，从插件 Tab 的「插件设置」卡片进入。
     *
     * 为什么在授权卡下面：用户 2026-12-03「（第三方插件设置）入口:在插件授权卡片下面。
     * 增加原因:插件设置可以有效缓解插件数量多找不到对应插件的设置问题。」
     *
     * 它是**自画顶栏**的（走 `SubScreenScaffold`）⇒ `PluginTab` 直接渲染，不许套 `SubScreen`
     * （双顶栏 + 两层滚动，dsh196 闪退形状）。
     */
    PLUGIN_SETTINGS(R.string.plugin_settings_title, R.string.plugin_settings_card_hint, Icons.Outlined.Tune),
    COMPAT(R.string.page_compat, R.string.entry_compat_desc, Icons.Outlined.Security),
    ABOUT(R.string.page_about, R.string.entry_about_desc, Icons.Outlined.Info),
    /**
     * 「隐私说明」页（dsh266）：把发布文档 §四/§五 的用户可见版本放进应用内。
     *
     * 入口只在 [ABOUT] 页；不隐藏、不置灰、不写"即将支持"。内容口径：
     * 应用名/包名、全部权限逐条"用途 + 不给会怎样"、无障碍声明、数据只在本机、
     * 离开设备的三个目的地（Open-Meteo / GitHub / 插件声明的域名）。
     */
    PRIVACY(R.string.page_privacy, R.string.entry_privacy_desc, Icons.Outlined.PrivacyTip),
    /**
     * 「应用重置」二级页（C5，用户 2026-12-04 需求第 6 条）。
     *
     * 为什么是**真路由**而不是 AlertDialog：用户原话「点击时会进入 2 级界面，防止误触，
     * 在 2 级界面确认之后才可以重置」——那一层界面要能逐项列内容与体积，弹框装不下；
     * 而且弹框返回键一按就跑，二级页有真实的返回路径。
     *
     * 入口在 [ABOUT] 页（`AboutPage` 的入口行），不在任何 Tab 首屏。
     *
     * ⚠️ 它是**自画顶栏**的（`SubScreenList`，滚动也只有它那一层）⇒ `AdvancedTab` 必须
     * 直接渲染、不许套 `SubScreen`（双层竖直滚动 = 无限高约束 = 点进即崩，2026-12-04 真机踩过）。
     */
    APP_RESET(R.string.page_app_reset, R.string.entry_app_reset_desc, Icons.Outlined.Restore),
}

/**
 * 哪些子页已经是**真页面**（承载批 1 留下来的旧配置），哪些还是空壳。
 *
 * 只用于「关于 → 版本」下面的开发状态说明，以及空壳页的文案。
 * 真页面清单必须是这里唯一的事实来源，别在别处再写一遍。
 *
 * ## ⚠️ `true` 只表示"**不是空壳**"，**不表示用户点得到**
 * 这两件事必须分开读，否则下一个人会把"做了但没人能到"误当成"入口在"：
 * - `true` = 页面有真内容（不是 ComingSoon）；
 * - **能不能到**由入口决定（`open(Page.X)` / Tab 根屏），看的是别处的代码。
 *
 * **当前没有零入口的页面**（曾有一个：「资源管理」页 —— 开发者换帧工具页，
 * 2026-11-21 用户拍板删除；删前备份在
 * `D:\DSH-Test\Legacy_Archived\代码归档\Page.RESOURCE-删除备份-2026-11-21\`
 * —— 页面全文 + 调用点原文 + 7 步恢复流程）。
 * ⇒ 谁要是新增一个 `isWired = true` 的页面，请顺手确认它真的有点得到的入口；
 *   这条不是编译器能查的，只能靠读到这里的人自觉。**只有"有页面却零入口"时才算欠账。**
 */
val Page.isWired: Boolean
    get() = when (this) {
        // 互动与物理承载碰撞/喂食/闲置生气；互动池承载台词池与互动节奏；
        // 音色管理承载点击音效；权限与兼容性只留系统权限；关于是版本与开源声明。
        Page.PHYSICS, Page.POOL, Page.VOICE, Page.COMPAT, Page.ABOUT, Page.PRIVACY -> true
        // 「选择台词」：列出全部 49 条内置台词的文字，点哪条播哪条（P3.1 清债第 2 条）。
        Page.PHRASE_PICK -> true
        // 天气（P2.8 预备）：手动天气 + 联网开关已是真设置项（能存能读），
        // 只是天气 API 与 weather 台词池的触发源还没接 —— 页面本身不再是空壳。
        Page.WEATHER -> true
        // 形象管理三页（dsh245 拆页）：内置形象 / 已导入的第三方形象 / 导入形象包，
        // 各自只有一个职责，入口在资源 Tab 根屏的 4 行里。
        Page.BUILTIN_SKINS -> true
        Page.IMPORTED_SKINS -> true
        Page.SKIN_IMPORT -> true
        // 动作包补充（dsh246）：官方素材包下载/完成态、导入、已装列表（查看/卸载）。
        Page.ACTION_PACKS -> true
        // 个性化外观（dsh154）：应用背景图，写完立刻换底。
        Page.APPEARANCE -> true
        // 灵动岛（0.b 前置）：总开关 + 无障碍三态状态行 + 免责声明，都是真控件。
        Page.ISLAND -> true
        // 插件管理（dsh196）：真页面（列表 / 导入 / 详情 / 权限开关）。
        Page.PLUGIN -> true
        // 插件授权页（dsh240）：真页面，从插件管理的卡片进入。
        Page.PLUGIN_GRANTS -> true
        // 插件设置页（dsh299）：真页面（声明→填写→插件读），同样从插件管理的卡片进入。
        Page.PLUGIN_SETTINGS -> true
        // 解锁（打招呼）：0.b 前置落成真页面（C7 的开关 + "会说哪一句"）。
        Page.UNLOCK -> true
        // 前台应用感知（200）：真页面（扫可启动应用 + 搜索 + 勾选 + 按包名添加），
        // 入口在高级 Tab「这些应用在前台时隐藏」开关下方的「选择应用」行。
        Page.WATCH_APPS -> true
        // 应用重置（C5）：二级确认页，入口在「关于」页；内容是真清单（逐项体积）。
        Page.APP_RESET -> true
    }
