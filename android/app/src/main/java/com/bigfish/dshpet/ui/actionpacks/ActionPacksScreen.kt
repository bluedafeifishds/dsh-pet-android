package com.bigfish.dshpet.ui.actionpacks

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.AssetCatalog
import com.bigfish.dshpet.MergedBuiltinCatalog
import com.bigfish.dshpet.PetOverlayService
import com.bigfish.dshpet.R
import com.bigfish.dshpet.skin.PackPlan
import com.bigfish.dshpet.skin.PackVolume
import com.bigfish.dshpet.skin.RegistryParse
import com.bigfish.dshpet.skin.SkinCatalog
import com.bigfish.dshpet.skin.SkinPackRegistry
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.SettingsCard
import com.bigfish.dshpet.ui.SkinCacheResult
import com.bigfish.dshpet.ui.SkinPackDownloadCard
import com.bigfish.dshpet.ui.SubScreenList
import com.bigfish.dshpet.ui.VolumeInstall
import com.bigfish.dshpet.ui.copyToCache
import com.bigfish.dshpet.ui.formatBytes
import com.bigfish.dshpet.ui.installPackVolume
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「动作包补充」页（dsh246，真路由 `Page.ACTION_PACKS`，归资源 Tab）。
 *
 * 用户 2026-11-22 原话就是这一页的形状：
 * 「需要再建一个卡片：动作包补充（也可以直接放在"形象与皮肤"中，"装扮"的下面。）
 *  里面分别有"官方动作素材包"，"导入动作素材包"，"动作包资源管理界面"。」
 *
 * ## 三块各自的边界（别把职责混在一起）
 * - ① 官方动作素材包：**只负责"获取"**（下载 / 暂停 / 已完成状态 / 下载地址）。
 *   卸载不在这里 —— 管理已装的归 ③，一个动作只有一个入口（否则两个入口必然漂移）。
 * - ② 导入动作素材包：只认官方包里那种文件（`id = shenshen`）。
 *   ⚠️ **本批不支持任意第三方动作包**：动作表只从 `shenshen` 一个目录合并，
 *   别的 id 装进去只会变成第三方形象、动作永远不生效 ⇒ 提前拒掉，说「文件格式不支持」。
 *   文案与注释都**不许**写"将来支持任意包"（未实现项渲染）。
 * - ③ 动作包资源：列表 + 查看（只读动作清单）+ 卸载。
 *
 * ## 状态全部取自磁盘
 * 「下载已完成」= 7 卷都装过（卷名标记写在包目录内，卸载时跟目录一起删）。
 * 所以重启应用后状态不变、卸载后自动回到未下载态 —— 没有第二份状态可漂移。
 */
