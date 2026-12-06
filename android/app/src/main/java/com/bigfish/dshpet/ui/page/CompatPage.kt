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

/**
 * 权限与兼容性：**只放真正的系统权限**（用户 2026-10-25 纠偏：「把这三个功能从
 * 『权限与兼容性』里彻底移出去。这一页只留真正的系统权限（悬浮窗、通知、电池优化等）
 * 和兼容性自检」）。
 *
 * 所以碰撞 / 喂食 / 闲置生气**不在这一页**——它们在 [PhysicsPage]。
 * 通知权限这一项还没接（需要权限状态监听 + 跳系统设置），按「未实现项不得渲染」
 * 的规矩先不画假开关，等阶段 4 的通知相关补丁一起做。
 */
@Composable
fun CompatPage(
    options: PetOptions,
    overlayAllowed: Boolean,
    onChanged: (PetOptions) -> Unit,
    onGrantOverlay: () -> Unit,
) {
    SettingsCard(title = stringResource(R.string.grant_overlay)) {
        Text(
            text = stringResource(
                if (overlayAllowed) R.string.overlay_granted else R.string.permission_required,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = if (overlayAllowed) PetPalette.TextSecondary else PetPalette.Danger,
        )
        if (!overlayAllowed) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onGrantOverlay) { Text(stringResource(R.string.grant_overlay)) }
        }
    }
    // 开机自启属系统集成（受厂商自启动白名单限制），留在这一页。
    // 欢迎语已搬到互动池；碰撞/喂食/闲置已搬到【物理与互动】卡片 + [PhysicsPage]；
    // **灵动岛已搬到高级 Tab 的独立一页**（`Page.ISLAND`，0.b 前置）——这一页只留真正的系统权限，
    // 与用户 2026-10-25 的纠偏口径一致。
    // 通知权限、电池优化、兼容性自检三项**还没接**，按「未实现项不得渲染」先留白，
    // 等阶段 4 的通知相关补丁一起做——不放假开关。
    SettingsCard { BootSection(options, onChanged) }
}
