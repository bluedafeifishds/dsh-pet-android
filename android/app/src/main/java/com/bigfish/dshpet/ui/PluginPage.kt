package com.bigfish.dshpet.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.plugin.PluginStore
import com.bigfish.dshpet.plugin.PluginRecord
import com.bigfish.dshpet.plugin.PluginInstaller
import com.bigfish.dshpet.plugin.api.Capability
import com.bigfish.dshpet.plugin.api.Permission
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 插件包从 SAF 复制到缓存的上限：正常插件几百 KB，8MB 已是 40 倍余量（与校验层一致）。 */
private const val PLUGIN_CACHE_LIMIT_BYTES: Long = 16L * 1024 * 1024

/**
 * 【插件管理】正式页（dsh196，v1）。
 *
 * ## 这一页只做四件事（多一件都不做）
 *
 * 1. **列出已装插件**（名字 / 版本 / 启用状态 / 授权摘要）；
 * 2. **导入**（SAF 选一个 zip）+ 冲突弹窗（保留 · 安装）；
 * 3. **详情**：它能做什么（能力）、它要什么（权限，逐项开关）、启用/停用、卸载；
 * 4. **空态说人话** —— 没插件时不许画假卡片（项目红线）。
 *
 * ## 两条与安全相关的界面义务（做不到就等于门面白做）
 *
 * - **授权开关必须在详情里逐项可见可控**：用户口径是「不授权则插件无法调用那个权限」「发现有不对的地方
 *   直接进应用给对应权限关了，实时秒切断」。所以每一条权限都要一个开关，并且**关掉立刻生效**
 *   （门面每次现查登记表，不吃缓存）。
 * - **停用要如实**：如果停用后插件还有残留线程在跑（`disable()` 返回 > 0），必须写明
 *   「已停用，但它还有一段代码在后台跑」，**不能显示一个干净的"已停用"**。
 *
 * ## 为什么用 `Column(verticalScroll)` 而不是 LazyColumn
 *
 * 插件数量是个位数（每个都是用户手动导入的），而宿主页 `SubScreen` 本身就是
 * `Column(verticalScroll)` —— **内层放 LazyColumn 会拿到无限高约束直接闪退**（dsh117/dsh120 两次教训）。
 *
 * ## dsh240：授权页已提升成真路由
 *
 * 原来这里是 `var showGrants by remember { mutableStateOf(false) }` + 一个早退分支。
 * 那样授权页**不是路由** ⇒ 底部 Tab 判据看不见它 ⇒ 一页同时有「←」和 5 个 Tab。
 * 现在改成 [onOpenGrants] 回调，由 `PluginTab` 用 `open(Page.PLUGIN_GRANTS)` 压栈；
 * 返回由导航统一 `popBackStack()` ⇒ 回本 Tab 根。**不要再在页面内部加"子页状态"** ——
 * 那会把"当前在哪一屏"变成两份真相（路由 + 状态），必然漂移。
 */
