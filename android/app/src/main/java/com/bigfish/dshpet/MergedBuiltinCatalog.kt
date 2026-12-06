package com.bigfish.dshpet

import android.content.Context
import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import com.bigfish.dshpet.assets.pipeline.AssetLayout
import com.bigfish.dshpet.skin.SkinCatalog
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 内置形象 + 官方动作包 的合并结果。
 *
 * `source` 必须是 [CompositeFrameSource]：合并后 catalog 里同时存在
 * `pet/...`（内置帧，APK assets）与 `frames/...`（素材包帧，目录）两种路径。
 */
class MergedBuiltin(val catalog: AssetCatalog, val source: FrameSource)

/**
 * dsh231：把官方动作包**补进内置形象**，让用户不必先「切换形象」才看得到动作。
 *
 * ## 用户给的设计依据（2026-11-21 原话）
 * 「动作包下载完之后把剩下的动作都补进基础形象中。」三条理由：
 * 1. 「用户可以不用再多走一步去手动切换了。」；
 * 2. 「下载完之后，会显示基础形象（蓝色大肥鱼）和 shenshen1.0.0，但**这两个本质上是一个东西**，
 *    甚至 shenshen **只是动作的补充而已**。」；
 * 3. 「省去基础形象和 shenshen1.0.0 的**共同动作占用**，因为有些动作是基础形象，
 *    也就是我们的安装包自带有一部分动作。」
 *
 * 实测依据：core 卷 11 段动作与内置**同名**（idle/drag/turn 各 1、move 3、click 4、
 * 外加「点击回应-傲娇生气」内置在 `anger` 组、素材包在 `click` 组），真正"补充"的是
 * extra1~6 那 97 段（真机 manifest 实际 107 段，不是 106）。
 *
 * ## 三条硬约定（改这块前必须读懂）
 *
 * 1. **去重键是 `name`（不是 `(group, name)`，也不是 `id`）。**
 *    按 `(group, name)` 的后果是真机上**喂食出现两个「吃白饭」**（内置在 `eat` 组、素材包在
 *    `random` 组，键不同 ⇒ 两条都留下）。而 `group` 是**引擎状态组**、不是用户分类
 *    （`ActionCatalog.tagsOf` 先看 `ActionMenu.topOf(name)`，`group` 只是表外兜底；实测 106 条
 *    名字全在表里 ⇒ `group` 一次都没参与分类），所以按名字合并**不改变任何一条的用户可见分类**。
 *    真机实测（按名字）：`dup=11 pack-only=96`，合并后 **108 段**，喂食 **21**（= `ActionMenu` 表）。
 *
 * 2. **id 保留内置的，帧用素材包的。**
 *    `actions.json` 里存的槽位是**内置 id**，保留 id ⇒ **零迁移**；
 *    `ClipSpec.files` 一旦非空，`framePath()` 自动改读目录 ⇒ 被 [CompositeFrameSource] 接住；
 *    素材包被卸载后 `files` 回到空 ⇒ 自动回落 `pet/clips/...` ⇒ **零还原代码**。
 *
 * 3. **`body` 取内置、`unionCrop` 取合并后的并集 —— 这两个量故意不同源。**
 *    `body` 是**缩放基准**（`scaleFor` 的分母），必须稳定：取并集会让整只鱼的大小
 *    随"装没装素材包"漂 1.2 倍（324 vs 270，正是"两个都 100% 却一大一小"那个坑）。
 *    `unionCrop` 只是**外壳**，必须装得下所有动作：真机实测内置 412x322@114,17 →
 *    合并后 **301x324@159,33**（变窄是因为 10 段内置动作的 `crop` 也跟着换成了素材包那份，
 *    按 B 规则帧换了框就该换；并集仍覆盖全部 109 段，不会裁帧）。
 *
 * ## 两条路径（乙 + 甲，缺一不可）
 * - **乙（快路径）**：读 [CACHE_NAME] 摘要（几毫秒）⇒ 首次就 109 条；
 * - **甲（慢路径）**：摘要缺失/失效 ⇒ **立刻用内置 12 条把桌宠起起来**，后台线程合并完成后
 *   走 `applySkin` 热替换。**用户任何时候都能立刻看到桌宠**，这条比"首次即 109"重要
 *   （缓存缺失时现算实测 2776ms，主线程上会接近 ANR）。
 *
 * ## 缓存的硬规矩：**不造第三份互相漂移的缓存**
 * 包目录里已有 `frames_index.bin`（导入时生成，帧清单）与 `measure_cache.json`（首帧 alpha 框）。
 * 本摘要是第三份，所以它的有效性**必须由前两份 + manifest 一起判定**：
 * `manifest.json / frames_index.bin / measure_cache.json` 的 `mtime+size` 任一变化、任一缺失
 * ⇒ **摘要立即视为失效**（不是"部分可用"）。**要么全有效，要么全重算，没有中间态。**
 * 反过来：摘要失效不会去动那两个文件，它们由 `SkinCatalog` 自己维护。
 *
 * ## 卸载
 * 合并结果不落盘成"真相"，摘要只是**可丢弃的加速缓存**：删目录 ⇒ 摘要随之消失（它就在包目录里）
 * ⇒ 自动回到 12 条，无撤回逻辑。
 */
