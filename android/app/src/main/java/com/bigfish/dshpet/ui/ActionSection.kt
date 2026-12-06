package com.bigfish.dshpet.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetOverlayService
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.R
import com.bigfish.dshpet.actions.ActionCatalog
import com.bigfish.dshpet.actions.ActionClip
import com.bigfish.dshpet.actions.ActionConfig
import com.bigfish.dshpet.actions.ActionConfigStore
import com.bigfish.dshpet.actions.ActionMenu
import com.bigfish.dshpet.actions.ActionPurpose
import com.bigfish.dshpet.actions.ActionSelection
import com.bigfish.dshpet.actions.ActionSettings
import com.bigfish.dshpet.config.ConfigMigrator
import com.bigfish.dshpet.skin.SkinRegistry
import com.bigfish.dshpet.skin.SkinStore

/**
 * 状态自定义动作 —— 多槽位版（dsh116 首版 → dsh124「动作完善」）。
 *
 * 层级：**槽位 → 当前配置 → 新建/修改 → 勾选动作 → 保存**。
 *
 * dsh124 用户要求「完善动作」：之前只能配「闲置」一个状态，而他要能配置
 * 「闲置 / 闲置-超 5 分钟 / 左右边缘吸附」这些**不同状态**各自的动作。
 * 所以槽位从"写死 idle"扩成 6 个（见 `ActionConfig.KINDS`），每个槽位
 * **各自独立**地存多套配置、可切换、带自己的等待阈值。
 *
 * ## 三条数据红线（不要改回去）
 * 1. **过滤在数据层**：候选来自 `ActionCatalog.select(purpose)`——动作槽位排除喂食类，喂食槽位只留喂食类。
 * 2. **不画假控件**：喂食槽位只存配置，消费要等喂食模块接入，界面上**明写**这件事。
 * 3. **一个 LazyColumn 都不放**：本组件挂在设置页（`Column(verticalScroll)`）里，
 *    内层懒加载会拿到无限高度约束直接闪退（dsh117/dsh120 两次教训）。列表用 `Column`+`forEach`。
 *
 * ## dsh190：同一个组件服务两个 Tab，靠 [purpose] 分岔
 *
 * 用户 2026-11-20 把互动池顶部分成四个 Tab（文字编辑 / 图片编辑 / 动作 / 喂食），
 * ⇒ 「动作」Tab 只显示非喂食槽位，「喂食」Tab 只显示喂食槽位。
 *
 * **为什么要参数而不是复制一份组件**：配置读写、`sanitize`、`MAX_CLIPS`、槽位文案这些
 * 一旦有第二份实现，两份就会漂移（本项目已经因为"两份真源"栽过多次）。
 * 槽位清单仍然只有 `ActionConfig.KINDS` 一个真源，这里只是**按用途筛**它。
 *
 * @param purpose [ActionPurpose.ACTION]（默认）= 动作 Tab；[ActionPurpose.FEEDING] = 喂食 Tab。
 *   `ALL` 不适用（那是预览/诊断用的，界面不该出现"两个都显示"）。
 */
