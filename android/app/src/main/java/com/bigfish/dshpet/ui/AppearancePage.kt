package com.bigfish.dshpet.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.R
import com.bigfish.dshpet.SettingsRepository
import com.bigfish.dshpet.pool.BackgroundStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 【个性化外观】页（dsh154，用户 2026-10-25 的长期欠账）。
 *
 * 用户原话（2026-10-25）：「必须支持 jpg/png/webp 及 gif 动图；必须用 Coil 加载并限制长边
 * 最大 2048px；动图需限制时长防发热；必须自动加半透明深色遮罩保证文字清晰。请确保现在的
 * 背景代码是通过统一状态读取的，方便以后接入。」另两条铁律：
 * ①入口在**全屏 MainActivity** 的子页（这里）；
 * ②**绝不在悬浮窗里放任何选图按钮** —— 这一页只存在于应用内。
 *
 * 只管三件事：选图（jpg/png/webp/gif）/ 看当前用的是哪张 / 移除回纯色。
 * 选完立刻生效：写 `PetOptions.backgroundPath`，所有页面共用的 `PetBackdropLayer` 自动换底。
 */
@Composable
fun AppearancePage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val options by SettingsRepository.options.collectAsState()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val current = BackgroundStore.fileOf(context.filesDir, options.backgroundPath)

    fun clear(note: String?) {
        val previous = SettingsRepository.current().backgroundPath
        // 先把状态切回纯色、再删文件：反过来的话状态会短暂指向一个已经不存在的文件。
        SettingsRepository.save(SettingsRepository.current().copy(backgroundPath = null))
        BackgroundStore.remove(context.filesDir, previous)
        status = note
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        status = context.getString(R.string.appearance_importing)
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                BackgroundStore.import(context, context.filesDir, uri)
            }
            if (!imported.ok) {
                status = when (imported.failure) {
                    BackgroundStore.Failure.TOO_LARGE -> context.getString(R.string.appearance_too_large)
                    else -> context.getString(R.string.appearance_bad_file)
                }
                busy = false
                return@launch
            }
            // 换图顺序：记旧路径 → 状态切到新图 → 删旧文件。
            val previous = SettingsRepository.current().backgroundPath
            SettingsRepository.save(
                SettingsRepository.current().copy(backgroundPath = imported.path),
            )
            BackgroundStore.remove(context.filesDir, previous)
            status = context.getString(R.string.appearance_applied)
            busy = false
        }
    }

    SettingsCard(
        title = stringResource(R.string.appearance_current_title),
        hint = stringResource(R.string.appearance_current_hint),
    ) {
        Text(
            text = if (current != null) {
                stringResource(R.string.appearance_current_value, sizeText(current))
            } else {
                stringResource(R.string.appearance_current_none)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (current != null) {
            TextButton(onClick = { clear(context.getString(R.string.appearance_removed)) }) {
                Text(stringResource(R.string.appearance_remove))
            }
        }
    }

    SettingsCard(
        title = stringResource(R.string.appearance_pick_title),
        hint = stringResource(R.string.appearance_pick_hint),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            TextButton(
                onClick = {
                    // OpenDocument 而不是 OpenDocumentTree：只选一张图，不要目录权限。
                    picker.launch(arrayOf("image/*"))
                },
                enabled = !busy,
            ) {
                Text(stringResource(R.string.appearance_pick_button))
            }
        }
        if (status != null) {
            Text(
                text = status!!,
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
    }

    SettingsCard(
        title = stringResource(R.string.appearance_limits_title),
        hint = stringResource(R.string.appearance_limits_hint),
    ) {
        Text(
            text = stringResource(R.string.appearance_limits_body),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }
}

/** 文件大小的用户口径（1 位小数），不暴露字节数。 */
private fun sizeText(file: File): String {
    val kb = file.length() / 1024.0
    return if (kb < 1024) "${kb.toInt()} KB" else String.format("%.1f MB", kb / 1024.0)
}
