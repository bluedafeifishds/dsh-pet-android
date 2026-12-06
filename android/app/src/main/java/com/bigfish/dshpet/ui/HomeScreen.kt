package com.bigfish.dshpet.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.GravityMode
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R
import com.bigfish.dshpet.RuntimeState
import com.bigfish.dshpet.skin.SkinList
import com.bigfish.dshpet.skin.SkinResult
import com.bigfish.dshpet.skin.SkinRow
import com.bigfish.dshpet.skin.SkinStore

/** 大按钮的圆角，和卡片一致。 */
private val ButtonCorner = RoundedCornerShape(16.dp)

/** 卡片内部可点行的小圆角（比卡片收一档，点下去才不像整卡被按下）。 */
private val RowCorner = RoundedCornerShape(12.dp)

/**
 * 「基础」Tab 的**卡片本体**（0.b 重写）。
 *
 * ## 这个文件不决定"首页有哪几张卡"
 * 用户第一眼看到的那一屏、哪几块、什么顺序，全部归 `ui/tab/BasicTab.kt`（Tab 根容器）：
 * 它读 `AppDeps`、按需求顺序摆卡片、把回调接进去。这里只提供一块块**卡片实现**。
 * 如果两个文件都能决定"首页有几张卡"，那就是同一个状态两个切面，必然漂移 ——
 * 以后加卡只改 `BasicTab.kt`，别在这里顺手加。
 *
 * ## 这一版的自上而下（顺序写在 `BasicTab.kt`）
 * 状态与启停 → 切换形象（内置 / 第三方两档）→ 外观与状态 → 快捷操作 → 互动偏好 → 物理与互动。
 *
 * ## 已经从这一页搬走的东西（别再搬回来）
 * - **「高级配置中心」整张卡**（11 个页面入口）：0.a 起每个入口归自己的 Tab。同理互动池 /
 *   插件 / 高级各有各的 Tab。首页再列一遍等于两套入口，用户会点进两个不同的地方。
 *   ⚠️ 其中原来那个「资源管理」页（给做素材的人换帧用）**已于 2026-11-21 删除**：
 *   0.b 之后它全应用零入口，按 dsh150 红线（界面不出现开发者内容）用户拍板删掉，
 *   删前备份在 `D:\DSH-Test\Legacy_Archived\代码归档\Page.RESOURCE-删除备份-2026-11-21\`（含 7 步恢复流程）。
 * - **「恢复默认」按钮**：按需求归「高级 → 关于与应用重置」，而且要做二级确认。
 * - **底部版本号**：归「高级 → 关于」。
 *
 * ## 图标
 * 页面入口的图标一律从 `Page.icon` 取（0.a 起的全应用单一来源，`TabRoutingTest` 钉着）。
 * 本文件里只剩播放 / 暂停 / 停止三个**动作**图标（`Icons.Default.*`）——
 * 它们不对应任何 `Page`，是按钮自己的语义，所以没有进 `Page` 的必要。
 */
@Composable
internal fun PetStatusHeader(
    runtime: RuntimeState,
    overlayAllowed: Boolean,
    onStartPause: () -> Unit,
    onStop: () -> Unit,
    onGrantOverlay: () -> Unit,
) {
    val status = when {
        !runtime.running -> stringResource(R.string.status_stopped) to PetPalette.TextSecondary
        runtime.paused -> stringResource(R.string.status_paused) to Color(0xFFFFC46B)
        else -> stringResource(R.string.status_running) to PetPalette.Accent
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.pet_icon),
                contentDescription = null,
                modifier = Modifier.size(64.dp).clip(CircleShape),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = PetPalette.TextPrimary,
                )
                StatusPill(status.first, status.second)
            }
        }

        runtime.error?.let {
            Text(it, color = PetPalette.Danger, style = MaterialTheme.typography.bodySmall)
        }

        // 没有悬浮权限时先把这一张摆出来：不给权限，下面的「启动」按钮点了也没用。
        if (!overlayAllowed) {
            SettingsCard {
                Text(
                    text = stringResource(R.string.permission_required),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PetPalette.TextPrimary,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onGrantOverlay,
                    modifier = Modifier.fillMaxWidth(),
                    shape = ButtonCorner,
                ) { Text(stringResource(R.string.grant_overlay)) }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onStartPause,
                enabled = overlayAllowed,
                modifier = Modifier.weight(1f).height(52.dp),
                shape = ButtonCorner,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PetPalette.Accent,
                    contentColor = PetPalette.OnAccent,
                ),
            ) {
                Icon(
                    if (runtime.running && !runtime.paused) Icons.Default.Pause
                    else Icons.Default.PlayArrow,
                    contentDescription = null,
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(when {
                    !runtime.running -> R.string.start
                    runtime.paused -> R.string.resume
                    else -> R.string.pause
                }))
            }
            OutlinedButton(
                onClick = onStop,
                enabled = runtime.running,
                modifier = Modifier.weight(1f).height(52.dp),
                shape = ButtonCorner,
            ) {
                Icon(Icons.Default.Stop, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.stop))
            }
        }
    }
}

