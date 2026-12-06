package com.bigfish.dshpet.ui

import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.TtsModelStore
import com.bigfish.dshpet.tts.VitsZhEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 试听文本：短、常用、能覆盖中文 G2P 的声母/韵母与标点。 */
private const val PROBE_TEXT = "你好呀，我是大肥鱼"

/** 把字节数说成人话（用户示例：「高阶自定义音色（1376MB）」——统一用 MB，不混 GB）。 */
private fun sizeLabel(bytes: Long?): String = "${(bytes ?: 0L) / 1024 / 1024}MB"

/**
 * 高阶音色包导入卡（dsh127 起，dsh147 全面改写文案）。
 *
 * ## 为什么主程序里没有大模型
 * 版权合规 + 体积：主程序只带一个极简内置音色做兜底，大模型（大肥鱼等）由用户导入。
 *
 * ## dsh147（群友反馈「文案太怪」）
 * 旧文案把 `.onnx`、`shared_weights.bin`、`:tts` 进程、`tts_models` 目录直接糊在界面上，
 * 标题还写「自带」、正文又说「不内置」，自相矛盾。现在这一页只说三件事：
 * **现在用的是什么 / 怎么换成更好的 / 想换点哪里**。
 * 底层术语全部收进代码注释与 logcat，不再出现在 UI 上。
 *
 * ## 导入后怎么生效
 * `:tts` 是独立进程且会缓存引擎，所以导入/删除后这里调 [TtsClient.reload] 让服务丢掉
 * 旧引擎，下一次合成自动重新选模型 —— 所以文案能直接说「已自动加载完毕」，不用叫用户重启。
 */
