package com.bigfish.dshpet.ui.menu

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bigfish.dshpet.MenuItem
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.PetTokens
import kotlinx.coroutines.delay

/**
 * 菜单卡片（用户 2026-10-25 批准：菜单改用 **Compose + LazyColumn**）。
 *
 * 需求-A 的硬指标都落在这里：
 * - 菜单项固定 **48dp** 高（可点区域的物理下限，不再压），项与项之间不留空行；
 * - 最大高度由 [SafeArea] 算好传进来（竖屏 70%/横屏 60%），**内容不足时自适应**，
 *   所以用 `heightIn(max=)` 而不是 `height()`；
 * - 超出最大高度时**内部滚动**，不撑破屏幕；
 * - 滚动条 2dp、半透明、不占布局宽度、**3 秒无操作淡出**。
 *
 * 宽度**包裹内容**（用户 2026-10-25 第二次真机反馈：固定 240dp 对两三个字的项来说右边全是空白）：
 * 不再给卡片固定宽度，也不让行 `fillMaxWidth()`，于是 LazyColumn 取最宽一行的宽度，
 * 卡片就只比最长的那条文字宽一点点。`maxWidth` 仍是安全区给的上限，只做兜底。
 *
 * 这里**不能用** `Modifier.width(IntrinsicSize.Max)`：LazyColumn 不支持 intrinsic 测量，
 * 拿它求内容宽度会在运行时抛 `Intrinsic measurements are not supported by lazy layouts`。
 * 靠「行不 fill + 卡片不设固定宽」让它自然 wrap 才是对 Lazy 列表有效的写法。
 *
 * 圆角 16dp + 一圈 6% 白描边做出浮起感。描边而不是投影：卡片窗口是 WRAP_CONTENT 紧贴卡片，
 * 投影会被窗口边界裁掉，看不见。
 *
 * 配色：**高亮色与全屏 UI 共用 `PetPalette`**（用户要求双端视觉统一）；卡片底色仍写死，
 * 因为它盖在任意壁纸上，必须保证固定不透明度下的对比度。
 */
