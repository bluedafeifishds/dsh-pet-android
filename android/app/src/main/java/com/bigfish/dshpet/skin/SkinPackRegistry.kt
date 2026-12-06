package com.bigfish.dshpet.skin

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.arrayField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField

/**
 * 素材包**分卷清单**（dsh191）。
 *
 * 用户 2026-11-20 裁决：素材包照 TTS 那套做 —— 「上传到 GitHub 上和 tts 同一个处理方式」，
 * 也就是**应用内下载**，不再让用户自己去找 zip 手动导入。
 *
 * 这个类只做**解析与算术**，一个字节都不下载（下载在 [SkinPackDownloader]，装包在 [SkinInstaller]）。
 * 清单本身打进 APK 的 `assets/skin/`：只有几 KB，离线也能校验，还省掉一次"清单请求失败"的失败面。
 *
 * ## 为什么清单里要钉 sha256
 *
 * 7 卷共约 1.5GB，任何一卷下一个字节都可能出问题（代理返回 200 的 HTML 错误页、
 * 断流后写入半截、旧缓存串台）。**逐卷按清单校验**是唯一能在"装进去之前"发现问题的位置：
 * 装完再发现就晚了——[SkinInstaller] 已经把 250MB 铺进 characters/ 了。
 *
 * ## 分卷的语义（与 [PartInfo] 同一套）
 *
 * `core` 是**主卷**（带身份与基础动作），`extra1..6` 是**增补卷**（并入已有形象、只加动作）。
 * 所以下载/安装顺序必须是 core → extra1..6，账号上也是这个用词（`卷` 而不是"包"）。
 */
data class PackVolume(
    /** 卷名：`core` / `extra1`…；同时用作本地文件名前缀。 */
    val name: String,
    /** 下载大小（zip 字节数，清单里说的是这个）。 */
    val bytes: Long,
    /** 解开后占用的字节数（官方素材是已压好的帧文件，两个数字往往相等）。 */
    val unpackedBytes: Long,
    /** 64 位小写十六进制。 */
    val sha256: String,
    val url: String,
    /**
     * dsh247：这一卷**带来的动作目录**（相对包目录，如 `anim/random/下五子棋`）。
     *
     * 为什么需要它：用户可能早已用旧入口把动作包装进去了（那时没有"完成标记"）。
     * 判断"这一卷在不在"不能靠标记，要靠**目录里实际有什么** —— 这些目录都在 ⇒ 这一卷装过。
     * 清单里缺这个字段时为空表（旧清单仍能解析，只是退回"只认标记"）。
     */
    val clipDirs: List<String> = emptyList(),
) {
    val isCore: Boolean get() = name.lowercase() in CORE_NAMES

    /** sha256 前 8 位：给用户看的部分——整串太长，报错时只说"哪卷、期望什么、实际什么"。 */
    val shortSha: String get() = sha256.take(8)

    companion object {
        /** 主卷的卷名（与 [PartInfo.isCore] 同一份口径，别各写一套）。 */
        val CORE_NAMES = setOf("core", "base", "main", "full")

        private val SHA256 = Regex("^[0-9a-f]{64}$")

        /**
         * 卷名 → 本地文件名。卷名来自清单，**不能直接当路径用**：
         * 只允许 `[a-z0-9_]`，其余一律替换掉，防 `../` 这类路径穿越。
         */
        fun fileNameOf(name: String): String =
            name.lowercase().map { if (it.isLetterOrDigit() || it == '_') it else '_' }
                .joinToString("")
                .take(32)
                .ifEmpty { "part" } + ".zip"

        fun isSafeSha(value: String): Boolean = SHA256.matches(value)
    }
}

/**
 * 一份素材包的完整计划：7 个分卷 + 总量。
 *
 * `volumes` **保持清单里的顺序**（core 在前），下载与安装都按它走。
 */
data class PackPlan(
    val id: String,
    val name: String,
    val version: String,
    val canvas: List<Int>?,
    val appMin: String?,
    val volumes: List<PackVolume>,
) {
    val core: PackVolume? get() = volumes.firstOrNull { it.isCore }

    /** 增补卷（按清单顺序）。 */
    val extras: List<PackVolume> get() = volumes.filterNot { it.isCore }

    val totalBytes: Long get() = volumes.sumOf { it.bytes }
    val totalUnpackedBytes: Long get() = volumes.sumOf { it.unpackedBytes }

    /**
     * 这份素材包**总共要占多少空间** = 下载的 zip（留在 cache 里，装完才删）
     * + 解压安装后的体积 × 1.5（宪法那条预检，见 [SpaceBudget]）。
     *
     * 用"要先算给用户看"的方式落在这里，而不是散在 UI 里：
     * 1.5 这个倍数是有出处的（《00_Project_Charter.md》第一部分第 1 条），不能靠调用方自觉。
     */
    /**
     * 空间预检要多少。
     *
     * **按"下载期峰值"算，不是把下载量和解压量直接相加**：一卷装完就把它的 zip 删掉
     * （下一卷才下），所以下载缓存里**同时最多只有一卷**；真正长期占地方的是解压后的素材。
     *
     * 峰值 ≈ 最大的一卷 + 解压总量 × 1.5（`SpaceBudget` 的 1.5 是宪法要求的解压预留）。
     * 旧算法（全部 zip 相加）会多要 1.2GB —— 把本来装得下的用户拦在门外。
     */
    fun requiredBytes(): Long =
        (volumes.maxOfOrNull { it.bytes } ?: 0L) + SpaceBudget.requiredBytes(totalUnpackedBytes)
}

