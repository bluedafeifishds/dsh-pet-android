package com.bigfish.dshpet.ui.tab

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.PhrasePickPage
import com.bigfish.dshpet.ui.SubScreen
import com.bigfish.dshpet.ui.nav.AppDeps
import com.bigfish.dshpet.ui.page.PoolPage

/**
 * 互动池 Tab。
 *
 * 根屏就是整块互动池（`Page.POOL` 与 Tab 根是同一条路由，见 `Tab.rootPage`）。
 * `PHRASE_PICK`（选择台词）是它的子页 —— 从「碎碎念 → 碎碎念管理」进来。
 *
 * 第 0 期只搬位置、不动内容；第 1 期 B 负责按需求重排（顶部给「全部动作」分类列表等）。
 */
@Composable
fun PoolTab(page: Page?, open: (Page) -> Unit, back: () -> Unit, deps: AppDeps) {
    // dsh253：切形象后整页按 skinId 重建 —— 否则页内 `remember`（编辑中的台词、折叠状态等）
    // 会带着上一个形象的数据留在界面里。
    val context = androidx.compose.ui.platform.LocalContext.current
    val registry = androidx.compose.runtime.remember {
        runCatching { com.bigfish.dshpet.skin.SkinStore.install(context) }.getOrNull()
    }
    val skinFlow = androidx.compose.runtime.remember(registry) {
        registry?.state ?: kotlinx.coroutines.flow.MutableStateFlow(
            com.bigfish.dshpet.skin.SkinRegistry.State(),
        )
    }
    val skinState by skinFlow.collectAsState()
    androidx.compose.runtime.key(skinState.activeId) {
        when (page) {
            null -> SubScreen(
                title = stringResource(Page.POOL.title),
                onBack = null,
            ) {
                PoolPage(
                    options = deps.options,
                    pool = deps.pool,
                    builtinCount = deps.builtinCount,
                    onPool = deps.onPool,
                    onChanged = deps.onOptions,
                    onOpenPhrasePick = { open(Page.PHRASE_PICK) },
                )
            }

            Page.PHRASE_PICK -> SubScreen(
                title = stringResource(page.title),
                onBack = back,
            ) {
                PhrasePickPage(onPlay = deps.onSayPhrase)
            }

            // 路由表（Tabs.kt 的 Page.tab）保证这里到不了；留着让 when 穷尽。
            else -> Unit
        }
    }
}
