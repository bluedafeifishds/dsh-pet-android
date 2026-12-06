package com.bigfish.dshpet.assets.pipeline

import java.io.File

/**
 * 素材/快照的**唯一路径来源**。
 *
 * 为什么必须集中：项目红线要求「所有路径动态获取，绝不写死」。一旦有多处自己拼
 * `filesDir/characters/x/frames`，就会出现「导入写到 A、读却读 B」的错位，
 * 而且 `../` 这类路径穿越只在某个入口校验、另一个入口漏掉。
 *
 * 所以：**任何落盘路径只能从本对象出**，且必须经过 [isSafeRelative]。
 */
object AssetLayout {

    /** 帧文件目录名。 */
    const val FRAME_DIR = "frames"

    /** 元信息文件名。 */
    const val MANIFEST = "manifest.json"

    /** 半成品目录名：写入器先在它里面拼装，最后整目录 rename 上去。 */
    const val STAGING = ".staging"

    /** 被替换下来的旧版本目录（成功后才删）。 */
    const val TRASH = ".trash"

    /** 已装形象清单文件名。 */
    const val REGISTRY = "registry.json"

    /**
     * 「导入进行中」标记目录名（dsh170）。
     *
     * 存在的意义：手机导入 137MB 的 core 卷要几十秒，这期间**随时可能被系统杀掉**
     * （用户切走、锁屏、内存回收、空间不足）。staging→swap 只保证"装完那一刻是原子的"，
     * 保证不了"装到一半被打断时目标目录是干净的"——尤其是**增补卷合并**原地往已装目录里写，
     * 中断就留下"清单说有这段动作、帧只落了一半"的半残形象，**切得过去、点一下就崩**
     * （UB-36 的真根因，用户自己实测确认：core 导入中途中断）。
     *
     * 所以标记必须放在**目标目录之外**（`characters/.installing/<id>`）：
     * 目标目录可能还不存在，写不进去；而标记的生命周期要覆盖整个 install/merge。
     *
     * 判据：**磁盘上绝不允许出现「能被激活、但内容不全」的形象**——
     * 有标记的形象一律不许被 `SkinCatalog.build()` 接受。
     */
    const val INSTALLING = ".installing"

    /** 某个形象的「导入进行中」标记文件。 */
    fun installingMarker(filesDir: File, characterId: String): File =
        File(File(charactersRoot(filesDir), INSTALLING), characterId)

    /** 帧文件名模板：`f_0001.webp`（与 4.4 素材包一致，便于直接对拷）。 */
    private const val FRAME_PATTERN = "f_%04d.webp"

    /** 单条相对路径的长度上限。超过基本可以断定是恶意或坏包。 */
    private const val MAX_PATH_LENGTH = 200

    /**
     * 单段文件名上限。
     *
     * 必须 ≥ 69：内容寻址的文件名是 `<sha256>.webp` = 64 + 1 + 4 = 69 字符。
     * 早期定成 64 会把**我们自己生成的合法文件名**判成非法（已被单测抓到）。
     */
    private const val MAX_SEGMENT_LENGTH = 96

    // ---- 形象包（P3.2） ------------------------------------------------------

    fun charactersRoot(filesDir: File): File = File(filesDir, "characters")

    fun characterRoot(filesDir: File, characterId: String): File =
        File(charactersRoot(filesDir), characterId)

    /** 写入期的工作目录；成功后整目录 rename 到 [characterRoot]。 */
    fun characterStaging(filesDir: File, characterId: String): File =
        File(File(charactersRoot(filesDir), STAGING), characterId)

    /**
     * 替换期停旧版本的"废纸篓"（P3.2 第 3 条：`.staging` → `.trash` 原子替换）。
     *
     * 顺序固定为：新包**完整写好** → 旧目录挪进 `.trash` → 新目录 rename 上来 → 删 `.trash`。
     * 任何一步失败都能把 `.trash` 挪回去，绝不允许"旧删了新的没进来"。
     */
    fun characterTrash(filesDir: File, characterId: String): File =
        File(File(charactersRoot(filesDir), TRASH), characterId)

    /** 已装形象清单（两态：`enabled` 启用 / `activeId` 使用中）。 */
    fun characterRegistry(filesDir: File): File =
        File(charactersRoot(filesDir), REGISTRY)

    /** 一个 clip 的帧目录。`clipDirRel` 来自 part.json 的 `dir` 字段（形如 `anim/idle/待机呼吸休闲`）。 */
    fun clipDir(characterRoot: File, clipDirRel: String): File {
        require(isSafeRelative(clipDirRel)) { "unsafe clip dir: $clipDirRel" }
        return File(characterRoot, clipDirRel)
    }

    fun frameName(index1Based: Int): String {
        require(index1Based >= 1) { "frame index is 1-based, got $index1Based" }
        return FRAME_PATTERN.format(index1Based)
    }

    fun frameFile(clipDir: File, index1Based: Int): File =
        File(clipDir, frameName(index1Based))

    /** 读文件：按相对路径找帧（用于校验阶段，不用于写）。 */
    fun frameIn(characterRoot: File, clipDirRel: String, index1Based: Int): File =
        frameFile(clipDir(characterRoot, clipDirRel), index1Based)


    // ---- 安全 ---------------------------------------------------------------

    /**
     * 包内相对路径是否安全。
     *
     * 拒绝的四类（与 ZIP 四步校验的第 1、4 步对应，两处共用同一判据）：
     * 1. 绝对路径（`/x`、`C:\x`）
     * 2. 上跳（任何 `..` 段）
     * 3. 反斜杠与控制字符（跨平台歧义 + 终端注入）
     * 4. 空段（`a//b`）与超长
     */
    fun isSafeRelative(path: String): Boolean {
        if (path.isEmpty() || path.length > MAX_PATH_LENGTH) return false
        if (path.startsWith('/') || path.startsWith('\\')) return false
        // Windows 盘符（`C:`）在 Android 上不该出现，出现即视为非法
        if (path.length >= 2 && path[1] == ':') return false
        if (path.contains('\\')) return false
        if (path.any { it.code < 0x20 || it.code == 0x7F }) return false

        for (segment in path.split('/')) {
            when {
                segment.isEmpty() -> return false      // a//b
                segment == "." || segment == ".." -> return false
                segment.length > MAX_SEGMENT_LENGTH -> return false
            }
        }
        return true
    }

    /** 扩展名白名单（小写）。导入任何包都只认这三类。 */
    val ALLOWED_EXTENSIONS: Set<String> = setOf("webp", "png", "json")

    fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }

    fun hasAllowedExtension(name: String): Boolean = extensionOf(name) in ALLOWED_EXTENSIONS
}
