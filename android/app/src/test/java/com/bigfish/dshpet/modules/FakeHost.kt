package com.bigfish.dshpet.modules

import android.content.Context
import com.bigfish.dshpet.ClipSpec
import com.bigfish.dshpet.CompanionCodec
import com.bigfish.dshpet.PetEngine
import com.bigfish.dshpet.PetHandle
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.PhraseBook
import com.bigfish.dshpet.RiceSnapshot
import com.bigfish.dshpet.SourceBox
import com.bigfish.dshpet.pool.PhraseState

/** A host with no Android in it, so modules can be exercised on the JVM. */
internal class FakeHost(override var options: PetOptions) : ModuleHost {
    override val builtinPhrases: MutableList<String> = mutableListOf("好女孩……")
    override val pets: MutableList<PetHandle> = mutableListOf()
    override val bodyBox = SourceBox(212.0, 60.0, 428.0, 330.0)
    override val context: Context
        get() = throw UnsupportedOperationException("unit tests have no Android context")

    var clock = 1_000L
    val phrases = mutableListOf<String>()
    val cleared = mutableListOf<Int>()
    val squashed = mutableListOf<Int>()
    var spawnCalls = 0
    var exitCalls = 0
    var liveCompanions = 0

    override fun now() = clock

    /**
     * 198：宿主一侧的「宠物能不能自己开口」开关。
     * 默认 true ⇒ 不接这个闸门的宿主（以及 198 之前的所有用例）行为不变。
     */
    var speechAllowed = true

    override fun petSpeechAllowed() = speechAllowed

    override fun scaleRatio(pet: PetHandle) =
        if (pet.isCompanion) CompanionCodec.COMPANION_SCALE else 1.0

    override fun phrase(resId: Int) = "string:$resId"

    override fun effectivePhrases() = PhraseBook.resolve(options.phrases, builtinPhrases)

    /** P2.4：按状态分池。没配的池回退到上面那条全局逻辑，旧用例因此不受影响。 */
    val statePhrases = HashMap<PhraseState, List<String>>()

    override fun phrasesFor(state: PhraseState, pet: PetHandle): List<String> =
        statePhrases[state] ?: super.phrasesFor(state, pet)

    /** P2.4：模块之间的广播（FeedingModule 进食 → SpeechModule 说吃食台词）。 */
    val events = mutableListOf<PetEvent>()

    override fun emitEvent(event: PetEvent) {
        events += event
    }

    override fun showPhrase(
        pet: PetHandle,
        text: String,
        durationMs: Long,
        withBubble: Boolean,
        withVoice: Boolean,
    ) {
        // 记录所有台词；withBubble=false 时也记（"只语音"路径同样要说这句）。
        phrases += text
    }

    override fun clearPhrase(pet: PetHandle) {
        cleared += pet.id
    }

    override fun squash(pet: PetHandle) {
        squashed += pet.id
    }

    override fun companionCount() = liveCompanions

    override fun spawnCompanion(skinId: String?): Boolean {
        spawnCalls++
        liveCompanions++
        return true
    }

    override fun exitCompanion(pet: PetHandle): Boolean {
        exitCalls++
        liveCompanions = (liveCompanions - 1).coerceAtLeast(0)
        return true
    }

    // ---- 喂食（需求 5）：桌上有一碗就停在 (48, 280) ----
    // 位置是挑过的：在身体框（0,0,216,270）**下方 10px**，所以不会触发「碰撞即食」，
    // 但仍落在够得着的判定里——大部分用例要的是「走过去慢慢吃」这条路径。

    val bowl = mutableListOf<RiceSnapshot>()
    var riceSpawnCalls = 0
    var riceClearCalls = 0
    val bites = mutableListOf<Double>()

    override fun riceCount() = bowl.size

    override fun spawnRice(): Boolean {
        riceSpawnCalls++
        val id = (bowl.maxOfOrNull { it.id } ?: 0) + 1
        bowl += RiceSnapshot(id, 48.0, 280.0, settled = true, dragging = false, remaining = 1.0)
        return true
    }

    override fun clearRices(): Int {
        riceClearCalls++
        val cleared = bowl.size
        bowl.clear()
        return cleared
    }

    override fun rices(): List<RiceSnapshot> = bowl.toList()

    override fun biteRice(id: Int, remaining: Double) {
        bites += remaining
        val index = bowl.indexOfFirst { it.id == id }
        if (index >= 0) bowl[index] = bowl[index].copy(remaining = remaining.coerceIn(0.0, 1.0))
    }

    override fun removeRice(id: Int): Boolean = bowl.removeAll { it.id == id }

    companion object {
        val CLIPS = listOf(
            ClipSpec("idle", "idle", 24.0, 4, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            ClipSpec("turn", "turn", 24.0, 4, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            ClipSpec("move", "move", 24.0, 4, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            ClipSpec("click", "click", 24.0, 4, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            ClipSpec("drag", "drag", 24.0, 4, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            // 真·吃白饭那段（测试片同样是 4 帧）：喂食模块要靠它播进食动画。
            ClipSpec("eat_c6b046550a9c", "eat", 24.0, 4, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            // 生气那段：manifest 里已经单独归到 group=anger，不再混在点击池里（Bug-04）。
            ClipSpec("click_8b04e2a6d739", "anger", 24.0, 4, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
        )

        fun pet(id: Int = 0): PetHandle = PetHandle(id, PetEngine(CLIPS))

        /**
         * dsh111：造一只「吃食动画有 [seconds] 秒」的宠物。
         *
         * 看门狗误杀长动画（真机 dsh110：播到 50% 被 forceIdle 打断）只有用长片才测得出；
         * 默认测试片是 4 帧（0.17 秒），任何窗口都不会触发，等于没测。
         */
        fun petWithEatSeconds(seconds: Double, id: Int = 0): PetHandle {
            val frames = kotlin.math.round(seconds * 24.0).toInt().coerceAtLeast(2)
            val clips = CLIPS.filterNot { it.group == "eat" } +
                ClipSpec("eat_c6b046550a9c", "eat", 24.0, frames, crop = SourceBox(0.0, 0.0, 10.0, 10.0))
            return PetHandle(id, PetEngine(clips))
        }
    }
}
