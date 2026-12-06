package com.bigfish.dshpet

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import coil.compose.LocalImageLoader
import androidx.core.content.ContextCompat
import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.PetTheme
import com.bigfish.dshpet.ui.nav.AppDeps
import com.bigfish.dshpet.ui.nav.TabContainer
import kotlinx.coroutines.launch
import com.bigfish.dshpet.pool.PoolRepository

/**
 * 应用内全屏界面 = 卡片化首页 + 8 个「高级配置中心」子页（用户 2026-10-25 重构指令）。
 *
 * 双轨 UI：悬浮窗菜单只做快捷操作，这一页才是重度配置中心。
 * 主页只放导航与概览（单行开关、滑块、入口行），台词池、音源、物理、开机这些
 * 复杂参数全部下沉到子页——但它们**没有一项被删掉**，只是换了位置。
 *
 * 路由走 `navigation-compose`（第 0 期，2026-11-21）：底部 5 Tab + **每个 Tab 自己的一条回退栈**。
 * 旧口径「一个 `Page?` 状态加 `BackHandler` 就够」已作废 —— 见 `PROJECT_STATUS.md` §九 9.2。
 * 这一页只负责把「活动级」的状态与回调打包成 `AppDeps`；页面内容在 `ui/tab/` 与 `ui/page/`，
 * 第 1 期四个 agent 各改各的，**别把页面逻辑搬回这里**。
 */
class MainActivity : ComponentActivity() {
    private var overlayAllowed by mutableStateOf(false)
    private var audioName by mutableStateOf<String?>(null)
    private var builtinCount by mutableStateOf(0)
    private var preview: ClickAudio? = null
    private var previewState by mutableStateOf(ClickAudio.State.IDLE)

    /**
     * 设置不再由 Activity 自己持有一份（架构铁律 5）。这里只是订阅端：
     * `PetApp()` 里 `SettingsRepository.options.collectAsState()`，
     * 需要同步读的地方用 `SettingsRepository.current()`。
     *
     * 后果是「别处改了设置，本页立刻跟着变」——以前要等 `onResume` 重新读盘。
     */
    private val options: PetOptions
        get() = SettingsRepository.current()

