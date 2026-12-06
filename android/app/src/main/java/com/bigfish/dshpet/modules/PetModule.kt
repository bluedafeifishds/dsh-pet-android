package com.bigfish.dshpet.modules

import android.content.Context
import com.bigfish.dshpet.EndReason
import com.bigfish.dshpet.PetHandle
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.RiceSnapshot
import com.bigfish.dshpet.SourceBox
import com.bigfish.dshpet.WorldBox
import com.bigfish.dshpet.pool.PhraseState

/**
 * Everything a module may reach. Kept deliberately small: a module decides, the
 * service owns Android state (windows, decoders, the clock).
 */
interface ModuleHost {
    /** Pure snapshot of the current preferences; module gating reads it. */
    val options: PetOptions

    /** The built-in lines shipped in the asset manifest. */
    val builtinPhrases: List<String>

    /** Snapshot of every live pet. */
    val pets: List<PetHandle>

    /** The character's body box in source pixels; the collision anchor. */
    val bodyBox: SourceBox

    /** For modules that talk to framework services (audio). */
    val context: Context

    fun now(): Long

    /**
     * 宠物此刻**能不能自己开口**（198，用户原话：「需要在隐藏期间默认关闭语音语气包
     * （不然隐藏了还能说话就有点奇怪。）」）。
     *
     * 默认 `true`：模块的默认语义就是"可以说话"，只有**明确知道它现在不该出声**的宿主
     * 才覆盖它。**必须带默认实现** —— 测试替身（`FakeHost`）与其它宿主实现不该为了
     * 一条闸门全部改一遍，而且"默认允许"保证了不接这个闸门的宿主行为不变。
     *
     * 谁用：`SpeechModule.speakState()` 在取台词之前问一次 —— 自动碎碎念、状态台词、
     * `sayNow`、`onEvent`（点击/生气/吃食/菜单）四条入口全都汇进它，所以只问一处。
     *
     * 谁**不**用：`SpeechModule.sayKey()`。那是用户在音色/台词页主动点「播放」，
     * 他就是要现在听 —— 宠物藏起来不该连带禁掉试听。
     *
     * 真源：`PetOverlayService.petSpeechAllowed() = !inAppHidden`（196 的隐藏意图）。
     * 不许在这里另存一份状态（UB-40 的根因＝同一事实两套表达）。
     */
    fun petSpeechAllowed(): Boolean = true

    /**
     * 一条台词因为 [petSpeechAllowed] 为假而被丢掉（198）。
     *
     * 默认空实现：模块层不依赖 Android（JVM 单测直接跑），所以**日志/打点归宿主**。
     * 服务把它实现成一条 `Log.i` + 一个 dump 计数，这样"隐藏期间有没有真的拦到台词"
     * 在真机上不靠耳朵判断。
     */
    fun noteSpeechMuted() {}

    /** How much bigger this pet is drawn than the mother (1.0 for the mother). */
    fun scaleRatio(pet: PetHandle): Double

    /**
     * [pet] 在**世界坐标**里的身体矩形（见 [WorldBox]）。
     *
     * 这是「宠物 → 世界」唯一的换算点，服务与测试替身共用这份默认实现：
     * 模块做的碰撞/距离判定因此对本体和分身同样成立——分身在世界里
     * 按自己的比例缩小，不再各算各的坐标。
     */
    fun worldBody(pet: PetHandle): WorldBox {
        val ratio = scaleRatio(pet)
        val body = bodyBox
        return WorldBox(
            pet.engine.x * ratio,
            pet.engine.y * ratio,
            body.width * ratio,
            body.height * ratio)
    }

    /** The user pool when it is non-empty, otherwise the built-in lines. */
    fun effectivePhrases(): List<String>

    /**
     * 某个台词状态的候选台词（P2.4 互动池）。
     *
     * 实现方负责：读 `PoolRepository` → 看该状态的开关 → 空池回退内置默认。
     * 默认实现退回旧的「一个全局池」，这样既有的测试替身不必改动。
     */
    /**
     * 这只宠物的某状态台词（`dsh276` 3-2A：**按它自己的形象**取）。
     *
     * 旧签名没有 `pet`，多形象同屏后所有宠物都会读母宠那份配置；这里把"是哪只"传下去，
     * 由宿主决定查哪份池。默认实现保持老行为（单形象时不改变任何结果）。
     */
    fun phrasesFor(state: PhraseState, pet: PetHandle): List<String> = effectivePhrases()

    /**
     * 模块之间的事件广播（FeedingModule 开始进食时通知 SpeechModule 说吃食台词）。
     * 默认丢弃：没有事件系统的宿主不需要关心。
     */
    fun emitEvent(event: PetEvent) {}

    /**
     * 说一句话。
     *
     * @param withVoice dsh241：false = **只出气泡、不出声**（天气语音开关关掉时走这条路）。
     *   默认 true，其它调用方一行不用改。
     */
    fun showPhrase(
        pet: PetHandle,
        text: String,
        durationMs: Long,
        withBubble: Boolean = true,
        withVoice: Boolean = true,
    )

