package com.bigfish.dshpet.ui.page

// 外壳 / 卡片 / 配色等公共件都在 ui 包里（本文件是从那里拆出来的，所以按包导入）。
import com.bigfish.dshpet.ui.*

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.BuildConfig
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.R
import com.bigfish.dshpet.WeatherKind
import com.bigfish.dshpet.actions.ActionPurpose
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.PhraseCopy
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.PoolRepository
import com.bigfish.dshpet.pool.TtsQueue
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.VoiceBindingStore
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 互动池（P2.4 重构后的正文）。
 *
 * 结构：碎碎念三开关 + 节奏 → 9 个台词状态 → 欢迎语 → 恢复默认。
 *
 * 需求把 11 个台词状态列全了，但设置页**只显示 9 个**：`unlock` 归「解锁播放」页、
 * `app` 属阶段 3/7（用户 2026-10-25 拍板本轮不露）。图片事件的 5 个开关这一轮
 * **一个都不显示**——没有图片加载能力时画出来就是假开关，等 P2.5。
 */
@Composable
fun PoolPage(
    options: PetOptions,
    pool: InteractionPool,
    builtinCount: Int,
    onPool: (InteractionPool) -> Unit,
    onChanged: (PetOptions) -> Unit,
    // dsh167 / UB-34：碎碎念卡片里的【碎碎念管理】要能跳去台词管理。
    onOpenPhrasePick: () -> Unit = {},
) {
    // dsh118 互动池大改（四期 §五）：把这一页拆成**两个并列分类**——【文字编辑】与【图片编辑】，
    // 默认落在文字页。用户原话「随后单独分类出两项，分别是文字编辑与图片编辑」。
    // 拆分后的公共尾部（欢迎语 / 恢复默认）留在两页都可见的位置，避免"设置项消失"的错觉。
    var poolTab by remember { mutableStateOf(PoolTab.TEXT) }
    // 碎碎念默认收起（dsh119）：它是"设置一次就不管"的东西，不该占住文字编辑的开头。
    var rambleOpen by remember { mutableStateOf(false) }
    // dsh120：点某个状态的「编辑」→ 进入整页台词编辑器（左右分栏），而不是弹对话框。
    var phraseEditor by remember { mutableStateOf<PhraseState?>(null) }
    // dsh253：当前形象的台词来源（服务在换形象/启动时发布）。
    val phraseInfo by PetRuntime.skinPhraseInfo.collectAsState()

    // dsh121（用户 2026-11-08）：「给桌宠的**文字编辑窗口悬浮在互动池上面**感觉会好很多」。
    // → 不再 `return` 顶掉整页：互动池继续渲染在下面，编辑器以**独立窗口**浮在它上方
    //   （Dialog 自带遮罩，视觉上就是"浮在互动池上面"）。
    phraseEditor?.let { state ->
        // dsh257：一键沿用另一个形象的台词。来源每次现算（切形象/写字后立刻反映），只读不写；
        // 只复制 texts，不复制 hiddenBuiltin（那只对内置形象有意义）。
        val builtinName = stringResource(R.string.avatar_builtin_name)
        val skinEntries = SkinStore.state.collectAsState().value.entries.map { it.id to it.name }
        // `context` 在页面下方才声明，这里单独取一次（remember 的 lambda 里不能再调 Composable）。
        val appContext = LocalContext.current
        val copySources = remember(pool, phraseInfo.skinId, skinEntries, builtinName, state) {
            runCatching {
                PhraseCopy.sources(
                    filesDir = appContext.filesDir,
                    activeSkinId = phraseInfo.skinId,
                    skins = skinEntries,
                    builtinName = builtinName,
                )
                // 156 收窄：只列"这一栏确实有台词"的来源；复制也只动这一栏（见 PhraseCopy.applyForState）。
                    .filter { it.texts[state].orEmpty().isNotEmpty() }
            }.getOrDefault(emptyList())
        }
        PhraseEditorPage(
            state = state,
            initial = pool.phrasesOf(state).items,
            onSave = { items ->
                val config = pool.phrasesOf(state)
                onPool(pool.copy(phrases = pool.phrases + (state to config.copy(items = items))))
            },
            onExit = { phraseEditor = null },
            // dsh253：第三方形象没有自带台词、这个状态也还没写 ⇒ 提示（否则"不说话"像坏了）。
            showNoOwnPhrasesHint = phraseInfo.skinId != null &&
                !phraseInfo.hasOwnPhrases &&
                pool.phrasesOf(state).items.isEmpty(),
            copySources = copySources,
            currentTextCount = PhraseCopy.countTexts(pool, state),
            onCopyAll = { source ->
                // 确认已经在页面的对话框里做过（`currentTextCount > 0` 时必弹），这里 confirmed = true。
                PhraseCopy.applyForState(source, state, pool, confirmed = true)?.let(onPool)
            },
        )
    }
    SettingsCard(title = stringResource(R.string.pool_tabs_title)) {
        // 分类 chip 用 **FlowRow 自动换行**（dsh191，审查意见）。
        //
        // 为什么不是"两行 × 2 个"：那按数量硬编码，加第 5 个 Tab、换窄屏、或用户把系统字号调大，
        // 都会再撞一次裁切——而且下一次的形态更糟（没被裁掉、但挤得看不见字）。
        // FlowRow 按**可用宽度**换行，Tab 数量与字号都不再是问题。
        // 项目里已有两处用它（`ClickSoundSection` / `SettingsComponents.SettingChoice`），**没有引入新依赖**。
        val tabs = listOf(
            PoolTab.TEXT to R.string.pool_tab_text,
            PoolTab.IMAGE to R.string.pool_tab_image,
            PoolTab.ACTION to R.string.pool_tab_action,
            PoolTab.FEEDING to R.string.pool_tab_feeding,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEach { (tab, label) ->
                TabChip(stringResource(label), poolTab == tab) { poolTab = tab }
            }
        }
        HintText(
            text = stringResource(
                when (poolTab) {
                    PoolTab.TEXT -> R.string.pool_tab_text_hint
                    PoolTab.IMAGE -> R.string.pool_tab_image_hint
                    PoolTab.ACTION -> R.string.pool_tab_action_hint
                    PoolTab.FEEDING -> R.string.pool_tab_feeding_hint
                },
            ),
            modifier = Modifier.padding(top = 6.dp),
        )
    }

    if (poolTab == PoolTab.TEXT) {
        // dsh244：文字/图片混合播放（用户 2026-12-06：「在文字编辑那里会多出来一个开关，
        // 关掉后不生效」）。默认关 = 不改变现状；图片编辑页的事件规则**不受这个开关影响**。
        SettingsCard {
            SettingSwitch(R.string.pool_mixed_play, options.poolMixedPlay) {
                onChanged(options.copy(poolMixedPlay = it))
            }
            HintText(stringResource(R.string.pool_mixed_play_hint))
        }
        PoolPhraseSection(pool, onPool, onOpenEditor = { phraseEditor = it })
        // dsh130（用户 2026-11-14 原话）：「把互动池里「批量赋音」和 TTS 相关的灰色按钮解锁，
        // 移除那句「TTS 排在动作完善之后」的提示」。
        // 以前这里是 enabled=false 的占位（当时 :tts 只会出假音）；现在真引擎能出声了，
        // 按钮真的跑批：走 TtsQueue（按 UUID 配对、并发 2、结果回填 audioUri）。
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val ttsQueue = remember { TtsQueue(context, context.filesDir) }
        val ttsProgress by ttsQueue.progress.collectAsState()
        // dsh136：APK 不再内置模型 → 先问引擎到底就绪没有（"none"/"fake" 都是没就绪）。
        var ttsReady by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            ttsReady = runCatching { TtsClient(context).status() }
                .getOrDefault("none")
                .let { it != "none" && !it.startsWith("fake") }
        }
        val pendingCount = pool.phrases.values.sumOf { cfg ->
            cfg.items.count { !it.hasAudio && it.text.isNotBlank() }
        }
        // dsh137（用户原话）：「在导入 tts 的 zip 文件之前隐藏关于语音赋予/语音批量赋予、
        // 取消语音赋予等 tts 有关的内容，但保留导入语音」→ 未就绪时整张卡**不渲染**，
        // 只在下面留一行指路，避免用户看到一堆用不了的按钮。
        if (ttsReady) {
        SettingsCard(title = stringResource(R.string.pool_tts_card)) {
            androidx.compose.material3.OutlinedButton(
                onClick = {
                    val pending = pool.phrases.values.flatMap { cfg ->
                        cfg.items.filter { !it.hasAudio && it.text.isNotBlank() }
                    }
                    ttsQueue.start(pending) { id, relative ->
                        if (relative == null) return@start
                        // 回调来自 IO 线程：必须回主线程再改状态并落盘
                        // （dsh125 踩过"非主线程改 SnapshotStateList 被静默丢弃"）。
                        scope.launch(Dispatchers.Main) {
                            val cur = PoolRepository.current()
                            onPool(
                                cur.copy(
                                    phrases = cur.phrases.mapValues { (_, cfg) ->
                                        if (cfg.items.none { it.id == id }) {
                                            cfg
                                        } else {
                                            cfg.copy(
                                                items = cfg.items.map {
                                                    if (it.id == id) it.copy(audioUri = relative) else it
                                                },
                                            )
                                        }
                                    },
                                ),
                            )
                        }
                    }
                },
                enabled = ttsReady && pendingCount > 0 && !ttsProgress.running,
            ) {
                Text(stringResource(R.string.pool_tts_btn))
            }
            // dsh139（用户「语音生成中的时候看不到进度」）：批量队列给一条**实心进度条**，
            // 数据来自 `TtsQueue.progress`（StateFlow：jobs/finished/total/failed），
            // 不是"跑完才更新"——每完成一条 `markJob` 就 emit 一次。
            if (ttsProgress.running || ttsProgress.jobs.isNotEmpty()) {
                val total = ttsProgress.total.coerceAtLeast(1)
                val pct = (ttsProgress.finished.toFloat() / total).coerceIn(0f, 1f)
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { pct },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Text(
                    text = "${ttsProgress.finished}/${ttsProgress.total}" +
                        if (ttsProgress.failed > 0) "（失败 ${ttsProgress.failed}）" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = PetPalette.Accent,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Text(
                text = when {
                    ttsProgress.running -> stringResource(
                        R.string.pool_tts_hint_running, ttsProgress.finished, ttsProgress.total,
                    )
                    // dsh145（用户 2026-11-17）：「全部失败」和「部分失败」必须一眼分清，
                    // 而且部分失败要把**哪几句失败**念出来，不能只说"失败 3 条"。
                    ttsProgress.jobs.isNotEmpty() && ttsProgress.done == 0 && ttsProgress.failed > 0 ->
                        stringResource(R.string.pool_tts_all_failed)
                    ttsProgress.jobs.isNotEmpty() && ttsProgress.failed > 0 -> stringResource(
                        R.string.pool_tts_partial_failed,
                        ttsProgress.done,
                        ttsProgress.total,
                        ttsProgress.failedTexts.joinToString("、").ifBlank { "（${ttsProgress.failed} 条）" },
                    )
                    ttsProgress.jobs.isNotEmpty() -> stringResource(
                        R.string.pool_tts_hint_done, ttsProgress.finished,
                        ttsProgress.total, ttsProgress.failed,
                    )
                    pendingCount == 0 -> stringResource(R.string.pool_tts_hint_none)
                    else -> stringResource(R.string.pool_tts_hint, pendingCount)
                },
                style = MaterialTheme.typography.bodySmall,
                // 失败信息不再用"淡一点的红"，直接 Danger + 加粗，扫一眼就能看到。
                color = if (ttsProgress.failed > 0 && !ttsProgress.running) {
                    PetPalette.Danger
                } else {
                    PetPalette.TextSecondary
                },
                fontWeight = if (ttsProgress.failed > 0 && !ttsProgress.running) {
                    androidx.compose.ui.text.font.FontWeight.Bold
                } else {
                    null
                },
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        } else {
            // 未导入语音功能包：TTS 卡整块隐藏，只留一行指路。
            Text(
                text = stringResource(R.string.pool_tts_need_package),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        // 欢迎语归这里（用户 2026-10-25 任务1 之后从「权限与兼容性」搬来）：
        // 它本质是"桌宠出现时说一句话"，属台词范畴，不是系统权限。
        SettingsCard { WelcomeSection(options, onChanged) }
        // dsh119（用户 2026-11-08）：「顺手把碎碎念移动到最底下并按照流程加个折叠界面，
        // 不然感觉碎碎念界面太大了，尤其还是在文字编辑的顶部」。
        // → 碎碎念**移到文字编辑的最后**，并默认收起，卡头只留一行摘要。
        SettingsCard {
            val minMin = Math.round(pool.ramble.minSeconds / 60f)
            val maxMin = Math.round(pool.ramble.maxSeconds / 60f)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeader(stringResource(R.string.ramble_title))
                PetTextButton(
                    text = stringResource(if (rambleOpen) R.string.action_collapse else R.string.action_expand),
                    onClick = { rambleOpen = !rambleOpen },
                )
            }
            HintText(
                text = stringResource(
                    if (pool.ramble.auto) R.string.ramble_summary_on else R.string.ramble_summary_off,
                    minMin,
                    maxMin,
                ),
            )
            if (rambleOpen) {
                Spacer(Modifier.height(6.dp))
                RambleSection(pool, onPool, onOpenManager = onOpenPhrasePick)
                // 节奏滑块（原来的 20–60 秒与气泡停留）本质是"碎碎念多久说一次"，一起放这里。
                SpeechSection(options, builtinCount, onChanged, showToggle = false, showPhrases = false)
            }
        }
    } else if (poolTab == PoolTab.ACTION || poolTab == PoolTab.FEEDING) {
        // ⚠️ dsh246：动作包（下载 / 卸载 / 已装列表）**全在「资源 → 动作包补充」**。
        // 这里**一行动作包相关的东西都不许留** —— 用户 2026-11-20 的原话是
        // 「动作包要单独在一个槽位，不应该占第三方形象导入的位置」，11-22 又明确要求
        // 它是资源页里「形象与皮肤」卡下面的第 5 行。dsh245 曾把它挂在本分支顶部，
        // 那个方向是错的，已撤回。
        //
        // dsh190：**同一个组件、靠 `purpose` 分岔**，不复制第二份 ——
        // 配置读写、sanitize、MAX_CLIPS 这些一旦有两份就会漂移。
        //
        // ⚠️ **必须用 `key(poolTab)` 包起来**：两个 Tab 在 `if/else` 链里占的是同一个位置，
        // 不加 key 时 Compose 会把它们当成同一个可组合节点**复用**，于是 `editing`（正在编辑的草稿）
        // 会跟着穿过去 —— 真机实测就出现过"切到动作 Tab，屏幕上还挂着喂食 Tab 新建的草稿和它的折叠面板"。
        // key 一换 = 整段重建，草稿、槽位选择、展开状态全部回到该 Tab 自己的初始值。
        // 216：四类权重/动作间隔是全局偏好，放在按形象的动作配置之前，并明确“对所有形象生效”。
        ActionTempoCard(options, onChanged)
        // 「全部动作」/「全部喂食」总览（0.b）：用户要的 **3 步找到某个动作**（HANDOFF §五 ②）。
        // 只读展示（不写配置、不试播），实现在 `ui/page/PoolAllActions.kt` —— 本页只留这一个调用点。
        PoolAllActions(
            purpose = if (poolTab == PoolTab.FEEDING) ActionPurpose.FEEDING else ActionPurpose.ACTION,
        )
        key(poolTab) {
            ActionSection(
                purpose = if (poolTab == PoolTab.FEEDING) ActionPurpose.FEEDING else ActionPurpose.ACTION,
            )
        }
        // dsh140：语音功能包的导入入口**不在这里**——用户原话「我找了半天才发现在动作那，
        // 这位置反人类」。它属于音色范畴，已搬到 [VoicePage]（音色管理）里。
    } else {
        // P2.5 预备（用户 2026-10-25 挂机任务第 1 条）：5 个图片事件的开关 + 文件夹选择。
        // 只存 URI，不加载图片——所以组标题这里把"还没生效"写清楚，别让人以为选了图就能看见。
        SettingsCard {
            SectionHeader(stringResource(R.string.image_group_title))
            Spacer(Modifier.height(6.dp))
            HintText(stringResource(R.string.image_group_hint))
            // dsh243：图片设置**按形象**生效，界面必须写清归属 —— 否则用户切形象改完再切回，
            // 会以为设置串了（他之前就为「切过去了、还显示内置」纠结过一轮）。
            Spacer(Modifier.height(4.dp))
            HintText(stringResource(R.string.pool_image_scope_hint))
        }
        ImageEventSection(pool, onPool)
    }
    SettingsCard {
        HintText(stringResource(R.string.pool_reset_hint))
        // 重置是破坏性操作 ⇒ 危险色（1-b 起走通用按钮件，不再裸写 TextButton）。
        PetTextButton(
            text = stringResource(R.string.pool_reset),
            onClick = { onPool(InteractionPool.defaults()) },
            danger = true,
        )
    }
}

/**
 * 互动池的分类（dsh118 文字/图片，dsh122 加动作，**dsh190 加喂食**）。
 *
 * 顺序就是用户看到的顺序（用户 2026-11-20 原话：「"文字编辑"，"图片编辑"，"动作"，"喂食"（新增）」）。
 * **别把 FEEDING 挪回 ACTION 里面** —— 用户要的就是顶层分开、一眼能看直。
 *
 * ## ⚠️ 切 Tab 必须让内容**整段重建**（`key(poolTab)`）
 *
 * `ACTION` 与 `FEEDING` 在同一个 `if/else` 链的**同一个位置**，Compose 会把它们当成同一个可组合节点复用。
 * 那样 `ActionSection` 里的 `editing`（正在编辑的草稿）会跟着 Tab 一起穿过去 ——
 * 真机实测：在喂食 Tab 新建的草稿，切到动作 Tab 之后还挂在屏幕上，连它的折叠面板一起。
 * **所以两处缺一不可**：`key(poolTab)` 负责重建，`ActionSection(purpose=)` 负责语义。
 * 加第 5 个 Tab 时同样要套在 `key()` 里，别直接塞进链子。
 */
private enum class PoolTab { TEXT, IMAGE, ACTION, FEEDING }

/**
 * 分类切换用的小胶囊：选中态用主题强调色，未选中给描边（与设置页其它选择器同一口径）。
 */
@Composable
private fun TabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
    )
}
