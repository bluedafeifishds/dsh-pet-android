package com.bigfish.dshpet.modules

import com.bigfish.dshpet.AndroidClickOutput
import com.bigfish.dshpet.ClickAudio
import com.bigfish.dshpet.ModuleIds
import com.bigfish.dshpet.PetRuntime

class ClickSoundModule : HostBoundModule() {
    override val id = ModuleIds.CLICK_SOUND
    private var audio: ClickAudio? = null

    override fun onEnable() {
        audio = ClickAudio({ uri, changed -> AndroidClickOutput(host.context, uri, changed) },
            host::now, { PetRuntime.audioError.value = it == ClickAudio.State.ERROR },
            { PetRuntime.audioPlays.incrementAndGet() })
        onOptionsChanged()
    }

    override fun onOptionsChanged() {
        audio?.configure(host.options.clickSoundUri, host.options.clickSoundVolume)
    }

    override fun onEvent(event: PetEvent) {
        when (event) {
            // dsh153（用户 2026-11-18「感觉像加了倍速、只有尾音；长按只有前音，像是把
            // 前音和尾音拆开了」）：**一次手势只播一段**。
            //
            // 内置点击音是两段样本：按下 238ms、松开 108ms。旧实现按下播前段、松开播后段，
            // 而一次点击从按下到松开通常不到 150ms —— 两段必然在时间上打架：
            // 不掐断就是"叠成一声"，掐断前段就变成"只剩尾音、前音像被加速"。
            // 现在按下时把**前段完整播完**（238ms 原速），松开不再补一声；
            // 听感是干净的一声"咔"，单击与长按一致。
            is PetEvent.Pressed -> audio?.press()
            else -> Unit
        }
    }

    override fun onDisable() { audio?.close(); audio = null }

    /**
     * 播一次内置点击音（199：插件音效通道 `click`）。
     *
     * 只在就绪时真的播：`ClickAudio.press()` 自己会吞掉"没就绪"的情况，
     * 直接返回 true 就是谎报（插件会以为它播出去了）。**必须在主线程调用**
     * （`ClickAudio` 的契约），所以调用方 `PluginBridge` 会 `handler.post` 过来。
     */
    fun playClick(): Boolean {
        val current = audio ?: return false
        if (current.state != ClickAudio.State.READY) return false
        current.press()
        return true
    }

    override fun diagnostics() = audio?.diagnostics().orEmpty()
}
