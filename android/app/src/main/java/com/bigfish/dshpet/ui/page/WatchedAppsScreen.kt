package com.bigfish.dshpet.ui.page

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bigfish.dshpet.AccessibilityStatus
import com.bigfish.dshpet.IslandA11yService
import com.bigfish.dshpet.R
import com.bigfish.dshpet.WatchedAppsCodec
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.PetTokens
import com.bigfish.dshpet.ui.SettingsCard
import com.bigfish.dshpet.ui.SubScreenList
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 「前台应用感知 → 选择应用」页：勾选哪些应用在前台时要把桌宠藏起来。
 *
 * ## 外壳为什么是 `SubScreenList`（而且调用方**不许**再套 `SubScreen`）
 *
 * 这一页的主体是「所有带启动图标的第三方应用」，条数由用户装了多少应用决定、没有上限。
 * `SubScreen` 的内容区是 `verticalScroll` 的 Column，把 `LazyColumn` 塞进去会拿到无限高约束
 * 直接崩（`ImportedSkinsScreen` 与 `ActionPacksScreen` 头注释里各记了一次同样的教训）。
 * 所以走 `SubScreenList`——它自带 `LazyColumn` **和顶栏**，`title` 交给它画，
 * 调用方（`AdvancedTab`）必须**直接渲染本页**，不能再包一层 `SubScreen`（双顶栏）。
 *
 * ## 三条状态边界
 *
 * 1. **本页不持有选择结果**：`selected` 进、`onChange` 出，每次都给一个**新的** `Set`。
 *    就地改入参会绕过调用方的状态更新（Compose 看不到同一个对象的"变化"），必须 `+` / `-` 造新集合。
 * 2. **已卸载项也要看得见**：`selected` 里可能存在系统里查不到的包（装完又卸了、或按包名硬加进来的）。
 *    它们**不隐藏、不置灰**，行里直说"应用已卸载"，取消勾选照旧可用 —— 否则用户想清掉一条
 *    不存在的记录时没有任何入口。
 * 3. **无障碍没开也得能选**：本页的勾选只是一份清单，真正"躲起来"要靠无障碍服务读前台包名。
 *    所以顶部只给三态提示与跳转，**不置灰任何东西**（置灰等于让用户以为这功能坏了）。
 *
 * ## 上限为什么必须"拒绝 + 出声"
 *
 * `WatchedAppsCodec.MAX_APPS` 是存储格式的硬上限，超了写不进去。静默丢弃会让用户以为
 * 勾上了、实际没存 —— 所以到顶时拒绝，并且**同时**给行内文字与 Toast：
 * 行内文字可回看，Toast 在"用户当时的视野里"立刻可见（列表有两百行时，提示放在顶部等于没提示）。
 */