@Composable
fun MenuCard(
    title: String,
    items: List<MenuItem>,
    maxWidth: Dp,
    maxHeight: Dp,
    /**
     * 最小行数（dsh233）：子菜单传 [MIN_ROWS_SUBLEVEL]，主菜单传 0。
     *
     * **为什么需要它**：卡片高度是"跟随内容、上限 5 行"（[MENU_VISIBLE_ROWS]）。
     * 但合并素材包之后有的分类只有 **1 条动作**（「基础活动」= `ActionMenu` 表里就 1 条），
     * 二级/三级的卡片会缩成 `HEADER + 48 = 88dp` —— 那看起来像"菜单坏了/只剩一行"。
     *
     * ⚠️ **代价**：1~2 条的分类会有 **2 行留白**（`min = HEADER + 3*48 = 184dp`）。
     * **这是故意的**，不是布局 bug —— 别把那两行留白当问题去掉 `minRows`，
     * 去掉之后 88dp 的卡片会回来。判据是"像不像一份列表"，不是"有没有空白"。
     */
    minRows: Int = 0,
    /**
     * 列表滚动位置的**归属键**（dsh233）。换层级必须换键，否则新层会继承上一层的滚动位置。
     *
     * 真机实测（133 之前）：在二级往下滑到「游戏与玩具」再点进去，三级的第一屏直接从
     * 第 4 条动作开始 —— **「返回上一级」被顶到视野外**，看起来像三级没有返回项。
     * 传"层级 + 分类"当键，`remember(key)` 就会给每一层一个新的 `LazyListState`，天然回到顶部。
     */
    listKey: Any = Unit,
    onItem: (MenuItem) -> Unit,
    /** dsh247：任何触摸（点击/滑动）都通知宿主重置"5 秒自动关闭"计时。 */
    onInteract: () -> Unit = {},
) {
    val listState = remember(listKey) { LazyListState() }
    val shape = RoundedCornerShape(CORNER)

    // 滚动条透明度：滚动时全亮，停下 3 秒后淡出（需求原文）。
    var scrolling by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(listState.isScrollInProgress, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) {
        if (listState.isScrollInProgress) {
            scrolling = 1f
        } else {
            delay(SCROLLBAR_FADE_MS)
            scrolling = 0f
        }
    }
    val thumbAlpha by animateFloatAsState(targetValue = scrolling, label = "scrollbar")

    Box(
        modifier = Modifier
            .widthIn(max = maxWidth)
            // dsh123（用户 2026-11-08）：「顺手限制一下菜单长度……随后往下滑就可以看到剩下的两个」。
            // 上限取 `min(安全区给的 maxHeight, HEADER + 5 行)` —— 主菜单 7 项时正好前 5 项可见、
            // 「设置 / 停止」要滑一下才看到（用户点名的那两个）。列表本身仍是 LazyColumn，滑得动。
            // dsh233：子菜单再加一个 3 行下限（见 minRows 参数注释，代价是小分类会有 2 行留白）。
            .heightIn(
                min = if (minRows > 0) HEADER + ROW_HEIGHT * minRows else 0.dp,
                max = minOf(maxHeight, HEADER + ROW_HEIGHT * MENU_VISIBLE_ROWS),
            )
            // dsh247：只观察 Initial pass、不消费事件 —— 点击/滑动都能重置自动关闭计时。
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        onInteract()
                    }
                }
            }
            .clip(shape)
            .background(CardBackground)
            .background(Brush.verticalGradient(listOf(TopSheen, Color.Transparent)))
            .border(BorderWidth, BorderColor, shape)
            // 滚动条画在**内容之后**、且完全不参与测量。
            // 早先它是一个 `fillMaxHeight()` 的子 Box，结果 fillMaxHeight 会参与父级测量，
            // 把卡片顶到 maxHeight（真机 dump 抓到 card:720x1621、5 项内容却撑满 540dp）。
            .drawWithContent {
                drawContent()
                if (thumbAlpha <= 0.01f) return@drawWithContent
                val info = listState.layoutInfo
                val total = info.totalItemsCount
                val visible = info.visibleItemsInfo.size
                if (total <= visible || total == 0) return@drawWithContent
                val track = size.height
                val thumbHeight = (track * visible.toFloat() / total)
                    .coerceAtLeast(SCROLLBAR_MIN_HEIGHT.toPx())
                val maxScrollable = total - visible
                val progress = if (maxScrollable <= 0) 0f
                else listState.firstVisibleItemIndex.toFloat() / maxScrollable
                val top = ((track - thumbHeight) * progress).coerceIn(0f, track - thumbHeight)
                val barWidth = SCROLLBAR_WIDTH.toPx()
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.32f * thumbAlpha),
                    topLeft = Offset(size.width - barWidth - SCROLLBAR_INSET.toPx(), top),
                    size = Size(barWidth, thumbHeight),
                    cornerRadius = CornerRadius(barWidth / 2f),
                )
            },
    ) {
        // 1-c-2 · S3：套一层 `Surface` **只为了提供 `LocalContentColor`**。
        //
        // 背景：M3 的涟漪取 `LocalContentColor`，而 `MaterialTheme` **不提供**这个 CompositionLocal
        // （只有 `Surface` / `Scaffold` 这类会）。菜单行是裸 `Row.clickable`，所以 1-c-1 套了
        // `PetTheme` 之后涟漪**仍然是默认近黑**（实测：120 按下 `#343433→#252524`、121 `#363636→#323231`，
        // 两版都变暗）。`Surface` 提供 `contentColor` 给子树，涟漪就跟着亮了。
        //
        // ⚠️ **`color` 故意传 `Color.Transparent`，不是 `PetPalette.Card`**：
        // 卡片底色已经由外层 Box 的 `.background(CardBackground)` 画过了（那是 90% alpha，
        // 要让桌面壁纸透出来）。`Surface` 再画一层同样的 90% 会把合成后的不透明度推到
        // `1-(1-0.902)² ≈ 0.99`，**卡片会明显变实、壁纸不再透**——那不是 S3 想要的改动。
        // `Surface` 提供 `LocalContentColor` 与背景色无关，所以透明底一样能达到涟漪目的。
        // `contentColor` 必须显式传：默认值是 `contentColorFor(backgroundColor)`，
        // 透明底推导出来不是我们的语义色。
        Surface(
            color = Color.Transparent,
            contentColor = CardText,
        ) {
            // 不 fillMaxWidth：卡片宽度由「最宽的那一行」决定
            Column(modifier = Modifier) {
            // 标题：说明「当前在哪一层」，子菜单里不至于失去上下文
            Text(
                text = title,
                color = AccentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(
                    start = ROW_PADDING,
                    end = ROW_PADDING,
                    top = 8.dp,
                    bottom = 8.dp,
                ),
            )

            LazyColumn(
                state = listState,
                // 同上：不要 fillMaxWidth，否则又会拉满整张卡。
                // 上限同步跟着卡的限高走（否则列表比卡还高，最后一行会被裁掉点不到）。
                modifier = Modifier.heightIn(
                    max = minOf(maxHeight, HEADER + ROW_HEIGHT * MENU_VISIBLE_ROWS) - HEADER,
                ),
                contentPadding = PaddingValues(vertical = 4.dp),
                // 项与项之间不额外留白：48dp 行高本身就够，再加间距会显得松散。
            ) {
                items(items, key = { it.id }) { item ->
                    MenuRow(item = item, onClick = { onItem(item) })
                }
            }
            }
        }
    }
}