    fun clearPhrase(pet: PetHandle)

    /** The desktop's Q 弹 feedback, used by collision hits. */
    fun squash(pet: PetHandle)

    fun companionCount(): Int

    /** 生成一只分身；[skinId] = 这只用的形象（`null` = 内置）。 */
    fun spawnCompanion(skinId: String? = null): Boolean

    /** Exits [pet] when it is a companion, otherwise the newest companion. */
    fun exitCompanion(pet: PetHandle): Boolean

    /** 取一条本地化文案：模块不去碰 Android 资源，单元测试才能没有设备跑。 */
    fun phrase(resId: Int): String

    // ---- 喂食（需求 5）----------------------------------------------------
    // 模块负责「该怎么吃」的决定，服务负责窗口、物理和传感器。模块拿不到
    // 任何 Android 对象，只能读快照 + 下这几条命令。

    fun riceCount(): Int

    /** 在桌宠附近放一碗白饭，让它自己掉下去。 */
    fun spawnRice(): Boolean

    /**
     * 同上，但生成在 [near] 身边（长按哪只就在哪只旁边喂）。
     * 默认实现退回「生成在本体附近」，没有多宠物的宿主不必关心。
     */
    fun spawnRice(near: PetHandle?): Boolean = spawnRice()

    /** 收走桌上所有白饭，返回收走的碗数。 */
    fun clearRices(): Int

    /** 只读快照：走向哪一碗、还要不要继续吃。 */
    fun rices(): List<RiceSnapshot>

    /** 把 [id] 那碗的剩余量更新为 [remaining]（0..1），视图据此画米堆。 */
    fun biteRice(id: Int, remaining: Double)

    /** 吃干净后把碗收走。 */
    fun removeRice(id: Int): Boolean
}

/** A long-press menu entry contributed by a module. */
data class ModuleMenu(val labelRes: Int, val action: () -> Unit)

sealed class PetEvent {
    abstract val pet: PetHandle

    data class Pressed(override val pet: PetHandle) : PetEvent()

    data class Clicked(override val pet: PetHandle) : PetEvent()

    data class Spawned(override val pet: PetHandle) : PetEvent()

    data class Exited(override val pet: PetHandle) : PetEvent()

    /** 生气叠加态开始（Bug-04）：服务在 `engine.isAngry` 由假转真那一帧发出。 */
    data class AngerStarted(override val pet: PetHandle) : PetEvent()

    /** 生气叠加态结束：自然到点是 [EndReason.FINISHED]，被打断是 [EndReason.INTERRUPTED]。 */
    data class AngerEnded(override val pet: PetHandle, val reason: EndReason) : PetEvent()

    /** 菜单打开（P2.4：菜单是一个有台词池的状态）。 */
    data class MenuOpened(override val pet: PetHandle) : PetEvent()

    /**
     * 开始进食（P2.4）。
     *
     * 进食**不是** `PetEngine` 的 `PetMode`（它只是 FeedingModule 内部的相位），
     * 所以由 FeedingModule 主动广播，SpeechModule 才知道该说「吃食」台词。
     */
    data class AteStarted(override val pet: PetHandle) : PetEvent()
}

/**
 * One optional capability. A module that is switched off is never constructed,
 * so it owns no window, no thread, no decoder cursor and receives no per-frame
 * callback: "off" costs nothing to run.
 */
interface PetModule {
    val id: String

    /** Called once when the module becomes enabled; keep what you need. */
    fun enable(host: ModuleHost)

    /** Called once when it becomes disabled; release everything you kept. */
    fun disable() {}

    /**
     * Once per frame, before the per-pet callbacks, for modules that need the
     * whole household at once (collision). [host].pets is the current snapshot.
     */
    fun onTick(dt: Double) {}

    fun onFrame(pet: PetHandle, dt: Double) {}

    fun onEvent(event: PetEvent) {}

    fun menuItems(pet: PetHandle): List<ModuleMenu> = emptyList()

    /** Live preferences changed while the module stays enabled. */
    fun onOptionsChanged() {}

    /** Extra `dump()` fields; empty when the module has nothing to report. */
    fun diagnostics(): String = ""
}

/** Removes the enable/disable bookkeeping from each module. */
abstract class HostBoundModule : PetModule {
    protected lateinit var host: ModuleHost
    private var enabled = false

    final override fun enable(host: ModuleHost) {
        if (enabled) return
        this.host = host
        enabled = true
        onEnable()
    }

    final override fun disable() {
        if (!enabled) return
        enabled = false
        onDisable()
    }

    protected open fun onEnable() {}

    protected open fun onDisable() {}
}

/** A module id plus the factory that creates it, so a disabled module is never built. */
data class ModuleFactory(val id: String, val create: () -> PetModule)
