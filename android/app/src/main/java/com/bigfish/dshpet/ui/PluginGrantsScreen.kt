package com.bigfish.dshpet.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bigfish.dshpet.R
import com.bigfish.dshpet.plugin.PluginRecord
import com.bigfish.dshpet.plugin.PluginStore
import com.bigfish.dshpet.plugin.api.NetworkPermission
import com.bigfish.dshpet.plugin.api.Permission
import com.bigfish.dshpet.plugin.api.PermissionKind
import com.bigfish.dshpet.plugin.api.PermissionUiState

/**
 * 【插件授权】一屏页（用户 2026-11-20 最终形态：**就两列**）。
 *
 * ```
 * 余额显示（示例）
 *   普通权限
 *     网络访问                [开关]
 *   特殊权限
 *     管理所有文件   （应用还未得到相应的权限，点击授权。）
 * ```
 *
 * ## 五条口径
 *
 * 1. **左权限名、右开关，没有副行**。域名/路径这类细节**不进这一页**（放插件详情），
 *    多个域名也还是一个「网络访问」开关。
 * 2. **按普通/特殊两段分组**，归属由 `SystemPermission.kind` 回答，界面不许按名字判断。
 * 3. **第三种状态不是灰**：系统那一级没拿到时，右边没有开关，是一句
 *    「（应用还未得到相应的权限，点击授权。）」，**整行可点**跳系统页 ——
 *    灰掉等于让用户永远没法授权，那是最糟的一种"置灰"。
 * 4. **这一页只做赋予，不写"为什么要"**（用户原话：需要这些权限做什么？请在详情那里标注）。
 * 5. **权限 ≠ 提供什么**：`提供余额` 这类是 capability（插件给宿主的东西），由「启用/停用」控制；
 *    权限只记"这个插件在这台设备上**索取**什么"。
 */
/**
 * `Page.PLUGIN_GRANTS` 的**页面壳**（dsh240：这一页提升成真路由后必须自带外壳）。
 *
 * dsh299（195）：壳里的「背景 / 安全区 / 一层滚动 / 页边距 / ← 顶栏」已抽到
 * [SubScreenScaffold]（设置页要用同一份，不能再写第三遍）。本函数据此只剩一行委托：
 * **行为零变化**（同样的 backdrop、同样的 insets、同样一层 `verticalScroll`、同样的页边距与顶栏样式）。
 *
 * ## ⚠️ 本壳与 `SubScreen` 是**两份实现**（顶栏样式与滚动层数不同）
 *
 * 差别：`SubScreen` 是 `titleLarge` 顶栏 + 内层滚动；`SubScreenScaffold` 是 `titleMedium` 顶栏 +
 * 同一层滚动（内容跟着顶栏一起滚）。
 * 代价是**同一组职责写了两遍，必然漂移**：将来谁给其中一份加个底部 padding、换一层背景，
 * 另一份不会跟着变，而且**没人会觉得它应该变**。
 * ⇒ **若改 `SubScreen` 的背景/insets/页边距那三件事，`SubScreenScaffold` 这里必须同步改**
 *   （反向指针也写在 `SubScreen` 与 `SubScreenScaffold` 的 KDoc 里）。
 * ⇒ 结构性欠账已入账：页面外壳应有单一实现（`PageScaffold(withTopBar)`），**不在这批做**。
 */
@Composable
fun PluginGrantsScreen(onBack: () -> Unit) {
    SubScreenScaffold(
        title = stringResource(R.string.plugin_grants_title),
        onBack = onBack,
    ) {
        PluginGrantsBody()
    }
}