@Composable
internal fun ActionPacksScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    // 幂等：进程内只会真正 load 一次。
    remember { SkinStore.install(context) }

    val planState = remember {
        runCatching {
            context.assets.open(SkinPackRegistry.ASSET_PATH)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.map { SkinPackRegistry.parse(it) }
            .getOrElse { RegistryParse.Err("找不到素材包清单") }
    }
    val plan: PackPlan? = (planState as? RegistryParse.Ok)?.plan

    // 装/卸/导入之后 +1，让所有派生状态（完成态、目录大小、动作数）重新算一次。
    var refresh by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var importFlash by remember { mutableStateOf(false) }
    var confirmedUninstall by remember { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val dir = remember(refresh) { ActionPackStore.officialDir(context) }

    // ① 的状态（dsh247）：**从目录里实际有什么算出来**，不只看标记 —— 旧入口装进来的包没有标记。
    // 探测要碰几千个目录，放 IO 线程；探测期间界面显示「正在检查已装内容…」，不留空白。
    var presence by remember { mutableStateOf<ActionPackStore.PackPresence?>(null) }
    LaunchedEffect(refresh, plan) {
        val current = plan
        if (current == null) return@LaunchedEffect
        presence = withContext(Dispatchers.IO) {
            val probed = ActionPackStore.probe(dir, current.volumes)
            // 已确认七卷齐 ⇒ 补标记，下次进页面不用再扫一遍目录。
            if (probed is ActionPackStore.PackPresence.Complete) {
                ActionPackStore.backfill(dir, current.volumes)
            }
            probed
        }
    }
    val installed = remember(refresh) { dir.isDirectory }

    /**
     * 装一卷（① 与 ② 共用）：装成功后立刻补完成标记 —— 用户不该为"装过了但没记上"付第二次代价。
     * 文件名能对上清单里的卷名就记这一卷；对不上（用户自己打的整包）就把七卷全记上。
     */
    val installOne: suspend (File) -> VolumeInstall = { zip ->
        val result = installPackVolume(context, zip)
        if (result.ok) {
            val volumeName = plan?.volumes?.firstOrNull {
                PackVolume.fileNameOf(it.name).equals(zip.name, ignoreCase = true)
            }?.name
            if (volumeName != null) {
                ActionPackStore.recordVolume(dir, volumeName)
            } else {
                plan?.volumes?.forEach { ActionPackStore.recordVolume(dir, it.name) }
            }
            refresh++
        }
        result
    }

    // ③ 的数据：目录占用 + 这个包带来的动作（只读，装/卸/导入后重算）。
    var packActions by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var packBytes by remember { mutableStateOf(0L) }
    LaunchedEffect(refresh, installed) {
        if (!installed) {
            packActions = null
            packBytes = 0L
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            val builtin = AssetCatalog.load(context.assets)
            val skin = runCatching {
                SkinCatalog.build(context, ActionPackStore.OFFICIAL_ID, builtin.phrases)
            }.getOrNull()
            val actions = skin?.catalog?.clips.orEmpty()
                .filterNot { it.synthetic }
                .map { it.name.ifEmpty { it.id } to it.group }
            actions to ActionPackStore.dirBytes(dir)
        }
        packActions = loaded.first
        packBytes = loaded.second
    }

    fun installFiles(uris: List<android.net.Uri>) {
        if (uris.isEmpty() || busy) return
        busy = true
        scope.launch {
            // **主卷必须排在增补卷前面**：增补卷只能并入已有形象，先装它会直接报
            // "请先装主包"。文件选择器返回的顺序取决于系统/用户点选次序，不能信。
            // 按显示名排序即可：官方文件名里主卷带 `.core.`，增补卷是 `.extra1.` …
            val ordered = uris.sortedBy { displayNameOf(context, it).lowercase() }
            for (uri in ordered) {
                val copied = withContext(Dispatchers.IO) { copyToCache(context, uri) }
                val zip: File = when (copied) {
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
                // 先认身份再装：非官方包**不许**被装成"第三方形象"（那会污染形象列表、
                // 而它的动作又永远不生效，等于给用户一个假的"装好了"）。
                val declared = withContext(Dispatchers.IO) { ActionPackStore.declaredId(zip) }
                if (declared != ActionPackStore.OFFICIAL_ID) {
                    status = context.getString(R.string.action_packs_bad_format)
                    zip.delete()
                    busy = false
                    return@launch
                }
                status = context.getString(R.string.action_packs_import_busy, zip.name)
                val result = installOne(zip)
                if (!result.ok) {
                    status = result.label
                    zip.delete()
                    busy = false
                    return@launch
                }
                status = context.getString(R.string.action_packs_import_ok, zip.name)
                zip.delete()
            }
            busy = false
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        // 用户选中后直接返回：选空/取消 ⇒ 什么都不做。
        if (uris.isNotEmpty()) installFiles(uris)
    }

    SubScreenList(
        title = stringResource(R.string.action_packs_title),
        onBack = onBack,
        state = listState,
    ) {
        item(key = "official") {
            if (plan == null) {
                SettingsCard(title = stringResource(R.string.skin_pack_title)) {
                    Text(
                        text = stringResource(
                            R.string.skin_pack_unavailable,
                            (planState as? RegistryParse.Err)?.reason.orEmpty(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                    )
                }
            } else {
                when (val known = presence) {
                    // 还在扫目录：给一句话，别留白（用户会把空白当"没做"）。
                    null -> SettingsCard(title = stringResource(R.string.skin_pack_title)) {
                        Text(
                            text = stringResource(R.string.action_packs_checking),
                            style = MaterialTheme.typography.bodySmall,
                            color = PetPalette.TextSecondary,
                        )
                    }

                    is ActionPackStore.PackPresence.Complete -> SettingsCard(
                        title = stringResource(R.string.skin_pack_title),
                    ) {
                        Text(
                            text = stringResource(R.string.action_packs_done),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = PetPalette.Accent,
                        )
                        Text(
                            text = stringResource(R.string.action_packs_done_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = PetPalette.TextSecondary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }

                    // 装了一部分：告诉他还缺几卷，并且**只下缺的**（已装卷不下载也不重装）。
                    is ActionPackStore.PackPresence.Partial -> SkinPackDownloadCard(
                        only = known.missing.toSet(),
                        note = stringResource(
                            R.string.action_packs_partial_note,
                            known.present.size,
                            known.missing.size,
                        ),
                        installVolume = installOne,
                    )

                    is ActionPackStore.PackPresence.Absent -> SkinPackDownloadCard(
                        installVolume = installOne,
                    )
                }
            }
        }

        item(key = "url") {
            val page = plan?.core?.let { ActionPackStore.releasePageUrl(it.url) }.orEmpty()
            if (page.isNotEmpty()) {
                SettingsCard(
                    title = stringResource(R.string.action_packs_url_title),
                    hint = stringResource(R.string.action_packs_url_hint),
                ) {
                    // 长按可选 + 「复制链接」按钮：两条路都给，老人机也能复制。
                    SelectionContainer {
                        Text(
                            text = page,
                            style = MaterialTheme.typography.bodySmall,
                            color = PetPalette.Accent,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = {
                            clipboard.setText(AnnotatedString(page))
                            status = context.getString(R.string.action_packs_copied)
                        }) {
                            Text(stringResource(R.string.action_packs_copy))
                        }
                    }
                }
            }
        }

        item(key = "import") {
            SettingsCard(
                title = stringResource(R.string.action_packs_import_title),
                hint = stringResource(R.string.action_packs_import_hint),
            ) {
                if (importFlash) {
                    Text(
                        text = stringResource(R.string.action_packs_import_flash),
                        style = MaterialTheme.typography.labelSmall,
                        color = PetPalette.Accent,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                TextButton(
                    enabled = !busy,
                    onClick = { picker.launch(arrayOf("*/*")) },
                ) {
                    Text(stringResource(R.string.action_packs_import_pick))
                }
            }
        }

        item(key = "resources") {
            SettingsCard(title = stringResource(R.string.action_packs_res_title)) {
                if (!installed) {
                    Text(
                        text = stringResource(R.string.action_packs_res_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = PetPalette.TextPrimary,
                    )
                    Text(
                        text = stringResource(R.string.action_packs_res_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    TextButton(onClick = {
                        // 「去导入」= 滚到 ② 并让它的标题闪一下。
                        // 只滚不闪的话，一屏放得下时（`animateScrollToItem` 不动）用户会觉得点了没反应
                        // —— 这是本项目反复踩过的"点了没反应"族问题（见 dsh244）。
                        scope.launch {
                            listState.animateScrollToItem(IMPORT_INDEX)
                            importFlash = true
                            delay(FLASH_HOLD_MS)
                            importFlash = false
                        }
                    }) {
                        Text(stringResource(R.string.action_packs_res_go_import))
                    }
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = plan?.let { "${it.name} ${it.version}" }
                                    ?: stringResource(R.string.skin_pack_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = PetPalette.TextPrimary,
                            )
                            Text(
                                text = stringResource(R.string.action_packs_size, formatBytes(packBytes)) +
                                    " · " + if (packActions == null) {
                                    stringResource(R.string.action_packs_loading)
                                } else {
                                    stringResource(
                                        R.string.action_packs_action_count,
                                        packActions?.size ?: 0,
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = PetPalette.TextSecondary,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.action_packs_merged),
                            style = MaterialTheme.typography.labelMedium,
                            color = PetPalette.Accent,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { showActions = true }) {
                            Text(stringResource(R.string.action_packs_view))
                        }
                        TextButton(onClick = { confirmedUninstall = true }) {
                            Text(
                                text = stringResource(R.string.action_pack_uninstall),
                                color = PetPalette.TextSecondary,
                            )
                        }
                    }
                }
            }
        }

        item(key = "hint") {
            HintText(stringResource(R.string.action_packs_page_hint))
        }

        // 结果放在列表最后：导入成功时 ① 那张卡可能刚好被替换成"已完成"，提示跟着卡片走会丢。
        status?.let { message ->
            item(key = "status") { HintText(message) }
        }
    }

    if (showActions) {
        val actions = packActions.orEmpty()
        AlertDialog(
            onDismissRequest = { showActions = false },
            title = { Text(stringResource(R.string.action_packs_view_title, actions.size)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    if (actions.isEmpty()) {
                        Text(stringResource(R.string.action_packs_no_actions))
                    } else {
                        actions.forEach { (name, group) ->
                            Text(
                                text = name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = PetPalette.TextPrimary,
                            )
                            Text(
                                text = group,
                                style = MaterialTheme.typography.labelSmall,
                                color = PetPalette.TextSecondary,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showActions = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (confirmedUninstall) {
        AlertDialog(
            onDismissRequest = { confirmedUninstall = false },
            title = { Text(stringResource(R.string.action_pack_uninstall_confirm)) },
            text = { Text(stringResource(R.string.action_pack_uninstall_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmedUninstall = false
                    scope.launch {
                        val removed = withContext(Dispatchers.IO) {
                            SkinStore.removeWithFiles(ActionPackStore.OFFICIAL_ID)
                        }
                        // 删完必须让服务重扫：动作表是合并出来的，不重扫还会留着那些动作。
                        PetOverlayService.command(context, PetOverlayService.RESCAN_ASSETS)
                        status = context.getString(R.string.action_packs_uninstall_ok)
                        android.util.Log.i("ActionPacksScreen", "uninstall shenshen files=$removed")
                        refresh++
                    }
                }) { Text(stringResource(R.string.action_pack_uninstall)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmedUninstall = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** 「去导入」滚动到的位置：官方卡 / 下载地址 / 导入卡 / 资源卡 / 页脚。 */
private const val IMPORT_INDEX = 2

/** 标题闪一下的时长（与 dsh244 的闪蓝同量级，用户已经认得这个反馈）。 */
private const val FLASH_HOLD_MS = 550L

/**
 * SAF 的 `content://` 只在选择器返回时能问出文件名（用户点选顺序 ≠ 安装顺序）。
 * 问不到就退回 uri 字符串 —— 只用于排序，排序错了也只是多一次"请先装主包"的提示。
 */
private fun displayNameOf(context: android.content.Context, uri: android.net.Uri): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull() ?: uri.toString()
