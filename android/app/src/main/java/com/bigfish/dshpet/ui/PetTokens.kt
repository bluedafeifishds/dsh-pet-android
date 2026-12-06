package com.bigfish.dshpet.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 阶段 1 的**语义化设计令牌**（tokens）。
 *
 * ## 为什么要有这一层
 *
 * `PetPalette` 已经管住了颜色，但**圆角 / 间距 / 描边粗细 / 透明度**还散在各处写死
 * （`18.dp`、`1.dp`、`0.06f` 这种），改一次视觉要在十几个文件里找。
 * 这一层把它们收成**有名字的常量**，页面只引用名字，不写数字。
 *
 * ## 1-a 批的铁律：**值一个都不许变**
 *
 * 这一批只做"搬家"：下面每个值都**逐字照抄原有实现**（`Radius.Card = 16.dp` 就是原来
 * `CardCorner = 16.dp`）。判据是**真机节点树与上一版逐行相同**——有差异就说明搬错了。
 * ⇒ 想改观感的，等 1-b（组件）和 1-c（一致性）；**别在这批顺手"优化"任何数字**。
 *
 * ## 命名不带 "Dark"
 *
 * `Surfaces.*` / `Text.*` 这类名字是"角色"，不是"明暗"。将来真要加浅色主题，
 * 只换这一层的实现，调用点不用改。**别写 `CardDark` 这种名字**。
 *
 * ## 三层结构
 *
 * 1. [Color]：底色 / 卡片 / 描边 / 文字梯度 / 强调色——**全部指向 `PetPalette`**，不新造值；
 * 2. [Radius] / [Spacing] / [Stroke] / [Size] / [Alpha]：尺寸类；
 * 3. [Menu]：悬浮菜单（服务侧独立 ComposeView，没有 `MaterialTheme`）自己的值。
 */
object PetTokens {

    /** 颜色角色。值全部来自 [PetPalette]，这里只给"角色名"。 */
    object Color {
        /** 页面底色。 */
        val App = PetPalette.Background

        /** 卡片底（半透明，压在页面底色上）。 */
        val Card = PetPalette.Card

        /** 卡片顶部高光渐变。 */
        val CardSheen = PetPalette.CardSheen

        /** 卡片描边（15% 白）。 */
        val CardStroke = PetPalette.CardStroke

        /** 输入框 / 次级容器底（原 `surfaceVariant`）。 */
        val Field = PetPalette.Field

        /** 分割线 / 弱描边（原 `outline`）。 */
        val Outline = PetPalette.Outline

        /** 文字梯度：主要。 */
        val TextPrimary = PetPalette.TextPrimary

        /** 文字梯度：次要。 */
        val TextSecondary = PetPalette.TextSecondary

        /** 文字梯度：辅助（次要再压一档，用于"预览/示例"这种不该抢眼的行）。 */
        val TextTertiary = PetPalette.TextSecondary.copy(alpha = Alpha.TextTertiary)

        /** 强调色（开关、滑块、主按钮底）。 */
        val Accent = PetPalette.Accent

        /** 次强调（图标、强调文字）。 */
        val AccentSecondary = PetPalette.Secondary

        /** 强调色的深色容器（入口图标圆角底）。 */
        val AccentContainer = PetPalette.AccentContainer

        /** 强调色上的前景。 */
        val OnAccent = PetPalette.OnAccent

        /** 危险 / 错误（不是纯红，深色底上要能读）。 */
        val Danger = PetPalette.Danger
    }

    /** 圆角。 */
    object Radius {
        /**
         * 卡片：1-c-2 · R1 从 `16.dp` 提到 `20.dp`。
         *
         * 理由：卡内行内控件是 12dp（[Row]），16 与 12 只差 4dp，**大卡和小控件"圆度差不多"**，
         * 层级就钝了；20 vs 12 差 8dp，一眼能分出"容器"和"容器里的东西"。
         * 1-a 当时照抄 16dp 是因为那批铁律是"值一个都不许变"，不是 16 更好。
         */
        val Card: Dp = 20.dp

        /** 卡片内可点击整行。与 [Card] 保持 8dp 差。 */
        val Row: Dp = 12.dp

        /** 小方块图标底（1-c-2 · R3：10 → 12，与 [Row] 同值，少一个魔数）。 */
        val IconBox: Dp = 12.dp

        /** 胶囊（状态 pill）：足够大即"全圆"。 */
        val Pill: Dp = 999.dp

        /** 卡标题强调竖条的圆角：做成细胶囊，别是直角块。 */
        val TitleBar: Dp = 2.dp
    }

    /** 间距 / 内边距。 */
    object Spacing {
        val Xs: Dp = 4.dp
        val S: Dp = 8.dp
        val M: Dp = 12.dp
        val L: Dp = 16.dp

        /** 设置卡片的水平内边距（1-c-2 · P2：18 → 20，消掉全项目唯一的孤值 18）。 */
        val CardH: Dp = 20.dp

        /** 设置卡片的垂直内边距。 */
        val CardV: Dp = 16.dp

