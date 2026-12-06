package com.bigfish.dshpet.ui

import android.content.Context
import android.util.Log
import android.widget.Toast
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.R
import com.bigfish.dshpet.pool.ImageCopy
import com.bigfish.dshpet.pool.ImageEvent
import com.bigfish.dshpet.pool.ImageImportPolicy
import com.bigfish.dshpet.pool.ImageOrphans
import com.bigfish.dshpet.pool.ImagePrune
import com.bigfish.dshpet.pool.ImageScan
import com.bigfish.dshpet.pool.ImageStore
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.LocalImage
import com.bigfish.dshpet.pool.PoolRepository
import com.bigfish.dshpet.pool.PoolRules
import com.bigfish.dshpet.pool.SafDocuments
import com.bigfish.dshpet.skin.SkinStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "ImageEventSection"

/**
 * 互动池正文的「图片事件」分组：全局库 + 5 个事件，每个一张卡片。
 *
 * ## P3 第 11 条（2026-10-31）：私有化 + 动图防线
 * 用户拍板的口径是「显示时优先私有副本 + 提示重新导入，**绝对不要强制重选**」：
 * ① 选目录/重新统计时，把目录里的图片**流式复制**进 `filesDir/images/<事件>/`
 *    （[ImageStore]），池子里同时记 `files`（SAF 原路径，老存档兼容）与 `local`（副本）；
 * ② 播放层永远优先 `local`（见 [PoolRules.playSource]），SAF 授权失效也不影响；
 * ③ 老存档只有 `files` 时照旧能播，卡片上多一行「需重新导入」的提示 + 一键补做。
 *
 * 静态图超 2048 在导入期做**单次有界解码**后重编码；动图超 60 帧 / 画布超 2048
 * 直接拒收并计数（不假装抽帧，理由见 [ImageStore] 与 [com.bigfish.dshpet.pool.ImageMedia]）。
 */
@Composable
fun ImageEventSection(pool: InteractionPool, onPool: (InteractionPool) -> Unit) {
    // 全局图片库排在最上面：它是所有事件的兜底，放底下会让人以为它只管最后那个事件。
    GlobalFolderCard(pool, onPool)
    for (event in ImageEvent.settingsOrder) {
        ImageEventCard(event, pool, onPool)
    }
    // dsh263：整页级的「清理无主图片」（跨所有栏，所以不塞进任何一栏）。
    ImageOrphansCard()
}

/**
 * 【清理无主图片】卡片（dsh263 / 160）。
 *
 * 安全规则全部在 [ImageOrphans] 里（"存在但读不出 ⇒ 拒绝执行"、"并集覆盖所有来源"）；
 * 这里只负责：**dry-run 先看** → 用户显式点清理 → 确认 → 真删 → 同屏刷新。
 * 0 个孤儿 ⇒ **整行不渲染**（与 151 的清理入口同一规矩）。
 * **本卡片不会自动执行删除**：只有用户点「清理」并二次确认才会删。
 */
