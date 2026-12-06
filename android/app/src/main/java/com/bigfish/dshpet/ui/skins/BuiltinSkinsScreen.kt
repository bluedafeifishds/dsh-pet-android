package com.bigfish.dshpet.ui.skins

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.R
import com.bigfish.dshpet.skin.SkinList
import com.bigfish.dshpet.skin.SkinResult
import com.bigfish.dshpet.skin.SkinRow
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.tts.VoiceBindingStore
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.SettingsCard
import com.bigfish.dshpet.ui.SubScreen
import com.bigfish.dshpet.ui.skinVoiceLabel

/**
 * 「内置形象」页（dsh245，用户 2026-11-22 ③：「内置形象 / 内置皮肤点进去可以『看到第三方形象』」）。
 *
 * 这一页**只有内置形象一件事**：当前标记 +「使用」+「音色绑定」。
 * 用户抱怨的原话是"点内置形象却看到一堆第三方的卡片" —— 所以这里
 * **不许出现任何第三方元素**：没有导入卡、没有已导入列表、没有"管理第三方"入口。
 *
 * 外壳用 `SubScreen`（不是 List）：只有一张卡，用列表外壳既没必要，也会让"这一页有几件事"
 * 看起来像个清单。真正的列表页是 `ImportedSkinsScreen`。
 */
@Composable
internal fun BuiltinSkinsScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    // 幂等：进程内只会真正 load 一次。
    remember { SkinStore.install(context) }
    val state by SkinStore.state.collectAsState()

    // 绑定表改动后要重画卡片上的"已绑定/跟随全局"，用一个版本号触发 recompose。
    var bindVersion by remember { mutableStateOf(0) }
    val bindings = remember(bindVersion) { VoiceBindingStore.load(context) }
    var bindingFor by remember { mutableStateOf<SkinRow?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    val rows = SkinList.rows(
        state = state,
        builtinTitle = stringResource(R.string.avatar_builtin_name),
        builtinHint = stringResource(R.string.avatar_builtin_hint),
    )
    val builtin = rows.first()

    SubScreen(title = stringResource(R.string.resource_builtin_page_title), onBack = onBack) {
        BuiltinEntryCard(
            row = builtin,
            active = builtin.active,
            voiceLabel = skinVoiceLabel(context, bindings, null, null),
            onUse = {
                val result = SkinStore.activate(null)
                status = (result as? SkinResult.Fail)?.let { "${it.issue.code}：${it.issue.message}" }
            },
            onBindVoice = { bindingFor = builtin },
        )
        if (status != null) {
            SettingsCard {
                Text(
                    text = status.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.Danger,
                )
            }
        }
        SettingsCard {
            HintText(stringResource(R.string.avatar_switch_pending))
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
}