/** 解析结论。失败要能说清**为什么**，否则用户只看到"下载不了"。 */
sealed interface RegistryParse {
    data class Ok(val plan: PackPlan) : RegistryParse
    data class Err(val reason: String) : RegistryParse
}

object SkinPackRegistry {

    /** 清单在 APK 里的位置。改文件名要同步改这里（只有一个真源）。 */
    const val ASSET_PATH = "skin/shenshen-2.0.0.registry.json"

    private const val SUPPORTED_SCHEMA = 1

    /** 按 id 取第一份包（当前只有 `shenshen`）。 */
    fun parse(text: String): RegistryParse {
        val root = Json.parseOrNull(text)
            ?: return RegistryParse.Err("清单不是合法 JSON")
        val schema = (root.field("schema") as? JsonValue.Num)?.value?.toInt()
            ?: return RegistryParse.Err("清单没有版本号")
        if (schema != SUPPORTED_SCHEMA) {
            return RegistryParse.Err("清单版本 $schema 不认识（本机只认 $SUPPORTED_SCHEMA）")
        }
        val packs = root.arrayField("packs").orEmpty()
        if (packs.isEmpty()) return RegistryParse.Err("清单里没有素材包")
        val node = packs.first()

        val id = node.stringField("id")?.trim().orEmpty()
        if (id.isEmpty() || !SkinManifest.isSafeId(id)) return RegistryParse.Err("素材包 id 不合法")
        val version = node.stringField("version")?.trim().orEmpty()
        if (version.isEmpty()) return RegistryParse.Err("素材包没有版本号")

        val raw = node.arrayField("parts").orEmpty()
        if (raw.isEmpty()) return RegistryParse.Err("素材包没有分卷")

        val volumes = mutableListOf<PackVolume>()
        for (item in raw) {
            val name = item.stringField("name")?.trim().orEmpty()
            if (name.isEmpty()) return RegistryParse.Err("有分卷没写名字")
            if (volumes.any { it.name == name }) return RegistryParse.Err("分卷重名：$name")
            val bytes = (item.field("bytes") as? JsonValue.Num)?.value?.toLong() ?: -1L
            if (bytes <= 0L) return RegistryParse.Err("分卷 $name 的大小不合法")
            // 官方包两个数字相等；缺 unpacked_bytes 时按下载大小算，别当成 0（0 = 永远够空间）。
            val unpacked = ((item.field("unpacked_bytes") as? JsonValue.Num)?.value?.toLong())
                ?.takeIf { it > 0L } ?: bytes
            val sha = item.stringField("sha256")?.trim()?.lowercase().orEmpty()
            if (!PackVolume.isSafeSha(sha)) return RegistryParse.Err("分卷 $name 的校验值不合法")
            val url = item.stringField("url")?.trim().orEmpty()
            if (!url.startsWith("https://") && !url.startsWith("http://")) {
                return RegistryParse.Err("分卷 $name 的下载地址不是 http(s)")
            }
            // dsh247（可选）：这一卷的动作目录清单。老清单没有这个字段也能解析。
            val clipDirs = item.arrayField("clips").orEmpty()
                .mapNotNull { (it as? JsonValue.Str)?.value?.trim() }
                .filter { it.isNotEmpty() }
            volumes += PackVolume(name, bytes, unpacked, sha, url, clipDirs)
        }
        if (volumes.none { it.isCore }) {
            // 增补卷只能并入已有形象，没有主卷就永远装不上 —— 宁可在这里拒，别让用户下 1.2GB 才发现。
            return RegistryParse.Err("清单里没有主卷（core）")
        }
        // 主卷排最前：清单写错顺序时不能按错序下（先下增补卷会装不上）。
        val ordered = volumes.sortedBy { if (it.isCore) 0 else 1 }.toList()

        val canvas = (node.field("canvas") as? JsonValue.Arr)?.items
            ?.mapNotNull { (it as? JsonValue.Num)?.value?.toInt() }
            ?.takeIf { it.size == 2 && it[0] > 0 && it[1] > 0 }

        return RegistryParse.Ok(
            PackPlan(
                id = id,
                name = node.stringField("name")?.trim()?.takeUnless { it.isEmpty() } ?: id,
                version = version,
                canvas = canvas,
                appMin = node.stringField("app_min")?.trim()?.takeUnless { it.isEmpty() },
                volumes = ordered,
            ),
        )
    }
}