object MergedBuiltinCatalog {

    /** 官方动作包的登记 id（`assets/skin/shenshen-2.0.0.registry.json`）。 */
    const val OFFICIAL_PACK_ID = "shenshen"

    /** 合并摘要文件名（**放在包目录内**：目录被删 ⇒ 摘要自动消失，不会变成孤儿）。 */
    const val CACHE_NAME = "merge_summary.bin"

    private const val CACHE_MAGIC = 0x4D423031 // "MB01"

    private const val TAG = "PetOverlay"

    /** 摘要有效性戳：三个来源文件各自的 `mtime` 与 `size`。 */
    private class Stamp(
        val manifestTime: Long,
        val manifestSize: Long,
        val indexTime: Long,
        val indexSize: Long,
        val measureTime: Long,
        val measureSize: Long,
    ) {
        fun matches(other: Stamp?): Boolean = other != null &&
            manifestTime == other.manifestTime && manifestSize == other.manifestSize &&
            indexTime == other.indexTime && indexSize == other.indexSize &&
            measureTime == other.measureTime && measureSize == other.measureSize
    }

    /** 仅用于测试/排查：素材包目录。 */
    fun packDir(context: Context): File = AssetLayout.characterRoot(context.filesDir, OFFICIAL_PACK_ID)

    /**
     * 乙：读摘要。命中返回合并结果（毫秒级）；**任何不确定都返回 null**（调用方走甲）。
     */
    fun loadCached(context: Context, assets: AssetManager, builtin: AssetCatalog): MergedBuiltin? {
        val dir = packDir(context)
        if (!dir.isDirectory) return null
        val stamp = stampOf(dir) ?: return null
        val cache = File(dir, CACHE_NAME)
        if (!cache.isFile) return null
        val t0 = SystemClock.elapsedRealtime()
        val merged = runCatching { readCache(cache, stamp, builtin, assets) }.getOrNull() ?: return null
        Log.i(
            TAG,
            "startup: merged:cache-hit clips=${merged.catalog.clips.size} " +
                "crop=${cropText(merged.catalog.unionCrop)} +${SystemClock.elapsedRealtime() - t0}ms",
        )
        return merged
    }

