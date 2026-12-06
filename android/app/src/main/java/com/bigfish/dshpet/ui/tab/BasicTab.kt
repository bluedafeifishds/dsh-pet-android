package com.bigfish.dshpet.ui.tab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.ui.AppearanceCard
import com.bigfish.dshpet.ui.CardGap
import com.bigfish.dshpet.ui.InteractionPreferencesCard
import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.PetBackdropLayer
import com.bigfish.dshpet.ui.PetStatusHeader
import com.bigfish.dshpet.ui.PhysicsInteractionCard
import com.bigfish.dshpet.ui.ShortcutsCard
import com.bigfish.dshpet.ui.SkinSwitchCard
import com.bigfish.dshpet.ui.nav.AppDeps

/**
 * 基础 Tab —— **Tab 根容器**（0.b 重写）。
 *
 * ## 这个文件负责"首页长什么样"，卡片本体在 `ui/HomeScreen.kt`
 * - 这里只做三件事：读 [AppDeps]、决定**放哪几块、按什么顺序**、把回调接进去；
 * - 每一块卡片的实现（标题、行、开关）在 `ui/HomeScreen.kt` 里，那边**不决定首页有几张卡**。
 *   两个地方都能决定版面 = 同一个状态两个切面，必然漂移。
 *
 * ## 版面就是用户 2026-11-18 需求里的四条，顺序不许自己发明
 * 1. **桌宠的启动/暂停 + 切换形象**（内置形象 / 第三方形象两档；没有第三方时给导入指引）；
 *    「外观与状态」按需求原话「外观与状态调整在这个下面，包含在底下」紧跟在切换形象之后；
 * 2. **快捷操作**：立即喂一碗 / 生小鲸鱼；
 * 3. **互动偏好**；
 * 4. **物理与互动**：「详细参数」跳到高级 Tab 的同一页（跨 Tab 由导航层处理）。
 *
 * ## 刻意不在这页的东西
 * - 「高级配置中心」那 11 个入口：0.a 起归各自的 Tab（资源 / 互动池 / 插件 / 高级），
 *   首页再放一份就是两套入口；
 * - 「恢复默认」与版本号：归「高级 → 关于」（重置要做二级确认，不是首页一键能碰的）。
 *
 * ## 两个实现细节（别改回去）
 * - 宿主是 **`LazyColumn`**（和 0.a 的首页一样），卡片内部全是 `Column`。
 *   **绝不能在卡片里塞 `LazyColumn`** —— 设置页外壳是滚动容器，内层列表会拿到无限高约束直接崩（dsh117/dsh120）；
 * - 滚动位置用 `deps.homeListState`（活动级持有）：进子页/切 Tab 回来不跳回顶部。
 *
 * [page] 恒为 `null`：基础 Tab 名下没有 `Page`（`Tab.BASIC.rootPage == null`），
 * 参数留着只为 5 个 Tab 签名一致；[back] 同理（根屏没有上一层，不画返回箭头）。
 */
@Composable
fun BasicTab(page: Page?, open: (Page) -> Unit, back: () -> Unit, deps: AppDeps) {
    when (page) {
        null -> BasicHome(open, deps)
        // 基础 Tab 没有归属页面，走到这里说明有人往 Tab.BASIC 挂了 Page 却没接分支。
        else -> Unit
    }
}

/** 基础 Tab 的那一屏。卡片顺序全在这一个函数里，别在别处再排一次。 */
@Composable
private fun BasicHome(open: (Page) -> Unit, deps: AppDeps) {
    Box(Modifier.fillMaxSize()) {
        // 背景走统一入口（与子页同一层），将来接自定义图片只改那一处。
        PetBackdropLayer()
        LazyColumn(
            state = deps.homeListState,
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(CardGap),
        ) {
            // ① 状态 + 启动 / 暂停 / 停止（没有悬浮权限时这里先给授权卡）。
            item {
                PetStatusHeader(
                    runtime = deps.runtime,
                    overlayAllowed = deps.overlayAllowed,
                    onStartPause = deps.onStartPause,
                    onStop = deps.onStop,
                    onGrantOverlay = deps.onGrantOverlay,
                )
            }
            // ① 切换形象：内置形象 / 第三方形象两档，换形象即换皮肤。
            //    没有第三方形象时卡里给一条「去导入第三方形象」的指引；两条指路行**落点不同**
            //    （dsh246）：空态「去导入」→ 导入页（一步到位），非空「管理」→ 已导入页。
            item {
                SkinSwitchCard(
                    onImportThirdParty = { open(Page.SKIN_IMPORT) },
                    onManageThirdParty = { open(Page.IMPORTED_SKINS) },
                )
            }
            // ① 的尾巴：外观与状态（需求原话「外观与状态调整在这个下面，包含在底下」）。
            item { AppearanceCard(deps.options, deps.onOptions) }
            // ② 快捷操作：立即喂一碗 / 生小鲸鱼。
            item {
                ShortcutsCard(
                    enabled = deps.runtime.running,
                    hasCompanion = deps.companionCount > 0,
                    onFeed = deps.onFeed,
                    onSpawn = deps.onSpawn,
                )
            }
            // ③ 互动偏好。
            item {
                InteractionPreferencesCard(
                    options = deps.options,
                    companionCount = deps.companionCount,
                    onOptions = deps.onOptions,
                )
            }
            // ④ 物理与互动：「详细参数」→ 高级 Tab 的互动与物理页（同一页，不是副本）。
            item {
                PhysicsInteractionCard(
                    options = deps.options,
                    onOptions = deps.onOptions,
                    onOpen = open,
                )
            }
        }
    }
}