@Composable
fun WatchedAppsScreen(
    selected: Set<String>,
    onChange: (Set<String>) -> Unit,
    back: () -> Unit,
) {
    val context = LocalContext.current

    // 应用清单只在进页时扫一次：`queryIntentActivities` 要问 PackageManager（跨进程），
    // 装了几百个应用时能把主线程拖住，所以放 IO 线程。
    // 扫完之前列表区留空 —— 页面里可操作的部分（计数、搜索、按包名添加）不依赖清单，已经可用。
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadLauncherApps(context) }
    }

    var query by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var addOpen by remember { mutableStateOf(false) }
    var addText by remember { mutableStateOf("") }
    var addInvalid by remember { mutableStateOf(false) }

    /** 结果同时落成"行内一行字"与一条 Toast：两者的可见时机不同，缺一个就会出现"没反应"。 */
    fun announce(message: String) {
        status = message
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    /**
     * 唯一的勾选入口（整行与 Checkbox 两条点击路径都走它）。
     *
     * `wanted` 是"设为此值"而不是"翻转"：行与 Checkbox 各自会触发一次，做成翻转就会互相抵消
     * （`SettingSwitch` 头注释记过同一个坑）。
     */
    fun setWanted(pkg: String, wanted: Boolean) {
        if (wanted) {
            if (pkg in selected) return
            if (selected.size >= WatchedAppsCodec.MAX_APPS) {
                announce(
                    context.getString(R.string.watch_apps_limit_reached, WatchedAppsCodec.MAX_APPS),
                )
                return
            }
            onChange(selected + pkg)
        } else {
            if (pkg !in selected) return
            onChange(selected - pkg)
        }
        // 有新的选择动作就把上一条拒绝提示收掉：它还挂着说明"刚才那次没成"，会误导。
        status = null
    }

    val installedPkgs = remember(apps) { apps?.mapTo(HashSet()) { it.pkg } }

    // 已选但系统里查不到：清单还没扫完（null）时一律不算"已卸载"，否则会闪过一丝假提示。
    val uninstalled = remember(installedPkgs, selected) {
        val known = installedPkgs
        if (known == null) emptyList() else selected.filterNot { it in known }.sorted()
    }

    val needle = query.trim()
    val visible = remember(apps, needle) {
        val all = apps.orEmpty()
        if (needle.isEmpty()) {
            all
        } else {
            // 名称与包名都算命中：用户可能记得「微信」，也可能只记得 `com.tencent.mm`。
            all.filter {
                it.label.contains(needle, ignoreCase = true) ||
                    it.pkg.contains(needle, ignoreCase = true)
            }
        }
    }

    SubScreenList(
        title = stringResource(R.string.page_watch_apps),
        onBack = back,
    ) {
        // ① 无障碍三态：本页所有"生效"的前提，所以放最上面；不置灰任何控件。
        item(key = "a11y") { AccessibilityNotice() }

        // ② 计数 + 最近一次提示 + 空态 + "移除已卸载"。
        item(key = "summary") {
            SettingsCard {
                Text(
                    text = stringResource(
                        R.string.watch_apps_count,
                        selected.size,
                        WatchedAppsCodec.MAX_APPS,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PetPalette.TextPrimary,
                )
                val message = status
                if (message != null) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.Danger,
                        modifier = Modifier.padding(top = PetTokens.Spacing.Xs),
                    )
                }
                if (selected.isEmpty()) {
                    Spacer(Modifier.size(PetTokens.Spacing.Xs))
                    HintText(stringResource(R.string.watch_apps_empty))
                }
                if (uninstalled.isNotEmpty()) {
                    TextButton(onClick = {
                        onChange(selected - uninstalled.toSet())
                        status = null
                    }) {
                        Text(
                            text = stringResource(
                                R.string.watch_apps_remove_uninstalled,
                                uninstalled.size,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = PetPalette.TextSecondary,
                        )
                    }
                }
            }
        }

        // ③ 搜索：过滤的是**已加载的清单**，不影响已选集合。
        item(key = "search") {
            SettingsCard {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.watch_apps_search_hint),
                            color = PetPalette.TextSecondary,
                        )
                    },
                )
            }
        }

        // ④ 已卸载的已选项排在应用清单前面：它们现在是"坏记录"，先让人处理掉再挑新的。
        items(uninstalled, key = { "uninstalled:$it" }) { pkg ->
            UninstalledRow(pkg = pkg, onWanted = { wanted -> setWanted(pkg, wanted) })
        }

        // ⑤ 应用清单（已过滤）。`key` 用包名：过滤条件变化时行身份能对上，勾选状态不会串行。
        items(visible, key = { "app:${it.pkg}" }) { app ->
            AppRow(
                app = app,
                checked = app.pkg in selected,
                onWanted = { wanted -> setWanted(app.pkg, wanted) },
            )
        }

        // ⑥ 搜不到：只在"清单已加载"且确实有搜索词时说，别在加载中的一瞬间闪一句。
        if (apps != null && visible.isEmpty() && needle.isNotEmpty()) {
            item(key = "no_match") { HintText(stringResource(R.string.watch_apps_no_match)) }
        }

        // ⑦ 按包名添加：没有启动图标的应用（部分输入法、系统组件）只能走这条路。
        item(key = "add") {
            SettingsCard {
                TextButton(onClick = {
                    addText = ""
                    addInvalid = false
                    addOpen = true
                }) {
                    Text(stringResource(R.string.watch_apps_add_by_pkg))
                }
            }
        }
    }

    if (addOpen) {
        AlertDialog(
            onDismissRequest = { addOpen = false },
            title = { Text(stringResource(R.string.watch_apps_add_by_pkg)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = addText,
                        onValueChange = {
                            addText = it
                            // 一改内容就把上一条"不合法"收掉：那句话针对的是上一次输入。
                            addInvalid = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        isError = addInvalid,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.watch_apps_add_hint),
                                color = PetPalette.TextSecondary,
                            )
                        },
                    )
                    if (addInvalid) {
                        Text(
                            text = stringResource(R.string.watch_apps_add_invalid),
                            style = MaterialTheme.typography.labelSmall,
                            color = PetPalette.Danger,
                            modifier = Modifier.padding(top = PetTokens.Spacing.Xs),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val pkg = addText.trim()
                    if (!WatchedAppsCodec.isLegalPackage(pkg)) {
                        // 不合法就**留在框里**让他改：关掉重开是最烦人的那种交互。
                        addInvalid = true
                        return@TextButton
                    }
                    addInvalid = false
                    if (pkg !in selected) {
                        if (selected.size >= WatchedAppsCodec.MAX_APPS) {
                            addOpen = false
                            announce(
                                context.getString(
                                    R.string.watch_apps_limit_reached,
                                    WatchedAppsCodec.MAX_APPS,
                                ),
                            )
                            return@TextButton
                        }
                        // 系统里查不到也照加：可能是没有启动图标的组件，也可能刚卸载。
                        // 前台感知那边自然一直匹配不到，不能假装"添加失败"。
                        onChange(selected + pkg)
                        // 清单还没扫完（null）时不猜：猜错更糟。
                        val known = apps?.any { it.pkg == pkg }
                        if (known == false) {
                            announce(context.getString(R.string.watch_apps_add_unknown))
                        } else {
                            status = null
                        }
                    }
                    addOpen = false
                }) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { addOpen = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/**
 * 顶部无障碍三态提示 —— 与 `ui/BootSection.kt` 的 `IslandStatusBarRow` 同一套判据
 * （那份是 `private`，不能直接调，所以按它的实现照抄）。
 *
 * 为什么必须三态而不是"开/关"：`instance == null` 有两种成因 —— 真的没开，和"开了但系统还没绑上"。
 * 混成一种就会引导用户去重开一个本来就开着的开关（`AccessibilityStatus` 头注释记了那次探针事故）。
 *
 * 自动重查的两个触发点也照抄：`ON_RESUME`（从系统设置授权完返回时页面不能停在旧状态）
 * 与 `shouldPoll` 时的每秒一次、最多五次（系统绑服务有延迟）。
 */
@Composable
private fun AccessibilityNotice() {
    val context = LocalContext.current
    val component = remember { AccessibilityStatus.component(context.packageName) }
    // tick 只用来强制重算：这三个值都不是 Compose 能观察到的系统状态。
    var tick by remember { mutableStateOf(0) }
    val state = remember(tick, component) {
        val enabled = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull()
        AccessibilityStatus.of(
            bound = IslandA11yService.instance != null,
            enabledServicesCsv = enabled,
            component = component,
        )
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state) {
        if (AccessibilityStatus.shouldPoll(state)) {
            repeat(5) {
                delay(1000)
                tick++
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        HintText(
            stringResource(
                when (state) {
                    AccessibilityStatus.State.BOUND -> R.string.island_a11y_state_bound
                    AccessibilityStatus.State.ENABLED_NOT_BOUND ->
                        R.string.island_a11y_state_enabled_not_bound
                    AccessibilityStatus.State.OFF -> R.string.island_a11y_state_off
                },
            ),
        )
        // 已连上就什么都不用做：不给按钮，也不再说"这一项现在不会生效"。
        if (state != AccessibilityStatus.State.BOUND) {
            HintText(stringResource(R.string.advanced_watch_apps_need_a11y))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { openAccessibilitySettings(context) }) {
                    Text(stringResource(R.string.island_a11y_action_on))
                }
                TextButton(onClick = { tick++ }) {
                    Text(stringResource(R.string.island_a11y_action_retry))
                }
            }
        }
    }
}

/** 应用行：整行可点，Checkbox 与整行用同一个"设为此值"入口。 */
@Composable
private fun AppRow(
    app: InstalledApp,
    checked: Boolean,
    onWanted: (Boolean) -> Unit,
) {
    SettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(PetTokens.Radius.Row))
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = onWanted)
                .padding(vertical = PetTokens.Spacing.Xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // onCheckedChange 不能传 null：Material3 里那等于"受控但不可交互"，
            // 控件仍会吃掉落在自己身上的点击却什么都不做（`SettingSwitch` 头注释的真机结论）。
            Checkbox(checked = checked, onCheckedChange = onWanted)
            val icon = app.icon
            if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = null,
                    modifier = Modifier.size(PetTokens.Size.IconBox),
                )
            } else {
                // 图标取不到时也占住这块宽度，否则同一列的应用名会参差不齐。
                Spacer(Modifier.size(PetTokens.Size.IconBox))
            }
            Spacer(Modifier.width(PetTokens.Spacing.S))
            Column(Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = PetPalette.TextPrimary,
                )
                // 包名是"按包名搜索"能命中什么的唯一线索，同名应用也只能靠它区分。
                if (app.label != app.pkg) {
                    Text(
                        text = app.pkg,
                        style = MaterialTheme.typography.labelSmall,
                        color = PetPalette.TextSecondary,
                    )
                }
            }
        }
    }
}