    /**
     * 现算合并（甲）。没装 / 装了但建不出来时返回 null（调用方保留内置 12 条）。
     *
     * @param onMark `startup:` 打点回调（名字 → 本段毫秒 → 后缀）。
     */
    fun build(
        context: Context,
        assets: AssetManager,
        builtin: AssetCatalog,
        writeCache: Boolean = true,
        onMark: ((String, Long, String?) -> Unit)? = null,
    ): MergedBuiltin? {
        val tStart = SystemClock.elapsedRealtime()
        val dir = packDir(context)
        fun skip(reason: String) {
            onMark?.invoke("readPack", 0L, "skip")
            onMark?.invoke("framesIndex", 0L, "skip")
            onMark?.invoke("measureAll", 0L, "skip")
            Log.i(TAG, "merged: none ($reason) builtin=${builtin.clips.size} total=0ms")
        }
        if (!dir.isDirectory) {
            skip("no ${OFFICIAL_PACK_ID} dir")
            return null
        }

        // 三段耗时由 SkinCatalog.build 内部现成的 stage() 回调上来，这里只做归类，
        // 不重复计时（重复计时会和 build 自己的日志对不上）。
        var tRead = 0L
        var tFrames = 0L
        var tMeasure = 0L
        val pack = runCatching {
            SkinCatalog.build(context, OFFICIAL_PACK_ID, builtin.phrases) { stage, ms ->
                when {
                    stage.startsWith("manifest") -> tRead = ms
                    stage.startsWith("readActions") -> tFrames = ms
                    stage.startsWith("measureAll") -> tMeasure = ms
                }
            }
        }.getOrNull()
        if (pack == null) {
            // build 自己已经打过 reject 原因；这里只补一组 0 值基线，保持字段口径一致。
            skip("pack rejected")
            return null
        }
        val totalBuild = SystemClock.elapsedRealtime() - tStart
        onMark?.invoke("readPack", tRead, null)
        onMark?.invoke("framesIndex", tFrames, null)
        onMark?.invoke("measureAll", tMeasure, null)

        val packClips = pack.catalog.clips
        val combined = combine(builtin, packClips)
        val catalog = combined.catalog
        val source = CompositeFrameSource(assets, dir)
        Log.i(
            TAG,
            "startup: merged: builtin=${builtin.clips.size} pack=${packClips.size} " +
                "dup=${combined.dup} pack-only=${combined.packOnly} " +
                "builtin-only=${combined.builtinOnly} " +
                "crop=${cropText(catalog.unionCrop)} body=${builtin.body.height.toInt()} " +
                "src=${source.label} total=${totalBuild}ms",
        )
        if (writeCache) {
            val tWrite = SystemClock.elapsedRealtime()
            runCatching { writeCache(dir, catalog) }
                .onSuccess { Log.i(TAG, "merged: cache wrote +${SystemClock.elapsedRealtime() - tWrite}ms") }
                .onFailure { Log.w(TAG, "merged: cache write failed", it) }
        }
        return MergedBuiltin(catalog, source)
    }

    private fun cropText(box: SourceBox): String =
        "${box.width.toInt()}x${box.height.toInt()}@${box.left.toInt()},${box.top.toInt()}"

    /** [combine] 的结果 + 三个计数（`dup` / `pack-only` / `builtin-only`，日志与单测都看它）。 */
    class Combined(
        val catalog: AssetCatalog,
        val dup: Int,
        val packOnly: Int,
        val builtinOnly: Int,
    )

