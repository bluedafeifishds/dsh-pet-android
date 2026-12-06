package com.bigfish.dshpet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.decode.BitmapFactoryDecoder
import coil.request.ImageRequest
import com.bigfish.dshpet.R
import com.bigfish.dshpet.pool.ImageStore
import com.bigfish.dshpet.pool.InteractionPool
import java.io.File

/**
 * 照片墙的尺寸口径（R29 / Spec 6.3.1、6.3.7）。
 *
 * 全是**像素**不是 dp：R29 的原文就是 `.size(300)`。
 */
object ImageWallSpec {
    /** 墙上的缩略图请求尺寸（px）。R29 硬要求，禁止改成原图。 */
    const val THUMB_PX = 300

    /** 点开预览时的有界解码长边（px）。6.3.7：预览才加载原图，但仍受 2048 有界约束。 */
    const val PREVIEW_PX = 2048

    /** 默认最多显示多少张（页面已经很长，不一次铺 200 张）。 */
    const val MAX_VISIBLE = 30

    /** 每行几张。 */
    const val COLUMNS = 3
}

/** 墙上一格：私有副本（[rel]）或老 SAF 图（[uri]），二选一。 */
internal data class WallItem(
    val rel: String? = null,
    val uri: String? = null,
    val animated: Boolean = false,
    val name: String = "",
)

/**
 * 照片墙的数据选择（纯函数，单测可钉）。
 *
 * 规则：**私有副本优先**。有 `globalLocal` 就只显示它（它才是实际播放源，
 * `PoolRules.playSource` 优先 local）；只有老 SAF 列表时才退回显示 `globalFiles`。
 * 两者不混排——同一张图出现两次会让用户以为是两张。
 */
internal object ImageWallItems {
    fun of(pool: InteractionPool): List<WallItem> {
        if (pool.globalLocal.isNotEmpty()) {
            return pool.globalLocal.map {
                WallItem(rel = it.rel, animated = it.animated, name = it.name)
            }
        }
        return pool.globalFiles.map { WallItem(uri = it) }
    }
}

/**
 * 全局图片库的【照片墙】（UB-05）。
 *
 * ## 硬约束（违反即 OOM/卡顿）
 * - **缩略图请求固定 `.size(300)`**，绝不加载原图（R29）；
 * - 墙内只用 [BitmapFactoryDecoder]**按请求**解首帧：动图在墙里不播（20 个动图同时解码会卡死），
 *   角标用 `LocalImage.animated` 判断，不额外探头部；
 * - 只有点开某一格才由 [ImagePreviewDialog] 按 [ImageWallSpec.PREVIEW_PX] 有界加载大图。
 *
 * ## 为什么默认区是普通 Column、而"查看全部"放进 Dialog 的 LazyVerticalGrid
 * 默认区会被放进可滚动的互动池页面里；`LazyVerticalGrid` 在无限高约束里会崩
 * （dsh117/dsh120/dsh196 的形状）。所以默认区用**普通 Column + 行**（最多
 * [ImageWallSpec.MAX_VISIBLE] 个，数量有界）；"查看全部"打开**全屏 Dialog**，
 * 那里高度有界，才允许用 `LazyVerticalGrid` 懒加载 200 张 —— 一次性 compose 200 个
 * AsyncImage 等于 200 个并发解码请求，正是 R29 要防的那类卡顿。
 */
