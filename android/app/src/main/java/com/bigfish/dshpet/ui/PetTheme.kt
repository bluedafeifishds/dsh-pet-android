package com.bigfish.dshpet.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

/**
 * 全应用配色（用户 2026-10-25：「使用深色模式背景……整体看起来要像一个现代大厂的 App」，
 * 随后又要求：「我不要默认的绿色。请把所有的开关（Switch）、滑块（Slider）的激活颜色，
 * 统一换成深海蓝（或者适合深色模式的亮蓝色）……确保这个颜色修改是全局生效的，
 * 不要在各个组件里硬编码，而是从全局 Theme 读取……悬浮窗菜单里的高亮颜色也同步使用。」）。
 *
 * 所以这一份是**唯一**的色彩来源：全屏页通过 [PetTheme] 的 `colorScheme` 拿，
 * 悬浮菜单（`ui/menu/MenuCard.kt`）直接引用这里的常量——那条路径没有 `MaterialTheme`
 * （菜单是 Service 里的独立 ComposeView），但常量对象是全进程共享的纯 Kotlin 值，
 * 因此两端不会漂移。**不要**再在组件里写字面色值（Danger/TextSecondary 这类语义色除外）。
 */
object PetPalette {
    /** 页面底色：比卡片更深，卡片才浮得起来。 */
    val Background = Color(0xFF0B0F14)

    /**
     * 卡片底色：**玻璃拟态**（用户 2026-10-25：「请将全屏 App 里的所有大卡片升级为毛玻璃 / 液态玻璃质感…
     * 背景使用半透明深色（如 Color(0xE6222222)），并给卡片加一圈 1dp 宽的半透明白色极细边框
     * （如 Color.White.copy(alpha = 0.15f)），模拟玻璃反光」）。
     *
     * 90% 不透明的深色叠在不透明底色上：既能让卡片"透"出一点底，又保证文字对比度不掉。
     * **红线：绝不用 RenderEffect/Blur 做实时高斯模糊**——尤其别放进 LazyColumn，那会直接卡死。
     *
     * 1-c-2 · C1：值从 `0xE6222222`（中性灰）改为 `0xE6151B22`（背景同色相的提亮版）。
     * 原因：页面底色 `0xFF0B0F14` 是蓝黑（色相约 210°），中性灰压在它上面**色相断裂**，
     * 卡片看起来像"贴上去的一块灰"。改成同色相后卡片＝背景上一层，而不是另一块颜色。
     * 用户原话里的 `0xE6222222` 是**举例**（"如"），不是定值。
     */
    val Card = Color(0xE6151B22)

    /** 卡片描边（1-c-2 · C2：15% → 10% 白）。15% 在近黑底上偏"实"，接近用户要避免的"厚重边框"。 */
    val CardStroke = Color(0x1AFFFFFF)

    /** 玻璃顶部的高光渐变（自上而下淡出），比单纯的半透明更接近"液面"。 */
    val CardSheen = Color(0x0DFFFFFF)

    /** 主色：深海蓝。Switch 打开、Slider 已选轨道、主按钮底色全走它。 */
    val Accent = Color(0xFF4C9AFF)

    /** 次色调：更浅的天蓝，用于图标、强调文字、图标的深色底之外的第二层强调。 */
    val Secondary = Color(0xFF7FD4FF)

    /** 主色的深色容器，用于入口图标的圆角底。 */
    val AccentContainer = Color(0xFF122A4A)

    /** 主色上的前景色：亮蓝底必须配深字，白字会糊。 */
    val OnAccent = Color(0xFF04121F)

    /** 悬浮菜单标题色：菜单盖在任意壁纸上，用比 [Accent] 更亮的一档保证可读。 */
    val AccentMenu = Color(0xFF9CCBFF)

    val TextPrimary = Color(0xFFEDF2F7)

    /**
     * 次要文字：说明、hint、副标题。
     *
     * 1-c-2 · C6：`0xFF97A3B4` → `0xFFA3AEBE`。**纯观感、非合规必需**——
     * 实算对比度 `#97A3B4` on 卡片实际底 `#202021` 是 6.37:1，`#A3AEBE` 是 7.25:1，两者都过 AA。
     * 提亮只是让说明文字在蓝黑卡上"不那么灰"。
     */
    val TextSecondary = Color(0xFFA3AEBE)
    val Danger = Color(0xFFFF9B8F)

