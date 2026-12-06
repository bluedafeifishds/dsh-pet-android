package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.Capability
import java.io.File
import java.security.MessageDigest

/**
 * 插件导入：把这个 zip **变成一条登记 + 一目录 dex**。
 *
 * ## 与形象安装（`SkinInstaller`）刻意不同的两点
 *
 * 1. **不覆盖 dex 目录**：先解到 `<id>.staging`，成功后再整目录换过去。
 *    中途失败时磁盘上什么都没有，不会留下"半个插件"（形象那边踩过 UB-36，这里不愿再踩）。
 * 2. **授权不跟着包走**：重装/升级时，`granted` 只保留"**新包还要的**那几条"。
 *    新版不再要某个权限时，那个授权自动失效 —— 否则下次它又要就"白送"了。
 *
 * ## 纯 JVM
 *
 * 不碰 Android（`hostVersionCode` 由调用方注入），所以导入流程能在单测里真跑真 zip。
 */
class PluginInstaller(
    private val filesDir: File,
    private val registry: PluginRegistry,
    private val hostVersionCode: Int,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    enum class Kind { FRESH, UPGRADE, DOWNGRADE, SAME_VERSION }

    data class Plan(
        val kind: Kind,
        val manifest: PluginManifest,
        val existing: PluginRecord?,
        val integrity: String,
        /** 冲突弹窗右上角该写什么（用户看得懂的一句话）。 */
        val reason: String,
    )

    sealed interface Result {
        data class Done(val record: PluginRecord, val upgraded: Boolean) : Result
        data class NeedConfirm(val plan: Plan) : Result
        data class Fail(val error: PluginError, val message: String) : Result
    }

    /**
     * 导入一个插件包。
     *
     * @param acceptUpgrade 用户已经点了「更新」。
     * @param acceptReplace 用户已经点了"同版本重装"（内容不同）。
     */
    fun install(
        zip: File,
        acceptUpgrade: Boolean = false,
        acceptReplace: Boolean = false,
    ): Result {
        // ---- 1. 包安全层 ------------------------------------------------------
        val inspected = when (val report = PluginArchive.inspect(zip)) {
            is PluginResult.Fail -> return Result.Fail(report.error, report.message)
            is PluginResult.Ok -> report.value
        }

        // ---- 2. 语义层 --------------------------------------------------------
        val manifest = when (val parsed = PluginManifest.parse(inspected.manifestText, hostVersionCode)) {
            is PluginResult.Fail -> return Result.Fail(parsed.error, parsed.message)
            is PluginResult.Ok -> parsed.value
        }

        val integrity = sha256Of(zip) ?: return Result.Fail(PluginError.IO, "算不出插件包指纹")
        val existing = registry.current().find(manifest.id)

        val kind = when {
            existing == null -> Kind.FRESH
            manifest.versionCode > existing.versionCode -> Kind.UPGRADE
            manifest.versionCode < existing.versionCode -> Kind.DOWNGRADE
            else -> Kind.SAME_VERSION
        }

        val plan = Plan(
            kind = kind,
            manifest = manifest,
            existing = existing,
            integrity = integrity,
            reason = when (kind) {
                Kind.FRESH -> "新插件：${manifest.name} ${manifest.version}"
                Kind.UPGRADE ->
                    "${existing!!.name}：${existing.version} → ${manifest.version}"
                Kind.DOWNGRADE ->
                    "${existing!!.name} 要降级：${existing.version} → ${manifest.version}（更旧的版本可能有已知问题）"
                Kind.SAME_VERSION ->
                    if (existing?.integrity == integrity) {
                        "${existing!!.name} ${existing.version} 已经装过了"
                    } else {
                        "${existing!!.name} ${existing.version} 内容不同（可能是作者重发了同一个版本号）"
                    }
            },
        )

        // 冲突必须先问过用户：升级/降级/同版本不同内容，一律走确认。
        when (kind) {
            Kind.UPGRADE -> if (!acceptUpgrade) return Result.NeedConfirm(plan)
            Kind.DOWNGRADE -> if (!acceptUpgrade) return Result.NeedConfirm(plan)
            Kind.SAME_VERSION -> if (!acceptReplace) return Result.NeedConfirm(plan)
            Kind.FRESH -> Unit
        }

        // ---- 3. 解包（staging → 换目录）---------------------------------------
        val staging = File(pluginsRoot(), "staging-${manifest.id}")
        val extracted = when (val value = PluginArchive.extract(zip, staging)) {
            is PluginResult.Fail -> return Result.Fail(value.error, value.message)
            is PluginResult.Ok -> value.value
        }

        val dexDir = registry.dexDir(manifest.id)
        dexDir.parentFile?.mkdirs()
        // 先把旧的挪开再换新的：失败时旧插件还能回退（比"删了再装"更安全）。
        val trash = File(pluginsRoot(), "trash-${manifest.id}")
        trash.deleteRecursively()
        if (dexDir.exists() && !dexDir.renameTo(trash)) {
            staging.deleteRecursively()
            return Result.Fail(PluginError.IO, "换不了插件目录（${manifest.id}），先卸载再装")
        }
        if (!staging.renameTo(dexDir)) {
            // 回滚：旧目录放回去，别让用户既没装上新的、又丢了旧的。
            trash.renameTo(dexDir)
            staging.deleteRecursively()
            return Result.Fail(PluginError.IO, "插件没能放到安装目录，已回退到原来的版本")
        }
        trash.deleteRecursively()

        // ⚠️ Android 14+ 拒绝从**可写**的 dex 加载类（`SecurityException: Writable dex file … is not allowed.`，
        // 防运行时代码注入）。解包出来的文件是属主可写，所以装完立刻把 dex 设成只读。
        // 加载侧 `PluginHost.enable` 也会再清一次 —— 那道负责已经装好的旧插件（升级不会重走这里）。
        dexDir.listFiles { file -> file.isFile && file.name.endsWith(".dex", true) }
            ?.forEach { dex -> if (dex.canWrite()) dex.setWritable(false, false) }

        // ---- 4. 登记 ----------------------------------------------------------
        // 授权只保留"新包还要的"那几条（见类注释第 2 条）。
        val keepGranted = existing?.granted.orEmpty()
            .filter { id -> manifest.permissions.any { it == id } }
            .toSet()
        val record = PluginRecord(
            id = manifest.id,
            name = manifest.name,
            version = manifest.version,
            versionCode = manifest.versionCode,
            entryClass = manifest.entryClass,
            capabilities = manifest.capabilities.map { it.id },
            permissions = manifest.permissions,
            reasons = manifest.reasons,
            author = manifest.author,
            description = manifest.description,
            granted = keepGranted,
            // 升级/重装**不自动启用**：插件换了版本，用户该再看一眼它的权限。
            enabled = false,
            installedAt = clock(),
            dexPath = dexDir.path,
            bytes = extracted,
            integrity = integrity,
            settingsCount = manifest.settings.size,
        )
        registry.upsert(record)
        // 升级时**保留**旧设置值（设计稿 3.4）：作者可能只是暂时移除某一项，而界面只渲染
        // 声明过的 key ⇒ 没声明的值不可见也不会被读到（`PluginHost.resolveSettings` 按声明过滤）。
        // 所以这里什么也不做 —— 别"顺手清理"，那会让用户重填一次。
        return Result.Done(record, upgraded = kind != Kind.FRESH)
    }

    /** 撤销一条授权（"一键切断"的单条版；门面每次现查，所以立刻生效）。 */
    /**
     * 按**原始 id** 授权（网络权限的 id 是 `NETWORK:<host>`，枚举装不下域名，所以入口留在这里）。
     *
     * 只接受插件自己申请过的 id：没申请过的一律拒绝，不允许"先授权再让插件偷偷用"。
     */
    fun grantId(pluginId: String, permissionId: String): PluginResult<Unit> {
        val record = registry.current().find(pluginId)
            ?: return PluginResult.Fail(PluginError.LOAD_FAILED, "这个插件已经不在了")
        if (permissionId !in record.permissions) {
            return PluginResult.Fail(PluginError.UNKNOWN_PERMISSION, "这个插件没有申请「$permissionId」")
        }
        registry.setGranted(pluginId, permissionId, true)
        return PluginResult.Ok(Unit)
    }

    /** 按原始 id 撤销（与 [grantId] 对称）。撤销没有"申请过"的限制：能关就一定关得掉。 */
    fun revokeId(pluginId: String, permissionId: String): Boolean {
        val record = registry.current().find(pluginId) ?: return false
        if (permissionId !in record.granted) return true
        registry.setGranted(pluginId, permissionId, false)
        return true
    }

    /** 这个插件声明了哪些能力（详情页展示用）。 */
    fun capabilitiesOf(record: PluginRecord): List<Capability> =
        record.capabilities.mapNotNull { Capability.of(it) }

    /** 这个插件申请的网络域名（授权页要逐个列出来）。 */
    fun networkHostsOf(record: PluginRecord): List<String> =
        record.permissions.mapNotNull { com.bigfish.dshpet.plugin.api.NetworkPermission.hostOf(it) }

    private fun pluginsRoot(): File = File(filesDir, "plugins")

    private fun sha256Of(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
