package com.bigfish.dshpet.ui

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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.outlined.Info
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
 * 子页面统一外壳：顶栏（标题 + 可选返回箭头）+ 可滚动的卡片内容。
 *
 * [onBack] 传 `null` = **不画返回箭头**（Tab 的根屏用这个：底部栏就是它的"上一层"，
 * 再给一个返回箭头会让人以为能退回某个地方）。传了值就画箭头，行为由调用方决定
 * （第 0 期起一律是 `navController.popBackStack()`，不再"返回首页"）。
 *
 * ## ⚠️ 与 `SubScreenScaffold` 是**两份实现**
 *
 * `SubScreenScaffold`（`SubScreenScaffold.kt`，插件授权页与插件设置页的页面壳）做了同样三件事：
 * 背景 / `safeDrawing` / **一层**滚动 + 页边距，外加自己的 ← 顶栏；差别只在顶栏样式（`titleLarge`
 * vs `titleMedium`）与滚动层数（本类是"顶栏固定、内容滚动"；那边是"顶栏跟着内容一起滚"）。
 * 原因与结构性欠账见那边的 KDoc。
 *
 * ⇒ **改这里的三件事（背景层 / insets / 滚动与页边距）时，那边必须同步改。**
 * 页面外壳的单一实现（`PageScaffold(withTopBar)`）已入账欠账，还没做。
 */
@Composable
fun SubScreen(
    title: String,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 背景走统一入口 PetBackdropLayer（与首页同一处，将来接自定义图片只改那一层）。
    Box(Modifier.fillMaxSize()) {
        PetBackdropLayer()
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = PetPalette.TextPrimary)
                    }
                } else {
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = PetPalette.TextPrimary,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = PetTokens.Spacing.PageH,
                        end = PetTokens.Spacing.PageH,
                        top = PetTokens.Spacing.PageTop,
                        bottom = PetTokens.Spacing.PageBottom,
                    ),
                verticalArrangement = Arrangement.spacedBy(CardGap),
                content = content,
            )
        }
    }
}

/**
 * [SubScreen] 的**列表版**：同样的顶栏与背景，但内容区是 `LazyColumn`。
 *
 * 为什么必须单独一个外壳：`SubScreen` 的内容区是 `verticalScroll` 的 Column，
 * 把 `LazyColumn` 嵌进去会拿"无限高约束"直接崩
 * （`Vertically scrollable component was measured with an infinity maximum height`）。
 * 列表页（形象管理）条目数量无上限，所以只能让**列表本身**当滚动容器。
 */
@Composable
fun SubScreenList(
    title: String,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(
        start = PetTokens.Spacing.PageH, end = PetTokens.Spacing.PageH,
        top = PetTokens.Spacing.PageTop, bottom = PetTokens.Spacing.PageBottom,
    ),
    /**
     * 列表状态（dsh241 新增，可选）。
     *
     * 为什么让页面传进来：有页面需要"滚到某一段"（形象管理的「查看 → 已导入的第三方形象」），
     * 那要拿到同一个 `LazyListState`。默认自建 ⇒ **既有调用一行不用改、行为不变**。
     */
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        PetBackdropLayer()
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = PetPalette.TextPrimary)
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = PetPalette.TextPrimary,
                )
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(contentPadding),
                // ⚠️ 一定要把外面的 `state` 接进来（dsh243 的真机坑）：不接的话，
                // 调用方持有的那个 state 根本没挂在列表上，`animateScrollToItem` 会**静默无效**
                // （不崩、不报错，用户看到的是"点了『查看』没反应"）。
                state = state,
                verticalArrangement = Arrangement.spacedBy(CardGap),
                content = content,
            )
        }
    }
}

/**
 * 空壳页（用户明确要求：这轮只做骨架，点进去是空页也行）。
 *
 * 这里**不放任何假开关**——一个点不动的控件等于骗人，也踩「未实现项隐藏」那条红线。
 * 只写清楚「还没接入」，等逻辑填进去时整页替换掉。
 */
@Composable
fun ComingSoonBody(page: Page) {
    SettingsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Info, contentDescription = null,
                tint = PetPalette.Accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.coming_soon),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = PetPalette.TextPrimary,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.coming_soon_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = PetPalette.TextSecondary,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(page.title),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }
}
