package com.bigfish.dshpet.reset

import androidx.annotation.StringRes
import com.bigfish.dshpet.R
import java.io.File

/**
 * 一条**会真的被删掉**的路径（白名单的一项）。
 *
 * `key` 进 journal，[label] 只给界面/失败列表用。
 * `characters` 整目录是一条 target（一次删干净），界面上拆成"形象 / 动作素材包"两行，
 * 见 [ResetPlan.rows]。
 */
data class ResetTarget(
    val key: String,
    val file: File,
    @StringRes val label: Int,
)

/** 确认页上的一行：人话名 + 数量 + 体积。 */
data class ResetRow(
    val key: String,
    @StringRes val label: Int,
    /** 0 = 这一行不显示数量（例如"应用设置"）。 */
    val count: Int,
    val bytes: Long,
)

/**
 * 重置的**唯一清单来源**：删哪些、界面上怎么列、哪些是"不认识的数据"。
 *
 * ## 为什么是枚举而不是"清空整个 filesDir"
 * 清空整个目录会把"我们还没见过的东西"一起删掉（比如将来新增的某类数据）。
 * 这里只删白名单，白名单外的一级项一律**只报告不删**，见 [unknownTopLevel]。
 *
 * ## 白名单从哪来
 * 2026-12-04 由 `grep filesDir` + 各 store 的目录常量两路枚举得出（SPEC §1 有全表）。
 * 新增一类落盘数据时，必须同步加进 [KNOWN_TOP_LEVEL] 与 [targets]，
 * 否则 `AppResetCoverageTest` 会把源码里出现、这里没有的一级目录抓出来。
 *
 * 本对象只碰 [File]，JVM 单测可跑真文件（`AppResetPlanTest`）。
 */
object ResetPlan {

    /** 重置自己的记账文件：**不在白名单里**，最后一步才删（见 `AppResetJournal`）。 */
    const val JOURNAL = ".reset-journal.json"

    /**
     * [targets] 可能删到的全部一级项（13 个目录 + 1 个根文件）。
     * 单测的下界断言拿它防"枚举不到任何东西却全绿"。
     */
    val KNOWN_TOP_LEVEL: List<String> = listOf(
        "settings",
        "characters",
        "config",
        "interaction",
        "images",
        "audio",
        "background",
        "custom_voices",
        "tts_models",
        "builtin_voice",
        "dress",
        "plugins",
        "diag",
        // dsh241：天气运行时状态（`weather/state.json`）与联网缓存（`weather.json` 在根上，
        // 属 `weather` 这一族）——重置必须能清掉，否则"重置后还记着上次播报时刻"。
        "weather",
        "actions.json",
    )

    /**
     * 白名单外**故意忽略**的一级项：不删，也**不在确认页报「未识别」**。
     *
     * 为什么需要它：`files/` 里本来就有几项不是我们的业务数据。若把它们算成"不认识的数据"，
     * 用户点完重置会看到「另有 4 项不会删除」——功能全对，但**界面在说假话**
     * （用户读到的是"没清干净"）。忽略 ≠ 认可，只是不归重置管。
     *
     * 两类来源：
     * 1. **AndroidX ProfileInstaller**（`profileInstalled`、`profileinstaller_*.dat`）：
     *    每次安装/覆盖安装都会被重写（真机 mtime = APK 安装时刻）。删了也会回来，
     *    报出来只会制造噪音。前缀一起忽略，因为该库升级会换文件名。
     * 2. **2026-11 调试期残留**（`pad.txt`、空目录 `tts_off/`，权限 666/777、源码 grep 0 命中）：
     *    **先只过滤、不删** —— 来源不明，删别人（adb/脚本）写的文件风险大于收益。
     *    等确认它们确实无主之后，再把它们挪进 [KNOWN_TOP_LEVEL]（那是另一批的事，别顺手做）。
     *
     * ⚠️ 与 [KNOWN_TOP_LEVEL] 互斥（有单测）：这里的项**不参与删除**，
     * 也不要往 [KNOWN_TOP_LEVEL] 里加源码里不存在的名字（双向守卫会红）。
     */
    val IGNORED_TOP_LEVEL: List<String> = listOf(
        "profileInstalled",
        "profileinstaller_profileWrittenFor_lastUpdateTime.dat",
        "pad.txt",
        "tts_off",
    )

