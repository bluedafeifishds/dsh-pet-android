package com.bigfish.dshpet.physics

/**
 * 形象几何的来源（P4 阶段 E）。
 *
 * ## 为什么现在是一段常量
 * `head_box` / `body_box` 属于**形象包元数据**（4.4 素材包的 `manifest.json`），
 * 而形象包导入（阶段 C）还没有接到渲染侧——引擎现在用的仍是 APK 内置素材。
 * 所以在接通之前，这里给出 shenshen 的实测值，并把它集中到一处：
 * 等阶段 H 把 manifest 读进来后，只改这个 object 的实现，调用方一行不用动。
 *
 * ## 这不是"硬编码屏幕尺寸"
 * 项目红线禁止的是写死**设备屏幕**的像素（1080×2412 这类）；
 * 这里是**素材自身的坐标系**（canvas 640×360 里的包围盒），与设备无关，
 * 换手机也不变。它属于内容元数据，本该随形象包走。
 */
object PetGeometrySource {

    /**
     * shenshen 的几何（源像素，来自 `shenshen-2.0.0-base-640x360.core.zip` 的
     * `manifest.json`：`body_box=[212,60,428,330]`、`head_box=[185,60,436,195]`）。
     */
    val SHENSHEN: EdgeAttachController.Geometry = EdgeAttachController.Geometry(
        bodyBox = listOf(212, 60, 428, 330),
        headBox = listOf(185, 60, 436, 195),
    )

    /**
     * 当前生效的几何。
     *
     * 目前恒为 shenshen；形象包接通后改为按 `characterId` 查导入结果里的 manifest。
     */
    fun current(): EdgeAttachController.Geometry = SHENSHEN

    /** 供 UI 显示"头部安全底线是多少 px"。 */
    fun headGuardPx(): Int = EdgeAttachController.headGuardPx(current())
}