@Composable
internal fun GlobalImageWall(pool: InteractionPool, filesDir: File) {
    val items = remember(pool.globalLocal, pool.globalFiles) { ImageWallItems.of(pool) }
    if (items.isEmpty()) return

    var showAll by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<WallItem?>(null) }
    val visible = items.take(ImageWallSpec.MAX_VISIBLE)

    // 注意：这里**不能再套 SettingsCard** —— 调用点在【全局图片库】卡片内部，
    // 套一层就是卡中卡。只画一行小标题 + 网格。
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionTitle(R.string.image_wall_title)
        visible.chunked(ImageWallSpec.COLUMNS).forEach { rowItems ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowItems.forEach { item ->
                    WallCell(
                        item = item,
                        filesDir = filesDir,
                        modifier = Modifier.weight(1f),
                        onClick = { preview = item },
                    )
                }
                // 最后一行不满时补空位，避免格子被拉宽（cell 用 weight 均分）。
                repeat(ImageWallSpec.COLUMNS - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
        if (items.size > ImageWallSpec.MAX_VISIBLE) {
            TextButton(onClick = { showAll = true }) {
                Text(stringResource(R.string.image_wall_more, items.size))
            }
        }
        if (items.first().uri != null) {
            HintText(stringResource(R.string.image_wall_legacy_hint))
        }
    }

    if (showAll) {
        WallAllDialog(
            allItems = items,
            filesDir = filesDir,
            onPreview = { preview = it },
            onClose = { showAll = false },
        )
    }
    preview?.let { item ->
        ImagePreviewDialog(item = item, filesDir = filesDir, onClose = { preview = null })
    }
}

/** "查看全部"：全屏 Dialog + LazyVerticalGrid（高度有界，才能懒加载）。 */
@Composable
private fun WallAllDialog(
    allItems: List<WallItem>,
    filesDir: File,
    onPreview: (WallItem) -> Unit,
    onClose: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(PetPalette.Background)) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.image_wall_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = PetPalette.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClose) {
                        Text(stringResource(R.string.image_wall_close))
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(ImageWallSpec.COLUMNS),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(allItems, key = { it.rel ?: it.uri ?: "" }) { item ->
                        WallCell(
                            item = item,
                            filesDir = filesDir,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { onPreview(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WallCell(
    item: WallItem,
    filesDir: File,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    // 私有副本找不到文件时给占位，不让 Coil 反复失败（也避免用户点开一个空白大图）。
    val file = remember(item) { item.rel?.let { ImageStore.fileOf(filesDir, it) } }
    val exists = remember(item, file) { item.rel == null || (file != null && file.isFile) }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(PetPalette.CardStroke)
            .clickable(enabled = exists, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (!exists) {
            Text(
                text = stringResource(R.string.image_wall_missing),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
            return@Box
        }

        val request = remember(item, file) {
            ImageRequest.Builder(context)
                .data(file ?: item.uri)
                // ★ R29：固定 300px 缩略图；**绝不许** size(Original)/不设尺寸。
                .size(ImageWallSpec.THUMB_PX)
                // ★ 只解首帧：per-request 指定，绝不改全局 loader
                //（宠物悬浮层/背景要动图，全局换 decoder 会让它们退化成只动第一帧）。
                .decoderFactory(BitmapFactoryDecoder.Factory())
                .crossfade(false)
                .build()
        }
        AsyncImage(
            model = request,
            contentDescription = item.name.ifBlank { null },
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (item.animated) {
            Text(
                text = stringResource(R.string.image_wall_animated),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}

/**
 * 全屏预览：**只有这里**才加载原图，且长边受 [ImageWallSpec.PREVIEW_PX] 约束（Spec 6.3.7）。
 *
 * 动图在预览里**允许动**（用户主动点开），所以这里用全局 loader 的默认
 * `ImageDecoderDecoder`，不指定 `BitmapFactoryDecoder`。
 */
@Composable
private fun ImagePreviewDialog(item: WallItem, filesDir: File, onClose: () -> Unit) {
    val context = LocalContext.current
    val file = remember(item) { item.rel?.let { ImageStore.fileOf(filesDir, it) } }
    val exists = item.rel == null || (file != null && file.isFile)

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f))
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            if (!exists) {
                Text(
                    text = stringResource(R.string.image_wall_missing),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                )
            } else {
                val request = remember(item, file) {
                    ImageRequest.Builder(context)
                        .data(file ?: item.uri)
                        .size(ImageWallSpec.PREVIEW_PX)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = item.name.ifBlank { null },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .fillMaxHeight(0.8f),
                )
            }
            TextButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(24.dp),
            ) {
                Text(
                    text = stringResource(R.string.image_wall_close),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                )
            }
        }
    }
}