@Composable
fun TtsModelSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(TtsModelStore.list(context)) }
    var busy by remember { mutableStateOf(false) }
    var engineStatus by remember { mutableStateOf("—") }
    // dsh129：试听结果（"正在合成…" / "OK 12345 B 1.2s" / "失败：原因"），供真机取证与用户自测。
    var probeMsg by remember { mutableStateOf<String?>(null) }
    // dsh139：试听播放器的强引用（裸 MediaPlayer 会被 GC 回收 → 播一半中断）。
    var probePlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    // dsh248：删除音色包必须先确认（一次点击直接删=缺陷：那是用户自己导入的东西）。
    var pendingDelete by remember { mutableStateOf<TtsModelStore.Installed?>(null) }
    // 删除进行中（防止重复点；删除是 IO，1GB 的包要删一会儿）。
    var deleting by remember { mutableStateOf(false) }
    // 「重新安装内置语音」的结果（成功/失败都要有反馈，不许点了没反应）。
    var reinstallMsg by remember { mutableStateOf<String?>(null) }
    var reinstallFailed by remember { mutableStateOf(false) }
    var reinstalling by remember { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            probePlayer?.let { runCatching { it.stop() }; it.release() }
            probePlayer = null
        }
    }

    fun refresh() {
        installed = TtsModelStore.list(context)
    }

    // 绑定 :tts 进程问一次当前引擎（`:tts` 没起来会返回 none，这是正常的）。
    LaunchedEffect(installed) {
        engineStatus = runCatching { TtsClient(context).status() }.getOrDefault("none")
    }

    fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
    }

    fun onImported(result: TtsModelStore.ImportResult) {
        busy = false
        refresh()
        if (result.ok) {
            // dsh147：导入完让 :tts 丢掉旧引擎 → 下一次合成就用新音色，用户不用重启。
            scope.launch {
                runCatching { TtsClient(context).reload() }
                engineStatus = runCatching { TtsClient(context).status() }.getOrDefault("none")
                probeMsg = context.getString(
                    if (engineStatus.startsWith("builtin") || engineStatus == "none") {
                        R.string.tts_model_reload_pending
                    } else {
                        R.string.tts_model_reload_ok
                    },
                )
            }
            toast(context.getString(R.string.tts_model_import_ok, sizeLabel(result.installed?.bytes)))
        } else {
            toast(context.getString(R.string.tts_model_import_fail, result.reason ?: "?"))
        }
    }

    val zipPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch { onImported(TtsModelStore.importZip(context, uri, "imported")) }
    }
    val treePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch { onImported(TtsModelStore.importTree(context, uri, "imported")) }
    }

    SettingsCard(title = stringResource(R.string.tts_model_section_title)) {
        Text(
            stringResource(R.string.tts_model_section_hint),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )

        // —— 状态行：只回答"我现在听到的是什么" ——
        val ready = installed.firstOrNull { it.complete }
        val showStatus = ready != null || engineStatus != "none"
        val statusText = when {
            engineStatus.startsWith("web-api") ->
                stringResource(R.string.tts_voice_current_cloud)
            ready != null ->
                stringResource(R.string.tts_voice_current_custom, sizeLabel(ready.bytes))
            VitsZhEngine.isBundled(context) ->
                stringResource(R.string.tts_voice_current_builtin)
            else ->
                stringResource(R.string.tts_voice_no_model)
        }
        if (showStatus) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = PetPalette.Accent,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        // —— dsh248：把原来「去下载高阶音色包」换成真有用的动作 ——
        // 那个 release 包拆开就是 APK 内置的这套模型（已用 md5 核实），下载它等于重装一遍内置，
        // 所以入口改成「重新安装内置语音」：不联网、直接从安装包里重铺。
        if (VitsZhEngine.isBundled(context)) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    enabled = !reinstalling && !busy,
                    onClick = {
                        if (reinstalling) return@OutlinedButton
                        reinstalling = true
                        reinstallFailed = false
                        reinstallMsg = context.getString(R.string.voice_reinstall_running)
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { VitsZhEngine.reinstallBundled(context) }
                            if (ok) {
                                runCatching { TtsClient(context).reload() }
                                engineStatus = runCatching { TtsClient(context).status() }.getOrDefault("none")
                                reinstallFailed = false
                                reinstallMsg = context.getString(R.string.voice_reinstall_ok)
                            } else {
                                reinstallFailed = true
                                reinstallMsg = context.getString(reinstallFailureHint(context))
                            }
                            reinstalling = false
                        }
                    },
                ) { Text(stringResource(R.string.voice_reinstall_builtin)) }
            }
        } else {
            // 230：安装包不再内置模型；不再显示必然失败的「重新安装内置语音」。
            Text(
                text = stringResource(R.string.tts_no_builtin_hint),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        reinstallMsg?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = if (reinstallFailed) PetPalette.Danger else PetPalette.Accent,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        // 已装列表：显示**包自己的名字**（dsh249）。旧的固定词「高阶音色包」等于替用户的包
        // 承诺品质，用户导入一个小包也会被叫"高阶" —— 这个承诺不成立，已删掉。
        val builtins = remember { TtsModelStore.builtinAssets(context) }
        var unzipProgress by remember { mutableStateOf<Float?>(null) }
        // 同名包（两个都叫 imported/downloaded 很常见）用"体积 + 导入时间"区分，**不加序号**：
        // 序号会随排序变化，用户记不住。
        val duplicateNames = remember(installed) {
            installed.groupingBy { it.displayName }.eachCount().filterValues { it > 1 }.keys
        }
        if (installed.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                installed.forEach { m ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = m.displayName.ifBlank {
                                    stringResource(R.string.tts_voice_pack_name)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = if (m.complete) {
                                    val size = sizeLabel(m.bytes)
                                    if (m.displayName in duplicateNames) {
                                        size + " · " + importedAt(m.dir)
                                    } else {
                                        size
                                    }
                                } else {
                                    stringResource(R.string.tts_voice_pack_incomplete)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (m.complete) PetPalette.TextSecondary else PetPalette.Danger,
                            )
                        }
                        TextButton(
                            enabled = !deleting,
                            onClick = { pendingDelete = m },
                        ) { Text(stringResource(R.string.tts_model_delete)) }
                    }
                }
            }
        }

        // 旧的"随包附带功能包"入口（历史上 APK 里塞过的包）。用户没装高阶包时才提示。
        if (builtins.isNotEmpty() && ready == null) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.tts_model_builtin_found, builtins.joinToString("、")),
                        style = MaterialTheme.typography.labelSmall,
                        color = PetPalette.TextSecondary,
                    )
                    unzipProgress?.let { p ->
                        Text(
                            stringResource(R.string.tts_model_unzipping, (p * 100).toInt()),
                            style = MaterialTheme.typography.labelSmall,
                            color = PetPalette.Accent,
                        )
                    }
                }
                TextButton(
                    enabled = unzipProgress == null && !busy,
                    onClick = {
                        unzipProgress = 0f
                        scope.launch {
                            val r = TtsModelStore.installBuiltin(context, builtins.first()) { p ->
                                unzipProgress = p
                            }
                            unzipProgress = null
                            onImported(r)
                        }
                    },
                ) { Text(stringResource(R.string.tts_model_enable_builtin)) }
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = false,
                enabled = !busy,
                onClick = { zipPicker.launch(arrayOf("application/zip", "application/octet-stream")) },
                label = { Text(stringResource(R.string.tts_model_import_zip)) },
            )
            FilterChip(
                selected = false,
                enabled = !busy,
                onClick = { treePicker.launch(null) },
                label = { Text(stringResource(R.string.tts_model_import_dir)) },
            )
        }

        // dsh129 试听：真机唯一"必然触发 synthesize"的入口。
        // 服务是懒加载的（只有 bindService 才会拉起 :tts 进程），所以没有这个按钮就永远
        // 拿不到"真的出声了"的证据 —— 也顺便让用户自己一键验收。
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = false,
                enabled = !busy,
                onClick = {
                    if (busy) return@FilterChip
                    busy = true
                    probeMsg = context.getString(R.string.tts_model_probing)
                    scope.launch {
                        val t0 = System.currentTimeMillis()
                        val r = runCatching { TtsClient(context).synthesize(PROBE_TEXT) }.getOrNull()
                        val cost = System.currentTimeMillis() - t0
                        if (r == null || r.isEmpty()) {
                            probeMsg = context.getString(R.string.tts_model_probe_fail, "引擎未就绪或合成失败")
                        } else {
                            val dir = File(context.filesDir, "audio").apply { mkdirs() }
                            val out = File(dir, "probe-${System.currentTimeMillis()}.wav")
                            runCatching { out.writeBytes(r) }
                            probeMsg = context.getString(
                                R.string.tts_model_probe_ok, out.name, r.size, cost,
                            )
                            // 直接播，用户点一下就听到；失败不弹窗、只写进状态行。
                            // dsh139：播放器必须被长生命周期对象持有——以前是裸的
                            // `MediaPlayer().apply{…}`，只有 lambda 里的 it 引用，GC 一跑就断。
                            runCatching {
                                probePlayer?.let { runCatching { it.stop() }; it.release() }
                                probePlayer = MediaPlayer().apply {
                                    setDataSource(out.absolutePath)
                                    setOnCompletionListener {
                                        probePlayer = null
                                        it.release()
                                    }
                                    setOnErrorListener { mp, _, _ ->
                                        probePlayer = null
                                        mp.release(); true
                                    }
                                    prepare()
                                    start()
                                }
                            }.onFailure { probeMsg = "已生成但播放失败：${it.javaClass.simpleName}" }
                        }
                        busy = false
                        engineStatus = runCatching { TtsClient(context).status() }.getOrDefault("none")
                    }
                },
                label = { Text(stringResource(R.string.tts_model_probe)) },
            )
        }
        probeMsg?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = PetPalette.Accent,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        // dsh147：底部只留一句"怎么生效"，不再出现 :tts 进程 / 扫描 / 引擎名。
        Text(
            stringResource(R.string.tts_model_restart_hint),
            style = MaterialTheme.typography.labelSmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 6.dp),
        )
    }

    // —— dsh248：删除音色包的二次确认 ——
    // 标题点名"删的是哪个、多大"；正文两句说清后果（你自己导入的、删了要重新导入 /
    // 内置语音不受影响）。删除确认后用同一份列表状态**立刻**刷新，不让用户以为没删掉。
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!deleting) pendingDelete = null },
            title = {
                Text(
                    text = stringResource(
                        R.string.voice_delete_title,
                        stringResource(R.string.tts_voice_pack_name) + " · " + sizeLabel(target.bytes),
                    ),
                )
            },
            text = {
                Column {
                    Text(stringResource(R.string.voice_delete_body_imported))
                    Text(
                        stringResource(R.string.voice_delete_body_builtin_ok),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    colors = ButtonDefaults.textButtonColors(contentColor = PetPalette.Danger),
                    onClick = {
                        deleting = true
                        scope.launch {
                            withContext(Dispatchers.IO) { TtsModelStore.remove(target.dir) }
                            // 先刷新列表再关弹窗：同一屏内看到这一行消失（不是等重进页面）。
                            refresh()
                            deleting = false
                            pendingDelete = null
                            runCatching { TtsClient(context).reload() }
                            engineStatus = runCatching { TtsClient(context).status() }.getOrDefault("none")
                        }
                    },
                ) { Text(stringResource(R.string.tts_model_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { if (!deleting) pendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/**
 * 重装内置语音失败时给哪句人话。
 *
 * 只分三类，且都**不出现内部术语**（assets/释放目录/版本文件一律不许露）：
 * 安装包本身缺模型 ⇒ 建议重装应用；空间不够 ⇒ 让他清空间；其余 ⇒ 再试一次。
 */
private fun reinstallFailureHint(context: android.content.Context): Int {
    val hasAsset = runCatching {
        context.assets.list("vits")?.any { it.endsWith(".onnx") } == true
    }.getOrDefault(false)
    if (!hasAsset) return R.string.voice_reinstall_fail_broken
    val free = runCatching { context.filesDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
    if (free < REINSTALL_NEED_BYTES) return R.string.voice_reinstall_fail_space
    return R.string.voice_reinstall_fail_retry
}

/** 内置语音重装需要的空间门槛。
 *
 * 依据（`VitsZhEngine.releaseAssets()` 的实现）：它把 `assets/vits/` 逐个文件**流式复制**到
 * `files/builtin_voice/`，**不写临时副本**，所以净需求就是三个文件的体积
 * （model.onnx 39,870,124 B + lexicon.txt 2,042,943 B + tokens.txt 1,671 B ≈ 41.9MB）；
 * 旧目录在复制前已删掉，还能再腾出一些。取 **48MB**（≈41.9MB + 15% 余量）作为"别在满盘上硬来"的判据。
 * 面向用户的文案**不写这个数字**：换算成"要清多少空间"不准，写错比不写更糟。
 */
private const val REINSTALL_NEED_BYTES = 48L * 1024 * 1024

/**
 * 同名音色包的"导入时间"标注（dsh249）。
 *
 * 两个包都叫 `imported` / `downloaded` 时，列表项靠**体积 + 导入时间**区分。
 * 用目录的最后修改时间近似"导入时间"：导入就是往这个目录写文件，写完 mtime 就是那一刻。
 * 只在这一行显示，不参与排序。
 */
private fun importedAt(dir: File): String = runCatching {
    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(dir.lastModified()))
}.getOrDefault("")