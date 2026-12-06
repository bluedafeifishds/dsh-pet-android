package com.bigfish.dshpet.ui.skins

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.PetOverlayService
import com.bigfish.dshpet.config.ConfigOrphans
import com.bigfish.dshpet.config.SkinConfigRetention
import com.bigfish.dshpet.R
import com.bigfish.dshpet.skin.SkinList
import com.bigfish.dshpet.skin.SkinResult
import com.bigfish.dshpet.skin.SkinRow
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.tts.VoiceBindingStore
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.SettingsCard
import com.bigfish.dshpet.ui.SubScreenList
import com.bigfish.dshpet.ui.skinVoiceLabel

/**
 * 「已导入的第三方形象」页（dsh245，用户 2026-11-22 ②）。
 *
 * 这一页**只有第三方卡片**：`rows.drop(1)` 的每一条一张卡（使用 / 启用停用 / 删除 / 音色绑定）。
 * 用户抱怨「已导入的第三方形象中还含有『内置形象（深蓝大肥鱼）』、『第三方形象-导入形象包』」——
 * 所以这里**不许出现** `BuiltinEntryCard`、导入卡或"去导入"以外的任何内置元素；
 * 空态时只给一张卡：「还没装第三方形象」+ 去导入（跳 `Page.SKIN_IMPORT`）。
 *
 * 外壳必须是 `SubScreenList`（自带 `LazyColumn`）：条目数量无上限，套 `SubScreen`
 * 会拿到无限高约束直接崩（dsh117/dsh120 的形状）。
 */
