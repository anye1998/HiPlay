package com.shilapi.xcertplay.hicar

/**
 * What a phone's USB interface set actually is, in the terms a reader of the log needs.
 *
 * This is a **description, never a verdict**: two layouts that look equally "wrong" need opposite
 * fixes, and the count of interfaces alone cannot tell them apart. The words matter because they
 * are what the next reader reasons from.
 *
 * It exists as a separate object because of 2026-12-10 22:02, where the log said
 * `→ vendor-specific` about a phone whose interfaces were `06/01/01` (PTP) and `08/06/50` (mass
 * storage) — the phone's ordinary file-transfer mode. Nothing in it was vendor-specific, and the
 * word sent the reader looking for a protocol the phone never spoke.
 */
internal object HiCarPortLayout {

    fun describe(interfaces: List<Pair<Int, Int>>): String = when {
        interfaces.any { it.first == CLASS_COMM && it.second == SUBCLASS_NCM } -> "CDC-NCM"
        interfaces.any { it.first == CLASS_WIRELESS } ->
            "RNDIS (wireless-controller class), which this driver cannot carry"
        interfaces.any { it.first == CLASS_COMM } -> "CDC but not NCM (no subclass 0x0d interface)"
        interfaces.any { it.first == CLASS_CDC_DATA } -> "CDC data only, no control interface"
        interfaces.any { it.first == CLASS_STILL_IMAGE } && interfaces.any { it.first == CLASS_MASS_STORAGE } ->
            "PTP and mass storage (the phone's normal USB mode, not switched)"
        interfaces.any { it.first == CLASS_STILL_IMAGE } -> "PTP only (camera or file transfer)"
        interfaces.any { it.first == CLASS_MASS_STORAGE } -> "mass storage only"
        interfaces.any { it.first == CLASS_VENDOR } -> "vendor-specific"
        interfaces.isEmpty() -> "no interfaces"
        else -> "classes " + interfaces.map { "${it.first}/${it.second}" }.distinct().joinToString(", ")
    }

    private const val CLASS_COMM = 2
    private const val CLASS_CDC_DATA = 10
    private const val CLASS_WIRELESS = 0xE0
    private const val SUBCLASS_NCM = 13
    private const val CLASS_STILL_IMAGE = 6
    private const val CLASS_MASS_STORAGE = 8
    private const val CLASS_VENDOR = 0xFF
}
