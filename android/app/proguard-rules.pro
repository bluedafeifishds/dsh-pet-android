# 发布前准备（dsh339，2026-12-05）：R8 规则。
#
# ⛔ 用户 2026-12-06 拍板：**不启用 R8**（isMinifyEnabled 固定 false）。
#    理由：改类名会打断插件按名字链接宿主（plugin.api.*），风险深；包体只省 10–20%，收益小。
#    要开必须先真机验插件/天气/语音，并**重新征得用户同意**。
#    本文件保留仅为将来真有需要时作基础，不作为发布路径（-PpetMinify 不再是开关）。
#
# 本文件只做**必须**的 keep。凡是"加了也不会坏"的宽规则尽量不写 —— 宽 keep 会让
# 混淆等于没做，还会掩盖该修的地方。

# ── 插件链接面（最重要的一条）─────────────────────────────────────────────
# 插件是外编译的 dex：它的字节码按**名字**引用宿主里的接口/枚举/数据类。
# 宿主一旦把这些名字混淆，所有已装插件立刻 NoClassDefFoundError（且只在真机、
# 只在装了插件的设备上出现 —— 本地单测抓不到）。
-keep class com.bigfish.dshpet.plugin.api.** { *; }

# 宿主侧装载器：`loader.loadClass(record.entryClass)` 是按字符串反射找插件入口
# （入口类在插件 dex 里，但 `Plugin` 接口必须保持可见名）。
-keep interface com.bigfish.dshpet.plugin.Plugin { *; }

# ── ONNX Runtime（本地 TTS）────────────────────────────────────────────────
# 它用 JNI + 反射（`OrtEnvironment` 按类名找 provider）。
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# ── 清单里声明的组件 ───────────────────────────────────────────────────────
# AGP 会自动 keep manifest/资源引用的类（Activity/Service/Receiver/Provider）。
# 这里只点名伴随反射的那几个入口，避免"清单里有、R8 说没人用"。
-keep class com.bigfish.dshpet.MainActivity { <init>(); }
-keep class com.bigfish.dshpet.PetOverlayService { <init>(); }
-keep class com.bigfish.dshpet.IslandA11yService { <init>(); }
