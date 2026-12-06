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
 * 互动与物理：碰撞弹力、喂食重力、长时间闲置生气（用户 2026-10-25 从权限页搬过来）。
 *
 * 每张卡片一个主题，开关自带名字，所以卡片不再加标题，免得「桌宠碰撞」出现两次。
 */
@Composable
fun PhysicsPage(
    options: PetOptions,
    onChanged: (PetOptions) -> Unit,
) {
    FeelSection(options, onChanged)
    // 229：贴边卡紧跟在手感下面（都属于“这宠物怎么动”）；角度=0 就是直立贴边。
    EdgeAttachSection(options, onChanged)
    SettingsCard { CollisionSection(options, onChanged) }
    SettingsCard { FeedingSection(options, onChanged) }
    SettingsCard { IdleSection(options, onChanged) }
    // dsh150：动作配置早就搬进【互动池 → 动作】了，这里原来留的那句"指路"
    // （「动作已经在【互动池 → 动作】里设置了，这里不重复」）是搬完之后的旧账，
    // 用户 2026-11-18 亲口要求去掉：这一页只放这一页能改的东西。
    SettingsCard { TouchSection(options, onChanged) }
    // 限制顶部活动区域（用户 2026-10-25 三号问题）：默认开，边界按状态栏高度动态算。
    SettingsCard {
        SettingSwitch(R.string.limit_top_area, options.limitTopArea) {
            onChanged(options.copy(limitTopArea = it))
        }
        HintText(stringResource(R.string.limit_top_area_hint))
    }
}