    /** 同库升级会换文件名，按前缀整族忽略（见 [IGNORED_TOP_LEVEL] 的说明）。 */
    private val IGNORED_PREFIXES: List<String> = listOf("profileinstaller_")

    /** 要删的路径：只返回**当前存在**的项，顺序固定（删 settings 在前，chars 在后，无所谓：互不包含）。 */
    fun targets(filesDir: File): List<ResetTarget> = buildList {
        fun dir(key: String, name: String, @StringRes label: Int) {
            val f = File(filesDir, name)
            if (f.isDirectory) add(ResetTarget(key, f, label))
        }

        dir("settings", "settings", R.string.reset_item_settings)
        dir("characters", "characters", R.string.reset_item_characters)
        dir("config", "config", R.string.reset_item_config)
        dir("interaction", "interaction", R.string.reset_item_legacy)
        dir("images", "images", R.string.reset_item_images)
        dir("audio", "audio", R.string.reset_item_audio)
        dir("background", "background", R.string.reset_item_background)
        dir("custom_voices", "custom_voices", R.string.reset_item_voices)
        dir("tts_models", "tts_models", R.string.reset_item_models)
        dir("builtin_voice", "builtin_voice", R.string.reset_item_builtin_voice)
        dir("dress", "dress", R.string.reset_item_dress)
        dir("plugins", "plugins", R.string.reset_item_plugins)
        dir("diag", "diag", R.string.reset_item_diag)
        dir("weather", "weather", R.string.reset_item_weather)
        val legacyActions = File(filesDir, "actions.json")
        if (legacyActions.isFile) {
            add(ResetTarget("actions.json", legacyActions, R.string.reset_item_legacy))
        }
    }