@Composable
fun ActionSection(purpose: ActionPurpose = ActionPurpose.ACTION) {
    val context = LocalContext.current
    val clips by PetRuntime.actionClips.collectAsState()
    // dsh253：动作配置跟着形象走。**必须订阅登记簿**：切形象后这一页要重建，
    // 否则 remember 里存的 skinId 会一直是旧值，界面继续显示上一个形象的动作配置。
    val registry = remember { runCatching { SkinStore.install(context) }.getOrNull() }
    val skinFlow = remember(registry) { registry?.state ?: MutableStateFlow(SkinRegistry.State()) }
    val skinState by skinFlow.collectAsState()
    val configDir = remember(skinState.activeId) {
        // 迁移失败时读老路径（与 Service 用同一个解析器，避免"界面空、服务有"的分裂）。
        ConfigMigrator.actionsDir(context.filesDir, skinState.activeId)
    }
    // 读配置也可能失败（文件损坏/权限异常）——失败就降级成空配置 + 一行提示，绝不让页面崩。
    val loaded = remember(configDir) {
        runCatching { ActionConfigStore(configDir).read() }
    }
    val store = remember(configDir) { ActionConfigStore(configDir) }
    var settings by remember(configDir) { mutableStateOf(loaded.getOrDefault(ActionSettings.EMPTY)) }
    var editing by remember(configDir) { mutableStateOf<ActionConfig?>(null) }
    // dsh251：选择器里最近一次被拒绝的原因（撞上限/全选超限）；下一次成功变更加清。
    var notice by remember(configDir) { mutableStateOf<PickerNotice?>(null) }
    var expanded by remember(configDir) { mutableStateOf(true) }

    // dsh190：槽位清单 = `ActionConfig.KINDS` 按用途筛（**一个真源 + 过滤**，不是第二份清单）。
    // 空列表在理论上不会出现（每种用途至少一个槽位），但仍然要兜底，否则 `first()` 会崩。
    val kinds = remember(purpose) {
        ActionConfig.KINDS.filter { ActionConfig.purposeOf(it) == purpose }
    }
    // 记住当前选中的槽位：**按 purpose 重置**，否则切成喂食 Tab 时会残留一个动作 Tab 的槽位，
    // 界面会出现"提示写着喂食、chip 一个都没选中"的怪状态。
    var slotKind by remember(purpose) {
        mutableStateOf(kinds.firstOrNull() ?: ActionConfig.KIND_IDLE)
    }

    // 组合函数里取资源要放在可组合作用域内：onClick 的 lambda 不是 @Composable。
    val newConfigName = stringResource(R.string.action_new_name)
    val slotLabels = kinds.associateWith { stringResource(slotLabelOf(it)) }
    val slotHints = kinds.associateWith { stringResource(slotHintOf(it)) }

    fun purposeOf(kind: String) = ActionConfig.purposeOf(kind)

    // dsh231：**读取路径也要 sanitize**（旧实现只在保存时过滤）。
    //
    // 场景：装了官方动作包又卸载 → `actionClips` 从 109 掉回 12，槽位里指向那 97 条
    // pack-only 动作的 id 就变成悬空 ⇒ 界面上是"点不动的空槽"。
    // 用户不点「保存」就永远不会被清掉，所以必须在读侧兜。
    //
    // 三条边界（别改成无条件洗）：
    // · `clips` 为空时**不洗**（服务还没 publish，洗一遍会把用户配置全抹掉）；
    // · 只改内存、不回写磁盘（下一次用户保存自然落盘，不替用户做删除动作）；
    // · `loaded` 失败时不动（读盘都坏了，别拿空列表当真相）。
    LaunchedEffect(clips, loaded) {
        if (loaded.isSuccess && clips.isNotEmpty()) {
            val cleaned = settings.copy(
                configs = settings.configs.map { config ->
                    config.copy(clipIds = ActionCatalog.sanitize(clips, purposeOf(config.kind), config.clipIds))
                },
            )
            if (cleaned != settings) settings = cleaned
        }
    }

    fun selectableClips(kind: String): List<ActionClip> =
        runCatching { ActionCatalog.select(clips, purposeOf(kind)) }.getOrDefault(emptyList())

    fun commit(next: ActionSettings) {
        settings = next
        runCatching { store.write(next) }
        // 保存后让服务立刻换用它（不重启宠物）。
        PetOverlayService.command(context, PetOverlayService.RELOAD_ACTIONS)
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (loaded.isFailure) {
            SettingsCard(title = stringResource(R.string.action_section_title)) {
                Text(
                    stringResource(R.string.action_load_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
            }
        }

        SettingsCard(title = stringResource(R.string.action_section_title)) {
            // ① 槽位选择：每个状态各自一份配置
            Text(
                stringResource(R.string.action_slot_pick),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
            Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                kinds.chunked(2).forEach { pair ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        pair.forEach { kind ->
                            FilterChip(
                                selected = slotKind == kind,
                                onClick = { slotKind = kind; editing = null; notice = null },
                                label = { Text(slotLabels.getValue(kind)) },
                            )
                        }
                    }
                }
            }
            Text(
                text = slotHints.getValue(slotKind),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
                modifier = Modifier.padding(top = 6.dp),
            )

            val current = settings.selectedFor(slotKind)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Text(
                    text = stringResource(
                        R.string.action_current,
                        current?.name ?: stringResource(R.string.action_current_none),
                        current?.clipIds?.size ?: 0,
                    ),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = { expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.action_collapse else R.string.action_expand))
                }
            }

            // ② 时间型槽位：等待多久才播（跟配置走，不用全局一个值）
            if (ActionConfig.isTimed(slotKind)) {
                val effective = current?.effectiveAfterSeconds()
                    ?: ActionConfig.defaultAfterSeconds(slotKind)
                SettingSlider(
                    // `SettingSlider` 的 label 收的是**资源 id**（Int），不要先 stringResource。
                    label = slotAfterLabelOf(slotKind),
                    valueText = formatSeconds(effective),
                    value = effective.toFloat(),
                    range = ActionConfig.MIN_AFTER_SECONDS.toFloat()..
                        ActionConfig.MAX_AFTER_SECONDS.toFloat(),
                    // 草稿态：拖动中只改本地，松手才落盘（dsh112 立的规矩）。
                    changed = { v ->
                        val next = v.toInt().coerceIn(
                            ActionConfig.MIN_AFTER_SECONDS, ActionConfig.MAX_AFTER_SECONDS,
                        )
                        val cfg = current
                        if (cfg != null) {
                            val updated = cfg.copy(afterSeconds = next)
                            settings = settings.copy(
                                configs = settings.configs.map { if (it.id == cfg.id) updated else it },
                            )
                        }
                    },
                    onFinished = { commit(settings) },
                )
                if (current == null) {
                    Text(
                        stringResource(R.string.action_after_needs_config),
                        style = MaterialTheme.typography.labelSmall,
                        color = PetPalette.TextSecondary,
                    )
                }
            }

            if (expanded) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                // ③ 已有配置：点一行 = 切换到它生效
                settings.configsFor(slotKind).forEach { cfg ->
                    ConfigRow(
                        cfg = cfg,
                        selected = cfg.id == current?.id,
                        onSelect = {
                            commit(
                                settings.copy(selected = settings.selected + (slotKind to cfg.id)),
                            )
                        },
                        onEdit = { editing = cfg; notice = null },
                    )
                }
                // ④ 新建
                OutlinedButton(
                    onClick = {
                        notice = null
                        editing = ActionConfig(
                            id = "cfg-" + System.currentTimeMillis().toString(36),
                            name = newConfigName,
                            kind = slotKind,
                        )
                    },
                    modifier = Modifier.padding(top = 4.dp),
                ) { Text(stringResource(R.string.action_new)) }
            }

            if (slotKind == ActionConfig.KIND_FEED) {
                // 只读诚实说明：喂食动作可以在这里挑好，但"什么时候播"由喂食模块决定。
                Text(
                    text = stringResource(R.string.action_feed_consume_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = PetPalette.TextSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        editing?.let { draft ->
            SettingsCard(title = stringResource(R.string.action_pick_title, draft.name)) {
                val candidates = selectableClips(draft.kind)
                // dsh251：平时只说"已选几个"；上限 200 平时**不展示**（用户不需要知道
                // 一个他永远碰不到的数），只有被拒绝时才把上限说出来。
                Text(
                    text = stringResource(R.string.action_pick_selected_count, draft.clipIds.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = PetPalette.TextSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
                notice?.let { n ->
                    Text(
                        text = if (n.atLimit) {
                            stringResource(R.string.action_pick_at_limit, ActionConfig.MAX_CLIPS)
                        } else {
                            stringResource(R.string.action_pick_group_exceeds, n.missing, n.free)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = PetPalette.Danger,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                ActionPicker(
                    clips = candidates,
                    selected = draft.clipIds,
                    onToggle = { id ->
                        when (val r = ActionSelection.toggle(draft.clipIds, id)) {
                            is ActionSelection.Outcome.Applied -> {
                                editing = draft.copy(clipIds = r.ids)
                                notice = null
                            }
                            is ActionSelection.Outcome.Rejected -> {
                                notice = PickerNotice(atLimit = true, missing = r.missing, free = r.free)
                            }
                        }
                    },
                    onSelectAll = { groupIds ->
                        when (val r = ActionSelection.selectGroup(draft.clipIds, groupIds)) {
                            is ActionSelection.Outcome.Applied -> {
                                editing = draft.copy(clipIds = r.ids)
                                notice = null
                            }
                            is ActionSelection.Outcome.Rejected -> {
                                notice = PickerNotice(atLimit = false, missing = r.missing, free = r.free)
                            }
                        }
                    },
                    onClearGroup = { groupIds ->
                        editing = draft.copy(clipIds = ActionSelection.clearGroup(draft.clipIds, groupIds))
                        notice = null
                    },
                    onFoldToggled = { notice = null },
                    onPreview = { id ->
                        PetOverlayService.command(
                            context, PetOverlayService.PREVIEW_CLIP, clipId = id,
                        )
                    },
                )
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { editing = null }) { Text(stringResource(R.string.action_cancel)) }
                    TextButton(
                        enabled = draft.clipIds.isNotEmpty(),
                        onClick = {
                            // 保存前在**数据层**再过滤一次：旧配置/手改 JSON/换形象都可能带进不该出现的 clip。
                            val clean = ActionCatalog.sanitize(
                                clips, purposeOf(draft.kind), draft.clipIds,
                            )
                            val saved = draft.copy(clipIds = clean)
                            val others = settings.configs.filterNot { it.id == saved.id }
                            commit(
                                settings.copy(
                                    configs = others + saved,
                                    selected = settings.selected + (saved.kind to saved.id),
                                ),
                            )
                            editing = null
                        },
                    ) { Text(stringResource(R.string.action_save)) }
                }
            }
        }
    }
}

/** 秒数显示：小于 60 秒显示秒，其余显示分钟（用户按分钟思考）。 */
private fun formatSeconds(seconds: Int): String =
    if (seconds < 60) "$seconds 秒" else "%d 分 %02d 秒".format(seconds / 60, seconds % 60)

/** 槽位 → 显示名资源。刻意不放进枚举（那是纯数据层，不该依赖 R）。 */
private fun slotLabelOf(kind: String): Int = when (kind) {
    ActionConfig.KIND_IDLE -> R.string.action_slot_idle
    ActionConfig.KIND_IDLE_LONG -> R.string.action_slot_idle_long
    ActionConfig.KIND_EDGE_LEFT -> R.string.action_slot_edge_left
    ActionConfig.KIND_EDGE_RIGHT -> R.string.action_slot_edge_right
    ActionConfig.KIND_CLICK -> R.string.action_slot_click
    else -> R.string.action_slot_feed
}

private fun slotHintOf(kind: String): Int = when (kind) {
    ActionConfig.KIND_IDLE -> R.string.action_slot_idle_hint
    ActionConfig.KIND_IDLE_LONG -> R.string.action_slot_idle_long_hint
    ActionConfig.KIND_EDGE_LEFT -> R.string.action_slot_edge_hint
    ActionConfig.KIND_EDGE_RIGHT -> R.string.action_slot_edge_hint
    ActionConfig.KIND_CLICK -> R.string.action_slot_click_hint
    else -> R.string.action_slot_feed_hint
}

private fun slotAfterLabelOf(kind: String): Int = when (kind) {
    ActionConfig.KIND_IDLE -> R.string.action_after_idle
    ActionConfig.KIND_IDLE_LONG -> R.string.action_after_idle_long
    else -> R.string.action_after_edge
}

@Composable
private fun ConfigRow(
    cfg: ActionConfig,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = (if (selected) "● " else "○ ") + cfg.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) PetPalette.Accent else MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.action_clip_count, cfg.clipIds.size),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
        TextButton(onClick = onEdit) { Text(stringResource(R.string.action_edit)) }
    }
}

/**
 * 动作选择器（勾选 + 预览），**按子分类折叠**（dsh190）。
 *
 * ## 折叠是用户反复强调的：两级菜单按分类分组
 *
 * 数据来自 `ActionMenu.groupClips(clips)` —— 它用的是 dsh188 那张从用户定稿 md 转录的分组表，
 * **这里不许再写第二份分类逻辑**（按名字猜分类已经在 `ActionMenu` 的 KDoc 里被明确禁止）。
 *
 * ## ⚠️ 仍然是 `Column` + `forEach`，不是 `LazyColumn`
 *
 * 本组件挂在**设置页**的 `Column(verticalScroll)` 里，内层 lazy 会拿到无限高约束直接闪退
 * （dsh117 / dsh120 两次教训，见文件顶注）。折叠面板不改变这条：**折叠只减少行数，不引入滚动容器**。
 *
 * ## 为什么默认**全部折叠**
 *
 * 9 个动作分组摊开有 85 行，混在设置页里会把它变成十几屏；默认全折叠时一屏就能看到"有哪几类、
 * 各几个"，用户点哪类展开哪类。**没有选"第一个展开"**：那会让"为什么第二个不是展开的"
 * 变成一个每次都要重新理解的问题，而且手指想点的组会被顶到屏幕外。
 */
@Composable
private fun ActionPicker(
    clips: List<ActionClip>,
    selected: List<String>,
    onToggle: (String) -> Unit,
    onSelectAll: (List<String>) -> Unit,
    onClearGroup: (List<String>) -> Unit,
    onFoldToggled: () -> Unit,
    onPreview: (String) -> Unit,
) {
    if (clips.isEmpty()) {
        Text(
            stringResource(R.string.action_empty_catalog),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
        return
    }
    // clips 每次重组都是新 list（上层 select 出来的），用它的身份做 key 会把折叠状态重置掉，
    // 所以 key 用**内容规模**：换形象/换用途时组结构变了才重建。
    val groups = remember(clips.size, clips.firstOrNull()?.id) { ActionMenu.groupClips(clips) }
    val folded = remember(clips.size, clips.firstOrNull()?.id) { mutableStateMapOf<String, Boolean>() }

    // 普通 Column：滚动交给最外层设置页（进来就崩的教训见类注释）。
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        groups.forEach { (groupName, items) ->
            val open = folded[groupName] ?: false
            val picked = items.count { it.id in selected }
            val groupIds = items.map { it.id }
            val allPicked = ActionSelection.isGroupAllSelected(selected, groupIds)
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // ⚠️ dsh251：「全选」按钮**不能**在展开/折叠的点击区域里 —— 否则点全选会把
                // 分类折起来。所以折叠手势只绑左边这一半（标题 + 计数），按钮是**兄弟节点**。
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            folded[groupName] = !open
                            // 提示只对"刚才那个分类"有意义：展开/折叠别的分类时清掉，
                            // 否则它会挂在一个不相干的分类下面，看起来像这个分类也有问题。
                            onFoldToggled()
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = (if (open) "▾ " else "▸ ") + groupName,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    // 每组带"已选/共几"：抽屉收起时也能看出自己在这一类挑过什么。
                    Text(
                        text = if (picked > 0) "$picked / ${items.size}" else "${items.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (picked > 0) PetPalette.Accent else PetPalette.TextSecondary,
                    )
                }
                // 空分类（理论上不该有）不渲染按钮：`isGroupAllSelected` 对空组返回 false，
                // 按钮会显示「全选」但点了什么都不发生 —— 那是最容易让人反复点的形状。
                if (items.isNotEmpty()) {
                    TextButton(onClick = {
                        // 全选只影响本分类；超上限由纯逻辑整体拒绝（不"选到上限为止"）。
                        if (allPicked) onClearGroup(groupIds) else onSelectAll(groupIds)
                    }) {
                        Text(
                            stringResource(
                                if (allPicked) R.string.action_pick_group_none else R.string.action_pick_group_all,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            if (!open) return@forEach
            items.forEach { clip ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onToggle(clip.id) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = (if (clip.id in selected) "☑ " else "☐ ") + clip.name,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = { onPreview(clip.id) }) {
                        Text(stringResource(R.string.action_preview))
                    }
                }
            }
        }
    }
}

/**
 * 选择器最近一次被拒绝的原因（dsh251）。
 *
 * 只存数字与种类，**文案在可组合作用域里用 `stringResource` 现取** ——
 * 在状态里存已翻译的 String 会让切语言后停在旧文案上。
 */
private data class PickerNotice(val atLimit: Boolean, val missing: Int, val free: Int)
