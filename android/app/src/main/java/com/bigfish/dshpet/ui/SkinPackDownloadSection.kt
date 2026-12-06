package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R
import com.bigfish.dshpet.skin.DiskSpace
import com.bigfish.dshpet.skin.PackVolume
import com.bigfish.dshpet.skin.RegistryParse
import com.bigfish.dshpet.skin.SkinPackDownloader
import com.bigfish.dshpet.skin.SkinPackRegistry
import com.bigfish.dshpet.skin.SpaceBudget
import com.bigfish.dshpet.ui.actionpacks.PackStage
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 一卷装完的结果：`ok` 决定要不要继续下一卷，`label` 直接显示在那一行。 */
internal data class VolumeInstall(val ok: Boolean, val label: String)

/**
 * 官方素材包**下载卡**（dsh191；dsh246 起唯一使用方是「资源 → 动作包补充」页的 ①）。
 *
 * 用户 2026-11-20 裁决：「上传到 GitHub 上和 tts 同一个处理方式」——
 * 也就是不再让用户自己去 GitHub 找 zip 再手动导入，而是在应用里点一下、看着进度下完、
 * 自动装好。这个卡只做三件事：把清单读出来、按卷下（可暂停/续传）、每卷下完交给调用方安装。
 *
 * ⚠️ **完成态不归它管**：7 卷全部装完之后，`ActionPacksScreen` 会把这张卡整个换成
 * 「下载已完成」（状态来自磁盘，重启后仍在）。这里只画"还没下完"的那一段。
 *
 * ## 三条约束写在这里，改之前先读
 *
 * 1. **只在用户点按钮后才联网**。项目红线是「除语音合成等主动操作外不进行额外联网」，
 *    所以这里**没有**任何自动开始、后台轮询、"Wi-Fi 下自动下"的行为。
 * 2. **不许写"能下完"**。7 卷约 1.4GB，网络与代理都可能中途断；界面只报**已经下到哪**，
 *    不做成功率承诺（`skin_pack_hint` 那句话是刻意的）。
 * 3. **安装复用 [com.bigfish.dshpet.skin.SkinInstaller]，这里不碰解压**。安装函数由调用方注入
 *    （[installVolume]），这样 `.installing` 标记、staging→swap、增补卷合并、装完
 *    通知服务重建动作表这些逻辑仍然只有一份。
 *
 * ## 为什么是"逐卷下 + 逐卷装"
 *
 * 一次拉完 7 卷等于"要么全成、要么全废"：第 6 卷断了，前 5 卷的 1.2GB 也用不上。
 * 逐卷的话，`core` 下完就能用（能看见动作），后面的卷下一卷多一批动作。
 */
