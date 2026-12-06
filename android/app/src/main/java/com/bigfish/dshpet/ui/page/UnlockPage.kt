package com.bigfish.dshpet.ui.page

// 只用得到这两个公共件；显式导入，别用通配符把依赖藏起来。
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetTokens
import com.bigfish.dshpet.ui.SettingSwitch
import com.bigfish.dshpet.ui.SettingsCard

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R

/**
 * 「解锁（打招呼）」页 —— 0.b 前置把 C7 落成**真页面**（原来只有 ComingSoonBody 的空壳）。
 *
 * ## 为什么它是一个开关，不是一段新文案
 *
 * 用户需求原文是「上滑解锁后打招呼」（原口径「锁屏播放」改过）。也就是说：
 * **说的那句话就是既有的欢迎语**，这里只决定"什么时候说"。
 * 所以本页只做一件事：把 `welcomeOnUnlock` 拨开/关上，并把"会说哪一句"直接显示出来，
 * 免得用户以为这里还能再写一句。
 *
 * ## 与欢迎语开关的联动（**不许装看不见**）
 *
 * `welcomeEnabled = false` 时，本开关无论开关都不会出声（`showPendingWelcome` 先看它）。
 * 这种"拨了没反应"的状态必须当场说清楚，并指路去互动池打开 —— 否则用户会当它是坏的。
 */
@Composable
fun UnlockPage(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    // 卡片不另起标题：页面顶栏已经写着「解锁（打招呼）」，再写一遍就是同一句话出现两次。
    SettingsCard {
        SettingSwitch(R.string.unlock_on_switch, options.welcomeOnUnlock) { on ->
            onChanged(options.copy(welcomeOnUnlock = on))
        }
        HintText(stringResource(R.string.unlock_hint))
        Spacer(Modifier.height(8.dp))
        if (!options.welcomeEnabled) {
            // 拨了也不会响：如实说，并给出下一步，不画假开关。
            Text(
                stringResource(R.string.unlock_need_welcome),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else {
            val text = options.welcomeText.trim()
            Text(
                text = if (text.isEmpty()) {
                    stringResource(R.string.unlock_preview_empty)
                } else {
                    stringResource(R.string.unlock_preview, text)
                },
                style = MaterialTheme.typography.bodySmall,
                color = PetTokens.Color.TextTertiary,
            )
        }
    }
}