@Composable
fun PluginGrantsBody() {
    val context = LocalContext.current
    remember { PluginStore.install(context) }
    val registryState by PluginStore.registry.state.collectAsState()

    // ON_RESUME 计数：每次回到前台 +1，逼下面所有 hasSystem 重新算一遍。
    var resumeTick by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick += 1
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    // ⚠️ 这里**不许**再套一层滚动容器：外壳 `SubScreenScaffold` 已经是那一层，
    // 本函数只是**列内容**（dsh196 首版踩过嵌套竖直滚动 ⇒ 真机闪退）。
    //
    // dsh239（用户 2026-11-22）：返回是 ← 图标，样式照抄 `SubScreen` 顶栏；dsh299（195）把它
    // 移进了 `SubScreenScaffold`（设置页复用），所以本函数不再画顶栏。
    Text(
        stringResource(R.string.plugin_grants_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
        SettingsCard(title = record.name) {
            val groups = permissionGroupsOf(record)
            if (groups.isEmpty()) {
                Text(
                    stringResource(R.string.plugin_grants_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            for (kind in PermissionKind.entries) {
                val inKind = groups.filter { it.permission.needs.kind == kind }
                if (inKind.isEmpty()) continue
                Text(
                    if (kind == PermissionKind.NORMAL) {
                        stringResource(R.string.plugin_grant_group_normal)
                    } else {
                        stringResource(R.string.plugin_grant_group_special)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                )
                for (group in inKind) {
                    PermissionRow(group = group, pluginId = record.id, resumeTick = resumeTick)
                }
            }
        }
    }
}

/**
 * 一个权限**类型**下挂着的原始 id（v1 只有网络权限：`NETWORK:<host>`，每个域名一个 id）。
 *
 * 页面上仍然只有一行一个开关 —— 用户要的是"这个插件要哪几类权限"，不是"它要访问哪些字符串"。
 */
private data class PermissionGroup(
    /** 界面主行用的权限（人话标签来自它的 `label`）。 */
    val permission: Permission,
    /** 这个权限在本插件下的原始 id（网络权限是每域名一个）。 */
    val ids: List<String>,
)

/** 插件声明的原始权限 id → 按类型分组（保持 [Permission.entries] 的稳定顺序）。 */
private fun permissionGroupsOf(record: PluginRecord): List<PermissionGroup> {
    val groups = mutableListOf<PermissionGroup>()
    for (permission in Permission.entries) {
        // 「某个 id 属于哪一类」只问 `Permission.resolve`。这里以前写的是
        // `when (permission) { NETWORK -> 过滤域名; else -> 比 id }` —— 那是一条**迟早要漂**的
        // 分支：199 加了 5 项权限，每项都要在 `else` 里靠 `it == permission.id` 恰好成立才对。
        val ids = record.permissions.filter { Permission.resolve(it) == permission }
        if (ids.isEmpty()) continue
        groups += PermissionGroup(permission = permission, ids = ids)
    }
    return groups
}

/** 一行授权：左边权限名，右边开关；系统缺权限时右边是一句说明且整行可点。 */
@Composable
private fun PermissionRow(group: PermissionGroup, pluginId: String, resumeTick: Int) {
    val context = LocalContext.current
    val permission = group.permission
    // resumeTick 只用来触发重算：hasSystem 每次组合都**现查**，不缓存。
    val hasSystem = remember(resumeTick, permission) { PluginStore.hasSystemPermission(permission.needs) }
    // 一个权限挂多个对象（多个域名）时仍然只有一个开关：全部授了才算"开"。
    val grantedAll = group.ids.isNotEmpty() && group.ids.all { it in grantedSetOf(pluginId) }
    val state = PermissionUiState.of(hasSystem = hasSystem, grantedToPlugin = grantedAll)
    var error by remember { mutableStateOf<String?>(null) }

    val needsSystem = state == PermissionUiState.NEEDS_SYSTEM
    val modifier = if (needsSystem) {
        Modifier.fillMaxWidth().clickable {
            runCatching {
                // 跳到哪个页面由权限自己说（`settingsAction`）：以后给某个权限换专用页
                // 只改那条数据，不用回头改这里的分支。
                context.startActivity(
                    Intent(
                        permission.needs.settingsAction,
                        android.net.Uri.fromParts("package", context.packageName, null),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    } else {
        Modifier.fillMaxWidth()
    }

    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(permissionLabelRes(permission)), style = MaterialTheme.typography.bodyMedium)
            error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        if (needsSystem) {
            // 不画开关，也不置灰不可点：用户要的是"点这行去授权"。
            Text(
                stringResource(R.string.plugin_perm_need_system_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Switch(
                checked = state.switchOn,
                onCheckedChange = { on ->
                    error = null
                    for (id in group.ids) {
                        val message = PluginStore.setGrantedRaw(pluginId, id, on)
                        if (message != null) error = message
                    }
                    PluginStore.reload()
                },
            )
        }
    }
}

/** 这个插件当前已授权的原始 id 集合（每次现读登记表，避免界面缓存出假状态）。 */
private fun grantedSetOf(pluginId: String): Set<String> =
    PluginStore.registry.current().find(pluginId)?.granted.orEmpty()