    /**
     * ★★★ **改下面 [combine] 的任何一行，这个常量就要 +1。** ★★★
     *
     * 它是合并**算法版本**，写进摘要头（`writeCache`）、读取时校验（`readCache` 不等即作废）。
     *
     * 为什么必须有它（2026-11-21 实测踩过）：摘要的有效性原本只看
     * `manifest`/`frames_index`/`measure_cache` 三个源文件的 `mtime+size`。
     * 但**换了算法、源文件一个字节都没变** ⇒ 旧摘要照样命中 ⇒ dump 还显示旧结果
     * （去重键从 `(group,name)` 改成 `name` 之后，喂食还是 22 而不是 21）。
     * 这类"缓存把代码更新吃掉"的 bug，靠源文件戳永远发现不了，
     * 而且它的症状是**把一处本来正确的改动判成没生效**，极容易让人去改对的地方。
     *
     * 为什么常量必须紧贴在函数上方、而不是放文件头：**位置比措辞重要** ——
     * 改这个函数的人一定看得见它；写在文件头就会被跳过。
     *
     * 两个真实实例（**写实例比写规则管用**，同一批里它救了两回）：
     * - **算法变了**：去重键从 `(group,name)` 改成 `name`，源文件一个字节没变 ⇒ 旧摘要照命中，
     *   真机 dump 还是 `clips=109`，差点被当成"改没生效"。
     * - **缓存格式变了**：给 `ClipSpec` 加了 `synthetic` 却没写进摘要 ⇒ 缓存命中的那份 catalog
     *   把引擎占位副本当成真实动作，动作数 85 变 86。
     *
     * ⇒ 所以：**改 [combine] 的任何一行、改摘要读写的任何一个字段，都必须把这个数 +1。**
     */
    internal const val CACHE_ALGO = 4

    /**
     * 合并的**纯函数**核心：给两份 `ClipSpec` 列表，算出合并后的 catalog。
     *
     * ★★ **这里不许读文件、不许开 Bitmap、不许访问 `Context`、不许碰 `AssetManager`。** ★★
     * 它之所以被单独抽出来，就是为了让下面这几条不变量能在 **JVM 单测**里钉死
     * （见 `MergedBuiltinCatalogTest`）。谁图方便在里面"顺手量一下首帧 alpha"，
     * 单测就会静默失效 —— 而合并算法的错，在真机上表现为"某个动作找不到帧"或"整只鱼大小漂掉"，
     * 都是要靠肉眼发现的。IO 全部留在 [build]。
     *
     * 三条约定：
     * 1. **去重键是 `name`（不是 `(group, name)`，也不是 `id`）**：
     *    · 内置「吃白饭」在 `eat` 组、素材包同名的那条在 `random` 组 —— 若按 `(group, name)` 去重，
     *      用户会在「喂食」里看到**两个「吃白饭」**（真机实测：喂食 22 而不是 21）；
     *    · `group` 是**引擎状态组**（`idle/move/turn/click/drag/eat` 那六条兜底链，决定"什么状态播哪段"），
     *      **不是用户看到的分类**：`ActionCatalog.tagsOf` 的第一判据是 `ActionMenu.topOf(name)`，
     *      `group` 只在"名字不在表里"时才兜底；而实测 106 条名字**全在表里**（未分类 = 0），
     *      所以按名字合并**不会改变任何一条的用户可见分类**。
     * 2. 同义动作**保留内置的 id / group / name**，只把"怎么取帧"换成素材包的
     *    （`files` / `frames` / `fps` / `crop` / `keyEvery`）⇒ `actions.json` 零迁移、卸载零还原；
     * 3. `body` 取内置（缩放基准，必须稳定）、`unionCrop` 取合并后全部 clips 的并集
     *    （外壳，必须装得下每一个 `crop`）。**两者故意不同源。**
     *
     * ⚠️ 例外：**必需组兜底副本**（`SkinCatalog` 复制一段动作、只改 `group`、**id 不变**、
     * 并且置 `synthetic = true`）永远保留、不参与同名聚合 —— 否则合并后的 catalog 会缺
     * `eat` 这类引擎必需组。
     *
     * ★ **凡"某条是特殊身份"的判断，必须来自数据字段或类型，不许来自"它出现在列表第几个"。** ★
     * 位置是排列顺序，不是语义。这条是 2026-11-21 的实测教训：第一版用
     * `idCount[id] > 1 ⇒ 排除出同名表` 来"保护副本"，结果**把副本的源条（素材包 idle）也排掉了**
     * —— 源条既没被吸收、也不算副本，真机上「待机呼吸休闲」出现 **3 条**（内置 + 素材包 + 副本）。
     * 第二版想改用"同 id 第二次才是副本"（`seen` 集合），也是错的：那依赖
     * "`SkinCatalog` 把副本追加在列表末尾"这个**位置假设**，一旦有人调整顺序就静默反转。
     * 最终版只看 `ClipSpec.synthetic` —— 身份写在数据里，与顺序无关。
     */
    internal fun combine(builtin: AssetCatalog, packClips: List<ClipSpec>): Combined {
        // 素材包侧的同名表：`name` → **第一条非合成**的动作（同名多段时保留目录序第一段）。
        val packByName = HashMap<String, ClipSpec>(packClips.size)
        for (p in packClips) {
            // 兜底副本是引擎占位（保证 `groups["eat"]` 不空），不是"同义动作的另一种写法"：
            // 它既不许被同名吸收，也不许占据同名表（否则它的源条就没人可吸收了）。
            if (p.synthetic) continue
            if (p.name.isEmpty()) continue
            packByName.putIfAbsent(p.name, p)
        }
        val merged = ArrayList<ClipSpec>(builtin.clips.size + packClips.size)
        val consumed = HashSet<String>(packClips.size)
        var dup = 0
        var builtinOnly = 0
        for (b in builtin.clips) {
            val p = if (b.name.isEmpty()) null else packByName[b.name]
            if (p != null && consumed.add(b.name)) {
                dup++
                merged += b.copy(
                    files = p.files,
                    frames = p.frames,
                    fps = p.fps,
                    crop = p.crop,
                    keyEvery = p.keyEvery,
                )
            } else {
                builtinOnly++
                merged += b
            }
        }
        var packOnly = 0
        for (p in packClips) {
            if (p.synthetic || p.name.isEmpty()) {
                // 必需组兜底副本 / 无名动作：永远保留，不参与同名聚合。
                packOnly++
                merged += p
                continue
            }
            if (packByName[p.name] !== p) continue // 同名的后续段
            if (consumed.contains(p.name)) continue // 已被内置吸收
            packOnly++
            merged += p
        }
        val catalog = AssetCatalog(
            canvasWidth = builtin.canvasWidth,
            canvasHeight = builtin.canvasHeight,
            body = builtin.body,
            head = builtin.head,
            unionCrop = WindowGeometry.union(merged),
            clips = merged,
            phrases = builtin.phrases,
        )
        return Combined(catalog, dup, packOnly, builtinOnly)
    }

