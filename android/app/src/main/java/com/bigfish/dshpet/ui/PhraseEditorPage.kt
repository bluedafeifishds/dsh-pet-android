package com.bigfish.dshpet.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bigfish.dshpet.PetOverlayService
import com.bigfish.dshpet.R
import com.bigfish.dshpet.pool.AudioStore
import com.bigfish.dshpet.pool.PhraseLength
import com.bigfish.dshpet.tts.TtsClient
import com.bigfish.dshpet.tts.TtsPipeline
import com.bigfish.dshpet.pool.PhraseExport
import com.bigfish.dshpet.pool.PhraseCopy
import com.bigfish.dshpet.pool.PhraseItem
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.TtsQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 台词编辑页（dsh120）——按用户 2026-11-08 的原话做的"左右分栏"形态：
 *
 * > 「左边是长方形框的台词选项（大约占百分之70），右边从上到下依次是
 * > 【导入文本.txt文件，按照分行自动排列预览，没问题后点击确定即可批量导入台词】、
 * > 【批量赋予语音】、【批量卸载语音】、【导出文本/语音文件】、【退出】。
 * > 左边长方形内通过上滑下滑来显示下面的台词。点击对应的台词即可选择这个台词，
 * > 此时右边会变化，有【修改】、【赋予语音】、【取消语音赋予】（如果这段台词有语音的话）、【取消】。」
 *
 * 三条实现约束：
 * 1. **选中的台词用 id 而不是下标**（`PhraseItem.id`）。改文本不会挪位置、删中间一条也不会让
 *    右侧面板指向错行——这是 P4.5 第 6 条留下的铁律。
 * 2. **TTS 没接之前"批量赋予语音"是灰的**（用户要求"暂时设置成不可用"），
 *    旁边写明为什么灰；"赋予语音"走的是**导入现成音频文件**，不是 TTS，所以可用。
 * 3. 每次改动都立刻 `onSave`（用户的预期是"确定即生效"，而不是"退出才保存"）。
 */
