package com.bigfish.dshpet.ui.page

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.reset.AppResetController
import com.bigfish.dshpet.reset.AppResetJournal
import com.bigfish.dshpet.reset.ByteText
import com.bigfish.dshpet.reset.ResetAbort
import com.bigfish.dshpet.reset.ResetFailure
import com.bigfish.dshpet.reset.ResetOutcome
import com.bigfish.dshpet.reset.ResetPlan
import com.bigfish.dshpet.reset.ResetRow
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetTokens
import com.bigfish.dshpet.ui.SettingsCard
import com.bigfish.dshpet.ui.SubScreenList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「应用重置」二级页。
 *
 * ## 两级结构
 * 一级 = 关于页的入口行；二级 = 本页。本页那次「确认重置」就是最终确认
 * （不弹三级框、不要求点两次）——「2 级界面」这个说法本身已经把确认放在这里了。
 *
 * ## ★ 外壳：自画顶栏 + **单层**滚动（`SubScreenList`），调用方直接渲染、不许套 `SubScreen`
 *
 * 2026-12-04 真机 P0：本页原来自带 `Column(verticalScroll)`，而 `AdvancedTab` 又套了一层
 * `SubScreen`（它的内容区也是 `verticalScroll`）⇒ 内层拿到**无限高约束** ⇒ 点进页面 100%
 * `IllegalStateException: Vertically scrollable component was measured with an infinity maximum
 * height constraints` 闪退。与 `ImportedSkinsScreen`/`ActionPacksScreen`/`WatchedAppsScreen`
 * 是同一个坑（dsh117/dsh120/dsh196）。
 *
 * 所以**滚动只能有一层**，且必须归本页（"滚到底才能按"要读同一个滚动状态）：
 * 外壳用 `SubScreenList`（自带 ← + 标题 + 唯一 `LazyColumn`），`AdvancedTab` 里直接渲染。
 *
 * ## 防误触靠什么（不是靠多点一次）
 * ①入口在关于页里，不在任何 Tab 首屏；②按钮是列表**最后一项**，没滚到底（`canScrollForward`）
 * 按不了；③重置进行中拦截返回（但**不**阻止系统杀进程——`AppResetJournal` 会在下次启动兜住）。
 *
 * ## 为什么扫描放 IO
 * 形象包可能上万个文件、1.4 GB；主线程 `walkTopDown` 会掉帧/ANR。扫描结果只在页面停留期间
 * 缓存（体积不会自己变），进页面扫一次、重置后再扫一次。
 */