    private fun stampOf(dir: File): Stamp? {
        val manifest = File(dir, AssetLayout.MANIFEST)
        val index = File(dir, "frames_index.bin")
        val measure = File(dir, "measure_cache.json")
        if (!manifest.isFile || !index.isFile || !measure.isFile) return null
        return Stamp(
            manifestTime = manifest.lastModified(), manifestSize = manifest.length(),
            indexTime = index.lastModified(), indexSize = index.length(),
            measureTime = measure.lastModified(), measureSize = measure.length(),
        )
    }

    /** 摘要：`magic + 三源戳 + 合并结果全量（含每段文件的相对路径）`。写临时文件再 rename，防半截。 */
    private fun writeCache(dir: File, catalog: AssetCatalog) {
        val stamp = stampOf(dir) ?: return
        val tmp = File(dir, "$CACHE_NAME.tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 1 shl 16)).use { out ->
            out.writeInt(CACHE_MAGIC)
            out.writeInt(CACHE_ALGO)
            out.writeLong(stamp.manifestTime); out.writeLong(stamp.manifestSize)
            out.writeLong(stamp.indexTime); out.writeLong(stamp.indexSize)
            out.writeLong(stamp.measureTime); out.writeLong(stamp.measureSize)
            out.writeInt(catalog.canvasWidth); out.writeInt(catalog.canvasHeight)
            writeBox(out, catalog.body)
            writeBox(out, catalog.unionCrop)
            out.writeInt(catalog.clips.size)
            for (c in catalog.clips) {
                out.writeUTF(c.id); out.writeUTF(c.group); out.writeUTF(c.name)
                out.writeDouble(c.fps); out.writeInt(c.frames); out.writeDouble(c.stride)
                out.writeInt(c.curve.size)
                for (v in c.curve) out.writeDouble(v)
                out.writeUTF(c.path)
                writeBox(out, c.crop)
                out.writeBoolean(c.noMirror)
                out.writeInt(c.keyEvery)
                // synthetic 必须进缓存：它是"这条是不是引擎占位副本"的**唯一**判据。
                // 漏掉它，缓存命中的那份 catalog 会把副本当真实动作（实测：动作数 85 变 86）。
                out.writeBoolean(c.synthetic)
                // 25,000 条路径如果一条一个 UTF 会抬高解析成本，这里用 '\n' 拼成一个串。
                out.writeUTF(c.files.joinToString("\n"))
            }
        }
        if (!tmp.renameTo(File(dir, CACHE_NAME))) {
            tmp.delete()
        }
    }

