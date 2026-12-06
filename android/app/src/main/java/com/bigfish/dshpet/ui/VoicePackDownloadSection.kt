package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.TtsModelStore
import com.bigfish.dshpet.tts.VoicePackDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 高阶音色包一键下载（dsh143，dsh147 加入直链接口与高亮）。
 *
 * ## ⚠️ dsh248 起**没有 UI 入口了**（用户拍板 A：音色页只留一个"装音色包"的语义）
 * 这一整块不再被 `VoicePage` 渲染。**代码保留、不删**，原因有两条：
 * 1. `MainActivity` 的调试直通 `pet.TTS_DOWNLOAD` 仍在调 [VoicePackDownloader]，删 UI 不影响那条链；
 * 2. 将来若要恢复"从链接安装"，入口和这条链是现成的，不必重写。
 * 恢复方式：在 `ui/page/VoicePage.kt` 末尾加回一行
 * `VoicePackDownloadSection(defaultUrl = HIGH_END_PACK_URL, highlighted = false)`。
 * ⚠️ 恢复前先换一个**真正不同**的模型包 —— dsh248 已核实 `feiyu-voice-model` 与 APK 内置 md5 相同。
 *
 * 用户 2026-11-17 的架构裁决：「APK 带保底音色 + 一键下载 VITS 大包」。
 * 这张卡负责后半句：地址 → 下载 → 自动调用 dsh137 做好的导入逻辑
 * （空间预检、流式解压、失败回滚都由 [TtsModelStore.importZipFile] 保证，这里不重复实现）。
 *
 * @param defaultUrl 预置的官方包地址（见 VoicePage 的 `HIGH_END_PACK_URL`）。留空则输入框为空，
 *   用户可自己贴地址；填了就自动带出来，点一下按钮即可下载。
 * @param highlighted 标题是否染成强调色（老入口"点按钮跳过来"时用；dsh248 后恒为 false）。
 *
 * 为什么不调系统下载器：系统 DownloadManager 把文件放到公共目录，我们还得再要一次
 * 存储权限去读；自己下到 `cacheDir` 再用 File 直接解压，权限面更小、链路更短。
 */
@Composable
fun VoicePackDownloadSection(defaultUrl: String = "", highlighted: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember(defaultUrl) { mutableStateOf(defaultUrl) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var message by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            stringResource(R.string.voice_dl_title),
            style = MaterialTheme.typography.titleMedium,
            color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        Text(
            stringResource(R.string.voice_dl_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text(stringResource(R.string.voice_dl_url)) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            TextButton(
                enabled = !busy && url.isNotBlank(),
                onClick = {
                    busy = true
                    progress = 0f
                    message = context.getString(R.string.voice_dl_starting)
                    scope.launch {
                        val dl = withContext(Dispatchers.IO) {
                            VoicePackDownloader.download(context, url) { p ->
                                progress = if (p < 0f) 0f else p
                            }
                        }
                        if (dl.file == null) {
                            message = context.getString(R.string.voice_dl_fail, dl.message)
                            busy = false
                            return@launch
                        }
                        message = context.getString(R.string.voice_dl_installing)
                        // 下载完成 → 复用 SAF 导入同一条路径（importZipFile 接受 File）。
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                TtsModelStore.importZipFile(
                                    context = context,
                                    file = dl.file,
                                    modelId = "downloaded",
                                ) { p -> progress = p }
                            }.getOrNull()
                        }
                        message = if (result?.ok == true) {
                            // dsh148：下完立刻让 :tts 丢掉旧引擎 → 新音色下一次说话就生效。
                            runCatching { TtsClient(context).reload() }
                            context.getString(
                                R.string.voice_dl_ok,
                                (result.installed?.bytes ?: 0L) / 1024 / 1024,
                            )
                        } else {
                            context.getString(
                                R.string.voice_dl_fail,
                                result?.reason ?: "导入失败：看 logcat 的 TtsModelStore",
                            )
                        }
                        runCatching { dl.file.delete() }
                        busy = false
                    }
                },
            ) { Text(stringResource(R.string.voice_dl_button)) }
        }
        if (busy) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
            Text(
                "${(progress * 100).toInt()}%",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 2.dp),
            )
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
}