@Composable
fun AppResetPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val phase by AppResetController.state.collectAsState()
    var scan by remember { mutableStateOf<Scan?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pending by remember { mutableStateOf<AppResetJournal.Snapshot?>(null) }
    val listState = rememberLazyListState()

    // 235：离开页面时把 Done 状态收掉；下次进来应优先回到清单，而不是被结果卡占死。
    DisposableEffect(Unit) {
        onDispose {
            if (AppResetController.state.value is AppResetController.Phase.Done) {
                AppResetController.dismiss()
            }
        }
    }

    LaunchedEffect(phase) {
        if (phase is AppResetController.Phase.Running) return@LaunchedEffect
        val dir = context.applicationContext.filesDir
        val result = withContext(Dispatchers.IO) {
            Scan(
                rows = ResetPlan.rows(dir),
                unknown = ResetPlan.unknownTopLevel(dir).size,
            )
        }
        scan = result
        if (selected.isEmpty()) selected = result.rows.map { it.key }.toSet()
        pending = AppResetController.pending(context)
    }

    val total = scan?.rows?.sumOf { it.bytes } ?: 0L
    val scannedRows = scan?.rows.orEmpty()
    val nonSettingsKeys = scannedRows.map { it.key }.filter { it != "settings" }.toSet()
    val allNonSettingsSelected = nonSettingsKeys.isNotEmpty() && nonSettingsKeys.all { it in selected }
    val full = scannedRows.isNotEmpty() && scannedRows.all { it.key in selected }
    val selectedRows = scannedRows.filter { it.key in selected }
    val selectedBytes = selectedRows.sumOf { it.bytes }
    fun toggle(key: String, checked: Boolean) {
        val next = if (checked) selected + key else selected - key
        // 「应用设置」只在全选时随全选走；取消任何一项就一起取消 settings。
        selected = if (key != "settings" && !checked) next - "settings" else next
    }
    // 「滚到底才能按」：确认按钮是最后一项；`canScrollForward == false` = 已经在绝对底部。
    // ⚠️ 闭包里必须读 `listState.layoutInfo` 这个 **State**（不是普通 val），否则 derivedStateOf
    // 只会记住第一次组合时的值，按钮永远不亮（本页历史上真踩过）。
    // `totalItemsCount > 0` 用来挡"首帧还没测量"：那时 canScrollForward 也是 false。
    val reachedBottom by remember {
        derivedStateOf {
            listState.layoutInfo.totalItemsCount > 0 && !listState.canScrollForward
        }
    }
    val busy = phase is AppResetController.Phase.Running

    // 重置中不许退出页面（退出不会中断任务，拦的是"误触返回以为没事了"）。
    BackHandler(enabled = busy) { }

    SubScreenList(
        title = stringResource(R.string.page_app_reset),
        onBack = { if (!busy) onBack() },
        state = listState,
    ) {
        when (val p = phase) {
            is AppResetController.Phase.Running -> item(key = "running") {
                SettingsCard {
                    Text(
                        text = stringResource(R.string.reset_running),
                        style = MaterialTheme.typography.titleSmall,
                        color = PetTokens.Color.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            is AppResetController.Phase.Done -> {
                item(key = "done") { DoneCard(p.outcome) }
                item(key = "back_to_list") {
                    // 回到清单时把局部勾选集清空：否则 `selected` 非空会跳过 `LaunchedEffect`
                    // 的"默认全选"回填，残留的旧 key 会让确认按钮写成"重置选中的 0 项"，
                    // 甚至带着 settings 触发拒绝路径（dsh338 review F3）。
                    TextButton(onClick = {
                        selected = emptySet()
                        AppResetController.dismiss()
                    }) {
                        Text(stringResource(R.string.reset_back_to_list))
                    }
                }
                if (p.outcome.aborted || p.outcome.failed.isNotEmpty()) {
                    item(key = "retry") {
                        // 必须沿用上一次的勾选集：`start(context)` 不传 = 全选重置，
                        // 会把用户明确没勾的应用设置一起清掉（数据破坏级，review B1）。
                        TextButton(
                            onClick = {
                                AppResetController.start(context, AppResetController.lastSelection)
                            },
                        ) {
                            Text(stringResource(R.string.reset_retry))
                        }
                    }
                }
            }

            AppResetController.Phase.Idle -> {
                pending?.let { snapshot ->
                    item(key = "pending") {
                        SettingsCard(title = stringResource(R.string.reset_pending_title)) {
                            // 中止（没删任何东西）与"删了但没删完"是两种事实，不许共用一句 0 项的话。
                            if (snapshot.state == AppResetJournal.State.ABORTED) {
                                HintText(stringResource(R.string.reset_aborted))
                            } else {
                                HintText(stringResource(R.string.reset_pending_body, snapshot.failed.size))
                            }
                        }
                    }
                }

                item(key = "warn") {
                    SettingsCard {
                        HintText(stringResource(R.string.reset_warn))
                        Spacer(Modifier.height(PetTokens.Spacing.Xs))
                        HintText(stringResource(R.string.reset_kept_note))
                    }
                }

                item(key = "list") {
                    SettingsCard(title = stringResource(R.string.page_app_reset)) {
                        val current = scan
                        if (current == null) {
                            HintText(stringResource(R.string.reset_scanning))
                        } else if (current.rows.isEmpty()) {
                            HintText(stringResource(R.string.reset_nothing))
                        } else {
                            current.rows.forEach { row ->
                                ResetRowView(
                                    row = row,
                                    checked = row.key in selected,
                                    enabled = row.key != "settings" || allNonSettingsSelected,
                                    onChecked = { toggle(row.key, it) },
                                )
                            }
                            Spacer(Modifier.height(PetTokens.Spacing.Xs))
                            Text(
                                text = stringResource(
                                    R.string.reset_selected_total,
                                    selectedRows.size,
                                    ByteText.format(selectedBytes),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = PetTokens.Color.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (current != null && current.unknown > 0) {
                            Spacer(Modifier.height(PetTokens.Spacing.Xs))
                            HintText(stringResource(R.string.reset_unknown_note, current.unknown))
                        }
                    }
                }

                item(key = "confirm") {
                    Button(
                        onClick = { AppResetController.start(context, selected) },
                        enabled = reachedBottom && selectedRows.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (full) {
                                stringResource(
                                    R.string.reset_confirm_all,
                                    ByteText.format(selectedBytes),
                                )
                            } else {
                                stringResource(
                                    R.string.reset_confirm_selected,
                                    selectedRows.size,
                                    ByteText.format(selectedBytes),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 进页面扫一次的结果（体积不会自己变，重置后靠 [LaunchedEffect] 重扫）。 */
private data class Scan(
    val rows: List<ResetRow>,
    val unknown: Int,
)

@Composable
private fun ResetRowView(
    row: ResetRow,
    checked: Boolean,
    enabled: Boolean = true,
    onChecked: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = onChecked)
        Text(
            text = stringResource(row.label),
            style = MaterialTheme.typography.bodyMedium,
            color = PetTokens.Color.TextPrimary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (row.count > 0) {
                stringResource(R.string.reset_row_value, row.count, ByteText.format(row.bytes))
            } else {
                ByteText.format(row.bytes)
            },
            style = MaterialTheme.typography.bodySmall,
            color = PetTokens.Color.TextSecondary,
        )
    }
}

@Composable
private fun DoneCard(outcome: ResetOutcome) {
    SettingsCard {
        if (outcome.auditFindings.isNotEmpty()) {
            Text(
                text = "引用审计：" + outcome.auditFindings.joinToString("；"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(PetTokens.Spacing.Xs))
        }
        when {
            // 239/F5：中止有三种原因，**不许共用一句**。原来全说成"没能停下正在运行的桌宠"，
            // 可"勾选集不合法被拒"根本没跑拆除 —— 那是把两件事实说成一件。
            outcome.aborted -> HintText(
                stringResource(
                    when (outcome.abortReason) {
                        ResetAbort.REJECTED -> R.string.reset_abort_rejected
                        ResetAbort.TEARDOWN_FAILED -> R.string.reset_abort_teardown
                        else -> R.string.reset_abort_crashed
                    },
                ),
            )

            outcome.failed.isEmpty() -> {
                Text(
                    text = if (outcome.selectedCount > 0 &&
                        outcome.removedCount > outcome.selectedCount) {
                        stringResource(
                            R.string.reset_done_with_chain,
                            outcome.removedCount,
                            outcome.removedCount - outcome.selectedCount,
                            ByteText.format(outcome.releasedBytes),
                        )
                    } else {
                        stringResource(
                            R.string.reset_done,
                            outcome.removedCount,
                            ByteText.format(outcome.releasedBytes),
                        )
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = PetTokens.Color.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                // 239/F1：全选时"清单行数"与"真实删除项数"不是 1:1（characters 拆两行只删一个
                // target、空目录被过滤），差额要说出来，否则用户看到"选了 6 项、只清了 5 项"。
                if (outcome.selectedCount > outcome.removedCount) {
                    Spacer(Modifier.height(PetTokens.Spacing.Xs))
                    HintText(
                        stringResource(
                            R.string.reset_done_fewer,
                            outcome.selectedCount - outcome.removedCount,
                            outcome.removedCount,
                        ),
                    )
                }
                if (outcome.wasRunning) {
                    Spacer(Modifier.height(PetTokens.Spacing.Xs))
                    HintText(stringResource(R.string.reset_done_hint))
                }
            }

            else -> {
                Text(
                    text = stringResource(R.string.reset_partial, outcome.removedCount, outcome.failed.size),
                    style = MaterialTheme.typography.titleSmall,
                    color = PetTokens.Color.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(PetTokens.Spacing.Xs))
                outcome.failed.forEach { item ->
                    val reason = when (item.failure) {
                        ResetFailure.PERMISSION -> stringResource(R.string.reset_failed_reason_permission)
                        else -> stringResource(R.string.reset_failed_reason_unknown)
                    }
                    HintText(stringResource(item.label) + " · " + reason)
                }
            }
        }
    }
}
