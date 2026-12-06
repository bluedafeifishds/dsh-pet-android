package com.bigfish.dshpet.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.ui.PetPalette
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

/**
 * 全 App 唯一的玻璃容器（dsh161）。
 *
 * 只做一件事：按 [tier] 决定这张卡片是"真玻璃"还是"半透明色 + 细描边"，调用方不再各写一套。
 *
 * **为什么 `shape` 的类型是 [CornerBasedShape] 而不是 `Shape`**：
 * 折射效果要在着色器里按四角半径算 SDF，库内部只认 `AbsoluteRoundedCornerShape` 与 `CornerBasedShape`，
 * 其它形状（`RectangleShape`、`CircleShape`、`CutCornerShape`）会**直接抛 `UnsupportedOperationException`**
 * （`Lens.kt:63`），没有任何降级——dsh160 真机就是这么闪退的。
 * 把参数类型收紧，传错形状会**编译不过**，比运行时崩强得多。
 *
 * 红线（用户 2026-10-25 / 2026-11-18 拍板）：**列表行一律 [GlassTier.SOLID]**；
 * 顶栏、弹窗、单张大卡片才允许 `BLUR` / `REFRACT`。实测（dsh160）列表行折射 jank 24.22%、p99 125ms。
 *
 * [backdrop] 为 null（或档位是 SOLID）时走纯色分支，不依赖任何捕获，任何容器都能安全使用。
 */
@Composable
fun GlassSurface(
    tier: GlassTier,
    shape: CornerBasedShape,
    modifier: Modifier = Modifier,
    backdrop: LayerBackdrop? = null,
    refractionHeight: Dp = 18.dp,
    blurRadius: Dp = 14.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    // 兜底两件：没有 backdrop 就没有可折射的内容；设备能力不足时也要降级。
    // 否则 REFRACT 在 API<33 上会被库内部 early return（既没折射也没底色），卡片变成一张白片。
    val supported = GlassTier.of()
    val effectiveTier = if (backdrop == null) GlassTier.SOLID else GlassTier.entries[minOf(tier.ordinal, supported.ordinal)]

    val base = if (effectiveTier == GlassTier.SOLID) {
        modifier.background(PetPalette.Card, shape).border(1.dp, PetPalette.CardStroke, shape)
    } else {
        modifier.drawBackdrop(
            backdrop = backdrop!!,
            shape = { shape },
            effects = {
                when (effectiveTier) {
                    GlassTier.REFRACT -> lens(
                        refractionHeight = refractionHeight.toPx(),
                        refractionAmount = refractionHeight.toPx(),
                    )

                    GlassTier.BLUR -> blur(blurRadius.toPx())
                    GlassTier.SOLID -> Unit
                }
            },
            highlight = { Highlight.Default },
            shadow = { Shadow.Default },
        )
    }

    Box(base) {
        // 高光层：比在 onDrawSurface 里手算圆角像素更简单，且不依赖 Density。
        // 0.12 与 dsh157 样张的 onDrawSurface 一致：用户验收看到的就是这个观感。
        Box(Modifier.matchParentSize().background(Color.White.copy(alpha = 0.12f), shape))
        content()
    }
}

/**
 * 便捷重载：四角同一半径。
 *
 * 四角同半径的便捷写法，内部转成 [RoundedCornerShape]——它属于 [CornerBasedShape]，不会踩折射形状异常。
 */
@Composable
fun GlassSurface(
    tier: GlassTier,
    radius: Dp,
    modifier: Modifier = Modifier,
    backdrop: LayerBackdrop? = null,
    refractionHeight: Dp = 18.dp,
    blurRadius: Dp = 14.dp,
    content: @Composable BoxScope.() -> Unit,
) = GlassSurface(
    tier = tier,
    shape = RoundedCornerShape(radius),
    modifier = modifier,
    backdrop = backdrop,
    refractionHeight = refractionHeight,
    blurRadius = blurRadius,
    content = content,
)

/** 供调试/日志用：当前档位在这张卡片上会走哪条渲染路径。 */
fun GlassTier.renderPath(hasBackdrop: Boolean): String {
    val supported = GlassTier.of()
    val effective = if (!hasBackdrop) GlassTier.SOLID else GlassTier.entries[minOf(ordinal, supported.ordinal)]
    return when {
        !hasBackdrop -> "solid(no-backdrop)"
        effective == GlassTier.SOLID -> "solid"
        effective == GlassTier.BLUR -> "blur(RenderEffect)"
        else -> "refract(RuntimeShader)"
    }
}
