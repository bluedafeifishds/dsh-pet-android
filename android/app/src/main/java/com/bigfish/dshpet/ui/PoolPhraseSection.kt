package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.PhraseBook
import com.bigfish.dshpet.R
import com.bigfish.dshpet.pool.AudioStore
import com.bigfish.dshpet.pool.ImageEvent
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.PhraseConfig
import com.bigfish.dshpet.pool.PhraseItem
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.PoolRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 互动池正文：每个台词状态一张紧凑卡片 = 一个开关 + 一行摘要 +「编辑」。
 *
 * 2026-10-25 清债指令第 3 条（用户原话）：
 * 「**立刻删除**互动池页面里旧版的"碎碎念"输入框卡片（与全局设置卡冲突）。
 *   其他状态（如生气、菜单）保留开关，把巨大的输入框折叠或改为弹窗编辑。」
 *
 * 所以这里做了两件事：
 * 1. `RAMBLE` 整个跳过——它已经有专门的全局设置卡（[RambleSection]），
 *    同一页出现两个碎碎念入口正是用户说的"冲突"。
 * 2. 其余状态的输入框收进弹窗：卡片上只留"已自定义 N 条 / 使用内置"，
 *    9 张卡不再各自撑开一个多行输入框，整页从一面文字墙变成可扫读的列表。
 */
@Composable
fun PoolPhraseSection(
    pool: InteractionPool,
    onPool: (InteractionPool) -> Unit,
    /** dsh120：非空时「编辑」改为进入**整页**台词编辑器（左右分栏），不再弹对话框。 */
    onOpenEditor: ((PhraseState) -> Unit)? = null,
) {
    for (state in PhraseState.settingsOrder) {
        if (state == PhraseState.RAMBLE) continue
        PhraseCard(state, pool, onPool, onOpenEditor)
    }
}

