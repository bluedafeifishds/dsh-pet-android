package com.bigfish.dshpet.ui.tab

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.AccessibilityStatus
import com.bigfish.dshpet.R
import com.bigfish.dshpet.ui.AppearancePage
import com.bigfish.dshpet.ui.EntryRow
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.IslandSection
import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.SettingSwitch
import com.bigfish.dshpet.ui.SettingsCard
import com.bigfish.dshpet.ui.SubScreen
import com.bigfish.dshpet.ui.nav.AppDeps
import com.bigfish.dshpet.ui.nav.Tab
import com.bigfish.dshpet.ui.openAccessibilitySettings
import com.bigfish.dshpet.ui.page.AboutPage
import com.bigfish.dshpet.ui.page.AppResetPage
import com.bigfish.dshpet.ui.page.CompatPage
import com.bigfish.dshpet.ui.page.PhysicsPage
import com.bigfish.dshpet.ui.page.PrivacyPage
import com.bigfish.dshpet.ui.page.UnlockPage
import com.bigfish.dshpet.ui.page.VoicePage
import com.bigfish.dshpet.ui.page.WatchedAppsScreen
import com.bigfish.dshpet.ui.page.WeatherPage
import com.bigfish.dshpet.ui.rememberAccessibilityState

/**
 * 高级 Tab。
 *
 * **第 0 期的桩**：根屏把旧首页下半截那几行入口搬过来，页面能力一个没动。
 * 第 1 期 D 负责按需求重排成 6 块：①互动与物理（高级）②灵动岛 ③权限 ④应用内壁纸
 * ⑤界面模式 ⑥关于与应用重置；其中「音色管理」按用户 2026-11-18 裁决**放高级 Tab 顶层**。
 */