/** 已卸载的已选项：行里直说原因，勾选状态由"它在不在 `selected` 里"决定（这里永远是选中）。 */
@Composable
private fun UninstalledRow(pkg: String, onWanted: (Boolean) -> Unit) {
    SettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(PetTokens.Radius.Row))
                .toggleable(value = true, role = Role.Checkbox, onValueChange = onWanted)
                .padding(vertical = PetTokens.Spacing.Xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = true, onCheckedChange = onWanted)
            Column(Modifier.weight(1f).padding(start = PetTokens.Spacing.S)) {
                Text(
                    text = pkg,
                    style = MaterialTheme.typography.bodyMedium,
                    color = PetPalette.TextPrimary,
                )
                Text(
                    text = stringResource(R.string.watch_apps_uninstalled),
                    style = MaterialTheme.typography.labelSmall,
                    color = PetPalette.TextSecondary,
                )
            }
        }
    }
}

/**
 * 扫一遍"有启动图标的应用"。
 *
 * 判据用 `ACTION_MAIN` + `CATEGORY_LAUNCHER`（桌面能点开的那批），flags 传 **0**：
 * 不需要 `MATCH_DEFAULT_ONLY`（启动器入口本身就是默认入口），也不要 `MATCH_ALL`（会把
 * 没有桌面入口的内部 Activity 也算进来，那会让列表变成几千条）。
 *
 * 去重按 `packageName`：同一个包可能声明多个 launcher activity（分组/别名），
 * 而选择与存储都以包名为单位。
 */
