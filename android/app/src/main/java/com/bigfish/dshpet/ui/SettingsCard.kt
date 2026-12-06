package com.bigfish.dshpet.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 卡片圆角：用户点名 16dp。**值在 `PetTokens.Radius.Card`**，这里只是历史别名。 */
internal val CardCorner = PetTokens.Radius.Card

/** 卡片之间的间距：用户点名 12dp。**值在 `PetTokens.Spacing.CardGap`**，这里只是历史别名。 */
internal val CardGap = PetTokens.Spacing.CardGap

/**
 * 统一的设置卡片外壳：16dp 圆角、玻璃拟态（半透明底 + 15% 白细边 + 顶部高光渐变）。
 *
 * 标题传 null 就是一张无头卡片（首页顶部的权限提示用这种）。
 * 用描边不用投影：深色底上投影几乎不可见，描边才能把卡片和背景分开。
 *
 * **性能红线（用户 2026-10-25）**：「绝对不要使用实时的高斯模糊（RenderEffect/Blur）API，
 * 尤其是在 LazyColumn 里，那会直接卡死。用"半透明色 + 细描边"来视觉模拟即可。」
 * 所以这里只有一个静态的 verticalGradient，没有 blur、没有 blurring modifier。
 */
@Composable
internal fun SettingsCard(
    title: String? = null,
    hint: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(CardCorner),
        colors = CardDefaults.cardColors(containerColor = PetTokens.Color.Card),
        border = BorderStroke(PetTokens.Stroke.Hairline, PetTokens.Color.CardStroke),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            Modifier
                // 玻璃高光：从卡片顶部往下淡出。放在 content 之前画，不参与测量。
                // 1-c-2 · E / C3：高光从「贯穿整卡高度 linearly 淡到透明」改成「顶部 40% 内淡完」。
                //
                // 原来是 `listOf(CardSheen, Transparent)`，渐变铺满整卡 ⇒ 大卡片（设置页那种多行卡）
                // 呈现"上亮下暗"，下半截发灰。收进顶部 40% 后，高光像"灯从上面打下来"，
                // 卡片下半回到纯粹的底色。**注意这是画法改动，不是色值改动**（色值仍是 CardSheen）。
                .background(
                    Brush.verticalGradient(
                        0f to PetTokens.Color.CardSheen,
                        PetTokens.Alpha.CardSheenFade to Color.Transparent,
                    ),
                )
                .padding(
                    horizontal = PetTokens.Spacing.CardH,
                    vertical = PetTokens.Spacing.CardV,
                ),
        ) {
            if (title != null) {
                // 1-c-2 · C4：卡标题从「Accent 蓝字」改成「白字 + 左侧一条 3dp×14dp 的蓝竖条」。
                //
                // 原来每张卡的标题都是蓝的，一屏 5 张卡 = 5 处强调色，强调色被稀释，
                // 开关/滑块这些真正需要吸引注意的控件反而不显眼。
                // 改成「中性标题 + 小面积强调」后，蓝色只出现在交互元素和这条细竖条上。
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .width(PetTokens.Size.TitleBarWidth)
                            .height(PetTokens.Size.TitleBarHeight)
                            .clip(RoundedCornerShape(PetTokens.Radius.TitleBar))
                            .background(PetTokens.Color.Accent),
                    )
                    Spacer(Modifier.width(PetTokens.Spacing.TitleBarGap))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = PetTokens.Color.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (hint != null) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = PetTokens.Color.TextSecondary,
                        modifier = Modifier.padding(top = PetTokens.Spacing.Xs),
                    )
                }
                Spacer(Modifier.height(PetTokens.Spacing.TitleGap))
            }
            content()
        }
    }
}

/** 高级配置中心的一行入口：图标 + 标题 + 副标题 + 右箭头。整行可点。 */
@Composable
internal fun EntryRow(
    icon: ImageVector,
    title: String,
    hint: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PetTokens.Radius.Row))
            .clickable(onClick = onClick)
            .padding(vertical = PetTokens.Spacing.RowV, horizontal = PetTokens.Spacing.RowH),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(PetTokens.Size.IconBox)
                .clip(RoundedCornerShape(PetTokens.Radius.IconBox))
                .background(PetTokens.Color.AccentContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = PetTokens.Color.Accent,
                modifier = Modifier.size(PetTokens.Size.Icon))
        }
        Spacer(Modifier.width(PetTokens.Spacing.IconGap))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge,
                color = PetTokens.Color.TextPrimary)
            Text(hint, style = MaterialTheme.typography.bodySmall,
                color = PetTokens.Color.TextSecondary)
        }
        Icon(Icons.Default.KeyboardArrowRight, contentDescription = null,
            tint = PetTokens.Color.TextSecondary, modifier = Modifier.size(PetTokens.Size.Icon))
    }
}

/** 状态小圆点 + 文案（绿=在跑，黄=暂停，灰=没启动）。 */
@Composable
internal fun StatusPill(text: String, dot: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(PetTokens.Radius.Pill))
            .background(Color.White.copy(alpha = PetTokens.Alpha.Pill))
            // 1-c-2 · C7：6% 白在卡片上几乎看不出来，胶囊只有文字在起作用。
            // 提到 8% 底 + 一圈极淡描边，边界才立得住（描边比底更淡，避免"又加了一圈框"）。
            .border(
                width = PetTokens.Stroke.Hairline,
                color = Color.White.copy(alpha = PetTokens.Alpha.PillStroke),
                shape = RoundedCornerShape(PetTokens.Radius.Pill),
            )
            .padding(horizontal = PetTokens.Spacing.PillH, vertical = PetTokens.Spacing.PillV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PetTokens.Spacing.PillGap),
    ) {
        Box(
            Modifier
                .size(PetTokens.Size.Dot)
                .clip(CircleShape)
                .background(dot),
        )
        Text(text, style = MaterialTheme.typography.labelMedium,
            color = PetTokens.Color.TextSecondary)
    }
}