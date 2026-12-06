package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 阶段 1 的**通用组件**：把页面里反复手写的小件收成一处。
 *
 * ## 为什么这几个，而不是更多
 *
 * 只收**已经在 3 个以上页面出现、且写法一致**的东西：
 * - 小节标题（`titleMedium` + `SemiBold` + 主文字色）——原来每个页面自己写一遍；
 * - 说明文字（`bodySmall` + 次要文字色）——出现次数最多，写法最散；
 * - 卡片内文本按钮（`TextButton`）——原来有的带 `enabled`、有的不带、有的颜色不对。
 *
 * **没有收的**：`Switch` / `Slider` / `FilterChip`，因为它们的外观由 `MaterialTheme`
 * + `PetPalette` 统一管，再包一层只是多一跳（`SettingSwitch` 已经包了带标签的那一类）。
 *
 * ⚠️ **1-c-1 删掉了两个没人用的件**：`EmptyHint` / `PetDivider`（1-b 建了但零调用）。
 * 不留"以后可能用得上"的件——那和为了给判据找锚点去造变更一样，是自欺。
 * 真需要时再加，成本就是几行。
 *
 * ## 尺寸约定
 *
 * 文本按钮的最小高度用 **44dp**（Material 的触控下限是 48dp，但卡片内的次要按钮
 * 放宽到 44dp 是这一版的既有观感；**这不是新观感**，1-a 之前多处按钮的实际高度就在这附近）。
 * 想改成 48dp 是一次**有意的视觉变更**，要单独说明，别在这里顺手改。
 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = PetTokens.Color.TextPrimary,
    )
}

/** 说明文字：一行到多行的小字，统一"次要"档，不许用它写错误（错误用 [PetTokens.Color.Danger]）。 */
@Composable
fun HintText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = PetTokens.Color.TextSecondary,
    )
}

/**
 * 卡片内的文本按钮。
 *
 * @param enabled `false` 时**必须**肉眼可分（降透明度 + 不响应点击）。禁用态用
 *   `TextButton` 自带的 `disabledContentColor`，不要自己再套一层 alpha（会叠两次）。
 * @param danger 破坏性操作（清空、重置、卸载）用危险色。
 */
@Composable
fun PetTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val colors: ButtonColors = if (danger) {
        ButtonDefaults.textButtonColors(contentColor = PetTokens.Color.Danger)
    } else {
        ButtonDefaults.textButtonColors(contentColor = PetTokens.Color.Accent)
    }
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        enabled = enabled,
        colors = colors,
    ) {
        Text(text)
    }
}
