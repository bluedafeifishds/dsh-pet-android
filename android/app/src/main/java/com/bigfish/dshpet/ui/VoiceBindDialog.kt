package com.bigfish.dshpet.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.tts.TtsModelStore
import com.bigfish.dshpet.tts.VoiceBindingStore

/**
 * dsh149：**一个可选音色**。
 *
 * [id] 语义与 [VoiceBindingStore] 一致：`null` = 跟随全局 / `builtin` = 内置极简 / 其他 = 模型目录名。
 */
data class VoiceChoice(val id: String?, val label: String, val detail: String)

/**
 * 可选音色清单（全局默认 + 内置 + 已导入的包）。
 *
 * 只列 `complete` 的包：不完整的包给人选上了，切过去必然静默降级，
 * 用户会以为"绑了没效果"（dsh145 的老问题），所以这里直接不给选。
 */
fun voiceChoices(context: Context): List<VoiceChoice> {
    val out = ArrayList<VoiceChoice>()
    out += VoiceChoice(null, context.getString(R.string.voice_bind_follow_global),
        context.getString(R.string.voice_bind_follow_global_hint))
    out += VoiceChoice(VoiceBindingStore.BUILTIN, context.getString(R.string.voice_bind_builtin),
        context.getString(R.string.voice_bind_builtin_hint))
    TtsModelStore.list(context)
        .filter { it.complete }
        .forEach { inst ->
            out += VoiceChoice(
                inst.id,
                context.getString(R.string.tts_voice_pack_name),
                "${inst.bytes / 1024 / 1024}MB" + " · " + inst.id,
            )
        }
    return out
}

/** 把一个 voiceId 说成人话（找不到对应包就退回 id 本身，比显示空白强）。 */
fun voiceLabel(context: Context, voiceId: String?, bindings: VoiceBindingStore.Bindings): String = when {
    voiceId == null -> bindings.global?.let { voiceLabel(context, it, bindings) }
        ?: context.getString(R.string.voice_bind_auto)
    voiceId == VoiceBindingStore.BUILTIN -> context.getString(R.string.voice_bind_builtin)
    else -> {
        val inst = TtsModelStore.list(context).firstOrNull { it.id == voiceId }
        if (inst != null && inst.complete) {
            context.getString(R.string.tts_voice_pack_name) + "（${inst.bytes / 1024 / 1024}MB）"
        } else {
            context.getString(R.string.voice_bind_missing, voiceId)
        }
    }
}

/**
 * 某个形象**当前实际会用什么音色**（三层优先级：手动绑定 → 包声明 → 全局）。
 *
 * 返回已经说成人话的字符串，形象卡片与音色页共用，避免两处口径漂移。
 */
fun skinVoiceLabel(
    context: Context,
    bindings: VoiceBindingStore.Bindings,
    skinId: String?,
    declared: String?,
): String {
    val effective = VoiceBindingStore.modelFor(bindings, skinId, declared)
    val manual = bindings.of(skinId)
    return when {
        manual != null -> context.getString(R.string.voice_bind_bound, voiceLabel(context, manual, bindings))
        declared != null -> context.getString(R.string.voice_bind_declared, voiceLabel(context, declared, bindings))
        else -> context.getString(R.string.voice_bind_follow_global_value, voiceLabel(context, effective, bindings))
    }
}

/**
 * 【音色绑定】弹窗：给一个形象挑音色。
 *
 * 用户 2026-11-18 需求原文：「在【形象管理】的每个形象卡片上…加一个【音色绑定】按钮。
 * 点击可以弹出一个弹窗，让用户从'已导入的音色列表'中选一个绑定给这个形象。如果不选，就默认用全局。」
 */
@Composable
fun VoiceBindDialog(
    skinId: String?,
    skinName: String,
    declared: String?,
    onDismiss: () -> Unit,
    onPicked: (String?) -> Unit,
) {
    val context = LocalContext.current
    val choices = remember(skinId) { voiceChoices(context) }
    val bindings = remember(skinId) { VoiceBindingStore.load(context) }
    val current = bindings.of(skinId)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.voice_bind_title) + " · " + skinName) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (declared != null && current == null) {
                    Text(
                        text = stringResource(R.string.voice_bind_declared, voiceLabel(context, declared, bindings)),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.Accent,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
                choices.forEach { choice ->
                    val selected = when {
                        current != null -> current == choice.id
                        else -> choice.id == null
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onPicked(choice.id)
                                onDismiss()
                            }
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = (if (selected) "✓ " else "") + choice.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) PetPalette.Accent else PetPalette.TextPrimary,
                        )
                        Text(
                            text = choice.detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = PetPalette.TextSecondary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
