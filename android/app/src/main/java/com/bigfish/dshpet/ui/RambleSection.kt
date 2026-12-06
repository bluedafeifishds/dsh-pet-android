package com.bigfish.dshpet.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.RambleConfig
import com.bigfish.dshpet.pool.SafDocuments
import com.bigfish.dshpet.voice.VoiceImporter
import kotlin.math.roundToInt

/**
 * 碎碎念设置（P3.1，需求 §162 + 用户 2026-10-25 追加与清债指令）。
 *
 * 「三个开关独立持久化，存储在互动池设置数据中；碎碎念子菜单只读写，
 * 互动池设置页新增"碎碎念"分组显示这三项，两处状态同步」。
 *
 * 清债指令第 4 条（2026-10-25）在这里落地两件事：
 * 1. 删掉「语音朗读的播放链路在后续阶段接入」这句**过时提示**（已经接入了）；
 * 2. 卡片内新增【导入语音包】——SAF 选文件夹，复制进 `filesDir/custom_voices/`。
 *    不直接记 URI，因为 SAF 授权会被系统回收（详见 [VoiceImporter]）。
 *
 * 间隔按用户口径 **3–10 分钟**默认，可调 1–30 分钟。
 */
@Composable
fun RambleSection(
    pool: InteractionPool,
    onPool: (InteractionPool) -> Unit,
    // dsh167 / UB-34：进台词管理（碎碎念用哪种台词由互动池决定，
    // 用户原话「在导入语音包的左边旁边添加个碎碎念管理，点击进入碎碎念的界面」）。
    onOpenManager: () -> Unit,
) {
    val ramble = pool.ramble
    // 空转组合：开着却什么都不输出。交互层直接挡住，不让用户存进去。
    val idleCombo = ramble.auto && !ramble.bubble && !ramble.voice

    fun update(next: RambleConfig) {
        onPool(pool.copy(ramble = next.normalized()))
    }

    SettingSwitch(R.string.ramble_auto, ramble.auto) {
        update(ramble.copy(auto = it))
    }
    SettingSwitch(R.string.ramble_bubble, ramble.bubble) {
        update(ramble.copy(bubble = it))
    }
    SettingSwitch(R.string.ramble_voice, ramble.voice) {
        update(ramble.copy(voice = it))
    }
    IntervalSlider(
        label = "最短间隔",
        seconds = ramble.minSeconds,
        onValue = { update(ramble.copy(minSeconds = it)) },
    )
    IntervalSlider(
        label = "最长间隔",
        seconds = ramble.maxSeconds,
        onValue = { update(ramble.copy(maxSeconds = it)) },
    )
    Text(
        text = if (idleCombo) {
            "自动碎碎念开着，但气泡和语音都关了 —— 这样它什么都不会说。已自动打开气泡显示。"
        } else {
            stringResource(R.string.ramble_hint)
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (idleCombo) PetPalette.Danger else PetPalette.TextSecondary,
        modifier = Modifier.padding(top = 6.dp),
    )
    VoicePackBlock(onOpenManager = onOpenManager)
}

/**
 * 语音包导入（用户清债第 4 条）。
 *
 * 复制而不引用 URI 的三个理由见 [VoiceImporter] 的类注释；这里只负责
 * 把 SAF 选到的目录交给它，并把结果如实显示出来（导入了几条、拒了几条）。
 */
@Composable
private fun VoicePackBlock(onOpenManager: () -> Unit) {
    val context = LocalContext.current
    val root = remember { VoiceImporter.rootOf(context) }
    var count by remember { mutableIntStateOf(VoiceImporter.count(root)) }
    var message by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 授权持久化：不调的话重启后整包失效（SafDocuments 的老教训）。
        SafDocuments.takeReadPermission(context, uri)
        val result = VoiceImporter.importTree(context, uri, root)
        count = VoiceImporter.count(root)
        message = when {
            result.error != null -> result.error
            result.accepted == 0 && result.rejected.isEmpty() -> null
            else -> buildString {
                append("导入完成：新增 ${result.imported} 条，替换 ${result.replaced} 条。")
                if (result.rejected.isNotEmpty()) {
                    append(" 有 ${result.rejected.size} 个文件没导入。")
                }
            }
        }
    }

    Text(
        text = stringResource(R.string.voice_pack_title),
        style = MaterialTheme.typography.titleSmall,
        color = PetPalette.TextPrimary,
        modifier = Modifier.padding(top = 14.dp),
    )
    Text(
        text = if (count > 0) {
            stringResource(R.string.voice_pack_count, count)
        } else {
            stringResource(R.string.voice_pack_none)
        },
        style = MaterialTheme.typography.bodySmall,
        color = PetPalette.TextSecondary,
    )
    Text(
        text = stringResource(R.string.voice_pack_hint),
        style = MaterialTheme.typography.bodySmall,
        color = PetPalette.TextSecondary,
        modifier = Modifier.padding(top = 4.dp),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        // 放在【导入语音包】**左边**（用户点名位置）。
        TextButton(onClick = onOpenManager) {
            Text(stringResource(R.string.ramble_manage))
        }
        TextButton(onClick = { picker.launch(null) }) {
            Text(stringResource(R.string.voice_pack_import))
        }
        if (count > 0) {
            TextButton(onClick = {
                VoiceImporter.clear(root)
                count = 0
                message = null
            }) {
                Text(stringResource(R.string.voice_pack_clear))
            }
        }
    }
    message?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.Accent,
        )
    }
}

/** 间隔滑块：1–30 分钟，显示成「3 分钟」这种人类单位。 */
@Composable
private fun IntervalSlider(label: String, seconds: Float, onValue: (Float) -> Unit) {
    // dsh112（UB-24）：拖动只改草稿（分钟），松手才写盘 —— 与其它滑块同一口径。
    var draftMinutes by remember(seconds) { mutableStateOf((seconds / 60f).coerceIn(1f, 30f)) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, modifier = Modifier.weight(1f))
        Text("${draftMinutes.roundToInt()} 分钟")
    }
    Slider(
        value = draftMinutes,
        onValueChange = { draftMinutes = it },
        onValueChangeFinished = { onValue(draftMinutes * 60f) },
        valueRange = 1f..30f,
        modifier = Modifier.fillMaxWidth(),
    )
}