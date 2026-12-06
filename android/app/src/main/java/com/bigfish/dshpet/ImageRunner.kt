package com.bigfish.dshpet

import android.util.Log
import com.bigfish.dshpet.modules.PetEvent
import com.bigfish.dshpet.pool.BubbleImage
import com.bigfish.dshpet.pool.BubblePick
import com.bigfish.dshpet.pool.EggAssets
import com.bigfish.dshpet.pool.ImageCatalog
import com.bigfish.dshpet.pool.ImageEvent
import com.bigfish.dshpet.pool.ImageMode
import com.bigfish.dshpet.pool.ImageOrder
import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.PhraseState
import com.bigfish.dshpet.pool.PoolRepository
import com.bigfish.dshpet.pool.PoolRules
import kotlin.random.Random

/**
 * 「引擎状态 → 该显示哪个图片事件」的**纯决策**。
 *
 * 抽成 object 而不是塞进 [ImageRunner]，是为了在 JVM 单测里钉死这几个容易错的点：
 * ①第一帧（previous == null）不能显示——否则服务一起来就冒一张图；
 * ②`AFTER_RELEASE` 必须在**离开** DRAG 时显示，不是进入时；
 * ③`NONE` 必须真的什么都不做（用户可能只关了这一项的 mode 而开着开关）。
 */
object ImageTrigger {

    /** 引擎模式跳变 → 要显示的图片事件（null = 不显示）。 */
    fun forMode(mode: PetMode, previous: PetMode?, pool: InteractionPool): ImageEvent? {
        if (previous == null || previous == mode) return null
        val drag = pool.imagesOf(ImageEvent.DRAG)
        // 松手那一刻：AFTER_RELEASE 在这里出图。
        if (previous == PetMode.DRAG && mode != PetMode.DRAG) {
            return if (drag.mode == ImageMode.AFTER_RELEASE) ImageEvent.DRAG else null
        }
        return when (mode) {
            // 进入拖动：只有 DURING_DRAG 才在拖的过程中出图。
            PetMode.DRAG -> if (drag.mode == ImageMode.DURING_DRAG) ImageEvent.DRAG else null
            // 进入行走：两种「移动」模式都在起步那一刻出图。
            // WHOLE_MOVE 的「整段保持」不在这里实现——displayMs 到点就淡出，
            // 让一张图盖住整段行走反而挡视线；真正的差别留给 P2.5 批 3 的 UI 一起定。
            PetMode.MOVE -> {
                val move = pool.imagesOf(ImageEvent.MOVE)
                if (move.mode == ImageMode.ONCE_ON_START || move.mode == ImageMode.WHOLE_MOVE) {
                    ImageEvent.MOVE
                } else {
                    null
                }
            }
            else -> null
        }
    }

    /** 模块事件 → 图片事件。点击/进食/生气都有精确的事件源，不靠 mode 猜。 */
    fun forEvent(event: PetEvent): ImageEvent? = when (event) {
        is PetEvent.Clicked -> ImageEvent.CLICK
        is PetEvent.AteStarted -> ImageEvent.EAT
        is PetEvent.AngerStarted -> ImageEvent.ANGRY
        else -> null
    }
}

/**
 * 图片事件的运行时（P2.5 批 2）：把 [ImageTrigger] 的决策落到 [ImageHost] 上，
 * 并负责推进播放游标。
 *
 * 刻意**不注册成 `PetModule`**：图片的开关在互动池的 5 个事件里，不在 `PetOptions`，
 * 硬塞进 `ModuleRegistry` 就得给 `enables()` 加一个恒真的假开关。挂在服务上更诚实。
 */
