package com.bigfish.dshpet.ui.tab

// 外壳 / 卡片 / 入口行这些公共件都在 ui 包里（本文件在 ui.tab 子包，所以按包导入）。
import com.bigfish.dshpet.ui.*

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.ui.nav.AppDeps
import com.bigfish.dshpet.ui.actionpacks.ActionPacksScreen
import com.bigfish.dshpet.ui.skins.BuiltinSkinsScreen
import com.bigfish.dshpet.ui.skins.ImportedSkinsScreen
import com.bigfish.dshpet.ui.skins.SkinImportScreen

/**
 * 资源 Tab：**4 个入口 + 3 个形象页**（dsh245 彻底拆页）。
 *
 * ## 这一版是什么
 * 用户 2026-11-22 逐字抱怨：「形象管理根本没有分离出来」——
 * 之前六个入口全指向同一个 `Page.AVATAR`，于是：
 * 「第三方资源导入」只是加个跳转开关、不管你导入成没成功都会进形象管理页；
 * 「已导入」里还混着内置形象；点「内置形象」又能看到第三方。
 *
 * ⇒ 现在拆成三条**互不重叠**的真路由：
 *
 * | 路由 | 页 | 只负责 |
 * |---|---|---|
 * | `Page.BUILTIN_SKINS` | `BuiltinSkinsScreen` | 内置形象（使用 / 音色绑定） |
 * | `Page.IMPORTED_SKINS` | `ImportedSkinsScreen` | 第三方卡片列表（使用/启用/删除/音色）+ 空态 |
 * | `Page.SKIN_IMPORT` | `SkinImportScreen` | 导入一件事（选文件 / 进度 / 失败 / 升降级确认） |
 *
 * ## 外壳形态（三页各不相同，别"统一"成一个）
 * - 内置形象：`SubScreen`（只有一张卡，不需要列表容器）；
 * - 已导入：`ImportedSkinsScreen` **自带 `SubScreenList`**（顶栏 + LazyColumn）⇒ 这里**不加**外壳；
 * - 导入：`SubScreen`（一张卡）。
 *
 * ## 用户 ①「返回直接回第三方形象、不回导入页」怎么实现
 * 装成功后 `SkinImportScreen` 回调 [onImported]，这里先 `back()`（把导入页从返回栈摘掉）
 * 再 `open(IMPORTED_SKINS)` ⇒ 返回链是 已导入 → 资源根，**不再经过导入页**。
 * 用两步而不是 `popUpTo` 是因为本层的导航能力只有 `open` / `back`（`TabContainer` 给的）；
 * 顺序不能反（先 `open` 再 `back` 会把刚压上去的已导入页弹掉）。
 *
 * ## 动作包也归这个 Tab（dsh246 修正了 dsh245 的错位）
 * 用户 11-22 的原话是「需要再建一个卡片：动作包补充（也可以直接放在"形象与皮肤"中，
 * "装扮"的下面）」⇒ 它是根屏第 5 行，落 `Page.ACTION_PACKS`。
 * dsh245 曾把这套 UI 搬到「互动池 → 动作」，那是理解错了 11-20 那句
 * 「不应该占第三方形象导入的位置」（不是"搬去动作 Tab"），已撤回。
 * **本文件只负责分派**；动作包的三块内容全在 `ui/actionpacks/ActionPacksScreen.kt`。
 *
 * ## 「多形象同频」本批不做、也不渲染
 * 它的语义（"改一个全改"）与数据（按形象存配置）都在阶段 2，现在画一行出来就是
 * 「未实现项渲染」——项目红线。所以这里**没有**占位行、也没有假开关。
 *
 * [deps] 目前用不到（资源 Tab 不需要活动级状态与回调），参数保留只为 5 个 Tab 签名一致。
 */
@Composable
fun ResourceTab(page: Page?, open: (Page) -> Unit, back: () -> Unit, deps: AppDeps) {
    when (page) {
        null -> ResourceRootScreen(open = open)

        // 三页**各自带外壳**（各自决定是 SubScreen 还是 SubScreenList），所以这里直接渲染，
        // **不许**再包一层 SubScreen —— 那是双顶栏 + 两层滚动（dsh196 闪退的形状）。
        Page.BUILTIN_SKINS -> BuiltinSkinsScreen(onBack = back)

        // 自带 `SubScreenList`（顶栏 + LazyColumn）。
        Page.IMPORTED_SKINS -> ImportedSkinsScreen(
            onBack = back,
            onImport = { open(Page.SKIN_IMPORT) },
        )

        // 导入页：成功回调负责"摘掉本页 + 落到已导入"。
        Page.SKIN_IMPORT -> SkinImportScreen(
            onBack = back,
            onImported = {
                back()
                open(Page.IMPORTED_SKINS)
            },
        )


        // 动作包补充（dsh246）：**自带 `SubScreenList`**（顶栏 + 列表），所以直接渲染。
        Page.ACTION_PACKS -> ActionPacksScreen(onBack = back)

        else -> Unit
    }
}
