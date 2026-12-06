package com.bigfish.dshpet.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.ui.PetPalette

/**
 * 底部导航栏的**材质档位**（用户 2026-11-18 需求：纯黑 / 悬浮玻璃 / 液态玻璃）。
 *
 * 它**只决定"怎么画"**，绝不决定"有哪些 Tab、哪个选中、点了去哪"——
 * 那三件事只在 [Tab] 与 `NavHost` 里（见 [tabItems] 的注释）。
 *
 * 第 0 期只用 [SOLID]；[GLASS] / [LIQUID] 要等第 3 期那次专门的性能 A/B 之后才上。
 */
enum class TabMaterial { SOLID, GLASS, LIQUID }

/**
 * 一个 Tab 项的**纯数据**视图（不含任何绘制细节）。
 *
 * [material] 带在项上是为了让"三档共享同一套项"可被单测检查：
 * `TabBarModelTest` 对三个材质各跑一遍，断言项数、选中下标、点击目标完全一致。
 */
data class TabItem(
    val tab: Tab,
    val index: Int,
    val selected: Boolean,
    val material: TabMaterial,
)

/**
 * 底部栏的项清单。
 *
 * ⚠️ **材质参数只被抄进 [TabItem.material]，不参与任何筛选/排序/选中判定**。
 * 这是"三档一套逻辑"的可检查形式：如果哪天有人写了第二份列表给玻璃态，
 * 这里的单测就会红。**不要**改成 `if (material == GLASS) …` 那种形状（用户明确禁止三套导航交互）。
 */
fun tabItems(current: Tab, material: TabMaterial): List<TabItem> =
    Tab.entries.mapIndexed { index, tab ->
        TabItem(tab = tab, index = index, selected = tab == current, material = material)
    }

/**
 * 底部导航栏（一个组件，三档共用）。
 *
 * 选中态照用户口径（**「用户认可的口径（GPT 整理）」，不是用户原话**）：
 * 1. 选中项**图标 + 文字变白**；
 * 2. 底部一条**白色短滑块**作为指示器；
 * 3. 三档布局完全相同，**只换材质**；
 * 4. **禁止**"主题色 + 浅色圆角背景"（用户早就否掉过，SPEC 5.2 也写着）。
 *
 * 为什么自己画 `Row` 而不用 `NavigationBar`：Material3 的 `NavigationBarItem` 自带一颗
 * 胶囊指示器，且它只在项内部、无法表达"跨项滑动的白色短滑块"。自己画 5 个等宽格子，
 * 滑块就是格子里的一个小 Box —— 三档共用同一份布局，材质只改底色。
 *
 * ⚠️ 性能红线：**底部导航栏的折射从来没测过**（dsh163 只测了顶栏与列表行）。
 * 第 0 期一律 [TabMaterial.SOLID]；`GLASS` / `LIQUID` 必须等第 3 期那次专门 A/B 过关，
 * 否则按"导航栏降一档"处理，**不要为了好看破红线**。
 *
 * ⚠️ 已知体验问题（**用户 2026-11-21 拍板：不修，接受现状**，见 HANDOFF §六·八 8.1）：
 * 桌宠是压在本 Activity 之上的悬浮窗，它飘到屏幕正下方时会**吃掉本栏的点击**。
 * 它**不会**被吸附走 —— 边缘吸附只有左 / 右 / 顶三个位（`EdgeAttachController.Edge`），底部没有。
 * 用户接受这个现状的理由是「它会自由游走、不会长期停在那」。
 * ⇒ **所以这条依赖"自由游走"开着**：谁要是把自由游走默认关掉、或让游走失效，
 *   "底栏点不动"就会从偶发变成常态 —— 那时请回来读这一段，别当成无关改动。
 * 真要修是 `PetOverlayService` 的触摸区问题，属悬浮窗回归批次，**不在 UI 重构范围**。
 */
@Composable
fun TabBar(
    current: Tab,
    onSelect: (Tab) -> Unit,
    material: TabMaterial = TabMaterial.SOLID,
) {
    val items = tabItems(current, material)
    Surface(color = containerColor(material), contentColor = PetPalette.TextSecondary) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(60.dp),
        ) {
            for (item in items) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable { onSelect(item.tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = item.tab.icon,
                        contentDescription = null,
                        tint = if (item.selected) Color.White else PetPalette.TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = stringResource(item.tab.label),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.selected) Color.White else PetPalette.TextSecondary,
                    )
                    Spacer(Modifier.height(3.dp))
                    // 白色短滑块：选中才有。三档同一尺寸（16×3dp），不要按档位改大小。
                    Box(
                        modifier = Modifier
                            .width(16.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (item.selected) Color.White else Color.Transparent),
                    )
                }
            }
        }
    }
}

/**
 * 三档的底色。
 *
 * 第 0 期只有 [TabMaterial.SOLID] 会真的被渲染；另外两档先给"半透明深色"这种
 * **零 blur、零背景开销**的占位，等第 3 期把真实玻璃组件接进来时**只改这个函数**。
 */
private fun containerColor(material: TabMaterial): Color = when (material) {
    TabMaterial.SOLID -> PetPalette.Background
    // 占位：真玻璃要折射/模糊时在这里换成 GlassSurface，别在 TabBar 里加 if。
    TabMaterial.GLASS, TabMaterial.LIQUID -> Color(0xCC0B0F14)
}