internal class ImageRunner(
    private val host: ImageHost,
    /** 桌宠当前屏幕矩形；拿不到（窗口还没挂）就不显示。 */
    private val anchorOf: (Int) -> SafeRect?,
    /** 这只宠物用哪个形象（`dsh277` 3-2B）：母宠 = 当前激活形象，分身 = 它自己的 skinId。 */
    private val skinOf: (PetHandle) -> String? = { null },
    /**
     * dsh244：内置彩蛋素材是否真的存在（`assets/egg/<name>`）。
     *
     * 由服务注入（`assets.open` 探测）；默认 false = 没素材 ⇒ 彩蛋回退用户图库。
     * 不在这里直接用 Context：JVM 单测要能构造。
     */
    private val assetAvailable: (String) -> Boolean = { false },
    private val random: Random = Random.Default,
) {
    /** 上一次看到的引擎模式，用于识别「刚进入某状态」。 */
    private val lastMode = HashMap<Int, PetMode>()

    private var triggered = 0L
    private var skipped = 0L

    /** 每帧调用：只比模式，不做事的情况下成本是两次 map 访问。 */
    fun observe(pet: PetHandle) {
        val mode = pet.engine.mode
        val previous = lastMode.put(pet.id, mode)
        if (previous == null) {
            // 首帧：只**预建图片层**，不触发任何图片。
            // 除了省一次 addView，更重要的是 z-order —— 同一 type 的 overlay 窗口按添加
            // 顺序叠放，图片层必须在气泡之前建好，否则点击弹出的图会盖住台词气泡。
            host.prewarm(pet.id)
            return
        }
        // 决策必须用"这只自己的图片池"：`local` 按形象分、全局库固定一份（见 PoolRepository.imagesForSkin）。
        val event = ImageTrigger.forMode(mode, previous, PoolRepository.imagesForSkin(skinOf(pet))) ?: return
        fire(pet, event)
    }

    fun onEvent(event: PetEvent) {
        val imageEvent = ImageTrigger.forEvent(event) ?: return
        val pet = when (event) {
            is PetEvent.Clicked -> event.pet
            is PetEvent.AteStarted -> event.pet
            is PetEvent.AngerStarted -> event.pet
            else -> return
        }
        fire(pet, imageEvent)
    }

    /** 停止服务 / 关闭时收起所有层。 */
    fun clear(petId: Int) {
        host.clear(petId)
        lastMode.remove(petId)
    }

    fun clearAll() {
        lastMode.keys.toList().forEach { host.clear(it) }
        lastMode.clear()
    }

    /**
     * 229 彩蛋卡：复用现有图片层。
     *
     * dsh244 起**优先内置 `assets/egg`**（用户：「彩蛋的图片目前是空的」——之前复用的是用户图库，
     * 图库空就没图）；素材缺失才回退用户图库（与旧的 CLICK 池逻辑一致）。
     *
     * ## 会话内不重复
     * 24 张里随机取**没用过**的；全部用过一轮才清空重来（用户 2026-12-06 明确：
     * 别做成"用完就永久不再出现"的洞）。集合只活在进程内，重启即重置，符合"一次会话"。
     *
     * ## 内存
     * `ImageHost` 交给 Coil 时带 `size(maxW,maxH)` ——**解码尺寸有界**（2.15MB 的 png 不会
     * 全尺寸进内存）；源文件字节仍会短暂占用，但同一层复用 + 换图前停旧动画已防叠加，
     * 不需要额外处理（用户 2026-12-06 拍板）。
     */
    fun showEgg(pet: PetHandle, anchor: SafeRect): Boolean {
        val builtin = EggAssets.NAMES.filter(assetAvailable)
        if (builtin.isNotEmpty()) {
            if (usedEggs.size >= builtin.size) usedEggs.clear()
            val remaining = builtin.filter { it !in usedEggs }
            val name = remaining[random.nextInt(remaining.size)]
            usedEggs += name
            // `local=false`：asset URI 原样交给 Coil（`file:///android_asset/...`）。
            host.showEgg(pet.id, EggAssets.uriOf(name), local = false, anchor = anchor)
            return true
        }
        val pool = PoolRepository.imagesForSkin(skinOf(pet))
        val source = PoolRules.playSource(pool, ImageEvent.CLICK)
        if (source.files.isEmpty()) return false
        val picked = ImageCatalog.pick(source.files, source.index, source.order, random)
        val uri = picked.uri ?: return false
        host.showEgg(pet.id, uri, source.local, anchor)
        return true
    }

    /** 用过一轮才清空的彩蛋集合（进程内 = 一次会话）。 */
    private val usedEggs = LinkedHashSet<String>()

    /**
     * dsh244 文图共放：给气泡内嵌挑一张图（**只挑不显示**）。
     *
     * 用户 2026-12-06：一个气泡里同时有台词（上）和图片（下），**不是二选一**；
     * **每次都配**（没有概率），图源：事件自己的池 → 空则全局库 → 全空返回 null。
     *
     * 同一张图 [BubbleImage.SAME_IMAGE_GAP_MS] 内不重复（池里只有 1 张时没得换）；
     * 这条只活在内存里，**不引入持久化键**。
     */
    fun pickForBubble(pet: PetHandle, state: PhraseState): BubblePick? {
        val event = BubbleImage.eventFor(state)
        val pool = PoolRepository.imagesForSkin(skinOf(pet))
        val source = if (event != null) {
            PoolRules.playSource(pool, event)
        } else {
            globalSource(pool)
        }
        if (source.files.isEmpty()) return null
        val now = System.currentTimeMillis()
        val last = lastBubbleImage[pet.id]
        var index = random.nextInt(source.files.size)
        if (source.files.size > 1 && last != null &&
            now - last.second < BubbleImage.SAME_IMAGE_GAP_MS
        ) {
            // 只有 1 张时没得换；多于 1 张就跳过上一张（最多试一圈）。
            var tries = 0
            while (source.files[index] == last.first && tries < source.files.size) {
                index = (index + 1) % source.files.size
                tries++
            }
        }
        val uri = source.files[index]
        lastBubbleImage[pet.id] = uri to now
        return BubblePick(uri, source.local, event)
    }

    /** 气泡配图用过的最后一张（按宠物），只防"一句一图但总是同一张"的观感问题。 */
    private val lastBubbleImage = HashMap<Int, Pair<String, Long>>()

    /**
     * 本次触发已经有气泡配图 ⇒ 独立图片层**跳过下一张**（用户 2026-12-06 去重口径：
     * 不是永久跳过某类图，只是"这一次触发别重复出图"）。
     */
    fun markBubbleImage(petId: Int) {
        bubbleImageMarked += petId
    }

    private val bubbleImageMarked = HashSet<Int>()

    /** 没有对位事件时用全局库：私有副本优先，其次老 SAF 列表。 */
    private fun globalSource(pool: InteractionPool): PoolRules.PlaySource =
        if (pool.globalLocal.isNotEmpty()) {
            PoolRules.PlaySource(
                files = pool.globalLocal.map { it.rel },
                index = pool.globalIndex,
                order = ImageOrder.SEQUENCE,
                global = true,
                local = true,
            )
        } else {
            PoolRules.PlaySource(
                files = pool.globalFiles,
                index = pool.globalIndex,
                order = ImageOrder.SEQUENCE,
                global = true,
            )
        }

    fun debugSummary(): String = "imgRun=trig:$triggered skip:$skipped ${host.debugSummary()}"

    /**
     * 跳过原因（`dsh278`）。
     *
     * **排查"点了不出图"时先看这个 reason**：这是唯一能区分「配置没开」（`off`）、
     * 「列表空」（`empty`）、「取了但没 URI」（`noUri`）、「窗口还没挂」（`noAnchor`）的出口。
     * 没有它，只能对着 UI 猜是哪一环。
     */
    private fun logSkip(pet: PetHandle, skinId: String?, event: ImageEvent, reason: String) {
        Log.d("PetImage", "skip pet=${pet.id} skin=${skinId ?: "builtin"} event=$event reason=$reason")
    }

    private fun fire(pet: PetHandle, event: ImageEvent) {
        // dsh244：这一次触发的气泡**已经配了图** ⇒ 独立层跳过这一张（只跳这一次，
        // 不是永久跳过这类图；彩蛋走 showEgg，不经过这里）。
        if (bubbleImageMarked.remove(pet.id)) {
            skipped++
            logSkip(pet, skinOf(pet), event, "bubble-image")
            return
        }
        val skinId = skinOf(pet)
        // `local` 按形象分、全局库固定一份；决策/播放源/游标都走这同一条规则。
        val pool = PoolRepository.imagesForSkin(skinId)
        val config = pool.imagesOf(event)
        // 第一道门：开关关就什么也不做（绝不因为"有图"就无视开关）。
        if (!config.enabled) { skipped++; logSkip(pet, skinId, event, "off"); return }
        // 第二道门：实际播放源（自己的列表优先，退到全局库，都空则静默）。
        val source = PoolRules.playSource(pool, event)
        if (source.files.isEmpty()) {
            skipped++
            logSkip(pet, skinId, event, "empty(local=${config.local.size} files=${config.files.size} global=${pool.globalLocal.size}/${pool.globalFiles.size})")
            return
        }
        val picked = ImageCatalog.pick(source.files, source.index, source.order, random)
        val uri = picked.uri ?: run { skipped++; logSkip(pet, skinId, event, "noUri"); return }
        val anchor = anchorOf(pet.id) ?: run { skipped++; logSkip(pet, skinId, event, "noAnchor"); return }

        // 游标写回。低频（一次点击/一次松手），写盘开销可忽略；
        // 换来的是「重启之后接着上次那张往下播」而不是每次都从第一张开始。
        // ⚠️ 游标必须写回**图片实际所属的那一份**：local 归该形象，全局库归内置那份（dsh277）。
        val cursorPool = if (source.local) {
            PoolRepository.forSkin(skinId)
        } else {
            PoolRepository.forSkin(null)
        }
        val next = PoolRules.withCursor(cursorPool, event, source, picked.nextIndex)
        runCatching { PoolRepository.saveForSkin(if (source.local) skinId else null, next) }
            .onFailure { Log.w("PetImage", "cursor save failed", it) }

        triggered++
        // 动图自带播放上限（≤10 秒，P2 需求「>10 秒只播前 10 秒」）；静态图返回 0。
        val playMs = if (source.local) {
            PoolRules.localImageOf(pool, event, uri)?.playMs ?: 0L
        } else {
            0L
        }
        host.show(pet.id, uri, source.local, config.displayMs, anchor, playMs)
    }
}
