package com.bigfish.dshpet.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.voice.VoiceLines

/**
 * 选择台词（P3.1 清债第 2 条，用户原话）：
 * 「在碎碎念子菜单新增一个【选择台词】列表入口。用户可浏览所有台词，
 *   点击哪条就播哪条对应的语音和文字，保留"随机播放"作为兜底。」
 *
 * 为什么放在全屏页而不是悬浮窗：菜单只放短列表（架构铁律①），
 * 49 条台词必须用可滚动的全屏页面。
 *
 * 每一行显示的**就是录音那条的原文**——文字从 [VoiceLines] 来，语音也按同一个 key 播，
 * 所以点哪条、看哪句、听哪句必然一致。
 */
@Composable
fun PhrasePickPage(onPlay: (String) -> Unit) {
    SettingsCard {
        Text(
            text = stringResource(R.string.phrase_pick_hint),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }

    // 先按上游分组列（这些组就是"随机播放"会抽到的范围）。
    for (group in GROUP_ORDER) {
        val keys = VoiceLines.filesOf(group)
        if (keys.isEmpty()) continue
        SettingsCard(title = groupTitle(group)) {
            for (key in keys) {
                PhraseRow(key, onPlay)
            }
        }
    }

    // 不在任何组里的 key（lore6–lore9 这类彩蛋）：上游只让外部接口点名播放，
    // 但我们既然收进来了，就让用户也能手动选。
    val grouped = GROUP_ORDER.flatMap { VoiceLines.filesOf(it) }.toSet()
    val extras = VoiceLines.LINES.keys.filter { it !in grouped }
    if (extras.isNotEmpty()) {
        SettingsCard(title = stringResource(R.string.voice_group_extra)) {
            Text(
                text = stringResource(R.string.voice_group_extra_hint),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
            Spacer(Modifier.height(6.dp))
            for (key in extras) {
                PhraseRow(key, onPlay)
            }
        }
    }
}

@Composable
private fun PhraseRow(key: String, onPlay: (String) -> Unit) {
    val text = VoiceLines.textOf(key) ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPlay(key) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = PetPalette.TextPrimary,
            )
            Text(
                text = key,
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.phrase_pick_play),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = PetPalette.Accent,
        )
    }
}

/** 组顺序：先日常（用户最常听的），再特殊场景。 */
private val GROUP_ORDER = listOf("idle", "click", "greet", "drag", "family", "sleep", "wake")

@Composable
private fun groupTitle(group: String): String = stringResource(
    when (group) {
        "idle" -> R.string.voice_group_idle
        "click" -> R.string.voice_group_click
        "greet" -> R.string.voice_group_greet
        "drag" -> R.string.voice_group_drag
        "family" -> R.string.voice_group_family
        "sleep" -> R.string.voice_group_sleep
        "wake" -> R.string.voice_group_wake
        else -> R.string.voice_group_extra
    },
)