@Composable
private fun PhraseCard(
    state: PhraseState,
    pool: InteractionPool,
    onPool: (InteractionPool) -> Unit,
    onOpenEditor: ((PhraseState) -> Unit)? = null,
) {
    val config = pool.phrasesOf(state)
    var editing by remember { mutableStateOf(false) }
    // P4.5 第 6 条：逐条配音弹窗（只在有自定义台词时出现入口）
    var audioOpen by remember { mutableStateOf(false) }
    // dsh118（四期 §5.1「列表折叠化」）：默认收起，点「展开」预览前 3 条。
    // 用户要的是"可扫读的列表"：9 张卡各自摊开就是一堵文字墙（2026-10-25 已批评过）。
    var preview by remember { mutableStateOf(false) }
    // dsh248：内置台词的屏蔽清单弹窗（只有"正在用内置"的状态才需要这个入口）。
    var builtinOpen by remember { mutableStateOf(false) }
    // dsh256（用户 2026-11-28 验收 152 后）：「互动池处在第三方形象时还有内置台词（点击后
    // 显示内置桌宠的碎碎念）」。内置台词只属于**内置形象**；第三方形象下这块整块不渲染。
    //
    // ⚠️ **数据别删**：`PhraseConfig.hiddenBuiltin` 原样保留在 `PhrasePool.json` 里 ——
    // 切回内置形象还要用它。这里只是"当前形象不是内置 ⇒ `builtin` 取空"，于是
    // 屏蔽入口 / 恢复入口 / 内置预览 / "使用内置台词"摘要全部自然消失（都依赖 builtin 非空）。
    val phraseInfo by PetRuntime.skinPhraseInfo.collectAsState()
    val builtinSkin = phraseInfo.skinId == null
    // 内置台词（文本来自 VoiceLines，与录音 key 一一对应）。第三方形象下故意取空。
    val builtin = remember(state, builtinSkin) {
        if (builtinSkin) PhraseBook.builtinFor(state) else emptyList()
    }
    // 只认"确实存在于这个状态内置池里"的屏蔽项：素材换版后失效的条目不该继续算数。
    val hiddenBuiltin = remember(config, builtin) { config.hiddenBuiltin.filter { it in builtin } }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    SettingsCard {
        SettingSwitch(labelOf(state), config.enabled) { on ->
            // 走 PoolRules 统一入口（当前互斥已关闭：开关只改自己，不连带图片事件）。
            onPool(PoolRules.applyPhraseToggle(pool, state, on))
        }
        if (!config.enabled) return@SettingsCard

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 四期 §5.1：收起状态下同时显示"这个状态关联了几张图"，
            // 免得用户为了确认有没有配图去另一页翻。`ImageEvent.of(state)` 是现成的映射。
            val imageCount = ImageEvent.of(state).sumOf { event ->
                pool.imagesOf(event).let { cfg -> cfg.files.size }
            }
            Text(
                // dsh248：屏蔽了几条要**常显**在卡片上 —— 屏蔽错了的表现是"宠物突然不说话"，
                // 用户不会想到是这里，所以摘要行必须替他把线索摆在眼前。
                text = buildString {
                    if (imageCount > 0) {
                        append(summaryOf(config, builtinSkin))
                        append(" · ")
                        append(stringResource(R.string.pool_image_count, imageCount))
                    } else {
                        append(summaryOf(config, builtinSkin))
                    }
                    if (hiddenBuiltin.isNotEmpty()) {
                        append(" · ")
                        append(stringResource(R.string.pool_builtin_hidden_count, hiddenBuiltin.size))
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { preview = !preview }) {
                Text(stringResource(if (preview) R.string.action_collapse else R.string.action_expand))
            }
            // 「内置台词」只在"这一状态还没写自定义台词"时出现：写了自定义就不会再用内置，
            // 这时给它一个屏蔽内置的入口等于给用户一个不起作用的开关。
            if (config.items.isEmpty() && builtin.isNotEmpty()) {
                TextButton(onClick = { builtinOpen = true }) {
                    Text(stringResource(R.string.pool_builtin_manage))
                }
            }
            // 「配音」只在有自定义台词时出现：内置语料自带录音，不需要配。
            if (config.items.isNotEmpty()) {
                TextButton(onClick = { audioOpen = true }) {
                    Text(stringResource(R.string.pool_audio_open))
                }
            }
            TextButton(onClick = { if (onOpenEditor != null) onOpenEditor(state) else editing = true }) {
                Text(stringResource(R.string.pool_edit))
            }
        }
        // dsh248：内有屏蔽就**常显**一行 + 一键恢复。屏蔽错了的表现是"宠物突然不说话"，
        // 用户想不到来这里查，所以恢复入口不许藏进弹窗。
        if (hiddenBuiltin.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.pool_builtin_hidden_count, hiddenBuiltin.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    onPool(
                        pool.copy(
                            phrases = pool.phrases + (state to config.copy(hiddenBuiltin = emptyList())),
                        ),
                    )
                }) {
                    Text(stringResource(R.string.pool_builtin_restore_all))
                }
            }
        }
        // 全屏蔽 = 这个状态彻底不说话。必须写出来，否则用户只会觉得"坏了"。
        if (config.items.isEmpty() && builtin.isNotEmpty() && hiddenBuiltin.size >= builtin.size) {
            Text(
                text = stringResource(R.string.pool_builtin_all_hidden),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
        if (preview) {
            // 自定义优先，没自定义就预览内置的可见部分——两种都要让人"看一眼再决定改不改"。
            val lines = if (config.items.isNotEmpty()) {
                config.items.map { it.text }
            } else {
                pool.visibleBuiltin(state, builtin).orEmpty()
            }
            if (lines.isEmpty() && config.items.isEmpty() && builtin.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.pool_builtin_all_hidden),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            // 全屏蔽的提示在卡片上已经常显（见上面的 all_hidden），预览这里不再重复一遍。
            lines.take(3).forEach { line ->
                Text(
                    text = "· $line",
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            if (lines.size > 3) {
                Text(
                    text = stringResource(R.string.pool_more_lines, lines.size - 3),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
        if (!state.wired) {
            Text(
                text = stringResource(R.string.pool_not_wired_hint),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
    }
    if (editing) {
        PhraseListDialog(
            state = state,
            config = config,
            onDismiss = { editing = false },
            onSave = { items ->
                // ★ 列表直接产出带 id 的 PhraseItem：增删改都由 UI 自己做，
                //   这里**不再**用 mergeTexts 按文本反推 id —— 那正是"删中间一条
                //   会让后面所有 id 错位"的根源（P4.5 第 6 条）。
                onPool(pool.copy(phrases = pool.phrases + (state to config.copy(items = items))))
                editing = false
                // 被删掉的台词：它的录音不能留在私有目录里，否则每改一次文本就多一份垃圾。
                val removed = config.items.filter { old -> items.none { it.id == old.id } }
                if (removed.isNotEmpty()) {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            removed.forEach { AudioStore.delete(context.filesDir, it.audioUri) }
                        }
                    }
                }
            },
        )
    }
    if (audioOpen) {
        PhraseAudioDialog(
            state = state,
            items = config.items,
            onItems = { items ->
                onPool(pool.copy(phrases = pool.phrases + (state to config.copy(items = items))))
            },
            onDismiss = { audioOpen = false },
        )
    }
    if (builtinOpen) {
        BuiltinPhrasesDialog(
            state = state,
            builtin = builtin,
            hidden = hiddenBuiltin,
            onHidden = { next ->
                onPool(
                    pool.copy(
                        phrases = pool.phrases + (state to config.copy(hiddenBuiltin = next)),
                    ),
                )
            },
            onDismiss = { builtinOpen = false },
        )
    }
}

/**
 * 内置台词的屏蔽清单（dsh248）。
 *
 * 每行一句、右侧一个「屏蔽 / 恢复」；勾选即时生效（走 `onHidden` 更新池子），
 * 底部的「全部恢复」把这张卡一次性清空 —— 用户把内置全屏蔽之后唯一的救生索。
 *
 * 用 [PhraseState] 而不是下标做身份：列表只来自 `PhraseBook.builtinFor(state)`，
 * 顺序稳定；屏蔽集合本身按**文本**存（`PhraseConfig.hiddenBuiltin` 的注释里有理由）。
 */
@Composable
private fun BuiltinPhrasesDialog(
    state: PhraseState,
    builtin: List<String>,
    hidden: List<String>,
    onHidden: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val hiddenSet = remember(hidden) { hidden.toHashSet() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(labelOf(state)) + " · " + stringResource(
                    R.string.pool_builtin_dialog_title,
                    builtin.size,
                ),
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.pool_builtin_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).padding(top = 6.dp),
                ) {
                    itemsIndexed(builtin) { _, line ->
                        val isHidden = line in hiddenSet
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "· $line",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isHidden) {
                                    PetPalette.TextSecondary
                                } else {
                                    PetPalette.TextPrimary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    onHidden(if (isHidden) hidden - line else hidden + line)
                                },
                            ) {
                                Text(
                                    stringResource(
                                        if (isHidden) R.string.pool_builtin_show
                                        else R.string.pool_builtin_hide,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.pool_builtin_close)) }
        },
        dismissButton = if (hidden.isNotEmpty()) {
            {
                TextButton(onClick = { onHidden(emptyList()) }) {
                    Text(stringResource(R.string.pool_builtin_restore_all))
                }
            }
        } else {
            null
        },
    )
}

/**
 * 卡片上的摘要：自定义了几条，或者正在用内置。
 *
 * dsh256：第三方形象下**不许出现"使用内置台词"** —— 它压根不读内置语料；
 * 如实显示"已自定义 0 条"（"这个形象没有自带台词"的提示在台词编辑页顶部）。
 */
@Composable
private fun summaryOf(config: PhraseConfig, builtinSkin: Boolean): String {
    val custom = PhraseBook.clean(config.texts)
    return when {
        custom.isNotEmpty() -> stringResource(R.string.pool_custom_count, custom.size)
        builtinSkin -> stringResource(R.string.pool_using_builtin)
        else -> stringResource(R.string.pool_custom_count, 0)
    }
}

/**
 * 台词列表弹窗：**逐条**展示、编辑、删除、新增（P4.5 第 6 条 UI 部分）。
 *
 * 为什么从"一个大文本框、一行一条"改成列表：
 * 文本框每存一次都要靠 [PhraseItem.mergeTexts] 用文本内容反推"这行还是不是原来那条"，
 * 而文本是会变的（改错别字）——一旦猜错，那一条的 UUID 和配套录音就跟着错位。
 * 列表里每一行本身就是一条 `PhraseItem`，改文本 `copy(text=…)`、删就 `removeAt`、
 * 新增就 `create()`，**id 从头到尾不需要被推断**。
 *
 * 提交方式沿用老规矩：点「保存」才落盘，不在每次按键时写文件。
 */
@Composable
private fun PhraseListDialog(
    state: PhraseState,
    config: PhraseConfig,
    onDismiss: () -> Unit,
    onSave: (List<PhraseItem>) -> Unit,
) {
    // 本地草稿：增删改都只动这份，点保存才提交。
    val draft = remember { mutableStateListOf<PhraseItem>().also { it.addAll(config.items) } }
    // 正在编辑的行下标；-1 = 没有在编辑。新增走同一个编辑框，只是提交时 create。
    var editingIndex by remember { mutableStateOf(-1) }
    val editingNew = editingIndex == Int.MAX_VALUE

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(labelOf(state)) + " · " + draft.size)
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (draft.isEmpty()) {
                    Text(
                        text = stringResource(R.string.pool_item_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        itemsIndexed(draft, key = { _, item -> item.id }) { index, item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = item.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 4.dp),
                                )
                                // 配音状态一眼可见：有录音的条目前面不需要额外图标，
                                // 但删除时用户要知道"这条删了录音也会删"，所以给个提示色。
                                if (item.hasAudio) {
                                    Text(
                                        text = stringResource(R.string.pool_item_audio_mark),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PetPalette.TextSecondary,
                                    )
                                }
                                TextButton(onClick = { editingIndex = index }) {
                                    Text(stringResource(R.string.pool_item_edit))
                                }
                                TextButton(onClick = { draft.removeAt(index) }) {
                                    Text(stringResource(R.string.pool_item_delete))
                                }
                            }
                        }
                    }
                }
                TextButton(
                    onClick = { editingIndex = Int.MAX_VALUE },
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Text(stringResource(R.string.pool_item_add))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft.toList()) }) {
                Text(stringResource(R.string.speech_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.back)) }
        },
    )

    if (editingIndex >= 0) {
        val original = if (editingNew) null else draft.getOrNull(editingIndex)
        PhraseItemEditDialog(
            initial = original?.text.orEmpty(),
            isNew = editingNew,
            onDismiss = { editingIndex = -1 },
            onConfirm = { text ->
                val trimmed = text.trim()
                if (trimmed.isNotEmpty()) {
                    if (editingNew) {
                        draft.add(PhraseItem.create(trimmed))
                    } else {
                        val index = editingIndex
                        val item = draft.getOrNull(index)
                        if (item != null) {
                            // 只换文本，**id 与 audioUri 原样保留** —— 改错别字不该丢录音。
                            draft[index] = item.copy(text = trimmed)
                        }
                    }
                }
                editingIndex = -1
            },
        )
    }
}

