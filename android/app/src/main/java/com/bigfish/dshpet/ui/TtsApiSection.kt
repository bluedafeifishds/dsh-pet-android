package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.tts.RemoteTtsEngine
import com.bigfish.dshpet.tts.TtsApiConfig
import com.bigfish.dshpet.tts.TtsApiConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 测试用的合成文本：短、常用、能覆盖中文声母韵母与标点。 */
private const val API_PROBE_TEXT = "你好呀，我是大肥鱼"

/**
 * 网页端语音接口卡片（dsh142）。
 *
 * 用户 2026-11-17 的裁决：「只需要给我们的应用装个语音生成的 tts/RVC 的 api 接入接口就行」。
 * 这张卡就是那个接口的配置入口：填地址 → 测试 → 保存。开启后 `:tts` 进程会优先用
 * [RemoteTtsEngine]，手机不再跑 ONNX，也不需要导入 944MB 模型包。
 */
@Composable
fun TtsApiSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(TtsApiConfigStore.load(context)) }
    var baseUrl by remember { mutableStateOf(config.baseUrl) }
    var refAudio by remember { mutableStateOf(config.refAudioPath) }
    var promptText by remember { mutableStateOf(config.promptText) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun persist() {
        config = config.copy(
            baseUrl = baseUrl.trim(),
            refAudioPath = refAudio.trim(),
            promptText = promptText.trim(),
        )
        TtsApiConfigStore.save(context, config)
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        // 232：配置项统一进 SettingsCard，卡片内容色才会命中 TextPrimary（129 同根因）。
        SettingsCard(title = stringResource(R.string.tts_api_title)) {
            Text(
                stringResource(R.string.tts_api_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            OutlinedTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it },
            label = { Text(stringResource(R.string.tts_api_base)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        OutlinedTextField(
            value = refAudio,
            onValueChange = { refAudio = it },
            label = { Text(stringResource(R.string.tts_api_ref)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        OutlinedTextField(
            value = promptText,
            onValueChange = { promptText = it },
            label = { Text(stringResource(R.string.tts_api_prompt)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )

        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            TextButton(onClick = {
                persist()
                message = context.getString(R.string.tts_api_saved)
            }) { Text(stringResource(R.string.tts_api_save)) }

            TextButton(
                enabled = !busy && baseUrl.isNotBlank(),
                onClick = {
                    persist()
                    busy = true
                    message = context.getString(R.string.tts_api_testing)
                    // 用刚保存的这份配置做一次真实合成：能拿回合法 WAV 才算"接口可用"。
                    val probe = config.copy(baseUrl = baseUrl.trim(), enabled = true)
                    scope.launch {
                        val started = System.currentTimeMillis()
                        val bytes = withContext(Dispatchers.IO) {
                            RemoteTtsEngine(probe).synthesize(API_PROBE_TEXT, "probe")
                        }
                        val cost = System.currentTimeMillis() - started
                        message = if (bytes != null) {
                            context.getString(R.string.tts_api_ok, bytes.size / 1024, cost)
                        } else {
                            context.getString(R.string.tts_api_fail, "拿不到 WAV（看 logcat 的 RemoteTts 标签）")
                        }
                        busy = false
                    }
                },
            ) { Text(stringResource(R.string.tts_api_test)) }
        }

        message?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        }

        // 232：启用开关是独立一块，单独一张卡；不再和地址配置挤在同一个无卡容器里。
        SettingsCard {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.tts_api_enabled),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = config.enabled, onCheckedChange = { on ->
                    config = config.copy(enabled = on)
                    TtsApiConfigStore.save(context, config)
                })
            }
        }
    }
}