    /**
     * dsh167 / UB-34：菜单里点「选择台词」进不去。
     *
     * `PetOverlayService.openActivityForPage()` 用 `FLAG_ACTIVITY_NEW_TASK` 起 MainActivity，
     * 而 Activity 已经存在时系统走 `onNewIntent`，旧代码没重写它 → 新 intent 被直接丢掉、
     * `EXTRA_PAGE` 永远读不到，于是永远落在首页。
     *
     * 现在把「要落到哪一页」放进这个可观察状态，Compose 侧消费后置空。
     */
    private val pendingPage = androidx.compose.runtime.mutableStateOf<String?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingPage.value = consumePageExtra(intent)
    }

    /**
     * 取走 `pet.PAGE` 并清除（同一个 intent 被读两次时不会重复跳页）。
     * [onCreate] 与 [onNewIntent] 共用这一份，避免两处口径漂移。
     */
    internal fun consumePageExtra(intent: android.content.Intent?): String? {
        val value = intent?.getStringExtra(PetOverlayService.EXTRA_PAGE) ?: return null
        intent.removeExtra(PetOverlayService.EXTRA_PAGE)
        return value
    }

    /**
     * `pet.PAGE` 的字符串 → [Page]。
     *
     * 只认菜单与 adb 真正用到的三个（选择台词 / 物理与互动 / 互动池）。
     * 旧的 `glass_sample` 直通随临时样张页一起删掉了（`Page.GLASS` 已不存在）——
     * 别把它加回来，那页是脚手架，不是功能。
     */
    private fun pageOfExtra(raw: String?): Page? = when (raw) {
        PetOverlayService.EXTRA_PAGE_PHRASE_PICK -> Page.PHRASE_PICK
        PetOverlayService.EXTRA_PAGE_PHYSICS -> Page.PHYSICS
        PetOverlayService.EXTRA_PAGE_POOL -> Page.POOL
        else -> null
    }

    /** Compose 侧读它（见 `PetApp` 里的 `LaunchedEffect`）。 */
    internal fun pendingPageState() = pendingPage

    override fun onCreate(savedInstanceState: Bundle?) {
        // 诊断日志：应用一打开就开始记账（导出入口在「关于」页）。幂等。
        com.bigfish.dshpet.diag.Diag.start(this)
        com.bigfish.dshpet.diag.Diag.rememberContext(this)
        super.onCreate(savedInstanceState)
        // 页面固定深色底，状态栏/导航栏图标必须走浅色，否则在浅色系统主题下看不见。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // 设置只有一份来源：装持久层，然后整个页面订阅它（架构铁律 5）。
        SettingsRepository.install(this)
        PoolRepository.install(this)
        audioName = resolveAudioName(options.clickSoundUri)
        builtinCount = runCatching { AssetCatalog.load(assets).phrases.size }.getOrDefault(0)
        setContent {
            // dsh155：全工程共用**一个** Coil 加载器（已显式装 `ImageDecoderDecoder`，
            // 否则 gif/动画 webp 只显示第一帧——Coil 2 不会自动注册动图解码器）。
            CompositionLocalProvider(
                LocalImageLoader provides PetImages.loader(this),
            ) { PetApp() }
        }
    }

    override fun onResume() {
        super.onResume()
        overlayAllowed = Settings.canDrawOverlays(this)
        audioName = resolveAudioName(options.clickSoundUri)
        // 196：应用一到前台就把"我在前台"这件事交给服务（用户 2026-12-03 裁决：
        // 「我们自己的应用在前台时，桌宠隐藏」）。
        //
        // 两件事**都要**做，顺序不重要但都不能省：
        // ① 写进程内状态 —— 服务没跑时（例如用户点了【停止】再来改设置）也要留着，
        //    这样他在应用里点【启动】时，宠物不会先当着他的面出现再被藏起来；
        // ② 发命令 —— 服务在跑时立刻重算并落地（这就是"立即生效"，不靠任何定时器）。
        //
        // 服务没跑时不发命令：不为一条状态去把服务拉起来。`PetRuntime.state.running`
        // 是服务自己发布的真值，和 `HIDE_MENU` 用的是同一个闸门。
        notifyAppForeground(true)
        // 架构铁律 3：应用内全屏界面一露头，悬浮窗菜单立刻关闭销毁、桌宠恢复待机。
        // 菜单是「全屏遮罩 + 卡片」两层悬浮窗，留在外面会盖在桌面甚至本页之上。
        // 只在服务本来就在跑时才发命令，避免为了关一个不存在的菜单把服务拉起来。
        if (PetRuntime.state.value.running) {
            PetOverlayService.command(this, PetOverlayService.HIDE_MENU)
        }
    }

    override fun onPause() {
        // 196：离开前台 ⇒ 宠物立刻回来（无闪回、无重建：只还原 visibility 与那一位 flag）。
        // ⚠️ 已知代价（**已接受，不要"顺手优化"**）：从这里跳出去选图 / 跳无障碍授权页时，
        // 系统会先 onPause 再让下一个界面出现，于是宠物会**闪回一次**。为了消掉它引入
        // 延迟定时器，会变成"回到应用后宠物还挡着按钮几百毫秒"，比闪回更坏。
        notifyAppForeground(false)
        super.onPause()
    }

    /** 196：把前后台状态交给服务（进程内状态一直在写，命令只在服务在跑时发）。 */
    private fun notifyAppForeground(foreground: Boolean) {
        PetRuntime.appForeground.set(foreground)
        if (PetRuntime.state.value.running) {
            PetOverlayService.command(this, PetOverlayService.APP_FOREGROUND,
                appForeground = foreground)
        }
    }

    override fun onStop() {
        preview?.close()
        preview = null
        super.onStop()
    }

    private fun previewSound() {
        preview?.close()
        preview = ClickAudio({ uri, changed -> AndroidClickOutput(this, uri, changed) },
            SystemClock::elapsedRealtime, { previewState = it }).also {
            it.configure(options.clickSoundUri, options.clickSoundVolume)
            it.press()
        }
    }

    private fun openOverlayPermission() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")))
    }

    /** The picked file's own name, so the row never shows an opaque URI. */
    private fun resolveAudioName(uri: String?): String? {
        if (uri == null) return null
        return runCatching {
            contentResolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                }
        }.getOrNull()
    }

    @Composable
    private fun PetApp() {
        val runtime by PetRuntime.state.collectAsState()
        val audioError by PetRuntime.audioError.collectAsState()
        // 单一数据源（架构铁律 5）：首页与子页都订阅仓库这条流，不自己持快照。
        val options by SettingsRepository.options.collectAsState()
        // 互动池同理（P2.4）：台词/碎碎念是另一份数据，但订阅入口同样唯一。
        val pool by PoolRepository.pool.collectAsState()
        // C5：应用重置会删掉自定义点击音效文件，并把设置恢复默认。旧的一键重置是在确认框里
        // 手动清 `preview`/`audioName` 的；现在那条路没了，改成跟着设置流自动对齐 ——
        // 否则首页会继续显示一个已经被删掉的音频文件名（看起来像没重置干净）。
        androidx.compose.runtime.LaunchedEffect(options.clickSoundUri) {
            audioName = resolveAudioName(options.clickSoundUri)
        }
        val context = androidx.compose.ui.platform.LocalContext.current
        // —— 从界面外跳进某一页（悬浮窗菜单 / adb）——
        // 旧骨架是 `Page?` 单栈 + BackHandler；现在由 TabContainer 的 NavHost 接管，
        // 这里只把「要落到哪一页」算成 Page，交给它去切 Tab + 压栈。
        var deepLink by remember {
            val host = context as? MainActivity
            mutableStateOf(pageOfExtra(host?.consumePageExtra(host.intent)))
        }
        // dsh167 / UB-34：菜单把已存在的 Activity 再次唤起时，目标页从 [MainActivity.pendingPage] 进来。
        // 旧代码只在 `remember` 初始化时读一次 intent，所以「碎碎念 → 选择台词」永远停在首页。
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val host = context as? MainActivity ?: return@LaunchedEffect
            androidx.compose.runtime.snapshotFlow { host.pendingPageState().value }
                .collect { raw ->
                    val target = pageOfExtra(raw)
                    if (target != null) deepLink = target
                    host.pendingPageState().value = null
                }
        }
        // dsh129 调试直通：`adb shell am start -n com.bigfish.dshpet/.MainActivity --es pet.TTS_PROBE <文本>`
        // 会在后台跑一次真合成并把结果写进 logcat（TAG=TtsProbe）。
        // 为什么需要它：`:tts` 是懒加载服务，只有 bindService 才会拉起，而 adb 的合成触摸
        // 打不进挂件/滚动区，靠点 UI 无法稳定复现 —— 这条通道是可脚本化取证的最小入口。
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val host = context as? MainActivity ?: return@LaunchedEffect
            // dsh137：「模拟用户选中 944.4MB 的 zip 包」——走与 SAF 完全相同的导入内核
            // （空间预检 → 流式解压 → 进度 → 合并/落盘校验），只是输入换成磁盘路径。
            // 用法：adb shell am start -n com.bigfish.dshpet/.MainActivity \
            //        --es pet.TTS_IMPORT /data/local/tmp/tts_engine_package.zip
            val importPath = host.intent?.getStringExtra("pet.TTS_IMPORT")
            if (importPath != null) {
                host.intent?.removeExtra("pet.TTS_IMPORT")
                kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val dir = java.io.File(host.filesDir, "audio").apply { mkdirs() }
                    val logFile = java.io.File(dir, "probe-log.txt")
                    fun note(s: String) {
                        android.util.Log.i("TtsImport", s)
                        runCatching { logFile.appendText(s + "\n") }
                    }
                    val src = java.io.File(importPath)
                    note("=== import start path=$importPath exists=${src.isFile} bytes=${src.length()}")
                    val t0 = System.currentTimeMillis()
                    var lastPct = -1
                    val r = runCatching {
                        com.bigfish.dshpet.tts.TtsModelStore.importZipFile(
                            host, src, "imported",
                        ) { p ->
                            val pct = (p * 100).toInt()
                            if (pct / 10 != lastPct / 10) {
                                lastPct = pct
                                note("progress=${pct}%")
                            }
                        }
                    }.onFailure { note("threw ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()
                    val cost = System.currentTimeMillis() - t0
                    note("=== import done ok=${r?.ok} reason=${r?.reason} cost=${cost}ms dir=${r?.installed?.dir?.name} desc=${r?.installed?.describe()}")
                    val active = runCatching { com.bigfish.dshpet.tts.TtsModelStore.active(host) }.getOrNull()
                    note("active=${active?.describe()}")
                }
                return@LaunchedEffect
            }
            val probe = host.intent?.getStringExtra("pet.TTS_PROBE") ?: run {
                // dsh143 调试直通：一键下载链路（下载 → 校验 → 导入）的无 UI 验证。
                // 用法：adb shell am start -n com.bigfish.dshpet/.MainActivity \
                //        --es pet.TTS_DOWNLOAD http://127.0.0.1:9884/pack.zip
                val dl = host.intent?.getStringExtra("pet.TTS_DOWNLOAD")
                if (dl != null) {
                    host.intent?.removeExtra("pet.TTS_DOWNLOAD")
                    kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val dir = java.io.File(host.filesDir, "audio").apply { mkdirs() }
                        val logFile = java.io.File(dir, "probe-log.txt")
                        fun note(s: String) {
                            android.util.Log.i("TtsDownload", s)
                            runCatching { logFile.appendText(s + "\n") }
                        }
                        note("=== download start url=$dl")
                        val t0 = System.currentTimeMillis()
                        var lastPct = -1
                        val r = com.bigfish.dshpet.tts.VoicePackDownloader.download(host, dl) { p ->
                            val pct = (p * 100).toInt()
                            if (pct / 20 != lastPct / 20) {
                                lastPct = pct
                                note("download=${pct}%")
                            }
                        }
                        note("download ok=${r.ok} msg=${r.message} file=${r.file?.name} bytes=${r.file?.length()}")
                        if (r.file != null) {
                            val imp = runCatching {
                                com.bigfish.dshpet.tts.TtsModelStore.importZipFile(
                                    host, r.file, "downloaded",
                                ) { p -> note("import=${(p * 100).toInt()}%") }
                            }.onFailure { note("import threw ${it.javaClass.simpleName}") }.getOrNull()
                            note("import ok=${imp?.ok} reason=${imp?.reason} dir=${imp?.installed?.dir?.name}")
                            runCatching { r.file.delete() }
                        }
                        note("=== download done cost=${System.currentTimeMillis() - t0}ms")
                    }
                    return@LaunchedEffect
                }
                return@LaunchedEffect
            }
            host.intent?.removeExtra("pet.TTS_PROBE")
            kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val tag = "TtsProbe"
                // 结论必须落盘：logcat 在本机被 WindowManager 刷爆过（20k 行里 0 命中），
                // `run-as … cat files/audio/probe-log.txt` 才是可复核的证据。
                val dir = java.io.File(host.filesDir, "audio").apply { mkdirs() }
                val logFile = java.io.File(dir, "probe-log.txt")
                fun note(s: String) {
                    android.util.Log.i(tag, s)
                    runCatching { logFile.appendText(s + "\n") }
                }
                val t0 = System.currentTimeMillis()
                // dsh131：支持连跑 N 句，用来验证"session 是否被复用"（每句建几次 session）。
                val repeat = runCatching {
                    host.intent?.getIntExtra("pet.TTS_PROBE_REPEAT", 1) ?: 1
                }.getOrDefault(1).coerceIn(1, 8)
                note("=== start len=${probe.length} repeat=$repeat text=$probe")
                val client = com.bigfish.dshpet.tts.TtsClient(host)
                for (round in 1..repeat) {
                    val r0 = System.currentTimeMillis()
                    val bytes = runCatching { client.synthesize(probe) }
                        .onFailure { note("threw ${it.javaClass.simpleName}: ${it.message}") }
                        .getOrNull()
                    val cost = System.currentTimeMillis() - r0
                    if (bytes == null || bytes.isEmpty()) {
                        val st = runCatching { client.status() }.getOrNull()
                        note("round=$round FAILED in ${cost}ms status=$st")
                    } else {
                        val out = java.io.File(dir, "probe-adb-${System.currentTimeMillis()}.wav")
                        runCatching { out.writeBytes(bytes) }
                        note("round=$round OK bytes=${bytes.size} cost=${cost}ms out=${out.name}")
                    }
                }
                // :tts 进程自己的分段日志（含每步 RSS），进程被杀也能看到卡在哪一段。
                runCatching {
                    val stages = java.io.File(dir, "probe-stages.txt")
                    if (stages.isFile) note("--- stages ---\n" + stages.readText().trimEnd())
                }
                note("=== done total=${System.currentTimeMillis() - t0}ms")
            }
        }
        // 首页滚动位置放在这里：切 Tab / 进子页回来时首页会重建，放在页面内就会跳回顶部。
        val homeScroll = rememberLazyListState()

        // 返回键**不再由这里接管**：第 0 期起交给 NavHost（栈里有上一页就 pop，
        // 到 Tab 根就回到「基础」，再退才结束 Activity）。旧写法 `BackHandler { page = null }`
        // 会绕过导航栈，表现为"返回直接跳首页、底部栏还亮在新 Tab"。

        val permissionRequest = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()) {
            PetOverlayService.command(context, PetOverlayService.START)
        }
        val audioPicker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                save(options.copy(clickSoundUri = uri.toString()))
                audioName = resolveAudioName(uri.toString())
            }
        }

        val onStartPause = {
            if (runtime.running) {
                PetOverlayService.command(context,
                    if (runtime.paused) PetOverlayService.RESUME else PetOverlayService.PAUSE)
            } else if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                    context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                PetOverlayService.command(context, PetOverlayService.START)
            }
        }

        PetTheme {
            // 第 0 期：路由交给 TabContainer（5 Tab + 每 Tab 一条回退栈）。
            // 这个 composable 只负责把"活动级"的状态与回调打包成 AppDeps —— 它不认识任何页面，
            // 页面内容在 ui/tab/*Tab.kt 与 ui/page/*.kt 里，第 1 期四个 agent 各改各的。
            TabContainer(
                deps = AppDeps(
                    options = options,
                    runtime = runtime,
                    overlayAllowed = overlayAllowed,
                    companionCount = runtime.companions,
                    pool = pool,
                    builtinCount = builtinCount,
                    audioName = audioName,
                    audioLoading = previewState == ClickAudio.State.LOADING,
                    audioFailed = previewState == ClickAudio.State.ERROR || audioError,
                    homeListState = homeScroll,
                    onOptions = ::save,
                    onStartPause = onStartPause,
                    onStop = { PetOverlayService.command(context, PetOverlayService.STOP) },
                    onFeed = { PetOverlayService.command(context, PetOverlayService.FEED) },
                    onSpawn = { PetOverlayService.command(context, PetOverlayService.PICK) },
                    onGrantOverlay = ::openOverlayPermission,
                    onPool = PoolRepository::save,
                    onPickAudio = { audioPicker.launch(arrayOf("audio/*")) },
                    onPreviewAudio = ::previewSound,
                    onSayPhrase = { key ->
                        PetOverlayService.command(context, PetOverlayService.SAY_KEY, voiceKey = key)
                    },
                ),
                deepLink = deepLink,
                onDeepLinkConsumed = { deepLink = null },
            )
        }
    }

    /**
     * 唯一的设置写入口。活动页与 Service 都从这里进，没有第二条路（架构铁律 5）。
     *
     * `SettingsRepository.save` 内部先更新内存再落盘，所以悬浮窗那边的 Service
     * 同一帧就能收到新值，不必等 `SharedPreferences` 的回调。
     */
    private fun save(next: PetOptions) {
        if (!next.clickSound || next.clickSoundUri != options.clickSoundUri) {
            preview?.close()
            preview = null
        } else preview?.configure(next.clickSoundUri, next.clickSoundVolume)
        SettingsRepository.save(next)
    }
}
