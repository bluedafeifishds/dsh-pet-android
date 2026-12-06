package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 224 3a 接线守卫：摸头开关/识别/回位/不吞单击，黄金回旋专用通道。 */
class HeadPatSpinWiringTest {

    private val module: File = listOf(File("src"), File("app/src"), File("android/app/src"))
        .map { it.absoluteFile }
        .firstOrNull { it.isDirectory }
        ?: error("找不到源码根目录")

    private fun source(relative: String): String {
        val f = File(module, relative)
        assertTrue("源文件不存在：${f.path}", f.isFile)
        return f.readText(Charsets.UTF_8)
    }

    @Test
    fun headPatHasOneSwitchAndNoNewRoute() {
        val prefs = source("main/java/com/bigfish/dshpet/PetPreferences.kt")
        assertTrue(prefs.contains("headPatEnabled"))
        assertTrue(prefs.contains("KEY_HEAD_PAT_ENABLED"))
        val home = source("main/java/com/bigfish/dshpet/ui/HomeScreen.kt")
        assertTrue("摸头开关放在基础→互动偏好", home.contains("R.string.head_pat_title"))
        assertTrue(home.contains("options.headPatEnabled"))
    }

    @Test
    fun headPatConsumesTheGestureWithoutReleaseOrClick() {
        val view = source("main/java/com/bigfish/dshpet/PetView.kt")
        assertTrue(view.contains("HeadPatDetector"))
        assertTrue(view.contains("headPatEnabled"))
        assertTrue("起手只看 hitsSprite 的不透明像素，不再碰 head_box",
            view.contains("headPatArmed = headPatEnabled"))
        assertTrue("头框判断必须删除", !view.contains("headContains"))
        assertTrue(view.contains("engine.cancelDrag()"))
        assertTrue(view.contains("headPatDone"))
        assertTrue("摸头 UP 必须跳过 performClick", view.contains("if (headPatDone)"))
        assertTrue("摸头不得回调 onReleased/performClick 的普通路径", view.contains("onHeadPat(petId)"))
        assertTrue("普通单击路径必须保留：未移动才 performClick",
            view.contains("if (!moved) engine.placeAt(originX, originY)"))
        assertTrue(view.contains("performClick()"))
    }

    @Test
    fun headPatServicePlaysAnActionNotAClick() {
        val service = source("main/java/com/bigfish/dshpet/PetOverlayService.kt")
        assertTrue(service.contains("override fun onHeadPat(petId: Int)"))
        assertTrue(service.contains("view.headPatEnabled = settings.headPatEnabled"))
        assertTrue("摸头复用 click 组", service.contains("it.group.equals(\"click\", ignoreCase = true)"))
        assertTrue("将来素材有 head_pat 组再切", service.contains("head_pat"))
        val zh = source("main/res/values/strings_feel.xml")
        assertTrue(zh.contains("在它身上快速左右来回晃几下，它会有反应。"))
    }

    @Test
    fun goldenSpinUsesItsOwnAnimationAndEndsAtZero() {
        val view = source("main/java/com/bigfish/dshpet/PetView.kt")
        assertTrue(view.contains("fun goldenSpin()"))
        assertTrue(view.contains("duration = 700L"))
        assertTrue(view.contains("-360.0"))
        assertTrue(view.contains("PathInterpolator(0.215f, 0.61f, 0.355f, 1f)"))
        assertTrue(view.contains("spinDegrees = 0.0"))
        assertTrue(view.contains("rotationDegrees + spinDegrees"))
        val menu = source("main/java/com/bigfish/dshpet/MenuItem.kt")
        assertTrue(menu.contains("\"黄金回旋\""))
        assertTrue(menu.contains("MenuCommand.GOLDEN_SPIN"))
        val service = source("main/java/com/bigfish/dshpet/PetOverlayService.kt")
        assertTrue(service.contains("MenuCommand.GOLDEN_SPIN"))
        assertTrue(service.contains("goldenSpin()"))
    }
}