/** 单条文本的编辑框（新增与修改共用）。 */
@Composable
private fun PhraseItemEditDialog(
    initial: String,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (isNew) R.string.pool_item_add else R.string.pool_item_edit))
        },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                minLines = 2,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Default,
                ),
                placeholder = { Text(stringResource(R.string.speech_phrases_hint)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draft) }) {
                Text(stringResource(R.string.speech_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.back)) }
        },
    )
}

/** 状态 → 文案资源。刻意不放进 `PhraseState`（那是纯数据层，不该依赖 R）。 */
internal fun labelOf(state: PhraseState): Int = when (state) {
    PhraseState.IDLE -> R.string.phrase_state_idle
    PhraseState.WALK -> R.string.phrase_state_walk
    PhraseState.EAT -> R.string.phrase_state_eat
    PhraseState.ANGRY -> R.string.phrase_state_angry
    PhraseState.RAMBLE -> R.string.phrase_state_ramble
    PhraseState.MENU -> R.string.phrase_state_menu
    PhraseState.WEATHER -> R.string.phrase_state_weather
    PhraseState.APP -> R.string.phrase_state_app
    PhraseState.UNLOCK -> R.string.phrase_state_unlock
    PhraseState.COMPANION -> R.string.phrase_state_companion
    PhraseState.CLICK -> R.string.phrase_state_click
    PhraseState.DRAG -> R.string.phrase_state_drag
}