/**
 * 【切换形象】卡：点「切换」展开，露出**内置形象**与**第三方形象**两档。
 *
 * 数据与规则全部来自 [SkinStore] / [SkinList]（列表顺序、当前使用、能不能点都不在这里算）：
 * - 内置形象永远第一档，且永远可用 —— 第三方包坏成什么样都有退路；
 * - 第三方形象一个都没装时，不给一片空白，而是给一条**可点的指引**
 *   （用户 2026-11-18 反复强调的那族问题：「点了没反应 / 什么都没有」）；
 * - 指引与「管理第三方形象」都落到资源 Tab 的「已导入的第三方形象」页（`Page.IMPORTED_SKINS`），
 *   导入 / 删除 / 停用 / 音色绑定都在那几页，这里只负责"换一个"。
 *
 * ## dsh246：两条指路行**落点不同**，别再合并成一个回调
 * - 空态「去导入第三方形象」→ [onImportThirdParty]（`Page.SKIN_IMPORT`）：文案承诺"去导入"，
 *   就必须一步到导入页；以前它和「管理」共用一个回调、落到已导入页，用户还得再点一次
 *   ⇒ **文案与行为不符**，是用户「还是原来那个界面」抱怨的一部分。
 * - 非空「管理第三方形象」→ [onManageThirdParty]（`Page.IMPORTED_SKINS`）。
 */
@Composable
internal fun SkinSwitchCard(
    onImportThirdParty: () -> Unit,
    onManageThirdParty: () -> Unit,
) {
    val context = LocalContext.current
    // 幂等：进程内只会真正读一次盘（与三个形象页同一个登记簿实例，写后两边同时刷新）。
    remember { SkinStore.install(context) }
    val state by SkinStore.state.collectAsState()

    val rows = SkinList.rows(
        state = state,
        builtinTitle = stringResource(R.string.avatar_builtin_name),
        builtinHint = stringResource(R.string.avatar_builtin_hint),
    )
    val builtin = rows.first()
    val thirdParty = rows.drop(1)
    val current = rows.firstOrNull { it.active } ?: builtin

    var expanded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val failedText = stringResource(R.string.basic_skin_switch_failed)

    // 换上另一个形象。写操作只有 [SkinStore.activate] 一个入口（登记簿会顺手把停用的启用起来），
    // 失败不抛异常，只把提示留在卡底。
    val pick: (SkinRow) -> Unit = { row ->
        if (!row.active) {
            failed = SkinStore.activate(row.id) is SkinResult.Fail
        }
    }

    SettingsCard(
        title = stringResource(R.string.basic_skin_title),
        hint = stringResource(R.string.basic_skin_hint),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RowCorner)
                .clickable { expanded = !expanded }
                .padding(vertical = 6.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.avatar_current),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
                Text(
                    text = current.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = PetPalette.TextPrimary,
                )
            }
            Text(
                text = stringResource(
                    if (expanded) R.string.basic_skin_collapse else R.string.basic_skin_expand,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = PetPalette.Accent,
            )
        }

        if (expanded) {
            SkinGroupTitle(stringResource(R.string.basic_skin_builtin_group))
            SkinChoiceRow(builtin) { pick(builtin) }

            SkinGroupTitle(stringResource(R.string.basic_skin_third_party_group))
            if (thirdParty.isEmpty()) {
                Text(
                    text = stringResource(R.string.basic_skin_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PetPalette.TextPrimary,
                    modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                )
                EntryRow(
                    icon = Page.SKIN_IMPORT.icon,
                    title = stringResource(R.string.basic_skin_import_title),
                    hint = stringResource(R.string.basic_skin_import_hint),
                ) { onImportThirdParty() }
            } else {
                thirdParty.forEach { row ->
                    SkinChoiceRow(row) { pick(row) }
                }
                Spacer(Modifier.height(4.dp))
                EntryRow(
                    icon = Page.IMPORTED_SKINS.icon,
                    title = stringResource(R.string.basic_skin_manage_title),
                    hint = stringResource(R.string.basic_skin_manage_hint),
                ) { onManageThirdParty() }
            }
        }

        // 失败提示放在展开块**外面**：收起之后用户还得看得见"这次没换成"，
        // 不然点了一下、卡面缩回去、什么也没发生，就是他说的那族"点了没反应"。
        if (failed) {
            Text(
                text = failedText,
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.Danger,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** 形象档位的小标题（内置形象 / 第三方形象）。 */
@Composable
private fun SkinGroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = PetPalette.Secondary,
        modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
    )
}

/**
 * 一行形象：名字 + 副标题 + 右侧状态，整行可点即「换上它」。
 *
 * 状态只用文字表达（使用中 / 设为使用 / 已停用），不叠图标：一是列表行要清，
 * 二是"能不能点"由 [SkinRow.active] 决定，图形再加一层会有歧义。
 */
@Composable
private fun SkinChoiceRow(row: SkinRow, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RowCorner)
            .clickable(enabled = !row.active, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = row.title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (row.active) PetPalette.Accent else PetPalette.TextPrimary,
            )
            Text(
                text = row.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
        Text(
            text = stringResource(
                when {
                    row.active -> R.string.avatar_in_use
                    // 停用的形象这里不显示「设为使用」：点它就会连启用一起生效（登记簿不变量 2），
                    // 但按钮上写「设为使用」会让人以为它现在是可用的，所以照实说「已停用」。
                    !row.enabled -> R.string.avatar_enabled_off
                    else -> R.string.avatar_use
                },
            ),
            style = MaterialTheme.typography.labelMedium,
            color = if (row.active) PetPalette.Accent else PetPalette.TextSecondary,
        )
    }
}

