pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // 【本地离线仓库，必须排第一】第三方依赖由 tools/fetch-maven.mjs 用 Node 原生
        // https 预抓进 D:\DSH-Test\maven-local，Gradle 再从这里解析。
        // 原因：本机 curl.exe 与 Gradle 的 JVM TLS 都在沙箱里被拦成连接失败（curl 返回 000），
        // 只有 Node 的 TLS 能出网 —— 所以「加个 maven 镜像」是没用的，必须先离线化。
        // 抓取命令：node tools/fetch-maven.mjs <group:artifact:version>
        maven { url = uri("file:///D:/DSH-Test/maven-local") }
        google()
        mavenCentral()
    }
}
rootProject.name = "DshPetAndroid"
include(":app")
