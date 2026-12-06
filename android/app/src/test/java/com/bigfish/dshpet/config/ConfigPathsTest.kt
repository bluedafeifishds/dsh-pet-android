package com.bigfish.dshpet.config

import com.bigfish.dshpet.skin.SkinManifest
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 每形象配置的路径规则（dsh253）。
 *
 * 关键防的是两件事：
 * ① 配置不能落进 `files/skins/`（那是素材安装目录，会被 `deleteRecursively` 连带删）；
 * ② 内置形象的目录名不能和任何第三方 id 撞。
 */
class ConfigPathsTest {

    private val filesDir = File("/tmp/app-files")

    @Test
    fun builtinConfigLivesInItsOwnReservedDir() {
        assertEquals(
            File(filesDir, "config/__builtin__"),
            ConfigPaths.dirFor(filesDir, null),
        )
        assertEquals(
            "空白 id 也按内置处理",
            ConfigPaths.builtinDir(filesDir),
            ConfigPaths.dirFor(filesDir, "   "),
        )
    }

    @Test
    fun thirdPartyConfigIsNotUnderTheMaterialDirectory() {
        val dir = ConfigPaths.dirFor(filesDir, "self.baie.q")
        assertEquals(File(filesDir, "config/self.baie.q"), dir)
        assertFalse(
            "配置绝不能落在 files/skins（素材目录）下",
            dir.path.replace('\\', '/').contains("/skins/"),
        )
    }

    @Test
    fun theReservedNameCannotBeClaimedAsASkinId() {
        assertFalse(
            "第三方 id 若等于内置配置目录名，两边会互相覆盖",
            SkinManifest.isSafeId(ConfigPaths.BUILTIN_DIR),
        )
        assertFalse("大小写不同也照样撞（双保险）", SkinManifest.isSafeId("__BUILTIN__"))
        assertTrue("正常 id 不受影响", SkinManifest.isSafeId("self.baie.q"))
        assertTrue("普通的 builtin 不是保留字（目录名是 __builtin__）", SkinManifest.isSafeId("builtin"))
    }
}