@Composable
fun AdvancedTab(page: Page?, open: (Page) -> Unit, back: () -> Unit, deps: AppDeps) {
    when (page) {
        null -> SubScreen(
            title = stringResource(Tab.ADVANCED.label),
            onBack = null,
        ) {
            // ① 互动与物理（高级）：两块真页面，另有「解锁（打招呼）」——它本身就是互动行为。
            // 无标题卡：卡标题若也叫「互动与物理」，就和第一行同名，同一句话出现两遍
            // （资源 Tab 那边踩过同一个坑；同理见下方 ④）。
            SettingsCard {
                EntryRow(
                    icon = Page.PHYSICS.icon,
                    title = stringResource(Page.PHYSICS.title),
                    hint = stringResource(Page.PHYSICS.entryHint),
                ) { open(Page.PHYSICS) }
                EntryRow(
                    icon = Page.UNLOCK.icon,
                    title = stringResource(Page.UNLOCK.title),
                    hint = stringResource(Page.UNLOCK.entryHint),
                ) { open(Page.UNLOCK) }
            }
            // 「音色管理」按用户 2026-11-18 裁决**放高级 Tab 顶层**，不嵌进互动与物理那一块。
            // 单入口的块用**无标题卡**（卡标题与行标题会重复，资源 Tab 那边踩过）。
            SettingsCard {
                EntryRow(
                    icon = Page.VOICE.icon,
                    title = stringResource(Page.VOICE.title),
                    hint = stringResource(Page.VOICE.entryHint),
                ) { open(Page.VOICE) }
            }
            // ② 灵动岛：0.b 前置从「权限与兼容性」独立出来的块（进页先检测无障碍权限）。
            SettingsCard {
                EntryRow(
                    icon = Page.ISLAND.icon,
                    title = stringResource(Page.ISLAND.title),
                    hint = stringResource(Page.ISLAND.entryHint),
                ) { open(Page.ISLAND) }
            }
            // ②′ 在本应用里隐藏桌宠（196 落的开关，198 搬到这里）。
            //
            // 用户原话（198）：「把"在本应用里隐藏桌宠"→高级tab的权限与兼容性上面」。
            // 归属是"它属于兼容性那一区"：将来「前台应用感知」那个开关就贴在它旁边，
            // 两者都是"怎么跟别的应用相处"的事，所以**不放进任何子页**、也不加卡标题
            // （单开关的块用无标题卡，与上面 ①/② 同一个理由）。
            SettingsCard {
                SettingSwitch(R.string.advanced_hide_in_app, deps.options.hideInApp) { on ->
                    deps.onOptions(deps.options.copy(hideInApp = on))
                }
                HintText(
                    stringResource(
                        if (deps.options.hideInApp) R.string.advanced_hide_in_app_hint
                        else R.string.advanced_hide_in_app_off_hint,
                    ),
                )
            }
            // ②″ 前台应用感知（200，用户 2026-12-03 点名）。
            //
            // 位置是**代码里早就写下来的约定**（见上面 ②′ 那段注释）：「将来『前台应用感知』
            // 那个开关就贴在它旁边，两者都是"怎么跟别的应用相处"的事」⇒ 同一种无标题卡、
            // 不放进任何子页。
            //
            // ⚠️ 无障碍没开时**开关也不置灰**：这一项可以拨、选择也会存下来，只是暂时不生效。
            // 置灰会让人以为"这个功能坏了"，而实际只是少一个系统授权（与灵动岛的口径一致：
            // 不开无障碍是"正常降级态"，不是故障）。
            SettingsCard {
                SettingSwitch(R.string.advanced_watch_apps, deps.options.watchApps) { on ->
                    deps.onOptions(deps.options.copy(watchApps = on))
                }
                HintText(
                    stringResource(
                        if (deps.options.watchApps) R.string.advanced_watch_apps_hint
                        else R.string.advanced_watch_apps_off_hint,
                    ),
                )
                if (deps.options.watchApps) {
                    val picked = deps.options.watchedApps.size
                    EntryRow(
                        icon = Page.WATCH_APPS.icon,
                        title = stringResource(R.string.advanced_watch_apps_pick),
                        hint = if (picked == 0) stringResource(R.string.entry_watch_apps_desc)
                        else stringResource(R.string.advanced_watch_apps_picked, picked),
                    ) { open(Page.WATCH_APPS) }
                    // 无障碍三态：BOUND 时什么都不画（别打扰）；没绑上时画一行**整行可点**的
                    // 引导行 —— 与「插件授权」页第三态同一形态：说明 + 点一下去系统设置，
                    // 不做灰按钮、不做"不可用"。
                    val a11yState = rememberAccessibilityState().state
                    if (a11yState != AccessibilityStatus.State.BOUND) {
                        // 先取 context 再进 lambda：onClick 不是 @Composable 上下文，
                        // 里面不能调 `LocalContext.current`（编译器会拒）。
                        val ctx = LocalContext.current
                        EntryRow(
                            icon = Page.ISLAND.icon,
                            title = stringResource(R.string.advanced_watch_apps_need_a11y),
                            hint = stringResource(
                                when (a11yState) {
                                    AccessibilityStatus.State.ENABLED_NOT_BOUND ->
                                        R.string.island_a11y_state_enabled_not_bound
                                    else -> R.string.island_a11y_state_off
                                },
                            ),
                        ) { openAccessibilitySettings(ctx) }
                    }
                }
            }
            // ③ 权限：只放真正的系统权限（用户 2026-10-25 纠偏口径）。
            SettingsCard {
                EntryRow(
                    icon = Page.COMPAT.icon,
                    title = stringResource(Page.COMPAT.title),
                    hint = stringResource(Page.COMPAT.entryHint),
                ) { open(Page.COMPAT) }
            }
            // ④ 应用内壁纸（+手动天气：两者都是"换个样子"）。同样用无标题卡，理由见 ①。
            SettingsCard {
                EntryRow(
                    icon = Page.APPEARANCE.icon,
                    title = stringResource(Page.APPEARANCE.title),
                    hint = stringResource(Page.APPEARANCE.entryHint),
                ) { open(Page.APPEARANCE) }
                EntryRow(
                    icon = Page.WEATHER.icon,
                    title = stringResource(Page.WEATHER.title),
                    // dsh241：入口**常驻**。关着时行内显示「已关闭」+ 怎么开 ——
                    // 入口消失 = 用户永远找不到怎么开回来（与插件空态同源）。
                    hint = if (deps.options.weatherEnabled) {
                        stringResource(Page.WEATHER.entryHint)
                    } else {
                        stringResource(R.string.weather_closed_hint)
                    },
                ) { open(Page.WEATHER) }
            }
            // ⑤ 界面模式：**阶段 3 才有**（要等玻璃材质性能实测），0.b 不画假开关。
            // ⑥ 关于与应用重置（重置是二级确认，见 `AboutPage` + `MainActivity` 的确认框）。
            SettingsCard {
                EntryRow(
                    icon = Page.ABOUT.icon,
                    title = stringResource(Page.ABOUT.title),
                    hint = stringResource(Page.ABOUT.entryHint),
                ) { open(Page.ABOUT) }
            }
        }

        Page.PHYSICS -> SubScreen(stringResource(page.title), back) {
            PhysicsPage(deps.options, deps.onOptions)
        }

        Page.VOICE -> SubScreen(stringResource(page.title), back) {
            VoicePage(
                options = deps.options,
                audioName = deps.audioName,
                onChanged = deps.onOptions,
                onPick = deps.onPickAudio,
                onPreview = deps.onPreviewAudio,
                loading = deps.audioLoading,
                failed = deps.audioFailed,
            )
        }

        Page.COMPAT -> SubScreen(stringResource(page.title), back) {
            CompatPage(
                options = deps.options,
                overlayAllowed = deps.overlayAllowed,
                onChanged = deps.onOptions,
                onGrantOverlay = deps.onGrantOverlay,
            )
        }

        Page.ABOUT -> SubScreen(stringResource(page.title), back) {
            AboutPage(
                onOpenReset = { open(Page.APP_RESET) },
                onOpenPrivacy = { open(Page.PRIVACY) },
            )
        }

        Page.PRIVACY -> SubScreen(stringResource(page.title), back) { PrivacyPage() }

        Page.WEATHER -> SubScreen(stringResource(page.title), back) {
            WeatherPage(deps.options, deps.onOptions)
        }

        Page.APPEARANCE -> SubScreen(stringResource(page.title), back) { AppearancePage() }

        // ② 灵动岛：整块 UI 在 `IslandSection`（总开关 + 三态无障碍状态行 + 免责声明），
        //    「进页先检测权限」由那段状态行完成 —— 它读系统已启用的无障碍服务列表。
        //
        // dsh229（用户原话 2026-11-21「灵动岛页面必须要变成一张卡片，这样子才能看得舒服」）：
        // **必须包 `SettingsCard`**。原因不是好看，是**颜色**：`PetTheme` 故意不 provide
        // `LocalContentColor`（见 PetTheme 里那条注释），而 `Card` 会 provide
        // `contentColorFor(containerColor)` —— 这里 containerColor 正好等于
        // `colorScheme.surface`，于是内容色拿到 `onSurface = TextPrimary`。
        // 裸放在 `SubScreen` 的 Column 里时没有这层 provide，`SettingSwitch` 的 label
        // 与 `island_a11y_title` 会画成**纯黑**（真机 `maxLum=15`，页面底色才 22）。
        // 与其他页一致：`CompatPage.kt:106` 也是 `SettingsCard { BootSection(...) }`（调用方包）。
        Page.ISLAND -> SubScreen(stringResource(page.title), back) {
            SettingsCard { IslandSection(options = deps.options, onChanged = deps.onOptions) }
        }

        // C7「解锁（打招呼）」：0.b 前置把它从 ComingSoon 空壳变成真页面（一个真开关）。
        Page.UNLOCK -> SubScreen(stringResource(page.title), back) {
            UnlockPage(options = deps.options, onChanged = deps.onOptions)
        }

        // 200 前台应用感知：**自画顶栏**（`SubScreenList`）⇒ 直接渲染，不许套 `SubScreen`
        // （双顶栏 + 两层滚动，dsh196 闪退形状；`Page.kt` 顶部那条约定说的就是这种页面）。
        Page.WATCH_APPS -> WatchedAppsScreen(
            selected = deps.options.watchedApps,
            onChange = { deps.onOptions(deps.options.copy(watchedApps = it)) },
            back = back,
        )

        // C5 应用重置：**自画顶栏**（`SubScreenList`，自带 ← + 标题 + 唯一 LazyColumn）
        // ⇒ 直接渲染，**不许**套 `SubScreen`。2026-12-04 真机 P0 就是套了它：
        // 两层竖直滚动 ⇒ 内层无限高约束 ⇒ 点进页面必闪退（与 dsh117/dsh120/dsh196 同形状）。
        Page.APP_RESET -> AppResetPage(onBack = back)

        else -> Unit
    }
}