@Composable
fun PhraseEditorPage(
    state: PhraseState,
    initial: List<PhraseItem>,
    onSave: (List<PhraseItem>) -> Unit,
    onExit: () -> Unit,
    /** dsh253：当前形象没有自带台词、且这个状态还没写台词 ⇒ 顶部给一句提示（文案单一来源）。 */
    showNoOwnPhrasesHint: Boolean = false,
    /**
     * dsh257（用户 2026-11-28）：「建议可以一键沿用另一个形象的台词…（省的用户配置）」。
     *
     * 可复制的来源（已经过"确实有台词"过滤，见 [PhraseCopy.sources]）；
     * 空表 = 不渲染入口（没有可选来源时给按钮是假控件）。
     */
    copySources: List<PhraseCopy.Source> = emptyList(),
    /** 当前形象已有的台词条数（覆盖前要确认"你这 M 条会被冲掉"）。 */
    currentTextCount: Int = 0,
    /**
     * 用户确认复制后回调：把 [PhraseCopy.Source] 的文本写进池子。
     *
     * **不在本页直接写盘**：页面只拿到当前状态的 `items` 快照，整池的写入必须走
     * `PoolRepository`/`onPool` 这条唯一入口（否则会绕过落盘与服务的同帧可见）。
     */
    onCopyAll: ((PhraseCopy.Source) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // dsh257：一键沿用台词的两步状态（选来源 → 覆盖确认）。
    var copyOpen by remember { mutableStateOf(false) }
    var confirmSource by remember { mutableStateOf<PhraseCopy.Source?>(null) }
    // dsh125：赋音队列——页面级 remember，离开页面才释放（关页面不该打断已开始的合成）。
    val ttsQueue = remember { TtsQueue(context.applicationContext, context.filesDir) }

    /**
     * dsh173：**批量赋音正在跑时，单条「赋予语音」必须禁用**。
     *
     * 用户实测反馈（0.15.3）：「点击批量赋予语音后再点击单条台词的赋予语音会出现问题，
     * 他那个的进程会一直在跑。」
     *
     * 真因不是按钮本身：本页与批量入口各自 `remember { TtsQueue(...) }` 建了**两个实例**，
     * 而守卫 `running` 是实例字段 —— 批量那个置了 1，本页这个仍是 0，于是**两个合成任务
     * 并发进 `:tts`**。`TtsQueue` 已把守卫提到进程级（`TtsQueue.busy`），
     * 这里只是把它接到 UI 上，**不是靠轮询猜**。
     */
    val batchBusy by TtsQueue.busy.collectAsState()
    val items = remember(initial) { initial.toMutableStateList() }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var editingItem by remember { mutableStateOf<PhraseItem?>(null) }
    var editingNew by remember { mutableStateOf(false) }
    // 导入预览：先把 .txt 的分行读出来给用户看，确认后才真正加进列表。
    var preview by remember { mutableStateOf<List<String>?>(null) }
    // dsh132：单条「赋予语音」（TTS 生成）的结果提示
    var ttsMsg by remember { mutableStateOf<String?>(null) }
    // dsh138：试听播放器的强引用（局部变量会被 GC 掉 → 播一半中断）。
    var previewPlayer by remember { mutableStateOf<android.media.MediaPlayer?>(null) }
    // dsh138（用户反馈「语音生成中的时候看不到进度」）：单条生成期间显示转圈 + 已用秒数。
    var generating by remember { mutableStateOf(false) }
    var genStartMs by remember { mutableStateOf(0L) }
    var genElapsed by remember { mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(generating) {
        if (generating) {
            genStartMs = System.currentTimeMillis()
            while (generating) {
                genElapsed = ((System.currentTimeMillis() - genStartMs) / 1000).toInt()
                kotlinx.coroutines.delay(300)
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            previewPlayer?.let { runCatching { it.stop() }; it.release() }
            previewPlayer = null
        }
    }
    // dsh136：引擎是否就绪（没导入语音功能包时 TTS 按钮要灰掉）
    var ttsReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        ttsReady = runCatching { TtsClient(context).status() }
            .getOrDefault("none")
            .let { it != "none" && !it.startsWith("fake") }
    }

    fun persist() = onSave(items.toList())

    val txtPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val lines = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader().readLines()
                    }.orEmpty()
                }.getOrDefault(emptyList())
            }
            val cleaned = lines.map { it.trim() }.filter { it.isNotEmpty() }
            if (cleaned.isEmpty()) {
                preview = emptyList()
            } else {
                preview = cleaned
            }
        }
    }

    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val target = editingItem
        if (target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                AudioStore.import(context, context.filesDir, uri, target.id)
            }
            val relative = result.relative
            if (relative != null) {
                val index = items.indexOfFirst { it.id == target.id }
                if (index >= 0) {
                    items[index] = items[index].copy(audioUri = relative)
                    persist()
                }
            }
            editingItem = null
        }
    }

    // dsh126 导出文本：SAF 的 MIME 在 launcher 创建时固定，所以文本/zip 必须各一个 launcher。
    val textExportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(PhraseExport.mimeOf(PhraseExport.KIND_TEXT)),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = PhraseExport.exportText(context, uri, state.name, items)
            Toast.makeText(
                context,
                result.fold(
                    onSuccess = { context.getString(R.string.phrase_editor_export_ok, "$it 条") },
                    onFailure = { context.getString(R.string.phrase_editor_export_fail, it.message ?: "?") },
                ),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val zipExportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(PhraseExport.mimeOf(PhraseExport.KIND_ZIP)),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = PhraseExport.exportZip(context, uri, context.filesDir, state.name, items)
            Toast.makeText(
                context,
                result.fold(
                    onSuccess = { context.getString(R.string.phrase_editor_export_ok_zip, it.toString()) },
                    onFailure = { context.getString(R.string.phrase_editor_export_fail, it.message ?: "?") },
                ),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    // ★ 必须开自己的窗口（Dialog），**不能**作为普通内容挂在设置页里：
    //   设置页外层的 SubScreen 是 `Column(verticalScroll)`，里面放 LazyColumn 就会
    //   `Vertically scrollable component was measured with an infinity maximum height`
    //   → 一进编辑页立刻闪退（dsh120 首次装机实测，堆栈同 dsh117 那次）。
    //   Dialog 自带窗口约束，左右两栏才拿得到有限高度。
    //
    // dsh121（用户）：窗口要**悬浮在互动池上面**、**居中**、比例**先试 4:3**。
    //   4:3 = 宽:高（横着的长方形），正好适合"左列表 + 右操作栏"这种横向分栏。
    //   实用上限：手机竖屏下再宽就会顶到状态栏/导航栏，所以同时限了 92% 宽与 70% 高。
    Dialog(
        onDismissRequest = onExit,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Surface(
                color = PetPalette.Background,
                shape = RoundedCornerShape(16.dp),
                // 比例必须**由宽度推高度**：先 `fillMaxWidth(0.92)` 再 `aspectRatio(4/3)`。
                // dsh121 首版还叠加了 `fillMaxHeight(0.70)`，结果宽高都被钉死、aspectRatio 失效——
                // 截图量出来是 993x679（1.462:1）而不是 4:3。去掉高度约束后高 = 993×3/4 = 745。
                modifier = Modifier
                    .fillMaxWidth(.92f)
                    .aspectRatio(4f / 3f)
                    // 取证用：把实际像素尺寸打到 logcat（`adb logcat -s DshPhraseEditor`）。
                    // 截图取色不可靠——被遮罩压暗的页面底色和对话框底色几乎一样，
                    // 直接读这行日志才能确定"到底是不是 4:3、有没有居中"。
                    .onGloballyPositioned { coords ->
                        if (coords.size.width > 0) {
                            android.util.Log.i(
                                "DshPhraseEditor",
                                "surface=${coords.size.width}x${coords.size.height} " +
                                    "ratio=${"%.3f".format(coords.size.width.toFloat() / coords.size.height)}",
                            )
                        }
                    },
            ) {
                Box(Modifier.fillMaxSize().padding(12.dp)) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // ── 左：台词列表（约 70%）─────────────────────────────────────────
        Column(Modifier.weight(.68f).fillMaxSize()) {
            Text(
                text = stringResource(R.string.phrase_editor_title, stringResource(labelOf(state)), items.size),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = PetPalette.TextPrimary,
            )
            Text(
                text = stringResource(R.string.phrase_editor_left_hint),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
            )
            // dsh257（用户 2026-11-28）：「建议可以一键沿用另一个形象的台词…（省的用户配置）」。
            // 刻意**不放进**下面那块"这个形象没有自带台词"的提示里 —— 那块是解释，不是操作区。
            if (copySources.isNotEmpty() && onCopyAll != null) {
                TextButton(onClick = { copyOpen = true }) {
                    Text(
                        text = stringResource(R.string.pool_copy_entry),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            // dsh253：这个形象没有自带台词（用户 2026-11-28：「第三方形象没有台词时提示一下，
            // 防止用户不知道」）。文案只在这里出现一次，不写"没有声音"——实际是完全静默。
            if (showNoOwnPhrasesHint && items.isEmpty()) {
                Text(
                    text = stringResource(R.string.pool_phrase_no_skin_lines),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.Accent,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(PetPalette.Card, RoundedCornerShape(12.dp))
                    // dsh134（用户 2026-11-15）：「给台词编辑的框加一下灰边，目前根本看不出来
                    // 这个框的大致边界在哪」→ 卡片底色与页面底色太接近，补一圈 1dp 灰描边。
                    .border(
                        width = 1.dp,
                        color = PetPalette.TextSecondary.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(12.dp),
                    ),
            ) {
                if (items.isEmpty()) {
                    Text(
                        text = stringResource(R.string.phrase_editor_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        itemsIndexed(items, key = { _, item -> item.id }) { _, item ->
                            val selected = item.id == selectedId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedId = item.id }
                                    .background(if (selected) PetPalette.Accent.copy(alpha = .16f) else PetPalette.Card)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = item.text,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = PetPalette.TextPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                // dsh175 / UB-30 **事后事实**层：这句上次生成时真被打满了 120 语义码。
                                //
                                // 为什么挂在**语音**而不是文本上：截断是**音频文件**的属性。
                                // 用户可能改了文本却没重新生成（此时播的仍是那份被截断的旧音频），
                                // 所以文案必须说"当前语音"，不能说"这句" —— 否则他会困惑
                                // "我都改短了怎么还说我截断"。
                                // 清除时机：重新生成成功且没打满时由生成流程重写为 false。
                                if (item.ttsTruncated && item.hasAudio) {
                                    Text(
                                        "语音被截断",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PetPalette.Danger,
                                        modifier = Modifier.padding(start = 6.dp),
                                    )
                                }
                                if (item.hasAudio) {
                                    // dsh131（用户 2026-11-14「互动池的文本编辑界面需要加个语音试听」）：
                                    // 之前生成的语音只能靠"对应状态被触发"才听得到，这里给每条挂一个试听。
                                    // dsh138（用户反馈「播放了一部分就中断」）：根因是这个 MediaPlayer
                                    // 是 onClick 里的**局部变量**，没有强引用 → 播到一半被 GC 掉就断。
                                    // 现在提到页面级 remember 持有，切下一段前先 stop+release。
                                    TextButton(
                                        onClick = {
                                            val f = AudioStore.fileOf(context.filesDir, item.audioUri)
                                            if (f != null && f.isFile) {
                                                runCatching {
                                                    previewPlayer?.let { runCatching { it.stop() }; it.release() }
                                                    previewPlayer = android.media.MediaPlayer().apply {
                                                        setDataSource(f.absolutePath)
                                                        setOnCompletionListener {
                                                            previewPlayer = null
                                                            it.release()
                                                        }
                                                        setOnErrorListener { mp, _, _ ->
                                                            previewPlayer = null
                                                            mp.release(); true
                                                        }
                                                        prepare()
                                                        start()
                                                    }
                                                }
                                            }
                                        },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                            horizontal = 6.dp, vertical = 0.dp,
                                        ),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.phrase_editor_preview),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = PetPalette.Accent,
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.pool_item_audio_mark),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PetPalette.TextSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── 右：操作栏（约 30%）───────────────────────────────────────────
        // dsh122（用户 2026-11-08）：「右边的按钮选项也支持一下上下滑动，因为按钮没显示完全
        // （有一部分因为空间问题在下面），导致有按钮用不了一点」。
        // → 整栏加 `verticalScroll`。这里是**有限高度**（Dialog + Surface 已定死 4:3），
        //   所以不是"竖向滚动嵌竖向滚动"那种崩溃场景（那种是 LazyColumn 拿到无限约束）。
        Column(
            Modifier
                .weight(.32f)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val selected = items.firstOrNull { it.id == selectedId }
            if (selected == null) {
                // 未选中：批量操作
                SmallButton(stringResource(R.string.phrase_editor_import_txt)) {
                    // dsh133（用户 2026-11-15）：导入不要限制成只剩 .txt 可选——「用户输入什么
                    // 就是什么，系统内部去处理格式」→ 放开成任意文件，按内容当 UTF-8 文本读。
                    txtPicker.launch(arrayOf("*/*"))
                }
                // TTS 已接入（dsh125）：批量把没有语音的条目交给 :tts 进程合成。
                // 队列按 UUID 配对、并发 2、结果回填 audioUri（绝不按下标配对）。
                val queue = ttsQueue
                val ttsProgress by queue.progress.collectAsState()
                // 进度同步到服务侧的悬浮球（dsh126）：用户切走应用也能看到还在生成。
                LaunchedEffect(ttsProgress.running, ttsProgress.finished, ttsProgress.total) {
                    if (ttsProgress.jobs.isEmpty()) return@LaunchedEffect
                    PetOverlayService.command(
                        context,
                        PetOverlayService.TTS_PROGRESS,
                        ttsDone = ttsProgress.finished,
                        ttsTotal = ttsProgress.total,
                        ttsRunning = ttsProgress.running,
                    )
                }
                if (ttsReady) {
                SmallButton(
                    stringResource(R.string.phrase_editor_batch_tts),
                    enabled = ttsReady && queue != null &&
                        items.any { !it.hasAudio } && !ttsProgress.running,
                ) {
                    val pending = items.filter { !it.hasAudio }
                    // 先标"生成中"（用户要能看见在跑），再入队。
                    pending.forEach { p ->
                        val i = items.indexOfFirst { it.id == p.id }
                        if (i >= 0) items[i] = items[i].copy(ttsStatus = PhraseItem.TTS_RUNNING)
                    }
                    persist()
                    queue?.start(pending) { phraseId, audioUri ->
                        // ★ 回调来自 IO 线程。`items` 是 Compose 的 SnapshotStateList，
                        //   在非主线程直接改会被静默丢弃（dsh125 真机实测：2 条只写回 1 条）。
                        //   所以统一 k 回主线程再改，改完立刻落盘。
                        scope.launch(Dispatchers.Main) {
                            val index = items.indexOfFirst { it.id == phraseId }
                            if (index >= 0) {
                                items[index] = if (audioUri != null) {
                                    items[index].copy(
                                        audioUri = audioUri,
                                        ttsStatus = PhraseItem.TTS_DONE,
                                    )
                                } else {
                                    items[index].copy(ttsStatus = PhraseItem.TTS_FAILED)
                                }
                                persist()
                            }
                        }
                    }
                }
                if (ttsProgress.jobs.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            if (ttsProgress.running) R.string.phrase_editor_tts_running
                            else R.string.phrase_editor_tts_finished,
                            ttsProgress.finished,
                            ttsProgress.total,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ttsProgress.failed > 0) PetPalette.Danger else PetPalette.TextSecondary,
                    )
                }
                } // 232：批量卸载不依赖 TTS，回到 if(ttsReady) 外面
                SmallButton(
                    stringResource(R.string.phrase_editor_batch_clear_audio),
                    enabled = items.any { it.hasAudio },
                ) {
                    items.replaceAll { it.copy(audioUri = null) }
                    persist()
                }
                SmallButton(stringResource(R.string.phrase_editor_add)) {
                    editingNew = true
                    editingItem = PhraseItem.create("")
                }
                // dsh126 导出：走 SAF，让用户自己选保存位置（分区存储下不许我们替他挑目录）。
                // 两个 launcher 分开建：SAF 的 MIME 在 launcher 创建时就定死了，
                // 想用同一个按类型切 mime 是不行的（会拿到 text/plain 的 zip）。
                SmallButton(
                    stringResource(R.string.phrase_editor_export_text),
                    enabled = items.isNotEmpty(),
                ) { textExportPicker.launch(PhraseExport.suggestedName(PhraseExport.KIND_TEXT, state.name)) }
                SmallButton(
                    stringResource(R.string.phrase_editor_export_voice),
                    enabled = items.any { it.hasAudio },
                ) { zipExportPicker.launch(PhraseExport.suggestedName(PhraseExport.KIND_ZIP, state.name)) }
                // dsh134（用户 2026-11-15）：「导出文本的解释有两条，而且都是一模一样的」
                // → 以前 export_hint 与 format_hint 内容重复，现在只保留后面那一条完整的格式说明。
                Text(
                    text = stringResource(R.string.phrase_editor_format_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = PetPalette.TextSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            } else {
                // 选中一条：单条操作
                Text(
                    text = stringResource(R.string.phrase_editor_selected),
                    style = MaterialTheme.typography.labelSmall,
                    color = PetPalette.TextSecondary,
                )
                Text(
                    text = selected.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                SmallButton(stringResource(R.string.pool_item_edit)) {
                    editingNew = false
                    editingItem = selected
                }
                // dsh132（用户 2026-11-15）：「建议区分开，赋予语音是调用 tts 生成语音，
                // 导入语音是从外部资源导入音频文件」。以前这一个按钮文案写"赋予语音"、
                // 干的却是 SAF 导入，难怪对不上。
                // dsh137：未导入语音功能包时**隐藏**「赋予语音」（保留「导入语音」）。
                if (ttsReady) {
                if (batchBusy) {
                    // dsh173：置灰必须说明**为什么**灰（项目规范：不能给了假控件不说原因）。
                    Text(
                        stringResource(R.string.phrase_editor_tts_batch_busy),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                SmallButton(
                    stringResource(R.string.phrase_editor_tts_generate),
                    // dsh173：批量赋音进行中时置灰，避免两个合成任务并发进 :tts。
                    enabled = ttsReady && !batchBusy,
                ) {
                    val target = selected
                    scope.launch {
                        generating = true
                        ttsMsg = null
                        val t0 = System.currentTimeMillis()
                        val client = TtsClient(context)
                        val bytes = withContext(Dispatchers.IO) {
                            client.synthesize(target.text)
                        }
                        // dsh174 / UB-30：`codes == MAX_STEPS` 就是「这句被硬截断」的铁证。
                        // 读它在合成**之后**立刻取，不能提前（会读到上一句的）。
                        val codes = withContext(Dispatchers.IO) { client.lastCodes() }
                        generating = false
                        val cost = System.currentTimeMillis() - t0
                        val index = items.indexOfFirst { it.id == target.id }
                        if (bytes == null || bytes.isEmpty()) {
                            ttsMsg = "生成失败（${cost}ms）：模型未就绪或引擎忙"
                        } else {
                            val rel = withContext(Dispatchers.IO) {
                                AudioStore.writeWav(context.filesDir, target.id, bytes)
                            }
                            if (index >= 0 && rel != null) {
                                val truncated = codes >= TtsPipeline.MAX_STEPS
                                items[index] = items[index].copy(
                                    audioUri = rel,
                                    ttsStatus = PhraseItem.TTS_DONE,
                                    // dsh175：**每次成功生成都重写**这个标记。
                                    // 只置不清会让用户"改短了句子还一直看到被截断"。
                                    ttsTruncated = truncated,
                                )
                                persist()
                                ttsMsg = if (truncated) {
                                    // 说人话：不写 codes、不写"截断"，只说用户能理解的现象 + 给出路。
                                    "已生成 ${bytes.size / 1024} KB（${cost}ms），但这句太长了，" +
                                        "后半段可能没念出来——建议拆成两句分别生成"
                                } else {
                                    "已生成 ${bytes.size / 1024} KB（${cost}ms），点上面「试听」听一下"
                                }
                            } else {
                                ttsMsg = "已生成但落盘失败"
                            }
                        }
                    }
                }
}
                SmallButton(stringResource(R.string.phrase_editor_import_audio)) {
                    editingItem = selected
                    audioPicker.launch(arrayOf("audio/*"))
                }
                // dsh138（用户「语音生成中的时候看不到进度」）：生成期间给转圈 + 已用秒数。
                if (generating) {
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = stringResource(R.string.phrase_editor_generating, genElapsed),
                            style = MaterialTheme.typography.labelSmall,
                            color = PetPalette.Accent,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
                ttsMsg?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = PetPalette.TextSecondary,
                    )
                }
                if (selected.hasAudio) {
                    SmallButton(stringResource(R.string.phrase_editor_clear_audio)) {
                        val index = items.indexOfFirst { it.id == selected.id }
                        if (index >= 0) {
                            val old = items[index]
                            items[index] = old.copy(audioUri = null)
                            persist()
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    AudioStore.delete(context.filesDir, old.audioUri)
                                }
                            }
                        }
                    }
                }
                SmallButton(stringResource(R.string.phrase_editor_delete)) {
                    val index = items.indexOfFirst { it.id == selected.id }
                    if (index >= 0) {
                        val old = items[index]
                        items.removeAt(index)
                        persist()
                        selectedId = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                AudioStore.delete(context.filesDir, old.audioUri)
                            }
                        }
                    }
                }
                SmallButton(stringResource(R.string.phrase_editor_cancel_selection)) {
                    selectedId = null
                }
            }
        }
                    // dsh133（用户 2026-11-15）：「退出键改成右上角的一个 X 叉号」
                    IconButton(
                        onClick = onExit,
                        modifier = Modifier.align(Alignment.Top),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.phrase_editor_exit),
                            tint = PetPalette.TextSecondary,
                        )
                    }
                }
            }
        }
    }
    }

    // dsh257：① 选来源（只列"确实有台词"的其它形象，含内置）
    if (copyOpen) {
        AlertDialog(
            onDismissRequest = { copyOpen = false },
            title = { Text(stringResource(R.string.pool_copy_title)) },
            text = {
                if (copySources.isEmpty()) {
                    Text(stringResource(R.string.pool_copy_empty))
                } else {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        itemsIndexed(copySources) { _, source ->
                            TextButton(
                                onClick = {
                                    copyOpen = false
                                    // 当前已有台词 ⇒ 先问一次"你这 M 条会被冲掉"；否则直接复制。
                                    if (currentTextCount > 0) {
                                        confirmSource = source
                                    } else {
                                        onCopyAll?.invoke(source)
                                        onExit()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(source.name)
                                    Text(stringResource(R.string.pool_copy_lines, source.texts[state].orEmpty().size))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { copyOpen = false }) { Text(stringResource(R.string.back)) }
            },
        )
    }

    // dsh257：② 覆盖确认 —— 只有当前形象已经有台词时才出现。
    confirmSource?.let { source ->
        AlertDialog(
            onDismissRequest = { confirmSource = null },
            title = { Text(stringResource(R.string.pool_copy_confirm_title)) },
            text = {
                Column {
                    Text(
                        stringResource(
                            R.string.pool_copy_confirm_body,
                            source.name,
                            source.texts[state].orEmpty().size,
                            currentTextCount,
                        ),
                    )
                    // 156 收窄：说清楚**只动这一栏**，别的状态一个字都不改（用户怕"删了别处"）。
                    Text(
                        text = stringResource(R.string.pool_copy_confirm_scope, stringResource(labelOf(state))),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSource = null
                        onCopyAll?.invoke(source)
                        onExit()
                    },
                ) { Text(stringResource(R.string.pool_copy_confirm_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSource = null }) { Text(stringResource(R.string.back)) }
            },
        )
    }

    // 导入预览：确认后批量追加
    preview?.let { lines ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(stringResource(R.string.phrase_editor_preview_title, lines.size)) },
            text = {
                if (lines.isEmpty()) {
                    Text(stringResource(R.string.phrase_editor_preview_empty))
                } else {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        itemsIndexed(lines) { index, line ->
                            Text(
                                text = "${index + 1}. $line",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = lines.isNotEmpty(),
                    onClick = {
                        items.addAll(lines.map { PhraseItem.create(it) })
                        persist()
                        preview = null
                    },
                ) { Text(stringResource(R.string.phrase_editor_confirm_import)) }
            },
            dismissButton = {
                TextButton(onClick = { preview = null }) { Text(stringResource(R.string.back)) }
            },
        )
    }

    // 单条文本编辑（新增/修改共用；只换文本，id 与 audioUri 原样保留）
    editingItem?.let { item ->
        var draft by remember(item.id, editingNew) { mutableStateOf(if (editingNew) "" else item.text) }
        AlertDialog(
            onDismissRequest = { editingItem = null },
            title = {
                Text(stringResource(if (editingNew) R.string.pool_item_add else R.string.pool_item_edit))
            },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        // dsh134：「给台词编辑的框加一下灰边」——编辑单条/新增时也要能看出边界。
                        .border(
                            width = 1.dp,
                            color = PetPalette.TextSecondary.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(8.dp),
                        ),
                    minLines = 2,
                    maxLines = 4,
                )
                // dsh175 / UB-30 三层提示（用户认可「只提示不自动拆」）：
                //   ① 事前信息：永远显示，客观、无阈值、不会误报；
                //   ② 事前建议：超过 60 字才出现，**建议**不是警告；
                //   ③ 事后事实：真打满 120 时标在列表/编辑页（见 ttsTruncated）。
                // 中间那层敢宽松（60 而非 27），正是因为第三层兜底。
                Spacer(Modifier.size(4.dp))
                Text(
                    "约 ${PhraseLength.chars(draft)} 字 · ${PhraseLength.seconds(draft)} 秒",
                    style = MaterialTheme.typography.labelSmall,
                    color = PetPalette.TextSecondary,
                )
                if (PhraseLength.isLong(draft)) {
                    // 文案是**建议**，不是警告：不写"会断"、不写"失败"，否则用户以为有 bug。
                    Text(
                        "这句很长，可能需要分成两句说",
                        style = MaterialTheme.typography.labelSmall,
                        color = PetPalette.Danger,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val text = draft.trim()
                        if (text.isNotEmpty()) {
                            if (editingNew) {
                                items.add(PhraseItem.create(text))
                            } else {
                                val index = items.indexOfFirst { it.id == item.id }
                                if (index >= 0) items[index] = items[index].copy(text = text)
                            }
                            persist()
                        }
                        editingItem = null
                    },
                ) { Text(stringResource(R.string.speech_save)) }
            },
            dismissButton = {
                Row {
                    // dsh133（用户 2026-11-15）：「单条的台词编辑界面，目前无法删除单条台词，
                    // 请加上删除按钮！」→ 单条编辑弹窗里直接可删（以前只有列表选中态才有）。
                    if (!editingNew) {
                        TextButton(
                            onClick = {
                                val index = items.indexOfFirst { it.id == item.id }
                                if (index >= 0) {
                                    val old = items[index]
                                    items.removeAt(index)
                                    persist()
                                    selectedId = null
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            AudioStore.delete(context.filesDir, old.audioUri)
                                        }
                                    }
                                }
                                editingItem = null
                            },
                        ) {
                            Text(
                                stringResource(R.string.phrase_editor_delete),
                                color = PetPalette.Accent,
                            )
                        }
                    }
                    TextButton(onClick = { editingItem = null }) { Text(stringResource(R.string.back)) }
                }
            },
        )
    }
}

@Composable
private fun SmallButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(label, style = MaterialTheme.typography.labelLarge) }
}





