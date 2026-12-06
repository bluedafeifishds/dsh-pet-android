package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.tts.BuiltinVoiceConfig
import com.bigfish.dshpet.tts.BuiltinVoiceConfigStore
import kotlin.math.roundToInt

/**
 * 内置音色的听感调节（dsh146）。
 *
 * 用户原话：「8kHz 声音太虚了，像剧烈运动后没喝水……给内置音色加两个滑块：语速 0.5x-2.0x、
 * 音调 -12 到 +12 半音，默认语速 1.1x、音调 +2。」
 *
 * 只影响**内置**音色（导入的大包 / 网页 API 有自己的参数，不动）。
 * 改完不需要重启进程：`VitsZhEngine` 每次合成前现读配置。
 */
@Composable
fun BuiltinVoiceSection() {
    val context = LocalContext.current
    val saved = remember { BuiltinVoiceConfigStore.load(context) }
    var speed by remember { mutableFloatStateOf(saved.speed) }
    var pitch by remember { mutableFloatStateOf(saved.pitch) }

    fun persist() {
        BuiltinVoiceConfigStore.save(context, BuiltinVoiceConfig(speed, pitch))
    }

    SettingsCard(title = stringResource(R.string.builtin_voice_title)) {
        // 用户要求"显眼的一句引导"：内置只是兜底，想要好听要换大包或云端 API。
        Text(
            text = stringResource(R.string.builtin_voice_lead),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.Accent,
            fontWeight = FontWeight.Bold,
        )

        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.builtin_voice_speed), style = MaterialTheme.typography.bodyMedium)
            Text(
                "%.2fx".format(speed),
                style = MaterialTheme.typography.labelMedium,
                color = PetPalette.Accent,
            )
        }
        Slider(
            value = speed,
            onValueChange = { speed = it },
            onValueChangeFinished = { persist() },
            valueRange = BuiltinVoiceConfig.MIN_SPEED..BuiltinVoiceConfig.MAX_SPEED,
            steps = 29, // 0.05 一档，手感细但不至于滑到崩溃
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.builtin_voice_pitch), style = MaterialTheme.typography.bodyMedium)
            Text(
                "%+.0f 半音".format(pitch),
                style = MaterialTheme.typography.labelMedium,
                color = PetPalette.Accent,
            )
        }
        Slider(
            value = pitch,
            onValueChange = { pitch = it.roundToInt().toFloat() },
            onValueChangeFinished = { persist() },
            valueRange = BuiltinVoiceConfig.MIN_PITCH..BuiltinVoiceConfig.MAX_PITCH,
            steps = 23, // -12..+12，每档 1 个半音
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = stringResource(R.string.builtin_voice_hint),
            style = MaterialTheme.typography.labelSmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
                onClick = {
                    speed = BuiltinVoiceConfig().speed
                    pitch = BuiltinVoiceConfig().pitch
                    persist()
                },
            ) { Text(stringResource(R.string.builtin_voice_reset)) }
        }
    }
}
