package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「锁屏防扰民」的接线契约（dsh113）。
 *
 * 用户原话：「手机锁屏状态下（屏幕黑了），我们的桌宠居然还在后台继续播放碎碎念语音，
 * 半夜吓死个人！」并给了四条死要求：锁屏立刻冻结（不等 10 秒）、必须切断音频、
 * 解锁自动恢复、亮屏正常使用不许冻。
 *
 * 为什么静态扫描：这条链跨了 BroadcastReceiver → 服务 → VoicePlayer → SpeechModule
 * 四个地方，任何一处漏接在 JVM 单测里都看不见，但真机上就是"半夜有人说话"。
 * 判据只看**接线在不在**，行为由 [IdleSuspenderTest] 与 [VoicePlayerTest] 负责。
 */
class ScreenLockFreezeWiringTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录=${File(".").absolutePath}）")
        return file.readText()
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun screenOffIsRegisteredAndFreezesImmediately() {
        val text = code(source("PetOverlayService.kt"))
        assertTrue("必须注册 SCREEN_OFF 广播", text.contains("addAction(Intent.ACTION_SCREEN_OFF)"))
        assertTrue("必须注册 USER_PRESENT（解锁）", text.contains("addAction(Intent.ACTION_USER_PRESENT)"))
        assertTrue("收到 SCREEN_OFF 立刻冻结（不等计时）", text.contains("freezeForLock(\"screenOff\")"))
        assertTrue("窗口不可见也要冻结（广播被吞的兜底）", text.contains("freezeForLock(\"invisible\")"))
        assertTrue("冻结必须调 suspendForLock", text.contains("idleSuspender.suspendForLock(reason)"))
        assertTrue("解锁必须解除挂起", text.contains("idleSuspender.resumeOnUnlock("))
    }

    @Test
    fun freezingSilencesEveryAudioSource() {
        val text = code(source("PetOverlayService.kt"))
        // 三层都要断：当前流 / 待说定时 / 气泡台词
        assertTrue("必须停当前语音流", text.contains("voicePlayer?.silence()"))
        assertTrue("必须清碎碎念的待说定时", text.contains("SpeechModule)?.hush()"))
        assertTrue("必须清气泡里的台词", text.contains("clearPhrase(handle)"))
        assertTrue("三层要在一个函数里统一断（避免漏一处）", text.contains("private fun hushAudio()"))
    }

    @Test
    fun theSpeechModuleCanDropItsPendingTimers() {
        val text = code(source("modules/SpeechModule.kt"))
        assertTrue("SpeechModule 必须有 hush()", text.contains("fun hush()"))
        // hush 的三个动作：清台词、清 nextAt、清 lastMode（漏掉 nextAt 就会灭屏后一两秒又开口）
        val body = text.substringAfter("fun hush()")
        assertTrue("清气泡/台词", body.contains("host.clearPhrase"))
        assertTrue("清下一句定时", body.contains("nextAt.clear()"))
        assertTrue("清状态记忆", body.contains("lastMode.clear()"))
    }

    @Test
    fun theDumpReplacesStaleStepResidueWithTheSuspendMarker() {
        val text = code(source("PetOverlayService.kt"))
        assertTrue("挂起时 dump 打 idle=suspended:<原因>",
            text.contains("idle=\${idleSuspender.label()}"))
        assertTrue("挂起时不许再打 physicsClock 的 steps 残值",
            text.contains("clock=frozen"))
    }

    @Test
    fun aLitButLockedScreenFreezesInsteadOfResuming() {
        val text = code(source("PetOverlayService.kt"))
        // 本轮真机 Bug：SCREEN_ON 无条件 forceResumeAll，把"锁屏界面"当成了解锁。
        assertTrue("必须能查锁屏态", text.contains("private fun keyguardLocked()"))
        assertTrue("SCREEN_ON 必须先判锁屏再决定是否恢复",
            text.contains("if (keyguardLocked())") && text.contains("freezeForLock(\"keyguard\")"))
        // 兜底自愈也不许在锁屏时把人叫醒
        assertTrue("帧循环自愈必须排除锁屏",
            text.contains("!keyguardLocked()"))
        // 真可见时必须解除挂起，否则"画面回来了但宠物是死的"
        assertTrue("可见路径要 resumeOnUnlock",
            text.contains("idleSuspender.resumeOnUnlock(idleNowMs())"))
    }
}