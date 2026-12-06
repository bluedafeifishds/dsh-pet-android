package com.bigfish.dshpet.skin

import com.bigfish.dshpet.assets.pipeline.AssetLayout
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.field
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

private const val TAG = "SkinInstaller"

/**
 * 形象包**安装层**（P3.2 第 3 步）。
 *
 * ## 四个防覆盖分支（用户 2026-11-01 逐条拍板）
 * | 已装 | 新包 | 行为 |
 * |---|---|---|
 * | 同 id · 同 version · 同 integrity | — | **拒绝**（`DSKIN_ALREADY_EXISTS`） |
 * | 同 id · 同 version · 不同 integrity | — | **拒绝**，提示升版本 |
 * | 同 id · 更高 version | — | 返回 [Result.NeedConfirm]，用户确认后才装 |
 * | 同 id · 更低 version | — | 返回 [Result.NeedConfirm] 且**默认取消** |
 *
 * ## 原子替换（`.staging` → `.trash`）
 * ```
 * ① 新包完整写进 characters/.staging/<id>/        ← 此时旧版本还在原地，随时可放弃
 * ② 旧目录 rename 到 characters/.trash/<id>/
 * ③ .staging/<id> rename 到 characters/<id>/
 * ④ 删 .trash/<id>
 * ```
 * ②③ 之间任何一步失败都会把 `.trash` 挪回去——**绝不允许"旧删了新的没进来"**。
 * 之所以不用 `deleteRecursively()` 再 rename（旧代码就是这么干的），是因为删除之后
 * 一旦 rename 失败，用户就同时失去了新旧两份。
 *
 * ## 逐文件校验
 * 每个条目落盘时都验 Magic Number（`webp/png/jpg/json`）：挡住"把 apk 改名成 .webp"
 * 这类绕过扩展名白名单的手法。`manifest.json` 由我们自己重写（补推导值与安装元信息），
 * 包里的原文件不落盘。
 */
