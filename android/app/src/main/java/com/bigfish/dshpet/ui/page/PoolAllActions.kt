package com.bigfish.dshpet.ui.page

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.R
import com.bigfish.dshpet.actions.ActionMenu
import com.bigfish.dshpet.actions.ActionPurpose
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.SettingsCard

/**
 * 「全部动作」/「全部喂食」总览 —— 用户要的 **3 步找到某个动作**（HANDOFF §五 ②，逐字原话）：
 *
 * > 「比如我想要寻找**下五子棋**的动作，那就在应用界面点击**互动池→动作→游戏与玩具→下五子棋**。」
 * > 「同理如果我要寻找**吃token**的动作（这个属于喂食的），那就按照**互动池→喂食→特殊食物→吃token**。」
 *
 * ## 它只"摆出来"，不改任何配置
 *
 * 槽位配置（新建/编辑/勾选/保存）仍然由下面的 [com.bigfish.dshpet.ui.ActionSection] 负责，
 * 本块**只读**：不写 `ActionConfig`、不碰 `pet.json`、不记"上次看了什么"。
 *
 * ## 为什么单独一个文件
 *
 * `PoolPage.kt` 有 390 行且被 dsh191 定型过（四个 chip 那一层谁都不许再动）。
 * 把这块塞进它内部会让"这页现在有多大"失去意义，下次动它也容易误伤 chip 层。
 * ⇒ 这里自成一块，`PoolPage` 里只留**一个调用点**。
 *
 * ## 三条不能碰的红线
 *
 * 1. **一个 `LazyColumn` 都不许有**：本块挂在 `Column(verticalScroll)` 的设置页里，
 *    内层懒加载会拿到无限高约束直接闪退（dsh117/dsh120 两次教训，`ActionSection` 头注释也钉着）。
 * 2. **分组与顺序不许在这里重算**：一律走 `ActionMenu.groupClips(...)`（纯函数、有 JVM 单测）。
 *    否则以后会出现"这里和动作选择器里分类不一致"。
 * 3. **数据源过滤在数据层**：候选来自 `ActionCatalog.select(clips, purpose)`，本块不再自己筛一遍
 *    （喂食动作不许出现在动作列表里 —— 用户 2026-11-07 的死命令）。
 *
 * ## 文案红线
 *
 * `ActionMenu.UNCLASSIFIED`（=「未分类」）是**开发者措辞，不许出现在界面上**；
 * 表外动作（第三方形象包自带的）统一显示成「其他」。
 *
 * @param purpose [ActionPurpose.ACTION] = 动作 Tab；[ActionPurpose.FEEDING] = 喂食 Tab。
 */
@Composable
fun PoolAllActions(purpose: ActionPurpose) {
    val actionPool by PetRuntime.actionPool.collectAsState()
    val feedingPool by PetRuntime.actionFeeding.collectAsState()
    // 218：服务侧已经按 purpose 过滤好；UI 不再二次 select，避免两处过滤结果分叉。
    val visible = if (purpose == ActionPurpose.FEEDING) feedingPool else actionPool
    val grouped = remember(visible) { ActionMenu.groupClips(visible) }
    // 手风琴式：同时只展开一个分类 —— 13 个分类全摊开会把槽位配置挤到看不见的地方。
    var openGroup by remember(purpose) { mutableStateOf<String?>(null) }

    SettingsCard {
        Text(
            text = stringResource(
                if (purpose == ActionPurpose.FEEDING) R.string.pool_all_feeding_title
                else R.string.pool_all_actions_title,
            ),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = PetPalette.TextPrimary,
        )
        if (visible.isEmpty()) {
            // 空的块不能一片空白：这正是项目反复踩的"点了没反应/什么都没有"那一族。
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(
                    if (purpose == ActionPurpose.FEEDING) R.string.pool_all_feeding_empty
                    else R.string.pool_all_actions_empty,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
            return@SettingsCard
        }
        Spacer(Modifier.height(4.dp))
        HintText(text = stringResource(R.string.pool_all_hint, visible.size))
        grouped.forEach { (rawName, items) ->
            // 开发者措辞「未分类」不许露脸；表外动作统一叫「其他」。
            val name = if (rawName == ActionMenu.UNCLASSIFIED) {
                stringResource(R.string.pool_all_other_group)
            } else {
                rawName
            }
            val open = openGroup == rawName
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = name,
                    modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = PetPalette.TextPrimary,
                )
                HintText(text = stringResource(R.string.pool_all_count, items.size))
                TextButton(onClick = { openGroup = if (open) null else rawName }) {
                    Text(
                        stringResource(
                            if (open) R.string.action_collapse else R.string.action_expand,
                        ),
                    )
                }
            }
            if (open) {
                // 只列名字：点动作名不发任何事件（不试播、不写盘、不动台词状态）。
                Column(Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 6.dp)) {
                    items.forEach { clip ->
                        Text(
                            text = clip.name,
                            modifier = Modifier.padding(vertical = 6.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = PetPalette.TextSecondary,
                        )
                    }
                }
            }
        }
    }
}
