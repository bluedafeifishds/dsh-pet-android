package com.bigfish.dshpet

/**
 * 甩出力度档位（220）：数值照抄桌面版 `pet/physics.py::THROW_STRENGTH_CAPS`。
 *
 * 不是任意数值，只有四档；缺省/坏值一律回 [STANDARD]。
 */
enum class ThrowStrength(val key: String, val cap: Double) {
    GENTLE("gentle", 3600.0),
    STANDARD("standard", 4800.0),
    STRONG("strong", 7200.0),
    CRAZY("crazy", 9000.0),
    ;

    companion object {
        fun fromKey(value: String?): ThrowStrength =
            entries.firstOrNull { it.key == value?.trim()?.lowercase() } ?: STANDARD
    }
}