@Composable
private fun ImageOrphansCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<ImageOrphans.Result?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf<ImageOrphans.Result.Ok?>(null) }

    fun rescan() {
        scope.launch {
            busy = true
            result = withContext(Dispatchers.IO) { ImageOrphans.scan(context.filesDir) }
            busy = false
        }
    }

    LaunchedEffect(Unit) { rescan() }

    when (val scanned = result) {
        null -> Unit
        is ImageOrphans.Result.Refused -> {
            // dsh150 文案红线：界面不出现 filesDir/私有目录/路径这类开发者措辞；路径只进 Log.
            val blockedPath = scanned.unreadableConfig
            if (blockedPath != null) Log.w("ImageOrphans", "config unreadable, cleanup refused: $blockedPath")
            SettingsCard(title = stringResource(R.string.image_orphans_title)) {
                Text(
                    text = stringResource(
                        if (blockedPath != null) R.string.image_orphans_refused
                        else R.string.image_orphans_refused_none,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.Danger,
                )
            }
        }
        is ImageOrphans.Result.Ok -> {
            if (scanned.files.isEmpty()) return@ImageOrphansCard
            SettingsCard(title = stringResource(R.string.image_orphans_title)) {
                Text(
                    text = stringResource(
                        R.string.image_orphans_found,
                        scanned.files.size,
                        formatBytes(scanned.bytes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
                Text(
                    text = stringResource(R.string.image_orphans_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
                TextButton(onClick = { confirming = scanned }, enabled = !busy) {
                    Text(stringResource(R.string.image_orphans_clean))
                }
            }
        }
    }

    confirming?.let { pending ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(stringResource(R.string.image_orphans_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.image_orphans_confirm_body,
                        pending.files.size,
                        formatBytes(pending.bytes),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = null
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) { ImageOrphans.clean(context.filesDir) }
                            val msg = when (outcome) {
                                is ImageOrphans.CleanResult.Deleted ->
                                    context.getString(
                                        R.string.image_orphans_done,
                                        outcome.count,
                                        formatBytes(outcome.bytes),
                                    )
                                is ImageOrphans.CleanResult.Refused ->
                                    context.getString(R.string.image_orphans_refused_none)
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            rescan()
                        }
                    },
                ) { Text(stringResource(R.string.image_orphans_confirm_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.image_copy_cancel)) }
            },
        )
    }
}

/** 导入进度的 UI 快照。只在主线程读写。 */
private data class ImportState(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val finished: Boolean = false,
    val imported: Int = 0,
    val animated: Int = 0,
    val skippedFrames: Int = 0,
    val skippedSize: Int = 0,
    val skippedLarge: Int = 0,
    val skippedOther: Int = 0,
)

/** 一次导入的最终结果（含扫描统计、逐类拒收计数与"该不该改配置/删旧文件"的决策）。 */
private class ImportResult(
    /** `null` = 目录读失败（与"空目录"区分，见 `SafDocuments.children`）。 */
    val scan: ImageScan?,
    val local: List<LocalImage>,
    val skippedFrames: Int,
    val skippedSize: Int,
    val skippedLarge: Int,
    val skippedOther: Int,
    /** 由 `ImageImportPolicy` 算出；`ABORT_*` 时调用方**不许**改配置。 */
    val decision: ImageImportPolicy.Decision,
)

/**
 * 【全局图片库】卡片（用户 2026-10-25 第二部分）。
 *
 * 用户原话的理由：「如果让用户给每个事件都手动选一次文件夹，操作成本太高」。
 * 所以这里选一次，5 个事件默认都吃它；某个事件想更精细再单独选。
 *
 * **故意没有开关**：它不是一项功能，只是兜底路径。给它开关会产生「全局库关着但某事件
 * 还在用它」这种说不通的状态。清空按钮就是它的"关"。
 */
@Composable
private fun GlobalFolderCard(pool: InteractionPool, onPool: (InteractionPool) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // dsh243：全局库的修剪要排除**当前正在编辑的形象**的旧引用，与事件 local 的两处
    // （`ImageEventSection` :431/:561）对齐。原来传 null（= 内置）会在第三方形象下把
    // 内置当"被替换方"，于是当前形象的旧全局副本清不掉（只影响垃圾回收，不误删数据）。
    val activeSkinId = PetRuntime.skinPhraseInfo.collectAsState().value.skinId
    var state by remember { mutableStateOf(ImportState()) }
    val folder = pool.globalFolderUri?.takeIf { it.isNotBlank() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // UB-05：**不在导入前清空旧配置**。读失败时旧列表必须原样保留
        // （删除红线①：数据源读失败 ⇒ 中止整次操作，不能当成"空目录"）。
        // 成功后才用新目录整体替换；旧副本由 prune 按"其它形象的并集"安全清理。
        startImport(
            context, scope, uri, ImagePrune.GLOBAL_KEY,
            excludeSkinId = activeSkinId,
            onProgress = { state = it },
            onResult = { result ->
                val latest = PoolRepository.pool.value
                onPool(
                    PoolRules.applyGlobalFolder(latest, uri.toString())
                        .copy(
                            globalFiles = result.scan?.images?.map { it.uri }.orEmpty(),
                            globalLocal = result.local,
                            globalIndex = 0,
                        ),
                )
            },
        )
    }
    SettingsCard(title = stringResource(R.string.image_global_title)) {
        Text(
            text = if (folder == null) {
                stringResource(R.string.image_global_none)
            } else {
                stringResource(R.string.image_picked, folderName(folder))
            },
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (folder == null) null else FontFamily.Monospace,
            color = PetPalette.TextSecondary,
        )
        if (folder != null) {
            if (pool.globalLocal.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.image_count, pool.globalLocal.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
                Text(
                    text = stringResource(
                        R.string.image_local_count,
                        pool.globalLocal.size,
                        pool.globalLocal.count { it.animated },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
            } else if (pool.globalFiles.isEmpty()) {
                Text(
                    text = stringResource(R.string.image_empty_folder),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
            }
        }
        ImportStatusLines(state)
        // UB-05：照片墙（只读）。有图才渲染；点格子才按 2048 有界加载原图。
        GlobalImageWall(pool = pool, filesDir = context.filesDir)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { picker.launch(null) }, enabled = !state.running) {
                Text(stringResource(if (folder == null) R.string.image_pick else R.string.image_change))
            }
            if (folder != null) {
                TextButton(
                    onClick = {
                        startImport(
                            context, scope, Uri.parse(folder), ImagePrune.GLOBAL_KEY,
                            excludeSkinId = activeSkinId,
                            onProgress = { state = it },
                            onResult = { result ->
                                val latest = PoolRepository.pool.value
                                onPool(
                                    latest.copy(
                                        globalFiles = result.scan?.images?.map { it.uri }.orEmpty(),
                                        globalLocal = result.local,
                                        globalIndex = 0,
                                    ),
                                )
                            },
                        )
                    },
                    enabled = !state.running,
                ) {
                    Text(
                        stringResource(
                            if (pool.globalLocal.isEmpty() && pool.globalFiles.isNotEmpty()) {
                                R.string.image_reimport
                            } else {
                                R.string.image_rescan
                            },
                        ),
                    )
                }
                TextButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                // 清空 = 解除引用 + **安全地**删私有副本：
                                // keep 取"其它配置仍引用的并集"；配置读不出来就一个文件都不删。
                                val keep = ImagePrune.keepFor(
                                    context.filesDir,
                                    ImagePrune.GLOBAL_KEY,
                                    excludeSkinId = activeSkinId,
                                )
                                if (keep == null) {
                                    Log.w("ImageEventSection", "global clear: config unreadable, skip prune")
                                } else {
                                    ImageStore.pruneEvent(context.filesDir, ImagePrune.GLOBAL_KEY, keep)
                                }
                            }
                        }
                        onPool(
                            PoolRules.applyGlobalFolder(pool, null)
                                .copy(globalFiles = emptyList(), globalLocal = emptyList(), globalIndex = 0),
                        )
                    },
                    enabled = !state.running,
                ) { Text(stringResource(R.string.image_clear)) }
            }
        }
        Text(
            text = stringResource(R.string.image_global_hint),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }
}

