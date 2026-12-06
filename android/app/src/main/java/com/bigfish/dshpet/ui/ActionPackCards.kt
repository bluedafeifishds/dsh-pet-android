package com.bigfish.dshpet.ui

import android.content.Context
import com.bigfish.dshpet.PetOverlayService
import com.bigfish.dshpet.R
import com.bigfish.dshpet.skin.SkinError
import com.bigfish.dshpet.skin.SkinInstaller
import com.bigfish.dshpet.skin.SkinStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 素材包**逐卷安装**的桥（dsh191 的下载卡要一个 `suspend (File) -> VolumeInstall`；dsh246 起
 * 唯一使用方是「资源 → 动作包补充」页，`PoolPage` 那份调用点已撤回）。
 *
 * 差别只在"等它装完再返回"：下载卡是逐卷循环的，必须拿到"这卷装成了没有"才能决定
 * 要不要继续下一卷。安装逻辑本身与「导入形象包」页同源（`SkinInstaller` 只有一份）。
 *
 * 注意 `NeedConfirm` 当失败处理：自动下载没有"点确认"的人在旁边，
 * 这时把结论原文交给界面显示，比静默跳过安全。
 */
internal suspend fun installPackVolume(context: Context, zip: File): VolumeInstall {
    val result = withContext(Dispatchers.IO) {
        SkinInstaller(context.filesDir, SkinStore.install(context)).install(zip)
    }
    return when (result) {
        is SkinInstaller.Result.Done -> {
            SkinStore.reload()
            // dsh228：素材目录变了 ≠ 换形象。旧写法只在 `activeId == 装进去的 id` 时才发，
            // 于是"装的是内置形象 / 装的是别的形象"这条路径完全不触发 ——
            // 1.09 GB 的一整条动作补包装完，服务里的动作表还是旧的（真机 `clips=12`）。
            // 现在无条件请求重扫；服务侧与 activeId 无关，且重活放后台线程。
            PetOverlayService.command(context, PetOverlayService.RESCAN_ASSETS)
            VolumeInstall(ok = true, label = context.getString(R.string.skin_pack_state_done))
        }

        is SkinInstaller.Result.NeedConfirm -> VolumeInstall(
            ok = false,
            label = "${result.plan.confirm?.code}：${result.plan.confirm?.message}",
        )

        is SkinInstaller.Result.Fail ->
            if (result.issue.error == SkinError.ALREADY_EXISTS) {
                // 分卷包里主卷很可能早就手动导入过：这不是失败，别让下载流程停在第一卷。
                VolumeInstall(ok = true, label = context.getString(R.string.skin_pack_state_already))
            } else {
                VolumeInstall(ok = false, label = "${result.issue.code}：${result.issue.message}")
            }
    }
}
