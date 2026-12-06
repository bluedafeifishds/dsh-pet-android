package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R
import com.bigfish.dshpet.ThrowStrength

/**
 * 手感（220）：点击 Q 弹 / 甩出力度 / 播放速率。
 *
 * 数值来源：Q 弹桌面硬编码 220ms + 10%/15%（`pet/pet_sprite.py`），
 * 甩出档位 `pet/physics.py::THROW_STRENGTH_CAPS`，播放速率桌面 UI 档位
 * `settings_pet_controls.py`。改完走 `onChanged -> SettingsRepository`，即时生效。
 */
@Composable
fun FeelSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    var ms by remember(options.clickSquashMs) { mutableIntStateOf(options.clickSquashMs) }
    var bounces by remember(options.clickSquashBounces) {
        mutableIntStateOf(options.clickSquashBounces)
    }
    var strength by remember(options.clickSquashStrength) {
        mutableStateOf((options.clickSquashStrength * 100f).toInt())
    }

    SettingsCard(title = stringResource(R.string.feel_title)) {
        HintText(stringResource(R.string.feel_hint))

        SettingSwitch(R.string.feel_squash_title, options.clickSquashEnabled) {
            onChanged(options.copy(clickSquashEnabled = it))
        }
        Text(
            text = stringResource(R.string.feel_squash_hint),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
        if (options.clickSquashEnabled) {
            Spacer(Modifier.height(2.dp))
            SettingSlider(
                label = R.string.feel_squash_ms,
                valueText = stringResource(R.string.feel_squash_ms_value, ms),
                value = ms.toFloat(),
                range = 100f..500f,
                changed = { ms = it.toInt().coerceIn(100, 500) },
                onFinished = { onChanged(options.copy(clickSquashMs = ms)) },
            )
            HintText(stringResource(R.string.feel_squash_ms_hint))
            SettingSlider(
                label = R.string.feel_squash_bounces,
                valueText = stringResource(R.string.feel_squash_bounces_value, bounces),
                value = bounces.toFloat(),
                range = 1f..5f,
                changed = { bounces = it.toInt().coerceIn(1, 5) },
                onFinished = { onChanged(options.copy(clickSquashBounces = bounces)) },
            )
            SettingSlider(
                label = R.string.feel_squash_strength,
                valueText = stringResource(R.string.feel_squash_strength_value, strength),
                value = strength.toFloat(),
                range = 50f..100f,
                changed = { strength = it.toInt().coerceIn(50, 100) },
                onFinished = {
                    onChanged(options.copy(clickSquashStrength = strength / 100f))
                },
            )
            HintText(stringResource(R.string.feel_squash_strength_hint))
        }

        Spacer(Modifier.height(8.dp))
        SettingChoice(
            label = R.string.feel_throw_title,
            selected = options.throwStrength.key,
            choices = listOf(
                ThrowStrength.GENTLE.key to R.string.feel_throw_gentle,
                ThrowStrength.STANDARD.key to R.string.feel_throw_standard,
                ThrowStrength.STRONG.key to R.string.feel_throw_strong,
                ThrowStrength.CRAZY.key to R.string.feel_throw_crazy,
            ),
            changed = { onChanged(options.copy(throwStrength = ThrowStrength.fromKey(it))) },
        )
        HintText(stringResource(R.string.feel_throw_hint))

        Spacer(Modifier.height(8.dp))
        val speeds = listOf(
            0.5f to R.string.feel_speed_05,
            0.75f to R.string.feel_speed_075,
            1.0f to R.string.feel_speed_1,
            1.25f to R.string.feel_speed_125,
            1.5f to R.string.feel_speed_15,
            2.0f to R.string.feel_speed_2,
        )
        SettingChoice(
            label = R.string.feel_speed_title,
            selected = speeds.firstOrNull { kotlin.math.abs(it.first - options.playbackSpeed) < 0.001f }
                ?.first?.toString() ?: "1.0",
            choices = speeds.map { it.first.toString() to it.second },
            changed = { onChanged(options.copy(playbackSpeed = it.toFloatOrNull() ?: 1f)) },
        )
        HintText(stringResource(R.string.feel_speed_hint))
        RestoreDefaultsButton {
            // 223 直接恢复默认，不做二次确认（低风险、可重调）。
            onChanged(
                options.copy(
                    clickSquashEnabled = true,
                    clickSquashMs = 220,
                    clickSquashBounces = 1,
                    clickSquashStrength = 1f,
                    throwStrength = ThrowStrength.STANDARD,
                    playbackSpeed = 1f,
                ),
            )
        }
    }
}