    /**
     * 输入框 / 次级容器底。
     *
     * 原来这个值**只写在 [PetTheme] 的 `colorScheme` 里**（`surfaceVariant = Color(0xFF212A35)`），
     * 页面拿不到、只能自己写死。阶段 1-a 把它提到这里（**值不变**），`PetTokens.Color.Field` 指向它。
     */
    val Field = Color(0xFF212A35)

    /** 分割线 / 弱描边（同理：原来是 `colorScheme.outline` 里的硬写值，值不变）。 */
    val Outline = Color(0xFF3A4550)
}

@Composable
fun PetTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = PetPalette.Accent,
            onPrimary = PetPalette.OnAccent,
            primaryContainer = PetPalette.AccentContainer,
            onPrimaryContainer = PetPalette.Secondary,
            // Switch 的拇指、Slider 的把手、TextButton 的文字都跟 primary/secondary 走，
            // 这里把 secondary 也定死，避免 Material3 兜底成默认的紫色系。
            secondary = PetPalette.Secondary,
            onSecondary = PetPalette.OnAccent,
            secondaryContainer = PetPalette.AccentContainer,
            onSecondaryContainer = PetPalette.Secondary,
            tertiary = PetPalette.Secondary,
            onTertiary = PetPalette.OnAccent,
            background = PetPalette.Background,
            onBackground = PetPalette.TextPrimary,
            surface = PetPalette.Card,
            onSurface = PetPalette.TextPrimary,
            surfaceVariant = PetPalette.Field,
            onSurfaceVariant = PetPalette.TextSecondary,
            surfaceTint = PetPalette.Accent,
            outline = PetPalette.Outline,
            outlineVariant = PetPalette.CardStroke,
            error = PetPalette.Danger,
        ),
        // 1-c-2 · T1：说明文字（`bodySmall`）从 12sp/16sp 提到 13sp/20sp。
        //
        // 为什么只改这一个：全站 hint 动辄两行，12sp 在 1080p（x3）上偏小、行高 16sp 让两行
        // "挤成一块"。**其余字号保持 Material3 默认**——T1 的风险就在"全站生效"，
        // 所以这一批只动一行、其余不碰，出问题只需回退这一处。
        typography = Typography(
            bodySmall = TextStyle(
                fontSize = 13.sp,
                lineHeight = 20.sp,
                letterSpacing = 0.4.sp,
            ),
        ),
        // ★★ 这里**故意不 provide `LocalContentColor`**（2026-11-21 dsh229 定的，别顺手补上）★★
        //
        // 现状：`MaterialTheme` 只提供 `colorScheme` / `typography` / `shapes`，
        // **`LocalContentColor` 不归它管** —— 它由 `Surface` / `Scaffold` / `Card` 提供，
        // 没人提供时默认是 `Color.Black`。
        //
        // 这件事在本项目里恰好是"能用"的：
        // · `SettingsCard` 内部是 M3 `Card`，`Card` 会 provide
        //   `contentColorFor(containerColor)`；而这里 `containerColor` 正好等于
        //   `colorScheme.surface`，于是拿到 `onSurface = TextPrimary` ⇒ **卡片里的裸 `Text` 是白的**；
        // · 全站"没写 color"的 `Text` 绝大多数都在卡片里，所以看起来一切正常。
        //
        // **曾经唯一的两处受害者**：`IslandSection`（`ui/BootSection.kt`）—— 它当时被直接
        // 放进 `SubScreen` 的 Column、没包卡片，于是 `SettingSwitch` 的 label 与
        // `island_a11y_title` 画成纯黑（真机实测 `maxLum=15`，页面底色 22，肉眼几乎看不见）。
        // 修法是**给它包一层 `SettingsCard`**（`AdvancedTab.kt` 的 `Page.ISLAND` 分支），
        // 而不是在根上加 provider。
        //
        // 为什么**不许**在这里加 `CompositionLocalProvider(LocalContentColor provides …)`：
        // 那会一次性改掉**全站默认值**，把现在"靠 `Card` 兜住、看着正常"的 700+ 处文本
        // 全部换成另一套口径 —— 收益没有，风险是把视觉全局改一遍（而且没有任何判据能证明
        // 改完更好）。**要修某处黑字，就在那一处的容器上 provide，像 dsh229 那样。**
        content = content,
    )
}