    /**
     * 确认页的清单（只列存在的项）。
     *
     * `characters/` 拆两行：`shenshen`（官方动作素材包，不在形象列表里但占体积最大）
     * 与其余（第三方形象 + 登记簿/半成品目录，体积用"总 − 动作包"算，保证合计等于实际释放量）。
     */
    fun rows(filesDir: File): List<ResetRow> = buildList {
        fun row(key: String, label: Int, file: File, count: Int = 0) {
            if (!file.exists()) return
            val bytes = bytesOf(file)
            // dsh339：**0 字节且计数为 0** 的行不列（2026-12-04 验收折中项）。
            // 起因：`tts_models/` 空目录在清单里显示「音色包 0 B」——删了释放不了任何东西，
            // 还占一行让用户以为有东西可清。判据是"体积与计数都为 0"，所以
            // "0 字节文件但确实有 N 个"（count>0）仍然列出：那是真东西，只是很小。
            if (bytes == 0L && count == 0) return
            add(ResetRow(key, label, count, bytes))
        }

        row("settings", R.string.reset_item_settings, File(filesDir, "settings"))

        val characters = File(filesDir, "characters")
        if (characters.isDirectory) {
            val pack = File(characters, "shenshen")
            val packBytes = if (pack.isDirectory) bytesOf(pack) else 0L
            val remaining = bytesOf(characters) - packBytes
            val skins = characters.listFiles()
                ?.filter { it.isDirectory && !it.name.startsWith(".") && it.name != "shenshen" }
                ?.size
                ?: 0
            if (skins > 0 || remaining > 0L) {
                add(ResetRow("characters", R.string.reset_item_skins, skins, remaining))
            }
            if (pack.isDirectory && packBytes > 0L) {
                add(ResetRow("action_pack", R.string.reset_item_action_pack, 1, packBytes))
            }
        }

        row("config", R.string.reset_item_config, File(filesDir, "config"))

        val legacy = File(filesDir, "interaction")
        val legacyActions = File(filesDir, "actions.json")
        val legacyBytes = bytesOf(legacy) + bytesOf(legacyActions)
        // 同上：0 字节的残留不列（存在但删了不释放任何东西）。
        if ((legacy.isDirectory || legacyActions.isFile) && legacyBytes > 0L) {
            add(
                ResetRow(
                    "legacy",
                    R.string.reset_item_legacy,
                    0,
                    legacyBytes,
                ),
            )
        }

        row("images", R.string.reset_item_images, File(filesDir, "images"), filesIn(File(filesDir, "images")))
        row("audio", R.string.reset_item_audio, File(filesDir, "audio"), filesIn(File(filesDir, "audio")))
        row("background", R.string.reset_item_background, File(filesDir, "background"), filesIn(File(filesDir, "background")))
        row(
            "custom_voices",
            R.string.reset_item_voices,
            File(filesDir, "custom_voices"),
            filesIn(File(filesDir, "custom_voices")),
        )
        row(
            "tts_models",
            R.string.reset_item_models,
            File(filesDir, "tts_models"),
            dirsIn(File(filesDir, "tts_models")),
        )
        row("builtin_voice", R.string.reset_item_builtin_voice, File(filesDir, "builtin_voice"))
        row(
            "dress",
            R.string.reset_item_dress,
            File(filesDir, "dress"),
            filesIn(File(File(filesDir, "dress"), "packs"), ext = "json"),
        )
        row(
            "plugins",
            R.string.reset_item_plugins,
            File(filesDir, "plugins"),
            dirsIn(File(File(filesDir, "plugins"), "libs")),
        )
        row("diag", R.string.reset_item_diag, File(filesDir, "diag"))
        // dsh241：`files/weather/state.json` 是**运行时状态**，不是用户设置 ⇒
        // **只有全选才清，部分删不碰**（与 `settings/pet.json` 同一条规矩：部分删不许动用户配置，
        // 运行时状态更不该被某个单项带掉）。所以这里**不出行**，只在 `targets()` 里跟全选走。
    }

    /** 234：确认页当前可勾选的 key（与 [rows] 一一对应）。 */
    fun selectableKeys(filesDir: File): Set<String> = rows(filesDir).map { it.key }.toSet()

    data class Selection(
        val keys: Set<String>,
        val targets: List<ResetTarget>,
        val full: Boolean,
        val bytes: Long,
    )