@Composable
internal fun ImportedSkinsScreen(onBack: () -> Unit, onImport: () -> Unit) {
    val context = LocalContext.current

    remember { SkinStore.install(context) }
    val state by SkinStore.state.collectAsState()

    var bindVersion by remember { mutableStateOf(0) }
    val bindings = remember(bindVersion) { VoiceBindingStore.load(context) }
    var bindingFor by remember { mutableStateOf<SkinRow?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    // dsh253：删除确认框的目标 + "同时清理台词和图片"勾选（默认不勾）。
    var deleteTarget by remember { mutableStateOf<SkinRow?>(null) }
    var purgeConfig by remember { mutableStateOf(false) }

    val rows = SkinList.rows(
        state = state,
        builtinTitle = stringResource(R.string.avatar_builtin_name),
        builtinHint = stringResource(R.string.avatar_builtin_hint),
    )

    // dsh253：无主配置（`files/config/<id>/` 有、登记簿里已经没有这个 id）。
    // 判据全在 `ConfigOrphans` 里（内置永远不算无主），UI 只负责"什么时候出现这一行"。
    val knownSkinIds = state.entries.mapNotNull { it.id }
    var orphanVersion by remember { mutableStateOf(0) }
    val orphans = remember(orphanVersion, knownSkinIds) {
        ConfigOrphans.orphans(context.filesDir, knownSkinIds)
    }
    var confirmClean by remember { mutableStateOf(false) }

    SubScreenList(
        title = stringResource(R.string.resource_avatar_imported_section),
        onBack = onBack,
    ) {
        if (rows.size <= 1) {
            item { EmptyCard(onInstall = onImport) }
        } else {
            items(rows.drop(1), key = { it.id ?: "" }) { row ->
                EntryCard(
                    row = row,
                    voiceLabel = skinVoiceLabel(context, bindings, row.id, declaredVoiceOf(row)),
                    onUse = {
                        val result = SkinStore.activate(row.id)
                        status = if (result is SkinResult.Fail) {
                            "${result.issue.code}：${result.issue.message}"
                        } else {
                            null
                        }
                    },
                    onBindVoice = { bindingFor = row },
                    onToggle = { enable ->
                        val result = SkinStore.setEnabled(row.id!!, enable)
                        if (result is SkinResult.Fail) {
                            status = "${result.issue.code}：${result.issue.message}"
                        }
                    },
                    onDelete = {
                        // dsh253：删除是**不可逆**的（连带 `files/characters/<id>/`），
                        // 所以先挂起确认；真正执行在确认框里（顺序见 `confirmDelete`）。
                        deleteTarget = row
                        purgeConfig = false
                    },
                )
            }
        }

        // 失败提示与"切换即生效"的说明放列表末尾：卡片本身只负责画，不夹带页面级状态。
        item {
            SettingsCard {
                Text(
                    text = status ?: stringResource(R.string.avatar_switch_pending),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status != null) PetPalette.Danger else PetPalette.TextSecondary,
                )
            }
        }

        // 已经装过的人也可能想再装一个：**这里只给指路，不兼职导入**（导入只有一处）。
        item {
            HintText(stringResource(R.string.resource_imported_more_hint))
        }

        // dsh253：无主配置的出口。**只有真的存在残留时才出现**（没有就不占位、不写"暂无"）。
        // 典型来源：删形象时没勾"同时清理"，或者想清理却不想再装一遍那个形象。
        if (orphans.isNotEmpty()) {
            item {
                SettingsCard {
                    TextButton(onClick = { confirmClean = true }) {
                        Text(
                            text = stringResource(
                                R.string.resource_orphan_clean_row,
                                orphans.size,
                                ConfigOrphans.humanBytes(orphans.sumOf { it.bytes }),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = PetPalette.TextSecondary,
                        )
                    }
                }
            }
        }
    }

    SkinVoiceBindHost(
        target = bindingFor,
        activeId = state.activeId,
        onDismiss = { bindingFor = null },
        onBound = {
            bindVersion++
            status = it
        },
    )

    // dsh253：清理无主配置（先 dry-run 列出 + 合计体积，确认后才删）。
    if (confirmClean && orphans.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { confirmClean = false },
            title = { Text(stringResource(R.string.resource_orphan_clean_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.resource_orphan_clean_body,
                        orphans.joinToString("、") { it.id },
                        ConfigOrphans.humanBytes(orphans.sumOf { it.bytes }),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    // 判据在纯函数里（内置永远不算无主），UI 不做第二套判断。
                    ConfigOrphans.delete(context.filesDir, knownSkinIds)
                    confirmClean = false
                    orphanVersion++ // 同屏刷新：删完这一行就该消失
                }) {
                    Text(
                        text = stringResource(R.string.resource_orphan_clean_confirm),
                        color = PetPalette.Danger,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClean = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // dsh253：删除确认框（现状是"一点即删"，这是独立缺陷，不只是配置去留的附属品）。
    // 默认**不勾**"同时清理"：先保证"更新形象不丢配置"这个更安全的场景。
    val pending = deleteTarget
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = {
                Text(stringResource(R.string.resource_delete_skin_title, pending.title))
            },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.resource_delete_skin_keep_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    // ⚠️ 勾选行必须**紧跟**"会保留"那句话：用户先读到保留，再看到"要清吗"，
                    // 逻辑才连得上（lead 指定，不许挪位置）。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = purgeConfig, onCheckedChange = { purgeConfig = it })
                        Text(
                            text = stringResource(R.string.resource_delete_skin_purge),
                            style = MaterialTheme.typography.bodySmall,
                            color = PetPalette.Danger,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending.id?.let { id ->
                        // ★ 删的正是正在用的：**先切回内置再删登记**（用户 2026-11-01 第 4 条）。
                        if (pending.active) SkinStore.activate(null)
                        // ① 先删素材（dsh231：连目录一起删，旧实现只摘登记簿 → 存量泄漏）。
                        val removed = SkinStore.removeWithFiles(id)
                        // ② 再按勾选决定配置去留（单一决策点，顺序不许反）。
                        val purged = SkinConfigRetention.afterSkinRemoved(
                            filesDir = context.filesDir,
                            skinId = id,
                            retention = if (purgeConfig) {
                                SkinConfigRetention.Retention.DELETE
                            } else {
                                SkinConfigRetention.Retention.KEEP
                            },
                        )
                        // ③ 最后通知服务重扫：内置形象的动作表来自"内置 + 剩下还装着的包"。
                        PetOverlayService.command(context, PetOverlayService.RESCAN_ASSETS)
                        android.util.Log.i(
                            "ImportedSkinsScreen",
                            "removed: id=$id files=$removed configPurged=$purged",
                        )
                        status = null
                    }
                    deleteTarget = null
                    purgeConfig = false
                }) {
                    Text(
                        text = stringResource(R.string.resource_delete_skin_confirm),
                        color = PetPalette.Danger,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}
