import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// —— DSH-Test 安卓移植分支的构建改造（2026-10-17）——
// 1) 素材默认走 `src/main/assets` 与 `src/main/res`：内容取自官方 release v4.3.1 的
//    `dsh-pet-android-0.2.1.apk`（已生成的帧序列 + 图标 + 点击音，哈希已核对）。
//    上游的 Python 导出管线保留但改为**可选**：加 `-PpetPythonAssets` 才启用，
//    不加时 preBuild 不再依赖它，普通构建不需要 Python/Pillow。
// 2) 测试签名改为仓库内的 `android/debug.keystore`：默认的
//    `%USERPROFILE%/.android/debug.keystore` 在工作区之外，标准沙箱不可写。
val pythonAssets = providers.gradleProperty("petPythonAssets")

android {
    // 二期 v9.0 阶段0：包名定死 com.bigfish.dshpet（阶段1-10 不得变更，阶段10 不重构），
    // SDK 等级按 v9.0 §0.3：minSdk 30（Android 11）/ targetSdk 35 / compileSdk 35。
    namespace = "com.bigfish.dshpet"
    compileSdk = 35
    // DSH-Test 分支：显式钉住工作区里实际存在的 build-tools。
    // build-tools 版本与 compileSdk 相互独立，36.0.0 编译 SDK 35 是官方支持的组合。
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.bigfish.dshpet"
        minSdk = 30
        targetSdk = 35
        versionCode = 272
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // dsh131 瘦身（用户 2026-11-14：「确认 APK 体积降下来」）：
        // 之前四个 ABI 全打（x86 20.2 + x86_64 20.2 + armeabi-v7a 12.5 = 52.9MB 白带的 so），
        // 真机是 arm64，只留它。
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    if (pythonAssets.isPresent) {
        sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/petAssets"))
        sourceSets["main"].res.srcDir(layout.buildDirectory.dir("generated/petRes"))
    }
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // 阶段0 把 minSdk 提到 30 后，AGP 改成了「dex 不压缩存储」（为加快安装），
        // 调试包因此从 56.6MB 涨到 95.5MB。这里保持压缩：包体预算是硬指标，
        // 多花几秒安装时间换 39MB 体积，值。
        dex.useLegacyPackaging = true
    }
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // dsh339 发布前准备：release 签名**只**从工作区的 `android/keystore.properties` 读
        // （已在 .gitignore 里，不入库）。没有这个文件时**不配置** release 签名 ——
        // `assembleRelease` 产出 `app-release-unsigned.apk`，而不是静默退回 debug 身份
        // （静默降级 = 发出去的包带着公开的调试签名，事后还分不出来）。
        // 格式见 docs/05_方案与对账/RELEASE_发布前准备_2026-12-05.md §二。
        val keyProps = rootProject.file("keystore.properties")
        if (keyProps.isFile) {
            val props = Properties()
            keyProps.inputStream().use { props.load(it) }
            create("release") {
                storeFile = rootProject.file(props.getProperty("storeFile") ?: "release.keystore")
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            // 默认**不混淆**：R8 会改类名，而插件是外编译的、按名字链接宿主 API。
            // 用户 2026-12-06 拍板：**不启用 R8**（风险深 + 包体只省 10~20%）。
            // 固定 false；`-PpetMinify` 不再作为发布路径（属性保留仅为将来实验，开启前必须重新征得用户同意）。
            isMinifyEnabled = false
            isShrinkResources = false
            // 有 keystore.properties 就用 release 签名，否则保持未签名（见上面 signingConfigs）。
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
}

val exportPetAssets by tasks.registering(Exec::class) {
    // 只在显式传 -PpetPythonAssets 时执行（本分支默认用随仓库带上的素材）
    onlyIf { pythonAssets.isPresent }
    val repository = rootProject.projectDir.parentFile
    val python = providers.gradleProperty("petPython").orElse("python")
    inputs.dir(repository.resolve("assets/characters/shenshen/videos"))
    inputs.dir(repository.resolve("assets/sounds/duck"))
    inputs.file(repository.resolve("scripts/export_android_assets.py"))
    inputs.file(repository.resolve("pet/frameseq_provision.py"))
    inputs.file(repository.resolve("pet/config.py"))
    inputs.file(repository.resolve("scripts/make_icon.py"))
    inputs.file(rootProject.file("NOTICE.txt"))
    inputs.file(rootProject.file("LICENSE-APACHE-2.0.txt"))
    inputs.file(repository.resolve("THIRD_PARTY_NOTICES.md"))
    outputs.dir(layout.buildDirectory.dir("generated/petAssets"))
    outputs.dir(layout.buildDirectory.dir("generated/petRes"))
    workingDir(repository)
    commandLine(python.get(), "scripts/export_android_assets.py", "--output",
        layout.buildDirectory.dir("generated/petAssets").get().asFile.absolutePath,
        "--res-output", layout.buildDirectory.dir("generated/petRes").get().asFile.absolutePath)
}
tasks.named("preBuild").configure { dependsOn(exportPetAssets) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    // UI 重构第 0 期（2026-11-21）：底部 5 Tab + **每个 Tab 自己的回退栈**。
    // 为什么不再自写 `Page?` 单栈：它表达不了"每 Tab 一条栈"，也做不了跨 Tab 定向跳转（A3）。
    // 依赖由 `node tools\fetch-maven.mjs androidx.navigation:navigation-compose:2.9.0` 预抓进
    // `maven-local`（19 个 artifact 全齐），`settings.gradle.kts` 已把 `file:///D:/DSH-Test/maven-local`
    // 排首位 ⇒ **本机不联网也能解析**，别在 Gradle 里等 maven 超时。
    implementation("androidx.navigation:navigation-compose:2.9.0")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.core:core-ktx:1.16.0")
    // dsh127 BYOM：真实 TTS 用 ONNX Runtime（AAR 由 tools/fetch-maven.mjs 预抓到 maven-local）。
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    // SAF 目录树递归（"导入文件夹"这条路要遍历 DocumentFile）。
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // P2.5 图片闭环：本地图片的解码/降采样/内存复用交给 Coil。
    // 用户 2026-10-25 红线：**不许手写加载器** —— 用户可能选 4K 原图、无损 WebP 或大体积
    // 动图，手写极难处理好 inSampleSize 与生命周期，一旦加载大图直接 OOM 闪退。
    // 依赖由 tools/fetch-maven.mjs 离线抓取（本机 Gradle 直连 maven 会被沙箱拦成连接失败）。
    implementation("io.coil-kt:coil:2.7.0") {
        // coil-base 的 runtime 依赖里带了一整套 AppCompat / emoji2（appcompat-resources）
        // 和启动剖析（profileinstaller），只为「解码矢量图」和「启动器预热」服务。
        // 本项目的图片来源只有 SAF 里的 png/jpg/webp 位图，这两条路径永远走不到；
        // 不排除的话包体会多 5–8MB（实测 classes7.dex 单文件 13.6MB）。
        exclude(group = "androidx.appcompat", module = "appcompat-resources")
        exclude(group = "androidx.profileinstaller")
    }
    // P3 第 11 条（2026-10-31）：动图（GIF / 动画 WebP）。
    // Coil 2 **默认不带动图解码器**，不装这个的话 GIF 只会显示第一帧（看起来像"图不动"）。
    // 它走系统 `ImageDecoder`（API 28+，本项目 minSdk 30），按需解帧，不整段解进内存。
    implementation("io.coil-kt:coil-gif:2.7.0")
    // dsh154（应用背景自定义）：`AsyncImage` 在 coil-compose 里，核心 coil 包不含 Compose 绑定。
    implementation("io.coil-kt:coil-compose:2.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
}