        /** 卡片之间的间距（1-c-2 · P1：12 → 16，与卡内上下 16 对齐）。 */
        val CardGap: Dp = 16.dp

        /** 标题与内容的间距（1-c-2 · P4：10 → 12，标题自成一组）。 */
        val TitleGap: Dp = 12.dp

        /** 卡标题强调竖条与标题文字的间距（1-c-2 · C4）。 */
        val TitleBarGap: Dp = 8.dp

        /** 入口行：上下内边距（既有观感 10dp）。 */
        val RowV: Dp = 10.dp

        /** 入口行：左右内边距（既有观感 2dp，几乎贴边）。 */
        val RowH: Dp = 2.dp

        /** 入口行：图标框与文字的间距（14dp）。 */
        val IconGap: Dp = 14.dp

        /** 状态 pill：左右内边距。 */
        val PillH: Dp = 10.dp

        /** 状态 pill：上下内边距。 */
        val PillV: Dp = 5.dp

        /** 状态 pill：圆点与文字的间距。 */
        val PillGap: Dp = 6.dp

        /** 页面内容区：左右留白。 */
        val PageH: Dp = 16.dp

        /** 页面内容区：顶栏下方留白。 */
        val PageTop: Dp = 8.dp

        /** 页面内容区：底部留白（给导航栏让位；1-c-2 · P6：28 → 32）。 */
        val PageBottom: Dp = 32.dp
    }

    /** 描边粗细。 */
    object Stroke {
        /** 细描边（卡片边框）。深色底上靠它把卡片和背景分开，不用阴影。 */
        val Hairline: Dp = 1.dp
    }

    /** 组件尺寸。 */
    object Size {
        /** 入口图标的外框。 */
        val IconBox: Dp = 36.dp

        /** 图标本体。 */
        val Icon: Dp = 20.dp

        /** 状态小圆点。 */
        val Dot: Dp = 7.dp

        /** 开关行最小高度（触控下限）。 */
        val SwitchRowMinHeight: Dp = 56.dp

        /** 卡标题左侧强调竖条：宽（1-c-2 · C4 新增）。 */
        val TitleBarWidth: Dp = 3.dp

        /** 卡标题左侧强调竖条：高。 */
        val TitleBarHeight: Dp = 14.dp
    }

    /** 透明度档位（不是颜色，单独一组，避免各处写 `0.06f`）。 */
    object Alpha {
        /** 状态 pill 的底（1-c-2 · C7 从 0.06 提到 0.08）。 */
        const val Pill = 0.08f

        /** 状态 pill 的描边：比底更淡，只用来立边界。 */
        const val PillStroke = 0.07f

        /** 辅助文字（次要再压一档）。 */
        const val TextTertiary = 0.8f

        /**
         * 卡片高光淡出的位置（占卡片高度的比例）。
         *
         * 1-c-2 · E / C3：原来是 1.0f（贯穿整卡），大卡片"上亮下暗"、下半发灰；
         * 收到 0.4f 之后高光只作用于顶部四成。
         */
        const val CardSheenFade = 0.4f
    }

    /**
     * 悬浮菜单（`ui/menu/MenuCard.kt`）**自己的尺寸**。
     *
     * ## 1-c-1 之后这里只剩尺寸，**颜色一套都不留**
     *
     * 原来这里还有 4 个颜色（底/边/高光/文字），因为菜单是 Service 里的独立
     * `AbstractComposeView`、历史上没套 `MaterialTheme`，只好自己写一套数。
     * 1-c-1 给菜单宿主套了 `PetTheme`（`MenuHost.MenuCardView.Content()`），
     * 那 4 个颜色**直接引用 `PetPalette`**，于是两组数合并成一组：
     *
     * | 项 | 原菜单值 | 现在（= 全局） | 差异 |
     * |---|---|---|---|
     * | 卡底 | `0xE6222222` | `PetPalette.Card` = `0xE6222222` | 无 |
     * | 描边 | `White@0.15f` | `CardStroke` = `0x26FFFFFF`(≈0.149) | 1/255 |
     * | 高光 | `White@0.04f` | `CardSheen` = `0x0DFFFFFF`(≈0.051) | 0.011 |
     * | 文字 | `0xFFEDEDED` | `TextPrimary` = `0xFFEDF2F7` | 偏冷一点点 |
     * | 行点击涟漪 | M3 默认（近黑，深色卡上几乎看不见） | 主题内容色 | **唯一实际可见的变化** |
     *
     * 尺寸仍然单独一份是**有意的**：菜单行高/滚动条/表头由"一屏露 5 行"的排版决定，
     * 和页面卡片的间距体系本来就不是同一套，硬合并会让人以为它们该同步。
     */
    object Menu {
        val Corner: Dp = 16.dp
        val RowHeight: Dp = 48.dp
        val RowPadding: Dp = 16.dp
        val Header: Dp = 40.dp
        val ScrollbarWidth: Dp = 2.dp
        val ScrollbarMinHeight: Dp = 24.dp
        val ScrollbarInset: Dp = 3.dp
    }
}
