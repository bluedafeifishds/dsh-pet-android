package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.plugin.PluginRecord
import com.bigfish.dshpet.plugin.PluginSettingsSpec
import com.bigfish.dshpet.plugin.PluginStore
import com.bigfish.dshpet.plugin.SettingSpec
import com.bigfish.dshpet.plugin.SettingType

/**
 * `Page.PLUGIN_SETTINGS`（dsh299 / 195）·**一屏平铺所有插件的设置卡**。
 *
 * ## 为什么不是"列表 → 点进单个插件"
 *
 * 用户的痛点原话是「插件数量多**找不到对应插件的设置**」。再加一层列表就是痛点的重演
 * （先找插件、再找设置，两次查找）。所以：一屏，每个声明过设置项的插件一张 `SettingsCard`。
 *
 * ## 保存 → 停用 + 启用
 *
 * 插件只在 `onLoad` 读一次设置（见 `PluginContext.setting` 的 KDoc），所以
 * `PluginStore.saveSettings` 在插件启用着的时候重建 session。界面**不许**写"立即生效"，
 * 只说「已保存」—— 重建会打断插件正在做的事，那是宿主的选择，不是承诺。
 *
 * ## `required` 故意做轻
 *
 * 必填项为空时**照样能保存**，只在那一行下面加一句「还没填，插件可能用不了」。
 * 宿主不知道插件是否真的靠它才能跑，替作者判断会造出"明明能用却被拦住"。
 */
@Composable
fun PluginSettingsScreen(onBack: () -> Unit) {
    SubScreenScaffold(
        title = stringResource(R.string.plugin_settings_title),
        onBack = onBack,
    ) {
        PluginSettingsBody()
    }
}

@Composable
fun PluginSettingsBody() {
    val context = LocalContext.current
    remember { PluginStore.install(context) }
    val registryState by PluginStore.registry.state.collectAsState()

    // 只把"声明过设置项"的插件拿出来（老插件零变化：不渲染、不读盘）。
    // 这个映射在组合里算一次就够：`settingsCount` 变了会重建，值变化走 drafts 的本地状态。
    val withSettings: List<Pair<PluginRecord, List<SettingSpec>>> = registryState.entries
        .filter { it.settingsCount > 0 }
        .mapNotNull { record ->
            val specs = PluginStore.settingsOf(record.id)
            if (specs.isEmpty()) null else record to specs
        }

    if (registryState.entries.isEmpty()) {
        // 空态之一：一个插件都没装（用户原话，照抄）。
        SettingsCard(title = stringResource(R.string.plugin_settings_title)) {
            Text(
                stringResource(R.string.plugin_settings_no_plugin),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    if (withSettings.isEmpty()) {
        // 空态之二：装了插件，但都没有声明设置项 —— **不许**说成"没装插件"（那是假话）。
        SettingsCard(title = stringResource(R.string.plugin_settings_title)) {
            Text(
                stringResource(R.string.plugin_settings_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    for ((record, specs) in withSettings) {
        PluginSettingsCard(record = record, specs = specs)
    }
}

/** 一个插件一张卡：标题 = 插件名 · N 项，下面是各设置项与保存按钮。 */
@Composable
private fun PluginSettingsCard(record: PluginRecord, specs: List<SettingSpec>) {
    val savedText = stringResource(R.string.plugin_settings_saved)
    // 初值：用户填过的值 ?: 作者声明的默认值 ?: 空串。
    // **必须和 `PluginHost.resolveSettings` 同一套回落顺序** —— 界面显示什么，插件就读到什么。
    val drafts = remember(record.id, specs) {
        val stored = PluginStore.settingValuesOf(record.id)
        mutableStateMapOf<String, String>().apply {
            for (spec in specs) put(spec.key, stored[spec.key] ?: spec.default ?: "")
        }
    }
    // 哪些 secret 现在显示明文（key → 是否可见）。
    val revealed = remember(record.id) { mutableStateMapOf<String, Boolean>() }
    var pending by remember(record.id) { mutableStateOf(false) }
    var feedback by remember(record.id) { mutableStateOf<String?>(null) }
    var attempted by remember(record.id) { mutableStateOf(false) }

    SettingsCard(title = "${record.name} · ${specs.size}") {
        for (spec in specs) {
            when (spec.type) {
                SettingType.TEXT, SettingType.SECRET -> {
                    val isSecret = spec.type == SettingType.SECRET
                    val visible = revealed[spec.key] == true
                    val value = drafts[spec.key].orEmpty()
                    OutlinedTextField(
                        value = value,
                        onValueChange = {
                            drafts[spec.key] = it
                            feedback = null
                        },
                        label = { Text(spec.label) },
                        // 输入时就标红；保存时还会再挡一次（`PluginSettingsSpec.checkValue`）。
                        isError = value.length > PluginSettingsSpec.MAX_VALUE_LEN,
                        singleLine = true,
                        visualTransformation = if (isSecret && !visible) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                    if (isSecret) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.plugin_settings_secret_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = { revealed[spec.key] = !visible }) {
                                Text(
                                    stringResource(
                                        if (visible) R.string.plugin_settings_hide else R.string.plugin_settings_show,
                                    ),
                                )
                            }
                        }
                    }
                    spec.hint?.let { hint ->
                        Text(
                            hint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // 必填为空：点过一次保存之后才提示（别在用户还没动手时先报错）。
                    if (attempted && spec.required && value.isBlank()) {
                        Text(
                            stringResource(R.string.plugin_settings_required_missing, spec.label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                SettingType.SWITCH -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(spec.label, style = MaterialTheme.typography.bodyMedium)
                            spec.hint?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(
                            checked = drafts[spec.key] == "true",
                            onCheckedChange = {
                                drafts[spec.key] = if (it) "true" else "false"
                                feedback = null
                            },
                        )
                    }
                }

                SettingType.CHOICE -> {
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Text(spec.label, style = MaterialTheme.typography.bodyMedium)
                        spec.hint?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        // 不引下拉菜单组件：项目现有的选择控件就是 chip（FlowRow 自动换行）。
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (option in spec.options) {
                                FilterChip(
                                    selected = drafts[spec.key] == option,
                                    onClick = {
                                        drafts[spec.key] = option
                                        feedback = null
                                    },
                                    label = { Text(option) },
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                enabled = !pending,
                onClick = {
                    pending = true
                    attempted = true
                    val values = LinkedHashMap<String, String>()
                    for (spec in specs) drafts[spec.key]?.let { values[spec.key] = it }
                    // 保存是同步磁盘写（≤12 项小文件），不为它起协程；失败原因由 Store 给。
                    val error = PluginStore.saveSettings(record.id, values)
                    feedback = error ?: savedText
                    pending = false
                    if (error == null) {
                        // 保存成功后刷新登记表（启用态可能被重建过），让入口卡计数跟上。
                        PluginStore.reload()
                    }
                },
            ) { Text(stringResource(R.string.plugin_settings_save)) }
            feedback?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}