@Composable
private fun MenuRow(item: MenuItem, onClick: () -> Unit) {
    // 关键：这里**不能** fillMaxWidth()，否则每一行都会把卡片撑到可用宽度上限，
    // 就是用户看到的「右边一大片全黑的空白」。
    Row(
        modifier = Modifier
            .height(ROW_HEIGHT)
            .clickable(onClick = onClick)
            .padding(horizontal = ROW_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = item.label,
            color = CardText,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 行高固定 48dp（触控可点区域的物理下限，不再压）。 */
private val ROW_HEIGHT = PetTokens.Menu.RowHeight

/**
 * 菜单最多露出几行（dsh123）。
 *
 * 用户原话：「限制一下菜单长度，目前显示有 6 项……加入动作后的菜单页面应该是——
 * 喂食，动作，碎碎念，生小鲸鱼，暂停/继续，随后**往下滑就可以看到剩下的两个**，设置与停止。」
 * → 上限 5 行：主菜单 7 项时正好这一屏 5 项，最后两项靠滑动。
 */
private const val MENU_VISIBLE_ROWS = 5

/**
 * 子菜单（二级/三级）的最小可见行数（dsh233）。
 *
 * 3 行 = `HEADER + 144dp`：让"只有 1~2 条动作"的分类不塌成一条细线。
 * **代价是这类分类会留 2 行白** —— 见 [MenuCard] 的 `minRows` 注释，别把这留白当 bug。
 */
const val MIN_ROWS_SUBLEVEL = 3
private val ROW_PADDING = PetTokens.Menu.RowPadding
private val HEADER = PetTokens.Menu.Header
private val CORNER = PetTokens.Menu.Corner
private val BorderWidth = PetTokens.Stroke.Hairline
private val SCROLLBAR_WIDTH = PetTokens.Menu.ScrollbarWidth
private val SCROLLBAR_MIN_HEIGHT = PetTokens.Menu.ScrollbarMinHeight
private val SCROLLBAR_INSET = PetTokens.Menu.ScrollbarInset
private const val SCROLLBAR_FADE_MS = 3000L

// 悬浮窗卡片同步升级玻璃拟态（用户 2026-10-25：「悬浮窗的卡片同理，以不卡顿为最优先」）。
// 只改静态色值与描边，**没有**加 blur——悬浮卡每帧跟着桌宠走，任何实时模糊都是灾难。
//
// ## 1-c-1：**不再自有一套数，直接跟全局走**
//
// 原来这里有四个私有常量，值和全屏 UI 略有差异（文字 `0xFFEDEDED` vs `0xFFEDF2F7`、
// 高光 `White@0.04f` vs `CardSheen`≈0.051、描边 `White@0.15f` vs `CardStroke`≈0.149）。
// `MenuHost` 已给本菜单套上 `PetTheme`（原来裸调 `body()`，菜单根本没有 MaterialTheme），
// 所以这四处直接引用 `PetPalette`，**两份数从此不存在**。
//
// ⚠️ 代价（1-c-1 的有意变更，逐条记录在台账）：行文字色偏冷一点点、高光与描边各差不到 1/255、
// 行点击涟漪从"几乎不可见的黑色"变成主题内容色 —— 后一条是实际可见的那一条。
private val CardBackground = PetPalette.Card
private val BorderColor = PetPalette.CardStroke
private val TopSheen = PetPalette.CardSheen
private val CardText = PetPalette.TextPrimary

// 高亮色与全屏 UI 共用 `PetPalette`（用户 2026-10-25：「悬浮窗菜单里的高亮颜色也同步
// 使用这个新的主题色，保持双端视觉统一」）。菜单没有 MaterialTheme 包裹，所以直接取常量；
// 卡片底色仍写死——它盖在任意壁纸上，需要固定不透明度，不能跟主题的 surface 走。
private val AccentColor = PetPalette.AccentMenu