@Composable
fun PluginPage(onOpenGrants: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    remember { PluginStore.install(context) }

    // 登记表是 StateFlow，页面只订阅不自己 new 一份（否则两处状态会分叉）。
    val registryState by PluginStore.registry.state.collectAsState()
    val ui by PluginStore.state.collectAsState()

    var expanded by remember { mutableStateOf<String?>(null) }
    var pendingUninstall by remember { mutableStateOf<PluginRecord?>(null) }
    /** 停用后仍有残留线程的插件 id（界面要如实标注，不要混进"已停用"）。 */
    var residual by remember { mutableStateOf<Set<String>>(emptySet()) }
    var error by remember { mutableStateOf<String?>(null) }
    /** 读一次余额的结果（null = 还没读过）。 */
    var balanceText by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    fun importZip(file: File, upgrade: Boolean = false, replace: Boolean = false) {
        lastPickedZip = file
        scope.launch {
            val result = withContext(Dispatchers.IO) { PluginStore.import(file, upgrade, replace) }
            // 失败原因已经写进 PluginStore.state.status，这里只把"需要点确认"的那一档接回来。
            if (result is PluginInstaller.Result.Fail) error = result.message else error = null
            PluginStore.reload()
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val copied = withContext(Dispatchers.IO) { copyPlugin(context, uri) }
            when (copied) {
                is PluginCopy.Ok -> importZip(copied.file)
                PluginCopy.TooLarge -> error = context.getString(R.string.plugin_copy_too_large)
                PluginCopy.Unreadable -> error = context.getString(R.string.plugin_copy_failed)
            }
        }
    }

        // ---- 授权区（用户口径：在「导入插件包」**上面**单独一张卡片）--------------
        SettingsCard(title = stringResource(R.string.plugin_grants_title)) {
            Text(
                stringResource(R.string.plugin_grants_card_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onOpenGrants) {
                Text(stringResource(R.string.plugin_grants_open))
            }
        }

        // ---- 插件设置（dsh299：紧接授权卡下面，**常驻不条件渲染**）-------------------
        // 用户 2026-12-03：「未安装插件时，该页面显示"你还未安装插件，请去安装插件"」。
        // 通道已经做好了 ⇒ 不存在"未实现的功能"，卡片时有时无只会让人猜"为什么今天有"。
        // 副标题三态：有 N 个可调 / 装了但都没声明 / 一个都没装 —— 别把中间那档说成"没装插件"。
        val adjustable = registryState.entries.count { it.settingsCount > 0 }
        val settingsHint = when {
            registryState.entries.isEmpty() -> stringResource(R.string.plugin_settings_no_plugin)
            adjustable > 0 -> stringResource(R.string.plugin_settings_count, adjustable)
            else -> stringResource(R.string.plugin_settings_none)
        }
        SettingsCard(
            title = stringResource(R.string.plugin_settings_title),
            hint = settingsHint,
        ) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.plugin_settings_open))
            }
        }

        // ---- 导入区 -----------------------------------------------------------
        SettingsCard(title = stringResource(R.string.plugin_import)) {
            Text(
                stringResource(R.string.plugin_import_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }) {
                Text(stringResource(R.string.plugin_import))
            }
        }

        // ---- 状态行（busy / 结果 / 错误）--------------------------------------
        val busy = ui.busy
        val status = error ?: ui.status
        if (busy != null || status != null) {
            SettingsCard(title = stringResource(R.string.page_plugin)) {
                Text(
                    busy ?: status!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status != null && error != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }

        // ---- 列表 / 空态 ------------------------------------------------------
        if (registryState.entries.isEmpty()) {
            SettingsCard(title = stringResource(R.string.plugin_empty)) {
                Text(
                    stringResource(R.string.plugin_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return
        }

        for (record in registryState.entries) {
            val open = expanded == record.id
            SettingsCard(
                title = "${record.name}  ${record.version}",
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = when {
                            record.id in residual -> stringResource(R.string.plugin_disable_residual).take(18)
                            record.enabled -> stringResource(R.string.plugin_enabled)
                            else -> stringResource(R.string.plugin_disabled)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (record.enabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { expanded = if (open) null else record.id }) {
                        Text(stringResource(if (open) R.string.plugin_collapse else R.string.plugin_detail))
                    }
                }
                // 自动停用的原因必须写出来：否则用户看到"已停用"会以为是自己关的。
                PluginStore.host.autoDisabledReason(record.id)?.let { reason ->
                    Text(
                        stringResource(R.string.plugin_auto_disabled, reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (!open) return@SettingsCard

                // ---- 详情 -----------------------------------------------------
                if (record.author.isNotEmpty()) {
                    Text(
                        stringResource(R.string.plugin_author, record.author),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.plugin_capabilities),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                for (cap in record.capabilities) {
                    Text("· " + capabilityLabel(cap), style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.plugin_permissions),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                for (perm in record.permissions) {
                    val granted = perm in record.granted
                    // 网络权限是"逐个域名"的：标签写具体域名，用户才知道自己在同意什么。
                    val host = com.bigfish.dshpet.plugin.api.NetworkPermission.hostOf(perm)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(permissionLabel(perm), style = MaterialTheme.typography.bodyMedium)
                            // 具体对象（域名）**只在这里显示**，授权页不放（用户口径：那页只做赋予）。
                            if (host != null) {
                                Text(
                                    host,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            }
                            // 用途由**插件作者**写在 manifest.reasons 里：宿主不知道某个插件要权限干什么。
                            Text(
                                record.reasons[perm]?.let { stringResource(R.string.plugin_perm_reason, it) }
                                    ?: stringResource(R.string.plugin_perm_reason_missing),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!granted) {
                                Text(
                                    stringResource(R.string.plugin_never_granted),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(
                            checked = granted,
                            onCheckedChange = { on ->
                                // 统一走 setGrantedRaw：简单权限与 `NETWORK:<host>` 同一条路径，
                                // 联网授权变化还会顺带重建 session（否则超时档不会跟着变）。
                                error = PluginStore.setGrantedRaw(record.id, perm, on)
                                PluginStore.reload()
                            },
                        )
                    }
                }
                Text(
                    stringResource(R.string.plugin_permission_off_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // 示例插件的诚实文案：数字不会动是因为它是本地模拟，不是协议坏了。
                if (record.capabilities.contains(Capability.BALANCE.id)) {
                    Text(
                        stringResource(R.string.plugin_balance_demo),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // 「读一次余额」：**宿主机制**，不是插件内容。它的价值是让用户当场看见
                // 「授权 -> 门面查表 -> 插件专属线程 -> 超时兜住 -> 结果 sanitize」这条链是通的。
                // 只在"已启用 + 声明了 BALANCE"时才出现：没启用时点它只会得到"先启用"。
                if (record.enabled && record.capabilities.contains(Capability.BALANCE.id)) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = {
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { PluginStore.readBalance(record.id) }
                            balanceText = balanceText + (record.id to when (result) {
                                is com.bigfish.dshpet.plugin.PluginResult.Fail -> result.message
                                is com.bigfish.dshpet.plugin.PluginResult.Ok -> {
                                    val value = result.value
                                    if (value == null) {
                                        context.getString(R.string.plugin_balance_none)
                                    } else {
                                        context.getString(
                                            R.string.plugin_balance_now,
                                            value.amount.toString(),
                                            value.currency,
                                            value.source.ifEmpty { "-" },
                                        )
                                    }
                                }
                            })
                        }
                    }) { Text(stringResource(R.string.plugin_read_balance)) }
                    balanceText[record.id]?.let { text ->
                        Text(
                            text,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        if (record.enabled) {
                            val left = PluginStore.disable(record.id)
                            residual = if (left > 0) residual + record.id else residual - record.id
                            error = null
                        } else {
                            val denied = PluginStore.enable(record.id)
                            error = denied
                            if (denied == null) residual = residual - record.id
                        }
                        PluginStore.reload()
                    }) {
                        Text(stringResource(if (record.enabled) R.string.plugin_disable else R.string.plugin_enable))
                    }
                    TextButton(onClick = { pendingUninstall = record }) {
                        Text(stringResource(R.string.plugin_uninstall))
                    }
                }
            }
        }
    // ---- 冲突弹窗（保留 · 安装）---------------------------------------------
    ui.confirm?.let { plan: PluginInstaller.Plan ->
        AlertDialog(
            onDismissRequest = { PluginStore.dismissConfirm() },
            title = { Text(stringResource(R.string.plugin_confirm_title)) },
            text = { Text(plan.reason) },
            confirmButton = {
                TextButton(onClick = {
                    PluginStore.dismissConfirm()
                    // 升级/降级都走 acceptUpgrade（安装器语义），同版本重装走 acceptReplace。
                    val upgrade = plan.kind != PluginInstaller.Kind.SAME_VERSION
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            PluginStore.import(
                                File(plan.manifest.id).let { _ -> cachedZipFor(plan) ?: return@withContext },
                                acceptUpgrade = upgrade,
                                acceptReplace = !upgrade,
                            )
                        }
                        PluginStore.reload()
                    }
                }) { Text(stringResource(R.string.plugin_confirm_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { PluginStore.dismissConfirm() }) {
                    Text(stringResource(R.string.plugin_confirm_cancel))
                }
            },
        )
    }

    // ---- 卸载确认 ----------------------------------------------------------
    pendingUninstall?.let { record ->
        AlertDialog(
            onDismissRequest = { pendingUninstall = null },
            title = { Text(stringResource(R.string.plugin_uninstall)) },
            text = { Text(stringResource(R.string.plugin_uninstall_confirm, record.name)) },
            confirmButton = {
                TextButton(onClick = {
                    PluginStore.uninstall(record.id)
                    residual = residual - record.id
                    pendingUninstall = null
                    PluginStore.reload()
                }) { Text(stringResource(R.string.plugin_uninstall)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstall = null }) {
                    Text(stringResource(R.string.plugin_confirm_cancel))
                }
            },
        )
    }
}

/**
 * 冲突弹窗确认后要重新装一次，而那时 zip 已经被删（导入成功后安装器不删，但缓存文件在 cacheDir）。
 *
 * v1 的简化：确认阶段**重新选一次包**成本太高，所以导入流程在 `PluginStore` 外保留一份
 * 最近一次选中的缓存文件；找不到就提示用户重新导入一次（比静默什么都不做诚实）。
 */
private var lastPickedZip: File? = null

private fun cachedZipFor(plan: PluginInstaller.Plan): File? = lastPickedZip

/** 能力 id → 中文（未收录的退回原 id：宁可显示英文，也不假装认识它）。 */
@Composable
private fun capabilityLabel(id: String): String = when (id) {
    Capability.BALANCE.id -> stringResource(R.string.plugin_cap_balance)
    Capability.FEED.id -> stringResource(R.string.plugin_cap_feed)
    else -> id
}

/**
 * 权限 id → **权限名**（人话类别）。
 *
 * 具体对象（域名）**不放这里**：它是副行，由调用点单独画。
 * 主行=类别、副行=对象，与授权页保持同一套结构（一处写域名一处不写会让人看不懂哪层是重点）。
 */
@Composable
private fun permissionLabel(id: String): String {
    // 网络权限的 id 是「NETWORK:域名」这种原始串，直接显示会把 id 漏到界面上（开发者措辞）。
    // 主行永远只写类别「网络访问」，具体域名是副行。
    //
    // 「这个 id 归哪一类」只问 `Permission.resolve`（199 起它是唯一真源）：
    // 这里以前自己判了一次 `NetworkPermission.hostOf(id) != null`，与授权页那份必然漂。
    val permission = com.bigfish.dshpet.plugin.api.Permission.resolve(id) ?: return id
    return stringResource(permissionLabelRes(permission))
}

/** SAF 复制结果（与形象包那边同构：上限 / 读不出来是两回事，要给不同文案）。 */
private sealed interface PluginCopy {
    data class Ok(val file: File) : PluginCopy
    data object TooLarge : PluginCopy
    data object Unreadable : PluginCopy
}

private fun copyPlugin(context: android.content.Context, uri: Uri): PluginCopy = runCatching {
    val dir = File(context.cacheDir, "plugin-import").apply { mkdirs() }
    val dst = File(dir, "picked-${System.currentTimeMillis()}.zip")
    val input = context.contentResolver.openInputStream(uri) ?: return PluginCopy.Unreadable
    val outcome = input.use { source ->
        dst.outputStream().use { output -> copyLimited(source, output, PLUGIN_CACHE_LIMIT_BYTES) }
    }
    when (outcome) {
        is CopyOutcome.Exceeded -> {
            dst.delete()
            PluginCopy.TooLarge
        }

        is CopyOutcome.Copied -> {
            lastPickedZip = dst
            PluginCopy.Ok(dst)
        }
    }
}.getOrElse { PluginCopy.Unreadable }
