package com.bigfish.dshpet.ui.skins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.skin.SkinRow
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.VoiceBindingStore
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.SettingsCard
import com.bigfish.dshpet.ui.VoiceBindDialog
import com.bigfish.dshpet.ui.skinVoiceLabel
import kotlinx.coroutines.launch

/**
 * 三个形象页（内置 / 已导入 / 导入）共用的卡片与音色绑定件（dsh245 从 `AvatarPage.kt` 搬出）。
 *
 * ## 为什么要单独一个文件，而不是各页自己写
 * `EntryCard` / `BuiltinEntryCard` / `EmptyCard` / 音色弹窗这四样在拆页之后**每页都要用**。
 * 三份 copy 之后改一处文案/按钮顺序必然漂移 —— 这与用户抱怨的"什么都混在一起"是同一类问题的镜像：
 * **页面分开、组件共享**，才既能独立又能一致。
 *
 * ## 谁该在哪个文件
 * - 这里只放**纯展示**：卡片、空态、音色弹窗宿主；
 * - `SkinStore.activate / setEnabled / removeWithFiles` 这些**写操作**留在各页面里，
 *   因为它们的失败提示语与"页面在做什么"绑在一起。
 */
@Composable
internal fun EntryCard(
    row: SkinRow,
    voiceLabel: String,
    onUse: () -> Unit,
    onBindVoice: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    SettingsCard {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = row.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = PetPalette.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    when {
                        row.active -> R.string.avatar_in_use
                        row.enabled -> R.string.avatar_enabled_on
                        else -> R.string.avatar_enabled_off
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
                color = if (row.active) PetPalette.Accent else PetPalette.TextSecondary,
            )
        }
        Text(
            text = row.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )
        // dsh149：这个形象当前会用什么音色（三层优先级的最终结果，一眼可见）。
        Text(
            text = voiceLabel,
            style = MaterialTheme.typography.labelMedium,
            color = PetPalette.Accent,
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            if (!row.active) {
                TextButton(onClick = onUse) { Text(stringResource(R.string.avatar_use)) }
            }
            TextButton(onClick = onBindVoice) { Text(stringResource(R.string.voice_bind_button)) }
            if (row.canDisable) {
                TextButton(onClick = { onToggle(!row.enabled) }) {
                    Text(
                        stringResource(
                            if (row.toggleIsDisable()) R.string.avatar_disable
                            else R.string.avatar_enable,
                        ),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDelete) {
                Text(
                    text = stringResource(R.string.avatar_delete),
                    color = PetPalette.TextSecondary,
                )
            }
        }
    }
}

/**
 * 内置形象的那一张卡（**没有删除、没有停用**）。
 *
 * 用户 2026-11-01 第 1 条：内置形象是唯一的退路 —— 删了第三方包、包坏了都得能切回来。
 * 所以它没有"删除"，也不显示"启用/停用"（它永远可用）。
 */
@Composable
internal fun BuiltinEntryCard(
    row: SkinRow,
    active: Boolean,
    voiceLabel: String,
    onUse: () -> Unit,
    onBindVoice: () -> Unit,
) {
    SettingsCard {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = row.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = PetPalette.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    if (active) R.string.avatar_in_use else R.string.avatar_enabled_on,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = if (active) PetPalette.Accent else PetPalette.TextSecondary,
            )
        }
        Text(
            text = row.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = voiceLabel,
            style = MaterialTheme.typography.labelMedium,
            color = PetPalette.Accent,
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            if (!active) {
                TextButton(onClick = onUse) { Text(stringResource(R.string.avatar_use)) }
            }
            TextButton(onClick = onBindVoice) { Text(stringResource(R.string.voice_bind_button)) }
        }
    }
}

/**
 * 第三方为空时的空态（用户 2026-11-22 ③：「空态『还没装第三方形象』+ 去导入按钮」）。
 *
 * 按钮**跳到导入页**（`Page.SKIN_IMPORT`），不再像 dsh243 那样在本页直接拉起选择器 ——
 * 拆页之后"导入"只有一处，本页（已导入列表）不该再兼职导入。
 */
@Composable
internal fun EmptyCard(onInstall: () -> Unit) {
    SettingsCard {
        Text(
            text = stringResource(R.string.avatar_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = PetPalette.TextPrimary,
        )
        Text(
            text = stringResource(R.string.resource_imported_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )
        TextButton(onClick = onInstall) {
            Text(stringResource(R.string.resource_avatar_empty_install))
        }
    }
}

/**
 * 形象包里声明的推荐音色（`voiceId` / `default_tts`）。
 *
 * [SkinRow] 只带 UI 字段，所以这里回登记簿按 id 取一次；内置形象没有声明。
 */
internal fun declaredVoiceOf(row: SkinRow): String? =
    row.id?.let { id -> SkinStore.state.value.find(id)?.voiceId }

/**
 * 音色绑定弹窗的**宿主**：内置页与已导入页共用（写操作也只有这一份）。
 *
 * [target] 为 `null` 表示没开弹窗。选中后：
 * 1. 写绑定表（`VoiceBindingStore.bind`）；
 * 2. 回调 [onBound]（页面拿那句话更新提示、并让绑定标签重新读一次）；
 * 3. **改绑的就是正在用的形象** ⇒ 立刻让 `:tts` 换成新音色（后台线程，不卡 UI）。
 *    漏掉第 3 步的后果是"绑了没效果"，那是 dsh145 的老问题。
 */
@Composable
internal fun SkinVoiceBindHost(
    target: SkinRow?,
    activeId: String?,
    onDismiss: () -> Unit,
    onBound: (String) -> Unit,
) {
    if (target == null) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    VoiceBindDialog(
        skinId = target.id,
        skinName = target.title,
        declared = declaredVoiceOf(target),
        onDismiss = onDismiss,
        onPicked = { picked ->
            VoiceBindingStore.bind(context, target.id, picked)
            onBound(
                context.getString(
                    R.string.voice_bind_bound,
                    skinVoiceLabel(context, VoiceBindingStore.load(context), target.id, declaredVoiceOf(target)),
                ),
            )
            if (activeId == target.id) {
                scope.launch {
                    val client = TtsClient(context)
                    client.selectVoice(
                        VoiceBindingStore.modelFor(
                            VoiceBindingStore.load(context),
                            target.id,
                            declaredVoiceOf(target),
                        ),
                    )
                    client.release()
                }
            }
        },
    )
}