@Composable
private fun ImageEventCard(
    event: ImageEvent,
    pool: InteractionPool,
    onPool: (InteractionPool) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(ImportState()) }
    // dsh259/dsh265：一键沿用图片（选来源 → 选模式「覆盖/新增」→ 结果按三态提示）。
    var copyOpen by remember { mutableStateOf(false) }
    var copyMode by remember { mutableStateOf<ImageCopy.Source?>(null) }
    // dsh266：覆盖模式的**二次确认**（用户按下"覆盖"之前必须先看到"原来的会被删除"）。
    var confirmOverwrite by remember { mutableStateOf<ImageCopy.Source?>(null) }
    val config = pool.imagesOf(event)
    val eventKey = event.key

    // 来源列表：其它形象里**这一栏有私有图片**的（只有 SAF 外部目录的不列，因为复制不了）。
    val activeSkinId = PetRuntime.skinPhraseInfo.collectAsState().value.skinId
    val builtinName = stringResource(R.string.avatar_builtin_name)
    val skins = SkinStore.state.collectAsState().value.entries.map { it.id to it.name }
    val copySources = remember(pool, activeSkinId, skins, builtinName, event) {
        runCatching {
            ImageCopy.sources(context.filesDir, activeSkinId, skins, builtinName, event)
        }.getOrDefault(emptyList())
    }

    fun applyCopy(source: ImageCopy.Source, mode: ImageCopy.Mode) {
        val result = ImageCopy.applyForEvent(
            from = source.pool,
            event = event,
            to = pool,
            filesDir = context.filesDir,
            mode = mode,
            confirmed = true,
        ) ?: return
        onPool(result.pool)
        val msg = when {
            // 一张都没写成功 ⇒ 什么都没改，**不许说"复制成功 0 个"**。
            result.refusedNoCopy ->
                context.getString(R.string.image_copy_refused, result.skippedMissing)
            result.sourceHadNothing -> context.getString(R.string.image_copy_nothing)
            // 覆盖模式部分失败：旧图已被删，必须同时报"没复制成功 N 张"和"原来的 M 张已删除"。
            mode == ImageCopy.Mode.OVERWRITE && result.skippedMissing > 0 ->
                context.getString(
                    R.string.image_copy_overwrite_partial,
                    result.copied,
                    result.skippedMissing,
                    result.deletedOld,
                )
            // 三态（用户原话）：全部相同 / 部分相同 / 全部新增。**"失败"这个词不许出现**。
            mode == ImageCopy.Mode.MERGE && result.copied == 0 && result.duplicated > 0 ->
                context.getString(R.string.image_copy_all_same)
            mode == ImageCopy.Mode.MERGE && result.copied > 0 && result.duplicated > 0 ->
                context.getString(R.string.image_copy_partial, result.copied, result.duplicated)
            else -> context.getString(R.string.image_copy_done, result.copied)
        }.let { base ->
            if (result.skippedMissing > 0 && mode == ImageCopy.Mode.MERGE) {
                base + " " + context.getString(R.string.image_copy_skipped_suffix, result.skippedMissing)
            } else {
                base
            }
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    // 每个事件一个 launcher：独立、无共享 pending 状态，省掉「现在该写进哪张卡」的变量。
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // UB-05：**导入成功后才替换配置**。读失败时旧列表必须原样保留
        // （删除红线①：读失败 = 中止整次操作，不许当成空目录）。
        startImport(
            context, scope, uri, eventKey,
            excludeSkinId = activeSkinId,
            onProgress = { state = it },
            onResult = { result ->
                val latest = PoolRepository.pool.value
                val scan = result.scan
                if (scan != null) {
                    onPool(
                        latest.copy(
                            images = latest.images + (
                                event to latest.imagesOf(event).copy(
                                    folderUri = uri.toString(),
                                    fileCount = scan.fileCount,
                                    files = scan.images.map { it.uri },
                                    local = result.local,
                                    ignored = scan.ignored,
                                    index = 0,
                                )
                                ),
                        ),
                    )
                }
            },
        )
    }

    SettingsCard {
        SettingSwitch(labelOf(event), config.enabled) { on ->
            // 走 PoolRules 统一入口（当前互斥已关闭：开关只改自己，不连带台词池）。
            onPool(PoolRules.applyImageToggle(pool, event, on))
        }
        val own = config.folderUri?.takeIf { it.isNotBlank() }
        val fromGlobal = PoolRules.usesGlobal(pool, event)
        // 有私有副本、但没配外部目录：图是真的有、也真的会播（`dsh279`）。
        // 这时写「还没选文件夹」或「将使用全局图片库」都是错话 —— 只报张数，别解释来源。
        val localOnly = own == null && config.local.isNotEmpty()
        // 状态行说的是「这个事件**实际**用什么」，不是「这个事件自己配了什么」——
        // 回退到全局库时若还写「还没选文件夹」，用户会以为他选全局库没生效（他 2026-10-25 的原话）。
        Text(
            text = when {
                own != null -> stringResource(R.string.image_picked, folderName(own))
                localOnly -> stringResource(
                    R.string.image_local_count,
                    config.local.size,
                    config.local.count { it.animated },
                )
                fromGlobal -> stringResource(R.string.image_uses_global)
                else -> stringResource(R.string.image_not_picked)
            },
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (own != null) FontFamily.Monospace else null,
            color = if (fromGlobal) PetPalette.AccentMenu else PetPalette.TextSecondary,
        )
        // 统计结果只在「自己配了目录」时显示：全局库的统计不往每个事件上复制（会变成 5 份副本）。
        if (own != null) {
            when {
                config.local.isNotEmpty() -> {
                    Text(
                        text = stringResource(R.string.image_count, config.fileCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                    )
                    Text(
                        text = stringResource(
                            R.string.image_local_count,
                            config.local.size,
                            config.local.count { it.animated },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                    )
                }
                config.fileCount > 0 -> Text(
                    text = stringResource(R.string.image_count, config.fileCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
                // 选了目录但一张图都没有：必须说清楚，否则用户会以为是功能没生效。
                else -> Text(
                    text = stringResource(R.string.image_empty_folder),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
            }
            if (config.ignored.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.image_ignored, config.ignored.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
            }
            if (config.fileCount >= com.bigfish.dshpet.pool.ImageConfig.MAX_FILES) {
                Text(
                    text = stringResource(
                        R.string.image_truncated,
                        com.bigfish.dshpet.pool.ImageConfig.MAX_FILES,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
            }
        }
        ImportStatusLines(state)
        // 注意：dsh259 原先在这里**另画一行**「已存进 App N 张」（`own == null && local 非空`）。
        // dsh279 把这一态并进上面的**状态行**（`localOnly` 分支）后，两处条件完全等价，
        // 再留着就会同一张卡片出现两行一模一样的字 —— 所以这里不再重复画。
        // 这一态仍然必须显示张数（dsh259 的原始要求：别让用户"复制成功但页面没变化"）。
        // dsh259：这一栏只有外部目录图（`files`）而没有私有副本时，**明确说复制不了**，
        // 不许让用户以为"复制成功了 0 张"。
        if (config.local.isEmpty() && config.files.isNotEmpty()) {
            Text(
                text = stringResource(R.string.image_copy_saf_only),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
        if (copySources.isNotEmpty()) {
            TextButton(onClick = { copyOpen = true }) {
                Text(stringResource(R.string.image_copy_entry))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { picker.launch(null) }, enabled = !state.running) {
                Text(stringResource(if (own == null) R.string.image_pick else R.string.image_change))
            }
            // 「重新统计」：用户往文件夹里加了图之后不用重选目录；顺带补做私有化。
            if (own != null) {
                TextButton(
                    onClick = {
                        startImport(
                            context, scope, Uri.parse(own), eventKey,
                            excludeSkinId = activeSkinId,
                            onProgress = { state = it },
                            onResult = { result ->
                                val latest = PoolRepository.pool.value
                                val current = latest.imagesOf(event)
                                val scan = result.scan
                                if (scan != null) {
                                    onPool(
                                        latest.copy(
                                            images = latest.images + (
                                                event to current.copy(
                                                    fileCount = scan.fileCount,
                                                    files = scan.images.map { it.uri },
                                                    local = result.local,
                                                    ignored = scan.ignored,
                                                    index = 0,
                                                )
                                                ),
                                        ),
                                    )
                                }
                            },
                        )
                    },
                    enabled = !state.running,
                ) {
                    Text(
                        stringResource(
                            if (config.local.isEmpty() && config.files.isNotEmpty()) {
                                R.string.image_reimport
                            } else {
                                R.string.image_rescan
                            },
                        ),
                    )
                }
            }
            if (own != null) {
                TextButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                // UB-05：keep = 其它形象仍引用的并集；配置读不出来就一个文件都不删。
                                val keep = ImagePrune.keepFor(context.filesDir, eventKey, activeSkinId)
                                if (keep == null) {
                                    Log.w("ImageEventSection", "event clear: config unreadable, skip prune")
                                } else {
                                    ImageStore.pruneEvent(context.filesDir, eventKey, keep)
                                }
                            }
                        }
                        onPool(
                            pool.copy(
                                images = pool.images + (event to pool.imagesOf(event).copy(
                                    folderUri = null,
                                    fileCount = 0,
                                    files = emptyList(),
                                    local = emptyList(),
                                    ignored = emptyList(),
                                    index = 0,
                                )),
                            ),
                        )
                    },
                    enabled = !state.running,
                ) { Text(stringResource(R.string.image_clear)) }
            }
        }
        // 只有「开了、自己没配、也没有私有副本、全局也没有」才是真的没图可用。
        if (config.enabled && own == null && !localOnly && !fromGlobal) {
            Text(
                text = stringResource(R.string.image_need_folder),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
        // 私有副本已经能播时，"选完文件夹会自动统计"没有意义（那是在等用户选目录）。
        if (!localOnly) {
            Text(
                text = stringResource(R.string.image_pending_hint),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
    }

    // dsh259：① 选来源（只列这一栏有私有图片的其它形象）
    if (copyOpen) {
        AlertDialog(
            onDismissRequest = { copyOpen = false },
            title = { Text(stringResource(R.string.image_copy_title)) },
            text = {
                if (copySources.isEmpty()) {
                    Text(stringResource(R.string.image_copy_empty))
                } else {
                    androidx.compose.foundation.lazy.LazyColumn {
                        items(copySources.size) { index ->
                            val source = copySources[index]
                            TextButton(
                                onClick = {
                                    copyOpen = false
                                    copyMode = source
                                },
                            ) {
                                Row(
                                    modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(source.name)
                                    Text(stringResource(R.string.image_copy_lines, source.count))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { copyOpen = false }) { Text(stringResource(R.string.image_copy_cancel)) }
            },
        )
    }

    // dsh265：② 选模式。**覆盖会删旧文件** ⇒ 按钮上写死"删除原来的 N 张"，不能只写"覆盖"。
    //
    // ⚠️ 确认框的**不对称是有意的，不是遗漏**（用户 2026-11-28 定稿）：
    //   「只有会删除的选项才走二级确认；新增模式不删任何东西、失败也不损失，故不再确认。」
    //   下一任若看到"覆盖有确认、新增没有"就想补齐，先读这段：补齐会让"不删东西"也要连点两下。
    //   同理，取消按钮一律写「取消」而不是「返回」：前者是拒绝本操作，后者是导航回上一页，
    //   `R.string.back` 是子页顶栏那枚 ← 的键，这里共用会让语义漂移。
    copyMode?.let { source ->
        AlertDialog(
            onDismissRequest = { copyMode = null },
            title = { Text(stringResource(R.string.image_copy_mode_title)) },
            text = {
                Column {
                    Text(
                        stringResource(
                            R.string.image_copy_mode_body,
                            config.local.size,
                        ),
                    )
                    TextButton(
                        onClick = {
                            copyMode = null
                            confirmOverwrite = source
                        },
                    ) {
                        Text(stringResource(R.string.image_copy_mode_overwrite, config.local.size))
                    }
                    TextButton(
                        onClick = {
                            copyMode = null
                            applyCopy(source, ImageCopy.Mode.MERGE)
                        },
                    ) { Text(stringResource(R.string.image_copy_mode_merge)) }
                }
            },
            confirmButton = {
                TextButton(onClick = { copyMode = null }) { Text(stringResource(R.string.image_copy_cancel)) }
            },
        )
    }

    // dsh266：③ 覆盖的二次确认 —— **用户按下覆盖之前必须看到"原来的 M 张会被删除"**。
    // 不依赖事后 Toast 告知删除，因为那时文件已经没了。
    confirmOverwrite?.let { source ->
        AlertDialog(
            onDismissRequest = { confirmOverwrite = null },
            title = { Text(stringResource(R.string.image_copy_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.image_copy_confirm_body,
                        source.name,
                        source.count,
                        config.local.size,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmOverwrite = null
                        applyCopy(source, ImageCopy.Mode.OVERWRITE)
                    },
                ) { Text(stringResource(R.string.image_copy_confirm_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmOverwrite = null }) { Text(stringResource(R.string.image_copy_cancel)) }
            },
        )
    }
}


/** 导入进度与逐类拒收的计数行。没有导入过（[ImportState.finished] 为假且没在跑）时什么都不画。 */
@Composable
private fun ImportStatusLines(state: ImportState) {
    if (state.running) {
        Text(
            text = stringResource(R.string.image_importing, state.done, state.total),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.AccentMenu,
        )
        return
    }
    if (!state.finished) return
    Text(
        text = stringResource(R.string.image_imported, state.imported, state.animated),
        style = MaterialTheme.typography.bodySmall,
        color = PetPalette.TextSecondary,
    )
    if (state.skippedFrames > 0) {
        Text(
            text = stringResource(
                R.string.image_skipped_frames,
                state.skippedFrames,
                com.bigfish.dshpet.pool.ImageMedia.MAX_ANIMATED_FRAMES,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }
    if (state.skippedSize > 0) {
        Text(
            text = stringResource(
                R.string.image_skipped_size,
                state.skippedSize,
                com.bigfish.dshpet.pool.ImageMedia.MAX_EDGE,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }
    if (state.skippedLarge > 0) {
        Text(
            text = stringResource(
                R.string.image_skipped_large,
                state.skippedLarge,
                (ImageStore.MAX_BYTES / (1024 * 1024)).toInt(),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }
    if (state.skippedOther > 0) {
        Text(
            text = stringResource(R.string.image_skipped_other, state.skippedOther),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }
}

/**
 * 后台「扫描 + 私有化」并回报进度。
 *
 * 两个刻意的细节（沿用 P2.5 的教训）：
 * ①**先取持久权限**——顺序很重要，`query` 在权限没落实时可能拿不到任何行；
 * ②回调里重新读 `PoolRepository.pool.value`：导入可能持续十几秒，期间用户可能又点了
 *   别的开关，用旧闭包整体覆盖会把那次改动吃掉。
 *
 * ## UB-05：失败不再"看起来像成功"
 * [ImageImportPolicy.Decision] 为 `ABORT_*` 时**不调 [onResult]**（调用方就不会改配置），
 * 只弹一句"原来的图片都还在"。这样"读失败"和"目录真的空了"从入口就分开了。
 */
private fun startImport(
    context: Context,
    scope: CoroutineScope,
    uri: Uri,
    eventKey: String,
    excludeSkinId: String?,
    onProgress: (ImportState) -> Unit,
    onResult: (ImportResult) -> Unit,
) {
    onProgress(ImportState(running = true))
    scope.launch {
        SafDocuments.takeReadPermission(context, uri)
        val result = withContext(Dispatchers.IO) {
            importFolder(context, context.filesDir, eventKey, uri, excludeSkinId) { done, total ->
                withContext(Dispatchers.Main.immediate) {
                    onProgress(
                        ImportState(running = true, done = done, total = total),
                    )
                }
            }
        }
        val scanned = result.scan?.images?.size ?: 0
        onProgress(
            ImportState(
                finished = true,
                done = scanned,
                total = scanned,
                imported = result.local.size,
                animated = result.local.count { it.animated },
                skippedFrames = result.skippedFrames,
                skippedSize = result.skippedSize,
                skippedLarge = result.skippedLarge,
                skippedOther = result.skippedOther,
            ),
        )
        when (result.decision) {
            ImageImportPolicy.Decision.ABORT_READ_FAILED -> Toast.makeText(
                context,
                R.string.image_import_read_failed,
                Toast.LENGTH_SHORT,
            ).show()

            ImageImportPolicy.Decision.ABORT_ALL_FAILED -> Toast.makeText(
                context,
                R.string.image_import_all_failed,
                Toast.LENGTH_SHORT,
            ).show()

            else -> onResult(result)
        }
    }
}

/**
 * 真正的导入：枚举 → 逐个复制 → 决定要不要 prune。
 *
 * **只能在 IO 线程调用**（含解码）。预算 [ImageStore.MAX_TOTAL_BYTES] 用完就停：
 * 剩下的图计入"无法读取"，宁可少几张也不把手机存储吃掉。
 *
 * 旧文件的删除**只在全部成功时发生**（`ImageImportPolicy.APPLY_AND_PRUNE`），且 keep 是
 * "其它形象仍引用的并集"（[ImagePrune.keepFor]）——任何读失败/部分失败都只留孤儿，不删。
 */
private suspend fun importFolder(
    context: Context,
    filesDir: File,
    eventKey: String,
    uri: Uri,
    excludeSkinId: String?,
    onProgress: suspend (Int, Int) -> Unit,
): ImportResult {
    val scan = SafDocuments.scan(context, uri)
        ?: return ImportResult(
            scan = null,
            local = emptyList(),
            skippedFrames = 0,
            skippedSize = 0,
            skippedLarge = 0,
            skippedOther = 0,
            decision = ImageImportPolicy.Decision.ABORT_READ_FAILED,
        )

    val local = ArrayList<LocalImage>(scan.images.size)
    var skippedFrames = 0
    var skippedSize = 0
    var skippedLarge = 0
    var skippedOther = 0
    var budget = ImageStore.MAX_TOTAL_BYTES
    var budgetExhausted = false
    var done = 0
    for (entry in scan.images) {
        done++
        if (budget <= 0L) {
            budgetExhausted = true
            skippedOther++
            continue
        }
        val imported = ImageStore.import(context, filesDir, eventKey, Uri.parse(entry.uri), entry.name)
        val image = imported.image
        if (image != null) {
            local += image
            budget -= imported.bytes
        } else {
            when (imported.failure) {
                ImageStore.Failure.TOO_MANY_FRAMES -> skippedFrames++
                ImageStore.Failure.ANIMATED_TOO_LARGE -> skippedSize++
                ImageStore.Failure.TOO_LARGE -> skippedLarge++
                else -> skippedOther++
            }
        }
        if (done % 10 == 0 || done == scan.images.size) onProgress(done, scan.images.size)
    }

    val decision = ImageImportPolicy.decide(
        scanOk = true,
        scannedCount = scan.images.size,
        importedCount = local.size,
        skippedOther = skippedOther,
        budgetExhausted = budgetExhausted,
    )
    if (decision == ImageImportPolicy.Decision.APPLY_AND_PRUNE) {
        val keep = ImagePrune.keepFor(filesDir, eventKey, excludeSkinId)
        if (keep == null) {
            Log.w(TAG, "prune skipped: a config is unreadable (event=$eventKey)")
        } else {
            // ⚠️ 当前形象被 exclude 掉，所以**这一轮新写入的文件必须手动并进 keep**；
            // 否则 prune 会把刚导入的副本当孤儿删掉（`pruneEvent` 只保留 keep 里的）。
            ImageStore.pruneEvent(filesDir, eventKey, keep + local.mapTo(HashSet()) { it.rel })
        }
    }
    return ImportResult(scan, local, skippedFrames, skippedSize, skippedLarge, skippedOther, decision)
}

/**
 * 把 SAF 的 tree URI 变成人能认的名字。
 *
 * `content://com.android.externalstorage.documents/tree/primary%3ADCIM` 的末段
 * 解码后是 `primary:DCIM`，比整条 URI 短得多；取不到就原样显示，绝不抛异常。
 */
private fun folderName(raw: String): String {
    val segment = runCatching { Uri.parse(raw).lastPathSegment }.getOrNull() ?: return raw
    return runCatching { Uri.decode(segment) }.getOrDefault(segment)
}

/** 事件 → 文案资源。与 `labelOf(PhraseState)` 同理：数据层不依赖 R。 */
internal fun labelOf(event: ImageEvent): Int = when (event) {
    ImageEvent.CLICK -> R.string.image_click
    ImageEvent.DRAG -> R.string.image_drag
    ImageEvent.EAT -> R.string.image_eat
    ImageEvent.ANGRY -> R.string.image_angry
    ImageEvent.MOVE -> R.string.image_move
}
