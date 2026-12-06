package com.bigfish.dshpet.ui.nav

import androidx.compose.foundation.lazy.LazyListState
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.RuntimeState
import com.bigfish.dshpet.pool.InteractionPool

/**
 * 5 个 Tab 需要的全部外部依赖，用**一个包**传下去。
 *
 * 为什么不是每个 Tab 各自一长串参数：`MainActivity.PetApp()` 里的状态与回调（设置流、
 * 悬浮窗启停、SAF 选音源、预览播放、台词播放）本来就是**活动级**的，不属于任何一个 Tab。
 * 每加一个 Tab 就往 `TabContainer` 的签名里塞 5 个参数，会让第 1 期并行时四个 agent
 * 全都要改同一行。⇒ 一个不可变的 `AppDeps`，第 1 期只读不改。
 *
 * **它是快照**：每次重组都会新建一个实例（`options` / `runtime` 是 `collectAsState` 的最新值），
 * 所以 Tab 内不要 `remember(deps)`，会把旧值缓存住。
 */
class AppDeps(
    val options: PetOptions,
    val runtime: RuntimeState,
    val overlayAllowed: Boolean,
    val companionCount: Int,
    val pool: InteractionPool,
    val builtinCount: Int,
    val audioName: String?,
    val audioLoading: Boolean,
    val audioFailed: Boolean,
    val homeListState: LazyListState,
    /** 设置唯一写入口（`MainActivity.save`）。 */
    val onOptions: (PetOptions) -> Unit,
    val onStartPause: () -> Unit,
    val onStop: () -> Unit,
    val onFeed: () -> Unit,
    val onSpawn: () -> Unit,
    val onGrantOverlay: () -> Unit,
    val onPool: (InteractionPool) -> Unit,
    val onPickAudio: () -> Unit,
    val onPreviewAudio: () -> Unit,
    /** 「选择台词」点一条就播它（气泡 + 语音同源）。 */
    val onSayPhrase: (String) -> Unit,
)
