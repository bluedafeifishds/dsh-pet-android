package com.bigfish.dshpet.ui.skins

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetOverlayService
import com.bigfish.dshpet.R
import com.bigfish.dshpet.skin.SkinInstaller
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.SettingsCard
import com.bigfish.dshpet.ui.SkinCacheResult
import com.bigfish.dshpet.ui.SkinPickRequest
import com.bigfish.dshpet.ui.SubScreen
import com.bigfish.dshpet.ui.copyToCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「导入形象包」页（dsh245，用户 2026-11-22 ①）。
 *
 * 这一页**只做导入这一件事**：选文件 → 复制 → 安装 → 结果（成功 / 失败 / 升级降级确认）。
 *
 * ## 三条导航语义（用户抱怨的原话直接落成行为）
 * 1. **装成功才跳**：回调 [onImported] 只在 `SkinInstaller.Result.Done` 分支里调用；
 *    失败、要确认、用户取消选择器 ⇒ 都留在本页，把原因写在卡片里。
 * 2. **跳过去时把本页从返回栈摘掉**：由调用方（`ResourceTab`）先 `back()` 再 `open(IMPORTED_SKINS)`，
 *    所以从已导入列表返回直接回资源根，**不会回到一个已经没用的导入页**。
 * 3. **点了「选择形象包」又没选就返回 ⇒ 什么都不发生**（`uri == null` 直接 return）。
 *
 * ## 为什么选择器要在 `LaunchedEffect` 里消费一次信号
 * 资源根的「导入形象包」那一行点了就该直接弹选择器（用户 ②：「点击即导入，不要再点一次导入按钮」）。
 * 信号来自 [SkinPickRequest]（进程内一次性交接，**不是** `rememberSaveable`：可保存状态会在
 * 旋转/切换深色后恢复，进页逻辑再跑一遍 ⇒ 选择器又弹一次）。
 * 顺序是"**先 consume() 清零，再 launch()**"⇒ 至多拉起一次。
 */
@Composable
internal fun SkinImportScreen(onBack: () -> Unit, onImported: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 幂等：进程内只会真正 load 一次。
    remember { SkinStore.install(context) }

    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<SkinInstaller.Plan?>(null) }
    var pendingDowngrade by remember { mutableStateOf(false) }

    fun install(zip: java.io.File, upgrade: Boolean = false, downgrade: Boolean = false) {
        busy = true
        status = context.getString(R.string.avatar_import_running, zip.name)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                SkinInstaller(context.filesDir, SkinStore.install(context))
                    .install(zip, acceptUpgrade = upgrade, acceptDowngrade = downgrade)
            }
            when (result) {
                is SkinInstaller.Result.Done -> {
                    status = context.getString(
                        R.string.avatar_installed,
                        result.entry.name,
                        result.entry.version,
                        result.entry.fileCount,
                    )
                    // dsh253：台词警告与"导入成功"**合成一条 Toast**（lead：两条连着弹只会看见最后一条）。
                    // 成功必定只说一条；警告做后缀，最多列前 2 条 + "等 N 条"。
                    val warnings = result.plan.manifest.phraseWarnings
                    if (warnings.isNotEmpty()) {
                        val shown = warnings.take(2).joinToString("；") { shortWarning(it) }
                        val suffix =
                            if (warnings.size > 2) "$shown 等 ${warnings.size} 条" else shown
                        android.widget.Toast.makeText(
                            context,
                            context.getString(
                                R.string.avatar_import_warnings_toast,
                                warnings.size,
                                suffix,
                            ),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                    SkinStore.reload()
                    // dsh228：**素材目录变了** ≠ 换形象。旧写法只在 `activeId == 装进去的 id` 时才发，
                    // 于是"装的是内置形象/别的形象"这条路径完全不动 —— 用户看到「装好了但全部动作没变」。
                    // 现在无条件请求重扫；服务侧重活放后台，且与 activeId 无关。
                    PetOverlayService.command(context, PetOverlayService.RESCAN_ASSETS)
                    busy = false
                    // ★ 只有这里会离开本页（用户 ①：装成功才跳）。
                    onImported()
                }

                is SkinInstaller.Result.NeedConfirm -> {
                    status = "${result.plan.confirm?.code}：${result.plan.confirm?.message}"
                    pending = result.plan
                    pendingDowngrade = result.plan.kind == SkinInstaller.Kind.DOWNGRADE
                    busy = false
                }

                is SkinInstaller.Result.Fail -> {
                    status = "${result.issue.code}：${result.issue.message}"
                    busy = false
                }
            }
        }
    }

    // OpenDocument 而不是 OpenDocumentTree：选的是**一个文件**，不需要目录权限。
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // 用户点了「选择形象包」但没选就返回 ⇒ 什么都不发生（不跳页、不写状态）。
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        status = context.getString(R.string.avatar_copying)
        scope.launch {
            val copied = withContext(Dispatchers.IO) { copyToCache(context, uri) }
            // dsh167 / UB-35：三种结局必须给不同文案，否则用户只看到含糊的"读取失败"。
            val zip = when (copied) {
                is SkinCacheResult.Ok -> copied.file
                SkinCacheResult.TooLarge -> {
                    status = context.getString(R.string.avatar_copy_too_large)
                    busy = false
                    return@launch
                }
                SkinCacheResult.Unreadable -> {
                    status = context.getString(R.string.avatar_copy_failed)
                    busy = false
                    return@launch
                }
            }
            install(zip)
        }
    }

    LaunchedEffect(Unit) {
        if (SkinPickRequest.consume()) picker.launch(arrayOf("*/*"))
    }

    SubScreen(title = stringResource(R.string.avatar_import_title), onBack = onBack) {
        SettingsCard(
            title = stringResource(R.string.avatar_import_title),
            hint = stringResource(R.string.resource_import_page_hint),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) {
                    Text(stringResource(R.string.resource_import_pick))
                }
            }
            if (status != null) {
                Text(
                    text = status.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
            }
            if (pending != null) {
                Text(
                    text = pending?.confirm?.message.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PetPalette.Accent,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val plan = pending ?: return@TextButton
                        pending = null
                        install(
                            plan.zip,
                            upgrade = plan.kind == SkinInstaller.Kind.UPGRADE,
                            downgrade = plan.kind == SkinInstaller.Kind.DOWNGRADE,
                        )
                    }) {
                        Text(
                            stringResource(
                                if (pendingDowngrade) R.string.avatar_confirm_downgrade
                                else R.string.avatar_confirm_upgrade,
                            ),
                        )
                    }
                    TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) }
                }
            }
        }

        // 说明"装完会发生什么"：本页不再负责切换，切到已导入页是自动的。
        SettingsCard {
            HintText(stringResource(R.string.resource_import_after_hint))
        }
    }
}

/**
 * dsh253：把一条台词警告压成能塞进 Toast 的短句。
 *
 * "``anger`` 不是台词状态名，你是不是想写 ``angry``？可用的有 idle / …" → 去掉"可用的有…"
 * 那截（列表长、Toast 会截断），保留"应该写什么"这一半。
 */
private fun shortWarning(warning: String): String {
    val cut = warning.indexOf("？可用的有").takeIf { it >= 0 }
        ?: warning.indexOf("（可用的有")
    return if (cut >= 0) warning.substring(0, cut) + (if (warning[cut] == '？') "？" else "，已忽略") else warning
}
