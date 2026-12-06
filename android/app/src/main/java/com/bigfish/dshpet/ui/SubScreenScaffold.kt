package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R

/**
 * 「自画顶栏的子页」统一外壳：背景 + 安全区 + **一层**竖直滚动 + 页边距 + ← 顶栏。
 *
 * ## 谁该用它
 *
 * 页面需要 `← + 标题` 的顶栏，**而且内容本身不再建滚动容器**（只是列内容）。目前两处：
 * `PluginGrantsScreen`、`PluginSettingsScreen`。
 *
 * ## 谁不该用它
 *
 * - 由 `tab/XxxTab.kt` 套 [SubScreen] 的普通子页 —— 它们已经有顶栏；
 * - `SubScreenList` 那类**自画顶栏 + LazyColumn** 的列表页 —— 套上来就是双顶栏 + 嵌套滚动（dsh196 闪退）。
 *
 * ## 与 [SubScreen] 的分工（两份实现，别再写第三份）
 *
 * 两者的差别只有顶栏样式与滚动方式：
 * - [SubScreen]：`titleLarge` 顶栏 + 内层滚动，被一票 Tab 子页用着；
 * - 本类：`titleMedium` 顶栏 + **同一层**滚动（内容跟着顶栏一起滚），给插件这两页用。
 *
 * ⚠️ **改「背景 / insets / 页边距」这三件事时，[SubScreen] 必须同步改**（反之亦然）：
 * 它们不是同一份代码，漂移了没人会发现。合并成一份是欠账（`PageScaffold(withTopBar)`），不在本批做。
 */
@Composable
fun SubScreenScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        PetBackdropLayer()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(
                    start = PetTokens.Spacing.PageH,
                    end = PetTokens.Spacing.PageH,
                    top = PetTokens.Spacing.PageTop,
                    bottom = PetTokens.Spacing.PageBottom,
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = PetPalette.TextPrimary,
                        )
                    }
                } else {
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            content()
        }
    }
}