class SkinInstaller(
    private val filesDir: File,
    private val registry: SkinRegistry,
    /**
     * 可用空间采样（字节）。默认走 [DiskSpace]（StatFs），单测直接注入小数值
     * 就能覆盖「空间不够必须拒收」这条宪法红线，不需要真把磁盘写满。
     */
    private val availableBytes: (File) -> Long = { DiskSpace.availableBytes(it) },
) {

    enum class Kind { FRESH, UPGRADE, DOWNGRADE, SAME_VERSION }

    /** 一次安装的计划：已经校验完、还没动磁盘。确认类分支回给 UI 的就是它。 */
    data class Plan(
        val manifest: SkinManifest,
        val integrity: String,
        val zip: File,
        val report: SkinZip.Report,
        val existing: SkinEntry?,
        val kind: Kind,
        /** 非 null 表示"要用户确认"，UI 直接显示这句。 */
        val confirm: SkinIssue? = null,
        /** dsh152：分卷包的清单（`part.json`）；非 null 时按"主卷/增补卷"分别处理。 */
        val part: PartInfo? = null,
    )

    sealed interface Result {
        data class Done(val entry: SkinEntry, val plan: Plan, val replaced: SkinEntry?) : Result

        data class NeedConfirm(val plan: Plan) : Result

        data class Fail(val issue: SkinIssue) : Result
    }

    /**
     * 安装一个 `.dshskin.zip`。
     *
     * @param acceptUpgrade 用户已确认升级（UI 弹过"确认更新"）
     * @param acceptDowngrade 用户已确认降级（**默认取消**，所以必须显式传 true）
     */
    fun install(
        zip: File,
        acceptUpgrade: Boolean = false,
        acceptDowngrade: Boolean = false,
    ): Result {
        val api = SkinZip(zip)
        val result = installLocked(zip, api, acceptUpgrade, acceptDowngrade)
        // dsh170：**任何**结局（成功 / 失败 / 中途抛）都要清标记，否则一次失败会让该形象
        // 永久不可用。清标记在这里而不是各个 return 点，是为了不漏。
        if (result is Result.Done) {
            AssetLayout.installingMarker(filesDir, result.entry.id).delete()
        }
        return result
    }

    private fun installLocked(
        zip: File,
        api: SkinZip,
        acceptUpgrade: Boolean,
        acceptDowngrade: Boolean,
    ): Result {

        // ---- 1. 安全层 + 语义层 ------------------------------------------------
        val reportResult = api.inspect()
        if (reportResult is SkinResult.Fail) return Result.Fail(reportResult.issue)
        val report = (reportResult as SkinResult.Ok).value

        val textResult = api.readManifest()
        if (textResult is SkinResult.Fail) return Result.Fail(textResult.issue)
        val manifestText = (textResult as SkinResult.Ok).value

        // ---- 1.5 分卷包（dsh152）-----------------------------------------------
        // 官方 4.4 素材包是分卷的：manifest.json 只有两个 box，身份与动作清单在 part.json。
        // 只认 manifest 会在 `id 非法` 那一步整包拒收（用户看到的就是「动作素材装不上」）。
        val part = readPart(api, report)
        val manifestResult = SkinManifest.fromJson(
            manifestText,
            fallbackId = part?.id,
            fallbackVersion = part?.let { PART_VERSION },
            fallbackCanvas = part?.canvas?.takeIf { it.size == 2 }
                ?.let { SkinCanvas(it[0], it[1]) },
        )
        if (manifestResult is SkinResult.Fail) {
            // 分卷包没有 version，用固定版本号兜底；仍失败才是真的坏包。
            return Result.Fail(manifestResult.issue)
        }
        val manifest = (manifestResult as SkinResult.Ok).value

        val integrity = sha256(zip)
            ?: return Result.Fail(SkinIssue(SkinError.IO, "算不出包指纹"))

        // ---- 2. 防覆盖判定 -----------------------------------------------------
        val existing = registry.current().find(manifest.id)
        val order = existing?.let { compareVersions(manifest.version, it.version) } ?: 1
        val kind = when {
            existing == null -> Kind.FRESH
            order > 0 -> Kind.UPGRADE
            order < 0 -> Kind.DOWNGRADE
            else -> Kind.SAME_VERSION
        }

        val plan = Plan(manifest, integrity, zip, report, existing, kind, part = part)

        // dsh253：包自带台词里有未知状态名 ⇒ **必须留痕**（否则又变成"装完字段没了没人知道"）。
        // 不拒收：为一两句台词让整个形象装不上太重；警告同时进导入报告（UI 显示）。
        manifest.phraseWarnings.forEach { warning ->
            Log.w(TAG, "skin ${manifest.id}: $warning")
        }

        // ---- 2.5 空间预检（宪法第一部分第 1 条）--------------------------------
        // 「可用空间 < 解压大小 × 1.5 → 直接拒绝」。放在**确认分支之前**：
        // 让用户先点「确认更新」再告诉他装不下，等于白白羞辱一次。
        when (val space = SpaceBudget.check(report.expandedBytes, availableBytes(filesDir))) {
            is SpaceBudget.Verdict.NotEnough -> return Result.Fail(
                SkinIssue(
                    SkinError.NO_SPACE,
                    "解压需要 ${SpaceBudget.megabytes(space.requiredBytes)}（已按 1.5 倍余量计），" +
                        "当前可用 ${SpaceBudget.megabytes(space.availableBytes)}",
                ),
            )

            SpaceBudget.Verdict.Ok, SpaceBudget.Verdict.Unknown -> Unit
        }

        // ---- 2.6 增补卷（dsh152）：只并入已装的主卷，不覆盖用户现有形象 ----------
        // 官方 shenshen 素材包是「core + extra1..extra6」七卷，每卷都声明**同一个 id**。
        // 若走"同 id 同版本 → 已存在"的旧分支，第 2~7 卷全部会被拒——这正是用户说的
        // 「剩下的动作素材没有装上去」。
        if (part != null && !part.isCore) {
            if (existing == null) {
                return Result.Fail(
                    SkinIssue(
                        SkinError.IO,
                        "这是增补包（${part.parts.joinToString("/")}），请先装主包再装它",
                    ),
                )
            }
            return mergeAddon(api, plan, existing, part)
        }

        when (kind) {
            Kind.SAME_VERSION -> {
                val sameContent = existing?.integrity == integrity
                return Result.Fail(
                    SkinIssue(
                        SkinError.ALREADY_EXISTS,
                        if (sameContent) {
                            "${manifest.id} ${manifest.version} 已经装过了"
                        } else {
                            "${manifest.id} ${manifest.version} 已存在但内容不同，请改版本号后重新打包"
                        },
                    ),
                )
            }

            Kind.UPGRADE -> if (!acceptUpgrade) {
                return Result.NeedConfirm(
                    plan.copy(
                        confirm = SkinIssue(
                            SkinError.CONFIRM_UPDATE,
                            "${existing?.version} → ${manifest.version}（${manifest.name}）",
                        ),
                    ),
                )
            }

            Kind.DOWNGRADE -> if (!acceptDowngrade) {
                return Result.NeedConfirm(
                    plan.copy(
                        confirm = SkinIssue(
                            SkinError.CONFIRM_DOWNGRADE,
                            "${existing?.version} → ${manifest.version}（默认取消）",
                        ),
                    ),
                )
            }

            Kind.FRESH -> Unit
        }

        // ---- 3. 落盘（staging → 原子替换）--------------------------------------
        return extract(plan)
    }

    /** 卸载：删登记 + 删目录。删的正好是使用中的 → 登记回落内置（不拦，用户已确认）。 */
    fun uninstall(id: String): SkinResult<Unit> {
        val dir = AssetLayout.characterRoot(filesDir, id)
        val trash = AssetLayout.characterTrash(filesDir, id)
        registry.remove(id)
        runCatching {
            dir.deleteRecursively()
            trash.deleteRecursively()
        }.onFailure { return SkinResult.Fail(SkinIssue(SkinError.IO, "删除失败：${it.message}")) }
        return SkinResult.Ok(Unit)
    }

    // ---- 内部 ----------------------------------------------------------------

    /**
     * 读分卷清单 `part.json`（dsh152）。
     *
     * 位置：官方包放在根目录；也接受唯一一个任意层级的 `part.json`（有的打包工具会把它塞进
     * 子目录）。读不出来就返回 null，**不影响旧格式包**。
     */
    private fun readPart(api: SkinZip, report: SkinZip.Report): PartInfo? {
        if (report.entries.none { it.name == PartInfo.FILE }) return null
        val temp = runCatching { File.createTempFile("part", ".json") }.getOrNull() ?: return null
        return try {
            val copied = api.copyEntry(
                report.entries.first { it.name == PartInfo.FILE }, temp,
            )
            if (copied is SkinResult.Fail) return null
            PartInfo.fromJson(temp.readText(Charsets.UTF_8))
        } catch (t: Throwable) {
            null
        } finally {
            temp.delete()
        }
    }

    /**
     * 已落盘 `manifest.json` 里 `clips[].frames` 之和 = **应该有多少帧**。
     *
     * `frames` 是包里声明的帧数（0 = 没声明）。返回 0 表示"这一包不声明帧数"，
     * 调用方就该跳过完整性比对 —— 不能把"没声明"当成"应该 0 帧"。
     */
    private fun declaredFramesOf(manifestFile: File): Int {
        if (!manifestFile.isFile) return 0
        val root = runCatching { Json.parse(manifestFile.readText()) }.getOrNull() as? JsonValue.Obj ?: return 0
        val clips = root.field("clips") as? JsonValue.Arr ?: return 0
        return clips.items.sumOf { item ->
            val obj = item as? JsonValue.Obj ?: return@sumOf 0
            (obj.field("frames") as? JsonValue.Num)?.value?.toInt()?.coerceAtLeast(0) ?: 0
        }
    }

    /**
     * 统计一个已装形象目录里的**素材文件**：`(文件数, 字节之和)`。
     *
     * ## 口径定死在这里（改之前先读）
     *
     * - **只算素材文件**（[MATERIAL_SUFFIXES]）；`manifest.json` / `move_strides.json` 这类
     *   元数据**不算** —— 界面上写「N 个文件」时，用户理解的是"多少张动作帧"，
     *   把清单文件算进去就变成了对不上帧数的假数字；
     * - **是字节之和，不是磁盘占用**：不含 4K 块对齐（25k 个小文件会差 ~50MB）、不含目录项。
     *   "占多少空间"是另一个量，混进同一个字段以后每次都要解释"为什么显示 1.4GB 但只少了 1.35GB"；
     * - 跳过 `.installing` / `.trash` / `.staging` 目录与临时文件。
     *
     * 25k 个 `stat` 在手机上是 1~3 秒量级，所以只在**装包结束**时调（那时候本来就在做 IO）。
     */
    private fun measureMaterial(root: File): Pair<Int, Long> {
        var files = 0
        var bytes = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                val name = child.name
                if (child.isDirectory) {
                    if (name == AssetLayout.INSTALLING || name == ".trash" || name == ".staging") continue
                    stack.addLast(child)
                    continue
                }
                if (!child.isFile) continue
                if (name.endsWith(".tmp") || name.endsWith(".part")) continue
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext !in MATERIAL_SUFFIXES) continue
                files++
                bytes += child.length()
            }
        }
        return files to bytes
    }

    /**
     * 把增补卷并进已装的主卷（dsh152）。
     *
     * 三条规矩：
     * 1. **只加不覆盖**：目标目录里已存在的文件一律跳过（同一卷重复导入是幂等的）；
     * 2. 新动作按 `dir` 去重后**追加**到已装 manifest 的 `clips[]`，已有动作顺序不动；
     * 3. 登记簿的 `fileCount`/`bytes` 累加，**版本号保持不变**——增补卷不是升级。
     */
    private fun mergeAddon(
        api: SkinZip,
        plan: Plan,
        existing: SkinEntry,
        part: PartInfo,
    ): Result {
        val target = AssetLayout.characterRoot(filesDir, existing.id)
        if (!target.isDirectory) {
            return Result.Fail(SkinIssue(SkinError.IO, "已装形象目录不见了，请重新装主包"))
        }
        val manifestFile = File(target, AssetLayout.MANIFEST)
        val root = runCatching { Json.parse(manifestFile.readText()) }.getOrNull()
            as? JsonValue.Obj
            ?: return Result.Fail(SkinIssue(SkinError.IO, "已装形象的清单读不出来"))

        val oldClips = (root.field("clips") as? JsonValue.Arr)?.items
            ?.mapNotNull { ClipDecl.of(it) }
            .orEmpty()
        val known = oldClips.map { it.dir }.toHashSet()

        // ---- dsh169 自检：先验完再拷 -------------------------------------------
        // 必须在**任何文件落到目标目录之前**做完，失败时磁盘上什么都没变。
        // 反过来的做法（边拷边验、失败再回滚）要处理"哪些文件是我刚拷的"，
        // 一旦回滚漏一个就留下"清单多一条、帧少一截"的半残形象 —— 正是要堵的那类事故。
        val added = part.clips.filter { it.dir !in known }
        SkinIntegrity.firstProblemInZip(plan.report.payload.map { it.name }, added)?.let { problem ->
            return Result.Fail(SkinIssue(SkinError.IO, "这个包的动作不完整——$problem"))
        }

        // dsh170：合并是**原地往已装目录里写**，中途被打断就会留下半残（用户遇到的正是这条）。
        // 标记覆盖整个写入窗口；只有走到 Done / Fail 才清 —— 进程被杀时它留下，形象即被拒用。
        markInstalling(existing.id)

        var bytes = 0L
        var files = 0
        try {
            for (entry in plan.report.payload) {
                if (entry.name == SkinZip.MANIFEST || entry.name == PartInfo.FILE) continue
                val dst = File(target, entry.name)
                if (dst.exists()) continue
                val copied = api.copyEntry(entry, dst)
                if (copied is SkinResult.Fail) return Result.Fail(copied.issue)
                bytes += (copied as SkinResult.Ok).value
                files++
                val head = api.readHead(entry)
                if (head is SkinResult.Ok && !SkinZip.magicMatches(entry.name, head.value)) {
                    return Result.Fail(
                        SkinIssue(SkinError.ENTRY_MAGIC, "文件头不对：${entry.name.take(80)}"),
                    )
                }
            }

            val fields = root.fields.toMutableMap()
            fields["clips"] = JsonValue.Arr((oldClips + added).map { it.toJson() })
            fields["fileCount"] = JsonValue.Num((existing.fileCount + files).toDouble())
            fields["bytes"] = JsonValue.Num((existing.bytes + bytes).toDouble())
            fields["installedAt"] = JsonValue.Num(System.currentTimeMillis().toDouble())
            writeAtomically(manifestFile, Json.write(JsonValue.Obj(fields)))

            // **重算，不累加**（2026-11-20）：旧写法是 `existing.fileCount + files`，
            // 而上面循环里 `if (dst.exists()) continue` 跳过的文件不计入 `files` ——
            // 于是"重复装同一卷 / 与主卷有重叠"时这两个数只会越记越小（实测 7 卷装完后
            // 记成 22,588 个文件 / 1,311,213,630 字节，实际是 25,423 帧 / 1,484,474,520 字节）。
            // 重算是幂等的：装多少次、跳多少个已存在文件，结果都一样。
            // **不要"优化"回累加** —— 累加要求每条跳过路径都记得计数，漏一条就错，且错得看不出来。
            val material = measureMaterial(target)
            // **完整性断言（2026-11-20）**：重算只回答"目录里有什么"，不回答"该有的都在不在"。
            // 没有这一句时有一条裸奔路径：用户第一次装主卷装到一半中断（UB-36 那种），
            // 下次 `ALREADY_EXISTS` 判"已有这一卷"→ 跳过下载不补 → 重算把残缺数记成成功。
            val declared = declaredFramesOf(manifestFile)
            if (declared > 0 && material.first < declared) {
                return Result.Fail(
                    SkinIssue(
                        SkinError.IO,
                        "这一卷的文件不完整：清单写着 $declared 帧，本机只有 ${material.first} 帧；" +
                            "点「继续下载」重装这一卷",
                    ),
                )
            }
            val entry = existing.copy(
                fileCount = material.first,
                bytes = material.second,
            )
            registry.upsert(entry)
            clearInstalling(existing.id)
            return Result.Done(entry, plan, null)
        } catch (t: Throwable) {
            clearInstalling(existing.id)
            return Result.Fail(
                SkinIssue(SkinError.IO, "${t.javaClass.simpleName}: ${t.message.orEmpty().take(120)}"),
            )
        }
    }

    /**
     * 打「导入进行中」标记（dsh170）。
     *
     * 写在**目标目录之外**（`characters/.installing/<id>`），因为目标目录可能还不存在。
     * 进程被杀 / 空间耗尽时 `finally` 不会执行，标记就留下来了 —— 这正是我们要的：
     * 下次启动 `SkinCatalog.build()` 看到标记就**拒绝接受这个形象**，
     * 用户看到的是"切换失败"而不是"切过去点一下就崩"。
     */
    private fun markInstalling(id: String) {
        val marker = AssetLayout.installingMarker(filesDir, id)
        runCatching {
            marker.parentFile?.mkdirs()
            marker.writeText(id)
        }
    }

    private fun clearInstalling(id: String) {
        runCatching { AssetLayout.installingMarker(filesDir, id).delete() }
    }

    /**
     * 原子写一份 JSON（`.part` → fsync → rename）。
     *
     * 为什么合并增补卷必须原子：manifest 是"这个形象有哪些动作"的唯一真源，写到一半被杀
     * 就会留下"清单说 14 段、帧只落一半"的半残形象，而且**不会报错**——用户看到的是
     * 某些动作点了没反应。宪法第一部分第 10 条对持久化的要求同样适用于这里。
     */
    private fun writeAtomically(target: File, text: String) {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "${target.name}.part")
        FileOutputStream(part).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        val moved = runCatching {
            Files.move(
                part.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.isSuccess
        if (moved) return
        // 极少数文件系统不支持 ATOMIC_MOVE：退化成「复制 + 删临时文件」（与 AtomicJsonStore 同口径）。
        runCatching {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
    }

    private fun extract(plan: Plan): Result {
        // dsh170：标记覆盖整个落盘窗口。extract 本身是 staging→swap 的原子流程，
        // 但「swap 成功、registry.upsert 之前被杀」仍会留下"目录在、登记没更新"的错位，
        // 而 merge 那条路是原地写、更需要它。成功与失败都会清；只有被杀才留下。
        markInstalling(plan.manifest.id)
        val result = extractInner(plan)
        clearInstalling(plan.manifest.id)
        return result
    }

    private fun extractInner(plan: Plan): Result {
        val manifest = plan.manifest
        val api = SkinZip(plan.zip)
        val staging = AssetLayout.characterStaging(filesDir, manifest.id)
        val target = AssetLayout.characterRoot(filesDir, manifest.id)
        val trash = AssetLayout.characterTrash(filesDir, manifest.id)

        staging.deleteRecursively()
        if (!staging.mkdirs()) {
            return Result.Fail(SkinIssue(SkinError.IO, "建不了临时目录：${staging.path}"))
        }

        var bytes = 0L
        var files = 0

        try {
            for (entry in plan.report.payload) {
                // 包里的 manifest / part.json 都不落盘：我们写自己那份（推导值 + 动作清单）。
                // part.json 只用来在**安装这一刻**提供身份与动作表，落盘会让"装完之后改动作"
                // 出现两个真源（clip 归属到底以谁为准）。
                if (entry.name == SkinZip.MANIFEST || entry.name == PartInfo.FILE) continue

                val dst = File(staging, entry.name)
                val copied = api.copyEntry(entry, dst)
                if (copied is SkinResult.Fail) {
                    staging.deleteRecursively()
                    return Result.Fail(copied.issue)
                }
                bytes += (copied as SkinResult.Ok).value
                files++

                val head = api.readHead(entry)
                if (head is SkinResult.Ok && !SkinZip.magicMatches(entry.name, head.value)) {
                    staging.deleteRecursively()
                    return Result.Fail(
                        SkinIssue(SkinError.ENTRY_MAGIC, "文件头不对：${entry.name.take(80)}"),
                    )
                }
            }

            val installedAt = System.currentTimeMillis()
            val extra = linkedMapOf<String, JsonValue>(
                "integrity" to JsonValue.Str(plan.integrity),
                "installedAt" to JsonValue.Num(installedAt.toDouble()),
                "fileCount" to JsonValue.Num(files.toDouble()),
                "bytes" to JsonValue.Num(bytes.toDouble()),
                "source" to JsonValue.Str(plan.zip.name),
            )
            // dsh152：把分卷包声明的动作清单写进**我们自己**的 manifest。
            // 以前这里只写推导值，结果包里 100 段动作一段都不登记（界面只剩空壳）。
            plan.part?.clips?.takeIf { it.isNotEmpty() }?.let { clips ->
                extra["clips"] = JsonValue.Arr(clips.map { it.toJson() })
            }
            // dsh169 自检：在 staging 里、swap 之前验一遍"清单说的动作是不是真有帧"。
            // 放在这里的好处是失败只需删 staging，旧版本**原封不动**还在原地。
            plan.part?.clips?.takeIf { it.isNotEmpty() }?.let { clips ->
                SkinIntegrity.firstProblem(staging, clips)?.let { problem ->
                    staging.deleteRecursively()
                    return Result.Fail(SkinIssue(SkinError.IO, "这个包的动作不完整——$problem"))
                }
            }
            val ours = manifest.toJson(extra = extra)
            File(staging, AssetLayout.MANIFEST).writeText(Json.write(ours), Charsets.UTF_8)

            swap(staging, target, trash)

            // 与合并路径用**同一把尺子**（[measureMaterial]），否则"主卷"和"增补卷"
            // 记出来的数语义不同，用户重装一次数字就跳。
            val material = measureMaterial(target)
            val declared = declaredFramesOf(File(target, AssetLayout.MANIFEST))
            if (declared > 0 && material.first < declared) {
                return Result.Fail(
                    SkinIssue(
                        SkinError.IO,
                        "装出来的文件不完整：清单写着 $declared 帧，落盘只有 ${material.first} 帧",
                    ),
                )
            }
            val entry = SkinEntry(
                id = manifest.id,
                name = manifest.name,
                version = manifest.version,
                // 升级/降级都保留用户原来的启用状态；全新安装默认启用。
                enabled = plan.existing?.enabled ?: true,
                bytes = material.second,
                fileCount = material.first,
                installedAt = installedAt,
                integrity = plan.integrity,
                facing = manifest.facing,
                bodyBox = manifest.bodyBox,
                headBox = manifest.headBox,
                canvas = manifest.effectiveCanvas,
                voiceId = manifest.voiceId,
            )
            registry.upsert(entry)
            return Result.Done(entry, plan, plan.existing)
        } catch (t: Throwable) {
            staging.deleteRecursively()
            return Result.Fail(
                SkinIssue(SkinError.IO, "${t.javaClass.simpleName}: ${t.message.orEmpty().take(120)}"),
            )
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /**
     * 原子替换。**顺序不能换**：先把新包写完整，再动旧的。
     */
    private fun swap(staging: File, target: File, trash: File) {
        trash.deleteRecursively()
        val hadOld = target.exists()
        if (hadOld) {
            trash.parentFile?.mkdirs()
            if (!target.renameTo(trash)) error("旧版本挪不走（${target.path}）")
        }
        if (!staging.renameTo(target)) {
            // 回滚：把旧版本放回去，否则用户新旧两份都没了。
            if (hadOld && !trash.renameTo(target)) {
                error("新版本落不下、旧版本也回不去（旧目录在 ${trash.path}）")
            }
            error("新版本落不下（${staging.path}）")
        }
        trash.deleteRecursively()
    }

    private fun sha256(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    companion object {
        /**
         * 分卷包的兜底版本号（dsh152）。
         *
         * 官方 4.4 素材包**根本没有 version**（`part.json` 里只有 id/name/canvas/fps/clips），
         * 而登记簿与"同版本拒收"逻辑都需要它。取固定值即可：增补卷走 merge 分支、不参与版本
         * 比较；主卷重复导入也是幂等跳过已存在文件。
         */
        const val PART_VERSION = "1.0.0"

        /**
         * 计入「素材文件数 / 字节」的后缀。新增素材格式时**只改这里**。
         * 元数据（`manifest.json` / `move_strides.json`）**不在内** —— 界面上的「N 个文件」
         * 说的是动作帧数，把清单文件算进去反而对不上帧数。
         */
        val MATERIAL_SUFFIXES = setOf("webp", "png", "jpg", "jpeg", "avif", "webm", "mp4")

        /**
         * 版本比较：`0.1.0` vs `0.10.0` 必须比成"-1"（按数字比，不能按字符串比）。
         * `+build` 后缀忽略（语义化版本里它不参与优先级）。
         */
        fun compareVersions(a: String, b: String): Int {
            val pa = a.substringBefore('+').split('.').map { it.trim() }
            val pb = b.substringBefore('+').split('.').map { it.trim() }
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val x = pa.getOrNull(i) ?: "0"
                val y = pb.getOrNull(i) ?: "0"
                val nx = x.toIntOrNull()
                val ny = y.toIntOrNull()
                val cmp = if (nx != null && ny != null) nx.compareTo(ny) else x.compareTo(y)
                if (cmp != 0) return cmp
            }
            return 0
        }
    }
}
