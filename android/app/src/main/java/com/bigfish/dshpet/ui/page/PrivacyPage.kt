package com.bigfish.dshpet.ui.page

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.BuildConfig
import com.bigfish.dshpet.R
import com.bigfish.dshpet.ui.HintText
import com.bigfish.dshpet.ui.PetPalette
import com.bigfish.dshpet.ui.SettingsCard

/**
 * 「隐私说明」页（dsh266）。
 *
 * 内容口径来自 `docs/05_方案与对账/RELEASE_发布前准备_2026-12-05.md` §四/§五：
 * 应用身份、全部权限逐条「用途 + 不给会怎样」、无障碍声明、数据只在本机、
 * 离开设备的三个目的地。
 *
 * 文案红线：不出现开发者措辞；不承诺"不会上传"（只写"本应用自身不上传"，
 * 插件的行为由插件自己说明、由用户逐项授权）。
 */
@Composable
fun PrivacyPage() {
    SettingsCard(title = stringResource(R.string.privacy_app_title)) {
        Text(
            text = stringResource(
                R.string.privacy_app_body,
                stringResource(R.string.app_name),
                BuildConfig.VERSION_NAME,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = PetPalette.TextPrimary,
        )
    }

    SettingsCard(title = stringResource(R.string.privacy_permissions_title)) {
        HintText(stringResource(R.string.privacy_perm_internet))
        HintText(stringResource(R.string.privacy_perm_location))
        HintText(stringResource(R.string.privacy_perm_overlay))
        HintText(stringResource(R.string.privacy_perm_fgs))
        HintText(stringResource(R.string.privacy_perm_notify))
        HintText(stringResource(R.string.privacy_perm_boot))
        HintText(stringResource(R.string.privacy_perm_a11y))
    }

    SettingsCard(title = stringResource(R.string.privacy_a11y_title)) {
        Text(
            text = stringResource(R.string.privacy_a11y_body),
            style = MaterialTheme.typography.bodyMedium,
            color = PetPalette.TextPrimary,
        )
    }

    SettingsCard(title = stringResource(R.string.privacy_data_title)) {
        Text(
            text = stringResource(R.string.privacy_data_body),
            style = MaterialTheme.typography.bodyMedium,
            color = PetPalette.TextPrimary,
        )
    }

    SettingsCard(title = stringResource(R.string.privacy_out_title)) {
        HintText(stringResource(R.string.privacy_out_meteo))
        HintText(stringResource(R.string.privacy_out_github))
        HintText(stringResource(R.string.privacy_out_plugin))
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.privacy_no_upload),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
    }
}
