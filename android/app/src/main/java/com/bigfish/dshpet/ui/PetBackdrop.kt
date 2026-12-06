package com.bigfish.dshpet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import android.net.Uri
import coil.compose.AsyncImage
import coil.decode.BitmapFactoryDecoder
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.bigfish.dshpet.SettingsRepository
import com.bigfish.dshpet.pool.BackgroundStore
import kotlinx.coroutines.delay
import java.io.File

/**
 * 应用内与悬浮窗的**背景来源**（用户 2026-10-25 任务3；2026-11-18 dsh154 落地）。
 *
 * 用户给的架构要求（原话）：「必须支持 jpg/png/webp 及 gif 动图；必须用 Coil 加载并限制长边
 * 最大 2048px；动图需限制时长防发热；必须自动加半透明深色遮罩保证文字清晰。请确保现在的
 * 背景代码是通过统一状态读取的，方便以后接入。」
 *
 * 落地口径（dsh154）：
 * - **单一数据源**：背景是 `PetOptions.backgroundPath` 的一个字段，界面只 collect 这个仓库。
 *   骨架阶段那个恒 null 的 `imageUri` StateFlow 已删除——双源必然漂移，用户改了背景却不生效
 *   就是它最好的下场。
 * - **绝不存 SAF URI**：`backgroundPath` 指向 `filesDir/background/` 里的私有副本
 *   （见 [BackgroundStore]）。
 * - **长边 2048** 交给 Coil 的 `size()` 在解码期限制（不重编码，不丢画质）。
 * - **动图播满 8 秒停首帧**：8 秒后换一个"只解首帧"的请求重新加载，`gif/webp` 动图就冻住。
 *   常驻全屏动图是持续解码，手机真的会热——这条不是保守，是防发烫。
 * - **遮罩 0.55**：任何壁纸上文字都要读得清。
 */
object PetBackdrop {

    /** 图片长边上限（px）。再大对 1080p/1440p 手机没有额外收益，解码与显存却翻倍。 */
    const val MAX_EDGE_PX = 2048

    /** 动图允许播放的最长时间（毫秒）；到点停首帧。 */
    const val MAX_ANIMATION_MS = 8_000

    /** 图片上必须叠的遮罩不透明度。 */
    const val SCRIM_ALPHA = 0.55f
}

/**
 * 铺一页背景。**所有页面共用这一层**，所以换背景只改这里。
 *
 * 顺序：纯色（升级前行为）→ 图片（`ContentScale.Crop`）→ 遮罩。
 * 没有设置背景时与旧版逐像素一致：只有纯色 + 无遮罩。
 */
@Composable
fun PetBackdropLayer(modifier: Modifier = Modifier) {
    val options by SettingsRepository.options.collectAsState()
    val path = options.backgroundPath
    val context = LocalContext.current
    val file: File? = remember(path) { BackgroundStore.fileOf(context.filesDir, path) }

    // 动图到点冻结：先播，[PetBackdrop.MAX_ANIMATION_MS] 之后换成只解首帧的请求。
    // 只有 gif / webp 才需要这一步：静态图重载一次纯属浪费，还会闪一下。
    val maybeAnimated = path != null && (path.endsWith(".gif") || path.endsWith(".webp"))
    var frozen by remember(path) { mutableStateOf(false) }
    LaunchedEffect(path) {
        frozen = false
        if (!maybeAnimated) return@LaunchedEffect
        delay(PetBackdrop.MAX_ANIMATION_MS.toLong())
        frozen = true
    }

    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(PetPalette.Background))
        if (file != null) {
            // ★ 冻结必须让 Coil 认定"换了一张图"，否则它不会重新解码。
            // `ImageRequest.equals()` 只比 data / size / transformations 等，**不含 decoderFactory
            // 和缓存策略**：同一个 File 换个 decoder 的两个 request 是"相等"的，Compose 侧直接
            // 复用旧 painter，冻结永远不发生（真机实测：8 秒后仍在动）。
            // 所以冻结时把 data 换成 `Uri.fromFile(file)`——类型不同 ⇒ equals 不同 ⇒ 真的重新解码。
            val frozenData: Any = if (frozen) Uri.fromFile(file) else file
            val request = remember(path, file, frozen) {
                ImageRequest.Builder(context)
                    .data(frozenData)
                    .size(PetBackdrop.MAX_EDGE_PX)
                    // 冻结这次**不淡入**：8 秒到点突然做一次 crossfade，配着必然走盘的重解码，
                    // 用户看到的就是「播着播着闪一下」，低端机还会卡顿。
                    .crossfade(!frozen)
                    .apply {
                        if (frozen) {
                            // 冻结后强制走静态解码（gif/webp 只取首帧），不再持续解码。
                            decoderFactory(BitmapFactoryDecoder.Factory())
                            // 双保险：绕开内存缓存，避免命中上一次那个动画 drawable。
                            memoryCachePolicy(CachePolicy.DISABLED)
                        }
                    }
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = PetBackdrop.SCRIM_ALPHA)))
        }
    }
}
