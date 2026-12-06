package com.bigfish.dshpet.ui.page

// 外壳 / 卡片 / 配色等公共件都在 ui 包里（本文件是从那里拆出来的，所以按包导入）。
import com.bigfish.dshpet.ui.*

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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.VoiceBindingStore
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 关于：版本、开源声明、应用重置入口。 */
@Composable
fun AboutPage(onOpenReset: () -> Unit, onOpenPrivacy: () -> Unit = {}) {
    // 顶栏已经是「关于」，卡片不再重复标题。
    SettingsCard {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = PetPalette.TextPrimary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.version, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodyMedium,
            color = PetPalette.TextSecondary,
        )
        Spacer(Modifier.height(12.dp))
        HintText(text = stringResource(R.string.open_source_note))
    }
    // C5：这里只是**入口**（二级确认页才是动手的地方）。按钮不再直接删任何东西。
    SettingsCard {
        EntryRow(
            icon = Page.APP_RESET.icon,
            title = stringResource(Page.APP_RESET.title),
            hint = stringResource(Page.APP_RESET.entryHint),
            onClick = onOpenReset,
        )
        // dsh266：隐私说明（用户可见的权限/数据去向说明；不隐藏、不置灰）。
        EntryRow(
            icon = Page.PRIVACY.icon,
            title = stringResource(Page.PRIVACY.title),
            hint = stringResource(Page.PRIVACY.entryHint),
            onClick = onOpenPrivacy,
        )
    }
    // 诊断卡片：**只在诊断版里出现**（`Diag.ENABLED`）。正式发布前把开关关掉，
    // 这一段会整块消失，不用再回来删界面（dsh204）。
    if (com.bigfish.dshpet.diag.Diag.ENABLED) {
        val context = LocalContext.current
        var status by remember { mutableStateOf("") }
        var failed by remember { mutableStateOf(false) }
        SettingsCard(
            title = stringResource(R.string.diag_title),
            hint = stringResource(R.string.diag_hint),
        ) {
            TextButton(onClick = {
                val file = com.bigfish.dshpet.diag.Diag.export(context)
                if (file == null) {
                    failed = true
                } else {
                    failed = false
                    status = com.bigfish.dshpet.diag.Diag.snapshot(context)
                    runCatching {
                        context.startActivity(
                            Intent.createChooser(
                                com.bigfish.dshpet.diag.Diag.shareIntent(context, file),
                                null,
                            ),
                        )
                    }
                }
            }) { Text(stringResource(R.string.diag_export)) }
            if (failed) {
                HintText(text = stringResource(R.string.diag_export_failed))
            }
            if (status.isNotEmpty()) {
                HintText(text = status)
            }
        }
    }
}