/**
 * 【外观与状态】：桌宠在桌面上的大小。
 *
 * 需求原话「外观与状态调整在这个下面，包含在底下」—— 它跟着切换形象走，
 * 顺序由 `ui/tab/BasicTab.kt` 决定（这里不自己插位置）。
 */
@Composable
internal fun AppearanceCard(options: PetOptions, onOptions: (PetOptions) -> Unit) {
    SettingsCard(
        title = stringResource(R.string.card_appearance),
        hint = stringResource(R.string.card_appearance_hint),
    ) {
        AppearanceSection(options, onOptions)
    }
}

/**
 * 【快捷操作】：用户点名的两条，立刻做一件事。
 *
 * `dsh275`：**同一能力只允许一个入口**——这里和长按菜单里的「生成子代理」必须完全一致，
 * 所以按钮点下去是**弹形象列表**（服务端 `PICK` 直接开到 `MenuLevel.SKIN`），
 * 不再是"按母宠形象悄悄生一只"。
 *
 * 文案随状态变（与菜单同一套口径）：「生成子代理」/「再来一只」。
 * ⚠️ `hasCompanion` 分支里是**硬编码中文**：`strings.xml` 是冻结文件，
 * 本项目规矩是**只改值不加键**，所以没为「再来一只」新开 string key（和菜单 7 项同一取舍）。
 */
@Composable
internal fun ShortcutsCard(
    enabled: Boolean,
    hasCompanion: Boolean,
    onFeed: () -> Unit,
    onSpawn: () -> Unit,
) {
    SettingsCard(
        title = stringResource(R.string.card_shortcuts),
        hint = stringResource(R.string.card_shortcuts_hint),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(
                onClick = onFeed,
                enabled = enabled,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = ButtonCorner,
            ) { Text(stringResource(R.string.feed_now)) }
            FilledTonalButton(
                onClick = onSpawn,
                enabled = enabled,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = ButtonCorner,
            ) {
                Text(if (hasCompanion) "再来一只" else stringResource(R.string.spawn_companion))
            }
        }
    }
}

/**
 * 【互动偏好】：只放**轻量**开关（游走 / 气泡 / 音效 / 小鲸鱼）。
 *
 * 碰撞、喂食、闲置生气这三个带参数的重度互动不在这张卡里（见 [PhysicsInteractionCard]）——
 * 用户 2026-10-25 明确说过它们原本塞在别处"用户根本找不到"，别混回去。
 */