    /**
     * 234：把用户勾选的 row key 映射成真实 target。
     *
     * 关键边界：
     * - settings 只能跟全选走；部分勾选含 settings 直接拒绝（UI 已置灰，这里是第二道）。
     * - characters 只删第三方目录（shenshen 归 action_pack），并连坐这些皮肤的 config。
     * - full 走原有 [targets]，保持全清逐字节不变。
     */
    fun selection(filesDir: File, keys: Set<String>): Selection? {
        if (keys.isEmpty()) return null
        val allKeys = selectableKeys(filesDir)
        // dsh339：**不能省这个 isNotEmpty()**。`rows()` 会过滤 0 字节项，所以"目录全是空的"
        // 时 allKeys 为空，而 `containsAll(空集)` 恒真 ⇒ 任何一次局部选都会被判成全选，
        // 直接走 `targets()`（settings 全清 + 清单顺序），把用户选的那一项以外的也算了进去。
        val full = allKeys.isNotEmpty() && keys.containsAll(allKeys)
        if ("settings" in keys && !full) return null
        if (full) {
            val targets = targets(filesDir)
            return Selection(keys, targets, full = true, bytes = targets.sumOf { bytesOf(it.file) })
        }
        val out = ArrayList<ResetTarget>()
        fun add(key: String, file: File, label: Int) {
            if (file.exists()) out += ResetTarget(key, file, label)
        }
        // 图片/录音/背景的文件被配置引用；删任一项都连坐 config 与池子，避免 URI 悬空。
        val contentKeys = keys.any { it in setOf("images", "audio", "background") }
        // config 整目录只加**一次**：`config` 勾选与 contentKeys 连坐是同一条路径。
        // （dsh338 修：原来两条 if 各 add 一次 ⇒ 同一目录被当成两个 target，
        //  `removedCount` 虚高 1，界面还会把重复项说成"含连带"，等于计数继续骗人。）
        if ("config" in keys || contentKeys) add("config", File(filesDir, "config"), R.string.reset_item_config)
        if ("characters" in keys) {
            val root = File(filesDir, "characters")
            root.listFiles()?.forEach { child ->
                if (child.name != "shenshen") out += ResetTarget("characters", child, R.string.reset_item_skins)
            }
            // 形象配置跟着形象走，避免 config/<skinId> 悬空。
            // 但 config 整目录已经在上面入列时不再逐个加：父子同时入列会让同一份字节被算两遍，
            // 而且子项本来就被父目录覆盖（删起来也会先删父再删已不存在的子）。
            if (!("config" in keys || contentKeys)) {
                File(filesDir, "config").listFiles()?.forEach { child ->
                    if (child.name != "__builtin__") {
                        out += ResetTarget("characters", child, R.string.reset_item_config)
                    }
                }
            }
        }
        if ("action_pack" in keys) add("action_pack", File(filesDir, "characters/shenshen"), R.string.reset_item_action_pack)
        if ("legacy" in keys) {
            add("legacy", File(filesDir, "interaction"), R.string.reset_item_legacy)
            add("legacy", File(filesDir, "actions.json"), R.string.reset_item_legacy)
        }
        if ("images" in keys) add("images", File(filesDir, "images"), R.string.reset_item_images)
        if ("audio" in keys) add("audio", File(filesDir, "audio"), R.string.reset_item_audio)
        if ("background" in keys) add("background", File(filesDir, "background"), R.string.reset_item_background)
        if ("custom_voices" in keys) add("custom_voices", File(filesDir, "custom_voices"), R.string.reset_item_voices)
        if ("tts_models" in keys) add("tts_models", File(filesDir, "tts_models"), R.string.reset_item_models)
        if ("builtin_voice" in keys) add("builtin_voice", File(filesDir, "builtin_voice"), R.string.reset_item_builtin_voice)
        if ("dress" in keys) add("dress", File(filesDir, "dress"), R.string.reset_item_dress)
        if ("plugins" in keys) add("plugins", File(filesDir, "plugins"), R.string.reset_item_plugins)
        if ("diag" in keys) add("diag", File(filesDir, "diag"), R.string.reset_item_diag)
        // 天气运行时状态**不参与部分删除**（同 settings：只有全选才清，见 rows() 的注释）。
        return Selection(keys, out, full = false, bytes = out.sumOf { bytesOf(it.file) })
    }
    /**
     * 白名单外、忽略清单外的一级项：只报告、不删。
     */
    fun unknownTopLevel(filesDir: File): List<String> {
        val names = filesDir.list() ?: return emptyList()
        return names.filter { name ->
            !name.startsWith(JOURNAL) &&
                name !in KNOWN_TOP_LEVEL &&
                name !in IGNORED_TOP_LEVEL &&
                IGNORED_PREFIXES.none { prefix -> name.startsWith(prefix) }
        }.sorted()
    }

    /** 目录/文件的真实体积（删除后能释放的字节数，不含目录自身）。 */
    fun bytesOf(file: File): Long = runCatching {
        if (file.isFile) {
            file.length()
        } else {
            file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }.getOrDefault(0L)

    private fun filesIn(dir: File, ext: String? = null): Int {
        if (!dir.isDirectory) return 0
        return dir.walkTopDown().count { it.isFile && (ext == null || it.extension.equals(ext, ignoreCase = true)) }
    }

    private fun dirsIn(dir: File): Int {
        if (!dir.isDirectory) return 0
        return dir.listFiles()?.count { it.isDirectory && !it.name.startsWith(".") } ?: 0
    }
}
