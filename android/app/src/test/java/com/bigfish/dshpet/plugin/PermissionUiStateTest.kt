package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.Permission
import com.bigfish.dshpet.plugin.api.PermissionUiState
import com.bigfish.dshpet.plugin.api.SystemPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 两级权限模型的**界面三态**（用户 2026-11-20 定的）。
 *
 * 这一组测试存在的理由：第三种状态（系统那一级没有）如果被画成可点的开关，
 * 用户点亮它、插件调用仍然失败，而界面不会告诉他为什么 —— 这是"看着能用其实没用"的典型。
 * 把它做成纯函数 + 真值表之后，这条错**结构上写不出来**。
 */
class PermissionUiStateTest {

    @Test
    fun bothLevelsGrantedIsTheOnlyWayToShowAnOnSwitch() {
        assertEquals(PermissionUiState.GRANTED, PermissionUiState.of(hasSystem = true, grantedToPlugin = true))
        assertTrue(PermissionUiState.GRANTED.switchOn)
        assertTrue(PermissionUiState.GRANTED.switchEnabled)
    }

    @Test
    fun systemHasItButThePluginDoesNotIsStillClickable() {
        // 「应用有、只是没授给这个插件」是能正常开的状态，**不该置灰**。
        val state = PermissionUiState.of(hasSystem = true, grantedToPlugin = false)
        assertEquals(PermissionUiState.AVAILABLE, state)
        assertFalse(state.switchOn)
        assertTrue("能正常开的状态不许置灰", state.switchEnabled)
    }

    @Test
    fun aMissingSystemPermissionIsNeverDrawnAsAClickableSwitch() {
        // 系统那一级没有：授给插件也没用，所以开关必须是灰的（点了什么都不会发生）。
        for (granted in listOf(false, true)) {
            val state = PermissionUiState.of(hasSystem = false, grantedToPlugin = granted)
            assertEquals(PermissionUiState.NEEDS_SYSTEM, state)
            assertFalse("系统缺权限时开关不许可点（granted=$granted）", state.switchEnabled)
            assertFalse("系统缺权限时开关不许显示为开（granted=$granted）", state.switchOn)
        }
    }

    @Test
    fun everyPermissionDeclaresWhichSystemPermissionItNeeds() {
        // 两级模型的骨架：每条权限都必须能回答"第一级是什么"。
        // NONE = 宿主自己的内部能力（不需要系统权限）；其余必须写具体的 android.permission。
        // 余额/喂食**不是权限**（是 capability，由启用/停用控制）—— 这条断言钉的是
        // "权限枚举里就是这 6 项"这个规格本身：199 加了五项能力权限，加第 7 项必须回来改这里。
        assertEquals(
            listOf(
                Permission.NETWORK,
                Permission.SPEECH,
                Permission.SOUND,
                Permission.ANIMATION,
                Permission.NOTIFY,
                Permission.FILES,
            ),
            Permission.entries.toList(),
        )
        assertEquals(SystemPermission.INTERNET, Permission.NETWORK.needs)
        assertTrue(
            "联网的第一级必须是 INTERNET（不然两级模型对网络这一项是空的）",
            Permission.NETWORK.needs.manifest == "android.permission.INTERNET",
        )
        // 两项要系统权限：联网要 INTERNET（安装期即授），发通知要 POST_NOTIFICATIONS（13+ 运行时权限）。
        // 其余四项是宿主内部能力，问手机要不到任何东西。
        assertEquals(
            "新增权限时先问：它要不要手机先给应用一个系统权限？",
            listOf(Permission.NETWORK, Permission.NOTIFY),
            Permission.entries.filter { it.needs != SystemPermission.NONE },
        )
        assertEquals(
            "发通知的第一级必须是 POST_NOTIFICATIONS",
            "android.permission.POST_NOTIFICATIONS",
            Permission.NOTIFY.needs.manifest,
        )
        // 不许出现"声明了名字却没有对应系统权限"的条目
        for (permission in Permission.entries) {
            if (permission.needs == SystemPermission.NONE) continue
            assertTrue(
                "${permission.id} 的 needs 少了 manifest 字符串",
                permission.needs.manifest.isNotEmpty(),
            )
        }
    }

    @Test
    fun everyPermissionHasAHumanLabel() {
        // 授权页左列直接用这个 label：要么它有人话，要么界面得自己拼 —— 后者会各处写一份文案。
        for (permission in Permission.entries) {
            assertTrue("${permission.id} 缺 label", permission.label.isNotBlank())
        }
    }
}