private fun loadLauncherApps(context: Context): List<InstalledApp> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())

    val seen = HashSet<String>(resolved.size)
    val rows = ArrayList<InstalledApp>(resolved.size)
    for (info in resolved) {
        val activity = info.activityInfo ?: continue
        val pkg = activity.packageName ?: continue
        // 本应用不是"别的应用"：勾上自己只会让桌宠在自己界面里躲起来，没有意义。
        if (pkg == context.packageName) continue
        if (!seen.add(pkg)) continue
        val appInfo = activity.applicationInfo ?: continue
        val label = runCatching { appInfo.loadLabel(pm).toString().trim() }.getOrNull().orEmpty()
        // 图标一律下采样到 [ICON_EDGE_PX]：`loadIcon` 给的是原始位图，几百个应用全按原尺寸
        // 留在内存里是几十 MB，而这里最大只画 36dp。取不到图标不影响这一行可用。
        val icon = runCatching {
            appInfo.loadIcon(pm).toBitmap(ICON_EDGE_PX, ICON_EDGE_PX).asImageBitmap()
        }.getOrNull()
        rows.add(InstalledApp(pkg = pkg, label = label.ifBlank { pkg }, icon = icon))
    }

    // 中英混排下 `Collator` 比 `compareTo` 更像"按名字"（中文按拼音、英文按字母）。
    // 同名时用包名兜底 ⇒ 全序，排序结果稳定（不然每次进页顺序都可能不同）。
    val collator = Collator.getInstance()
    val ordering = object : Comparator<InstalledApp> {
        override fun compare(a: InstalledApp, b: InstalledApp): Int {
            val byLabel = collator.compare(a.label, b.label)
            return if (byLabel != 0) byLabel else a.pkg.compareTo(b.pkg)
        }
    }
    return rows.sortedWith(ordering)
}

/** 跳系统无障碍页。**不要**试图直接写 `Settings.Secure` 绕过：那是特权路径，普通安装没有。 */
private fun openAccessibilitySettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * 列表一行所需的最小数据。
 *
 * 图标在这里就已经是 `ImageBitmap`（不是 `Drawable`）：`Drawable` 要按需绘制，
 * 在 `LazyColumn` 每帧复用行时反复走一遍 drawable 的 draw 路径没有必要，转一次更省。
 */
private data class InstalledApp(
    val pkg: String,
    val label: String,
    val icon: ImageBitmap?,
)

/** 图标边长（像素）。行里最大画 36dp，x3 屏 = 108px，96 足够且不会把内存撑起来。 */
private const val ICON_EDGE_PX = 96