@Composable
internal fun InteractionPreferencesCard(
    options: PetOptions,
    companionCount: Int,
    onOptions: (PetOptions) -> Unit,
) {
    SettingsCard(
        title = stringResource(R.string.card_interaction),
        hint = stringResource(R.string.card_interaction_hint),
    ) {
        SettingSwitch(R.string.wander, options.wander) { onOptions(options.copy(wander = it)) }
        SettingSwitch(R.string.head_pat_title, options.headPatEnabled) {
            onOptions(options.copy(headPatEnabled = it))
        }
        HintText(stringResource(R.string.head_pat_hint))
        SettingSwitch(R.string.speech, options.speech) { onOptions(options.copy(speech = it)) }
        SettingSwitch(R.string.click_sound, options.clickSound) {
            onOptions(options.copy(clickSound = it))
        }
        SettingSwitch(R.string.companions, options.companions) {
            onOptions(options.copy(companions = it))
        }
        Text(
            text = stringResource(R.string.companion_count_hint, companionCount),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/**
 * 【物理与互动】：桌宠碰撞 / 喂食 / 闲置生气 / 全局重力四个开关，
 * 最后一行的「详细参数」跳到高级 Tab 的同一页（[Page.PHYSICS]，图标也从它取）。
 *
 * 跨 Tab 跳转由导航层处理（`TabContainer.openPage`），这里只把 `open` 回调叫出来。
 */
@Composable
internal fun PhysicsInteractionCard(
    options: PetOptions,
    onOptions: (PetOptions) -> Unit,
    onOpen: (Page) -> Unit,
) {
    SettingsCard(
        title = stringResource(R.string.card_physics),
        hint = stringResource(R.string.card_physics_hint),
    ) {
        SettingSwitch(R.string.collision, options.collision) {
            onOptions(options.copy(collision = it))
        }
        SettingSwitch(R.string.feeding, options.feeding) {
            onOptions(options.copy(feeding = it))
        }
        SettingSwitch(R.string.idle_anger, options.idleAnger) {
            onOptions(options.copy(idleAnger = it))
        }
        // FR-03 全局重力三选一（2026-12-02）。
        // 原来这里是一个 `SettingSwitch(gravityEnabled)` —— 双重假开关：引擎侧从没读过它（病根），
        // 键也不在 `WATCHED_KEYS` 里（而那个集合今天整体恒放行，见 PetPreferences 的注释 ——
        // 别再把它当生效机制）。三个互斥状态本来就**表达不成一个开关**，所以改成
        // 「折叠一行（右侧显示当前值）→ 展开三项 Radio」，默认折叠。
        var gravityExpanded by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = PetTokens.Size.SwitchRowMinHeight)
                .clip(RoundedCornerShape(PetTokens.Radius.Row))
                .clickable { gravityExpanded = !gravityExpanded }
                .padding(horizontal = PetTokens.Spacing.RowH),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.gravity_title), Modifier.weight(1f))
            Text(
                text = stringResource(gravityLabelOf(options.gravityMode)),
                style = MaterialTheme.typography.bodyMedium,
                color = PetPalette.TextSecondary,
            )
            Icon(
                imageVector = if (gravityExpanded) Icons.Default.KeyboardArrowUp
                else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = PetPalette.TextSecondary,
                modifier = Modifier.size(PetTokens.Size.Icon),
            )
        }
        if (gravityExpanded) {
            for (mode in GravityMode.entries) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOptions(options.copy(gravityMode = mode)) }
                        .padding(vertical = PetTokens.Spacing.Xs),
                ) {
                    // onClick = null：整行可点，RadioButton 自己不再抢一次点击（同 WeatherPage）。
                    RadioButton(selected = options.gravityMode == mode, onClick = null)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(gravityLabelOf(mode)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = PetPalette.TextPrimary,
                        )
                        Text(
                            text = stringResource(gravityDescOf(mode)),
                            style = MaterialTheme.typography.bodySmall,
                            color = PetPalette.TextSecondary,
                        )
                    }
                }
            }
        }
        // 这句话**只对 OFF 有意义**（解释"关了之后它为什么停在半空、不会自己走"）。
        // 常驻渲染会让默认状态（TILT + 折叠）的用户读到一句"它现在就停在半空"的错觉
        // —— 文案与当前状态不符（dsh150 同族）。**别改成无条件显示。**
        if (options.gravityMode == GravityMode.OFF) {
            Text(
                text = stringResource(R.string.gravity_hint),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        EntryRow(
            icon = Page.PHYSICS.icon,
            title = stringResource(R.string.physics_details),
            hint = stringResource(R.string.physics_details_hint),
        ) { onOpen(Page.PHYSICS) }
    }
}

/**
 * 重力三选一的选项名 / 一句解释（资源 id）。
 *
 * 文案红线（dsh150）：**不出现传感器名、`tilt`、`gravityMode` 这类内部词**，
 * 只说用户看得见的行为（"手机怎么倾斜它就往哪边滑"）。
 */
private fun gravityLabelOf(mode: GravityMode): Int = when (mode) {
    GravityMode.TILT -> R.string.gravity_mode_tilt
    GravityMode.DOWN -> R.string.gravity_mode_down
    GravityMode.OFF -> R.string.gravity_mode_off
}

private fun gravityDescOf(mode: GravityMode): Int = when (mode) {
    GravityMode.TILT -> R.string.gravity_mode_tilt_desc
    GravityMode.DOWN -> R.string.gravity_mode_down_desc
    GravityMode.OFF -> R.string.gravity_mode_off_desc
}
