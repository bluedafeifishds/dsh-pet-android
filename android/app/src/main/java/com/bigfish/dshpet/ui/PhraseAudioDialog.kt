package com.bigfish.dshpet.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.pool.AudioStore
import com.bigfish.dshpet.pool.PhraseItem
import com.bigfish.dshpet.pool.PhraseState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 台词配音（P4.5 第 6 条，UI 侧）：把台词池里**每一条**列出来，逐条绑定/解绑录音。
 *
 * ## 为什么是"逐条列表"而不是在编辑框里塞按钮
 * 台词编辑弹窗是多行纯文本（一行一条），文本与行之间没有稳定的对应关系——
 * 用户在中间插一行，按钮就会挂到别的台词上。真正的身份是 [PhraseItem.id]，
 * 所以配音必须发生在**条目列表**上，这才是"这条台词配这段录音"的唯一正确落点。
 *
 * ## 交互纪律
 * 1. SAF 选音频是系统 UI，选完**立刻整份复制**进私有目录（[AudioStore.import]），
 *    池子里只留相对路径——授权失效也不会变成哑巴。
 * 2. 复制期间该条按钮禁用（防连点产生两份文件）。
 * 3. 重绑 / 解绑都**同步删掉旧文件**，不让 `filesDir/audio/` 越攒越多。
 * 4. 文件被外部清理时如实显示「录音文件已丢失」，而不是假装"已绑定"。
 */
@Composable
fun PhraseAudioDialog(
    state: PhraseState,
    items: List<PhraseItem>,
    onItems: (List<PhraseItem>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val filesDir = context.filesDir
    val scope = rememberCoroutineScope()
    // 正在等系统文件选择器的那一条（SAF 是系统 UI，回调回来才知道用户选没选）
    var waiting by remember { mutableStateOf<String?>(null) }
    // 正在复制的那一条：复制期间把按钮禁掉
    var copying by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val itemId = waiting
        waiting = null
        if (uri == null || itemId == null) return@rememberLauncherForActivityResult
        val previous = items.firstOrNull { it.id == itemId }?.audioUri
        copying = itemId
        message = null
        scope.launch {
            val imported = AudioStore.import(context, filesDir, uri, itemId)
            copying = null
            val relative = imported.relative
            if (relative == null) {
                message = context.getString(
                    R.string.pool_audio_failed,
                    failureText(context, imported.failure),
                )
                return@launch
            }
            // 重绑：旧文件必须删掉，否则每换一次录音就多留一份垃圾。
            if (previous != null && previous != relative) {
                withContext(Dispatchers.IO) { AudioStore.delete(filesDir, previous) }
            }
            onItems(items.map { if (it.id == itemId) it.copy(audioUri = relative) else it })
            message = context.getString(R.string.pool_audio_done)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.pool_audio_title) + " · " + stringResource(labelOf(state)),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (items.isEmpty()) {
                    Text(
                        text = stringResource(R.string.pool_audio_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                    )
                }
                items.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 2.dp),
                        ) {
                            Text(
                                text = item.text,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = statusText(filesDir, item),
                                style = MaterialTheme.typography.bodySmall,
                                color = statusColor(filesDir, item),
                            )
                        }
                        if (copying == item.id) {
                            Text(
                                text = stringResource(R.string.pool_audio_importing),
                                style = MaterialTheme.typography.bodySmall,
                                color = PetPalette.Secondary,
                            )
                        } else {
                            IconButton(
                                onClick = {
                                    waiting = item.id
                                    picker.launch(arrayOf("audio/*"))
                                },
                                enabled = copying == null,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VolumeUp,
                                    contentDescription = stringResource(R.string.pool_audio_pick),
                                    tint = PetPalette.Accent,
                                )
                            }
                            TextButton(
                                onClick = {
                                    val previous = item.audioUri
                                    onItems(
                                        items.map {
                                            if (it.id == item.id) it.copy(audioUri = null) else it
                                        },
                                    )
                                    message = null
                                    if (previous != null) {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                AudioStore.delete(filesDir, previous)
                                            }
                                        }
                                    }
                                },
                                enabled = item.hasAudio && copying == null,
                            ) { Text(stringResource(R.string.pool_audio_clear)) }
                        }
                    }
                }
                Text(
                    text = stringResource(
                        R.string.pool_audio_hint,
                        AudioStore.MAX_SECONDS,
                        AudioStore.MAX_BYTES / (1024 * 1024),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
                message?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.Secondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.back)) }
        },
    )
}

@Composable
private fun statusText(filesDir: File, item: PhraseItem): String = when {
    !item.hasAudio -> stringResource(R.string.pool_audio_unbound)
    AudioStore.exists(filesDir, item.audioUri) -> stringResource(R.string.pool_audio_bound)
    else -> stringResource(R.string.pool_audio_missing)
}

@Composable
private fun statusColor(filesDir: File, item: PhraseItem) = when {
    !item.hasAudio -> PetPalette.TextSecondary
    AudioStore.exists(filesDir, item.audioUri) -> PetPalette.Secondary
    else -> PetPalette.Danger
}

/** 失败原因 → 用户看得懂的一句话（不让界面自己猜）。 */
private fun failureText(context: android.content.Context, failure: AudioStore.Failure?): String =
    when (failure) {
        AudioStore.Failure.NOT_AUDIO -> context.getString(R.string.pool_audio_failed_audio)
        AudioStore.Failure.TOO_LARGE -> context.getString(
            R.string.pool_audio_failed_large,
            AudioStore.MAX_BYTES / (1024 * 1024),
        )

        AudioStore.Failure.TOO_LONG -> context.getString(
            R.string.pool_audio_failed_long,
            AudioStore.MAX_SECONDS,
        )

        else -> context.getString(R.string.pool_audio_failed_io)
    }