    private fun readCache(
        cacheFile: File,
        stamp: Stamp,
        builtin: AssetCatalog,
        assets: AssetManager,
    ): MergedBuiltin? {
        val dir = cacheFile.parentFile ?: return null
        DataInputStream(BufferedInputStream(FileInputStream(cacheFile), 1 shl 16)).use { input ->
            if (input.readInt() != CACHE_MAGIC) return null
            if (input.readInt() != CACHE_ALGO) return null // 算法变了 ⇒ 旧摘要一律作废
            val cached = Stamp(
                manifestTime = input.readLong(), manifestSize = input.readLong(),
                indexTime = input.readLong(), indexSize = input.readLong(),
                measureTime = input.readLong(), measureSize = input.readLong(),
            )
            if (!cached.matches(stamp)) return null
            input.readInt() // canvasWidth：尺子一律用内置的，缓存值只作校验位
            input.readInt()
            readBox(input) // body：同上，故意不用缓存
            readBox(input)
            val count = input.readInt()
            if (count <= 0) return null
            val clips = ArrayList<ClipSpec>(count)
            repeat(count) {
                val id = input.readUTF()
                val group = input.readUTF()
                val name = input.readUTF()
                val fps = input.readDouble()
                val frames = input.readInt()
                val stride = input.readDouble()
                val curveSize = input.readInt()
                val curve = if (curveSize == 0) emptyList() else ArrayList<Double>(curveSize).also { list ->
                    repeat(curveSize) { list.add(input.readDouble()) }
                }
                val path = input.readUTF()
                val crop = readBox(input)
                val noMirror = input.readBoolean()
                val keyEvery = input.readInt()
                val filesText = input.readUTF()
                val synthetic = input.readBoolean()
                val files = if (filesText.isEmpty()) emptyList() else filesText.split('\n')
                clips += ClipSpec(
                    id = id, group = group, fps = fps, frames = frames, stride = stride,
                    curve = curve, path = path, crop = crop, noMirror = noMirror,
                    files = files, keyEvery = keyEvery, name = name, synthetic = synthetic,
                )
            }
            // body / canvas 一律取当前内置的：内置素材一随 APK 升级就变，缓存里的旧值不能当真相。
            val catalog = AssetCatalog(
                canvasWidth = builtin.canvasWidth,
                canvasHeight = builtin.canvasHeight,
                body = builtin.body,
                head = builtin.head,
                unionCrop = WindowGeometry.union(clips),
                clips = clips,
                phrases = builtin.phrases,
            )
            return MergedBuiltin(catalog, CompositeFrameSource(assets, dir))
        }
    }

    private fun writeBox(out: DataOutputStream, box: SourceBox) {
        out.writeDouble(box.left); out.writeDouble(box.top)
        out.writeDouble(box.right); out.writeDouble(box.bottom)
    }

    private fun readBox(input: DataInputStream): SourceBox =
        SourceBox(input.readDouble(), input.readDouble(), input.readDouble(), input.readDouble())
}