@Composable
internal fun SkinPackDownloadCard(
    /**
     * dsh247：只下这几卷（`null` = 全部）。
     *
     * 「继续下载（只补缺的）」靠它：调用方已经知道哪几卷在目录里，把**缺的**传进来，
     * 已装的卷既不下载也不重装 —— 用户不该为已经存在的东西再付一次代价。
     */
    only: Set<String>? = null,
    /** 卡片顶部的一句补充说明（如「已装 3 卷，还缺 4 卷」）。 */
    note: String? = null,
    installVolume: suspend (File) -> VolumeInstall,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 清单在 APK 的 assets 里（几 KB），所以读它不需要网络。
    val parsed = remember {
        runCatching {
            context.assets.open(SkinPackRegistry.ASSET_PATH)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.map { SkinPackRegistry.parse(it) }
            .getOrElse { RegistryParse.Err("找不到素材包清单") }
    }
    if (parsed is RegistryParse.Err) {
        SettingsCard(title = stringResource(R.string.skin_pack_title)) {
            Text(
                text = stringResource(R.string.skin_pack_unavailable, parsed.reason),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
        return
    }
    val plan = (parsed as RegistryParse.Ok).plan

    // dsh247：这一次要处理的卷（「只补缺的」时就是缺的那几卷）。
    val volumes = if (only == null) plan.volumes else plan.volumes.filter { it.name in only }
    val runBytes = volumes.sumOf { it.bytes }
    val runUnpacked = volumes.sumOf { it.unpackedBytes }
    val runRequired = (volumes.maxOfOrNull { it.bytes } ?: 0L) +
        SpaceBudget.requiredBytes(runUnpacked)

    val downloader = remember { SkinPackDownloader(File(context.cacheDir, "skinpacks")) }
    val control = remember { SkinPackDownloader.Control() }

    var running by remember { mutableStateOf(false) }
    var finished by remember { mutableLongStateOf(0L) }
    var current by remember { mutableStateOf<PackVolume?>(null) }
    var currentBytes by remember { mutableLongStateOf(0L) }
    // 已下但还没装进去的字节（失败/暂停后仍要显示在总进度里）
    var retainedBytes by remember { mutableLongStateOf(0L) }
    var message by remember { mutableStateOf<String?>(null) }
    var freeBytes by remember { mutableLongStateOf(0L) }
    // 当前这一卷是走直连还是镜像（归因用；日志会被 WindowManager 的 V 级噪声淹掉）。
    var sourceName by remember { mutableStateOf("") }
    // 速度采样：每 800ms 用两个时间点的字节差算一次（单点瞬时值抖得没法看）。
    var speedBps by remember { mutableLongStateOf(0L) }
    val sampleAt = remember { longArrayOf(0L) }
    val sampleBytes = remember { longArrayOf(0L) }
    val statuses = remember { mutableStateMapOf<String, String>() }
    // 哪几卷**已经装好**（配色用）。刻意不靠"文案是不是'装好'"来判断 —— 文案会改、会本地化。
    val installed = remember { mutableStateMapOf<String, Boolean>() }

    // dsh247 ⑦：分步提示。阶段的**唯一真相**是 `PackStage`（枚举），界面只负责显示。
    var stage by remember { mutableStateOf<PackStage?>(null) }
    var stageIndex by remember { mutableIntStateOf(0) }
    var stageTotal by remember { mutableIntStateOf(0) }

    val waiting = stringResource(R.string.skin_pack_state_waiting)

    // 进页面就采一次可用空间。**不能只在 start() 里采**：真机上打开卡片那一刻显示的是
    // 「本机现在可用 0 MB」——读起来像"没空间了"，而实际只是还没采过。
    LaunchedEffect(Unit) {
        freeBytes = withContext(Dispatchers.IO) { DiskSpace.availableBytes(context.filesDir) }
    }

    fun start() {
        if (running) return
        running = true
        control.cancelled = false
        message = null
        retainedBytes = 0L
        stage = PackStage.CHECKING_SPACE
        stageIndex = 0
        stageTotal = volumes.size
        scope.launch {
            freeBytes = withContext(Dispatchers.IO) { DiskSpace.availableBytes(context.filesDir) }
            val needed = runRequired
            // 预检放在**开始之前**：1.4GB 下到一半没空间，用户的时间就白费了。
            if (freeBytes in 1..(needed - 1)) {
                message = context.getString(
                    R.string.skin_pack_need_space, formatBytes(needed - freeBytes),
                )
                stage = null
                running = false
                return@launch
            }
            // 空间够：先看已有目录里哪些部分已经下过/装过（只读，不改下载逻辑）。
            stage = PackStage.CHECKING_FILES
            var index = 0
            for (volume in volumes) {
                index++
                stageIndex = index
                if (control.cancelled) break
                // ⚠️ 缓存里有 zip **不等于装好了**：上一次可能"下完但装失败"，缓存会留着。
                // 早退的话界面会显示「装好了」，而形象目录根本不存在 —— 用户重开一次还是没动作。
                // 所以这里只跳过**下载**，安装照跑（装过同一版会走 ALREADY_EXISTS → 跳过）。
                val cached = downloader.completed(volume)
                if (cached != null) {
                        // 缓存里已有整卷：跳过下载，直接进"装进手机"这一步。
                        stage = PackStage.INSTALLING
                        statuses[volume.name] = context.getString(R.string.skin_pack_state_installing)
                        current = volume
                        currentBytes = volume.bytes
                        val installedResult = installVolume(cached)
                        statuses[volume.name] = installedResult.label
                        if (!installedResult.ok) {
                            val hint = PackStage.INSTALLING.failureHint(context)
                            statuses[volume.name] = hint
                            message = "$hint：${installedResult.label}"
                            stage = null
                            running = false
                            current = null
                            return@launch
                        }
                        finished += volume.bytes
                        installed[volume.name] = true
                        withContext(Dispatchers.IO) { cached.delete() }
                        freeBytes = withContext(Dispatchers.IO) {
                            DiskSpace.availableBytes(context.filesDir)
                        }
                    continue
                }
                current = volume
                currentBytes = downloader.existingBytes(volume)
                statuses[volume.name] = waiting
                // 开始下这一卷：阶段切到"下载中"。
                stage = PackStage.DOWNLOADING

                val outcome = withContext(Dispatchers.IO) {
                    // 显式命名 onProgress：download() 后面还有镜像重试参数，尾随 lambda 会绑错位置。
                    downloader.download(volume, control, onProgress = { p ->
                        val now = System.currentTimeMillis()
                        if (sampleAt[0] == 0L) {
                            sampleAt[0] = now
                            sampleBytes[0] = p.bytes
                        } else if (now - sampleAt[0] >= 800) {
                            val dt = (now - sampleAt[0]).coerceAtLeast(1)
                            speedBps = ((p.bytes - sampleBytes[0]) * 1000 / dt).coerceAtLeast(0L)
                            sampleAt[0] = now
                            sampleBytes[0] = p.bytes
                        }
                        currentBytes = p.bytes
                        sourceName = p.source ?: ""
                        // 最后一个字节落盘之后、`download()` 返回之前，下载器在核对文件
                        // （长度 + 校验值，250MB 级要几秒）—— 阶段就切到"核对"。
                        stage = if (p.bytes >= volume.bytes) PackStage.VERIFYING else PackStage.DOWNLOADING
                    })
                }
                when (outcome) {
                    is SkinPackDownloader.Outcome.Failed -> {
                        // 停在哪一步就说哪一步 + 怎么办（只说"失败了"等于没说）。
                        val hint = (stage ?: PackStage.DOWNLOADING).failureHint(context)
                        statuses[volume.name] = hint
                        message = hint
                        // 一卷失败就停下：增补卷是"并入已有形象"的，主卷没装好时继续下没有意义。
                        running = false
                        current = null
                        // **已经下到的字节不能从界面上消失**：重试用的是同一份 `.part`，
                        // 这里不补记的话总进度会掉回 0 MB，看起来像"全白下了"。
                        retainedBytes = withContext(Dispatchers.IO) {
                            downloader.existingBytes(volume)
                        }
                        return@launch
                    }

                    is SkinPackDownloader.Outcome.Paused -> {
                        statuses[volume.name] = context.getString(
                            R.string.skin_pack_state_paused, formatBytes(outcome.bytes),
                        )
                        retainedBytes = outcome.bytes
                        current = null
                        running = false
                        return@launch
                    }

                    is SkinPackDownloader.Outcome.Done -> {
                        finished += volume.bytes
                        retainedBytes = 0L
                        stage = PackStage.INSTALLING
                        statuses[volume.name] = context.getString(R.string.skin_pack_state_installing)
                        val result = installVolume(outcome.file)
                        statuses[volume.name] = result.label
                        if (!result.ok) {
                            val hint = PackStage.INSTALLING.failureHint(context)
                            statuses[volume.name] = hint
                            message = "$hint：${result.label}"
                            stage = null
                            running = false
                            current = null
                            return@launch
                        }
                        installed[volume.name] = true
                        // 装好就把这一卷的 zip 删掉：下载缓存里只留"正在下的那一卷"，
                        // 这样空间峰值 ≈ 最大一卷 + 解压后的素材（否则 7 卷 zip 会一直堆着占 1.4GB）。
                        // **只在装成功时删**：装失败时留着，用户可以点继续重试，不用重下 250MB。
                        withContext(Dispatchers.IO) { outcome.file.delete() }
                        // **每装完一卷就重采一次可用空间**。不重采的话那行数字会一直停在进页面时的值，
                        // 下完几卷之后它就成了假话（和"颜色停在 0.15"是同一形状：只在入口写一次）。
                        freeBytes = withContext(Dispatchers.IO) {
                            DiskSpace.availableBytes(context.filesDir)
                        }
                    }
                }
            }
            current = null
            // 这一轮全部装好：显示「下载已完成」。随后 ① 会按目录内容翻成完成态整卡替换，
            // 这一步只是让最后那一下也有话说（不留"进度 100% 但什么都不写"的空窗）。
            if (!control.cancelled) stage = PackStage.DONE
            running = false
        }
    }

    SettingsCard(title = stringResource(R.string.skin_pack_title)) {
        note?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = PetPalette.Accent,
            )
        }
        Text(
            text = stringResource(R.string.skin_pack_hint),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
        Text(
            text = stringResource(
                R.string.skin_pack_size,
                formatBytes(runBytes),
                formatBytes(runUnpacked),
                // 第三个数是**安装期峰值**（最大的一卷 + 解压预留），不是把下载量全加上 ——
                // 每卷装完就删安装包，所以同时最多只有一卷在下。
                formatBytes(runRequired),
                formatBytes(freeBytes),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )

        // 总进度：按"已完成字节 / 全部字节"算，暂停时停住而不是清零。
        val done = finished + (current?.let { currentBytes } ?: retainedBytes)
        LinearProgressIndicator(
            progress = {
                if (runBytes <= 0L) 0f
                else (done.toDouble() / runBytes).toFloat().coerceIn(0f, 1f)
            },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Text(
            text = stringResource(
                R.string.skin_pack_total_progress,
                formatBytes(done), formatBytes(runBytes),
            ),
            style = MaterialTheme.typography.labelSmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 2.dp),
        )

        // dsh247 ⑦：阶段一句话（"正在下载（3/7）· 42% · 1.2 MB/s"）。
        // 速度只在真的采到样本后才写 —— 没有就别编。
        val stagePercent = percentOf(currentBytes, current?.bytes ?: runBytes)
        stage?.let { s ->
            Text(
                text = s.label(
                    context = context,
                    index = stageIndex,
                    total = stageTotal,
                    percent = stagePercent,
                    speed = if (speedBps > 0L) formatBytes(speedBps) else "",
                ),
                style = MaterialTheme.typography.labelMedium,
                color = PetPalette.Accent,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Column(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            volumes.forEach { volume ->
                val isCurrent = current?.name == volume.name
                val label = when {
                    // 走哪条路 + 多快都要写在界面上：同一卷断了，得知道断在直连还是镜像上；
                    // 速度是用户判断"要不要继续等"的唯一依据。
                    isCurrent && speedBps > 0L -> stringResource(
                        R.string.skin_pack_state_downloading_route_speed,
                        percentOf(currentBytes, volume.bytes),
                        sourceName,
                        formatBytes(speedBps),
                    )
                    isCurrent -> stringResource(
                        R.string.skin_pack_state_downloading_route,
                        percentOf(currentBytes, volume.bytes),
                        sourceName,
                    )
                    else -> statuses[volume.name] ?: waiting
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = volumeTitle(volume),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (installed[volume.name] == true) PetPalette.Accent
                        else PetPalette.TextSecondary,
                    )
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
            if (running) {
                TextButton(onClick = { control.cancelled = true }) {
                    Text(stringResource(R.string.skin_pack_pause))
                }
            } else {
                TextButton(onClick = { start() }) {
                    Text(
                        stringResource(
                            if (finished > 0L) R.string.skin_pack_resume else R.string.skin_pack_start,
                        ),
                    )
                }
            }
        }

        message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** 卷标题：主卷/增补卷 + 卷名 + 大小（用户看的是"哪一卷、多大"，不是"part 索引"）。 */
@Composable
private fun volumeTitle(volume: PackVolume): String = stringResource(
    if (volume.isCore) R.string.skin_pack_volume_core else R.string.skin_pack_volume_addon,
    volume.name,
    formatBytes(volume.bytes),
)

/** 字节 → 人能读的 GB/MB。纯函数，单测在 `SkinPackFormatTest`。 */
internal fun formatBytes(bytes: Long): String = when {
    bytes <= 0L -> "0 MB"
    bytes >= 1024L * 1024 * 1024 ->
        String.format(Locale.US, "%.1f GB", bytes.toDouble() / (1024.0 * 1024 * 1024))
    else -> String.format(Locale.US, "%.0f MB", bytes.toDouble() / (1024.0 * 1024))
}

/** 百分比（单卷进度用）。 */
internal fun percentOf(done: Long, total: Long): Int =
    if (total <= 0L) 0 else ((done.toDouble() / total) * 100).toInt().coerceIn(0, 100)
