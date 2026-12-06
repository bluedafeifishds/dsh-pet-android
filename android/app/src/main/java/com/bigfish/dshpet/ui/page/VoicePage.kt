package com.bigfish.dshpet.ui.page

// 外壳 / 卡片 / 配色等公共件都在 ui 包里（本文件是从那里拆出来的，所以按包导入）。
import com.bigfish.dshpet.ui.*
import com.bigfish.dshpet.tts.TtsModelStore
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.VitsZhEngine

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.BuildConfig
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R
import com.bigfish.dshpet.WeatherKind
import com.bigfish.dshpet.actions.ActionPurpose
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.PoolRepository
import com.bigfish.dshpet.pool.TtsQueue
import com.bigfish.dshpet.skin.SkinStore
import com.bigfish.dshpet.tts.VoiceBindingStore
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext

/** 音色管理：承载批 1 的点击音效（开关/音量/自选音源/试听）。 */
@Composable
fun VoicePage(
    options: PetOptions,
    audioName: String?,
    onChanged: (PetOptions) -> Unit,
    onPick: () -> Unit,
    onPreview: () -> Unit,
    loading: Boolean,
    failed: Boolean,
) {
    SettingsCard {
        ClickSoundSection(
            options = options,
            sourceLabel = audioName,
            onChanged = onChanged,
            onPick = onPick,
            onPreview = onPreview,
            loading = loading,
            failed = failed,
            showToggle = false,
        )
    }
    // dsh147：音色页的「去下载高阶音色包」按钮 → 把用户引到下面那张下载卡。
    // dsh248：**那张卡不再渲染**（用户拍板 A）。原因：同一页的 `TtsModelSection` 里本来就有
    // 「导入音色包（zip）/ 导入文件夹」两个正经入口，再留一张"贴 URL 下载"等于给同一件事
    // 开第二条路，而且它下的就是 APK 内置那套模型（已用 md5 核实），名不副实。
    // 代码保留：`VoicePackDownloader` 仍被 `MainActivity` 的调试直通 `pet.TTS_DOWNLOAD` 使用，
    // 不能当死代码删；`HIGH_END_PACK_URL` 一并留着（见文件末尾的注释）。
    // dsh149：当前全局音色 / 当前形象专属音色（用户要求"音色管理卡片里要明确显示"）。
    // 232：没有任何可用语音（本地模型/导入模型/云端）时，整张「当前音色」卡不可见。
    val voiceContext = LocalContext.current
    var voiceStatus by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        voiceStatus = runCatching { TtsClient(voiceContext).status() }.getOrDefault("none")
    }
    val hasAnyVoice = voiceStatus != null && voiceStatus != "none"
    if (hasAnyVoice) VoiceScopeCard()
    // dsh146：内置音色的语速/音调滑块（用户「8kHz 太虚了，给两个滑块让它精神点」）。
    // 放在最前面：它是"现在就能听到"的那一档，导入/下载属于"以后想更好"的档。
    // 230：没有内置资产且没有导入模型时，这组调节器没有任何效果 ⇒ 隐藏，不置灰。
    val hasLocalModel = runCatching {
        VitsZhEngine.isBundled(voiceContext) ||
            TtsModelStore.list(voiceContext).any { it.complete }
    }.getOrDefault(false)
    if (hasLocalModel) BuiltinVoiceSection()
    // dsh140（用户「我找了半天才发现在动作那，这位置反人类」）：语音功能包导入从
    // 「互动池 → 动作」搬到「音色管理」，紧跟在点击音效之后——它本来就属于音色范畴。
    // dsh248：这个区块里就是「导入 zip / 导入文件夹 / 试听 / 重新安装内置语音」，装包的入口在这里。
    TtsModelSection()
    // dsh142：网页端 TTS/RVC 接口配置（用户裁决「装个 api 接入接口就行」）。
    TtsApiSection()
}

/**
 * dsh149：「当前全局音色 / 当前形象专属音色」总览卡。
 *
 * 用户原话：「在【音色管理】卡片里，也要明确显示'当前全局音色'和'当前形象专属音色'。」
 *
 * 两行的区别：
 * - **全局音色**：没被形象绑定覆盖时，所有形象默认用的那个（可在弹窗里"跟随全局"回到这里）；
 * - **形象专属**：当前正在用的形象绑定的那个；没绑就写"未绑定（跟随全局）"，
 *   但若形象包自己声明了 `voiceId`，这里显示"形象自带"，避免用户误以为"我什么也没设"。
 */
@Composable
private fun VoiceScopeCard() {
    val context = LocalContext.current
    // 形象登记簿：跟随热切换实时刷新（页面写、服务读，同一份 StateFlow）。
    runCatching { SkinStore.install(context) }
    val skinState by SkinStore.state.collectAsState()
    // 每次进页面重新读一次绑定表（改绑在形象页完成，回来就能看到新值）。
    val bindings = remember { VoiceBindingStore.load(context) }
    val active = skinState.find(skinState.activeId)
    SettingsCard(title = context.getString(R.string.tts_scope_title)) {
        Text(
            text = context.getString(
                R.string.voice_page_global,
                voiceLabel(context, bindings.global, bindings),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = PetPalette.Accent,
            fontWeight = FontWeight.SemiBold,
        )
        HintText(
            text = context.getString(
                R.string.voice_page_skin,
                if (active == null && bindings.of(null) == null) {
                    voiceLabel(context, null, bindings)
                } else {
                    skinVoiceLabel(context, bindings, skinState.activeId, active?.voiceId)
                },
            ),
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = stringResource(R.string.tts_scope_hint),
            style = MaterialTheme.typography.labelSmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/**
 * 高阶音色包的官方直链（dsh148 正式接上；**dsh248 起不再有 UI 入口**）。
 *
 * 保留原因：`MainActivity` 的调试直通 `pet.TTS_DOWNLOAD` 仍会调 `VoicePackDownloader`，
 * 删这个常量会让"下载→校验→导入"那条无 UI 验证链断掉一半。
 *
 * 仓库：`bluedafeifishds/feiyu-voice-model` 的 `v1.0.0` release（**owner 2026-11-29 从
 * `tanggit20` 改成了当前登录账号 `bluedafeifishds`**，仓库内容没重打）。
 * 资产事实（已实测，别再来回查）：
 * ```
 * name:   feiyu-voice-v1.0.0.zip
 * size:   41921455
 * sha256: 52be1382191cfdec8249473a1f3d6159aeb81731953e7fc42b580f78845602f1
 * release:v1.0.0 "jijian voice pack v1.0.0"
 * ```
 * ⚠️ **不要加 `ghproxy.net/` 前缀**：那层代理本机实测只有 0.002 MB/s，而且"代理 + owner 改名"
 * 叠在一起时失效了根本分不清是哪一层的问题。直连能通就用直连。
 * ⚠️ dsh248 实测：解压出的三个文件与 APK 内置 VITS **md5 完全相同**，所以它**不是**"更高阶"的音色，
 * 下载它等于把内置再装一份。将来若真要恢复这个入口，先换一个真正不同的模型包。
 * 文件是 `model.onnx + lexicon.txt + tokens.txt`，与本 App 的 VITS 音色包布局一致。
 */
private const val HIGH_END_PACK_URL =
    "https://github.com/bluedafeifishds/feiyu-voice-model/releases/download/v1.0.0/feiyu-voice-v1.0.0.zip"
