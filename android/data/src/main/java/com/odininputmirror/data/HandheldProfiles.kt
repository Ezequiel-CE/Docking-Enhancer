package com.odininputmirror.data

/**
 * One supported handheld, described only by what `/proc/bus/input/devices` shows on it.
 *
 * To add a device, connect an external pad, run `cat /proc/bus/input/devices` and add one entry to
 * [HANDHELD_PROFILES]:
 *  - [vendorId]: the vendor the handheld's own pad carries. The firmware also republishes every
 *    external pad under this vendor (the "twin"), and deletes the pad's original /dev node.
 *  - [builtInPadProductIds]: the product id(s) the built-in pad reports (one per mode, if it has modes).
 *  - [twinProductIds]: the product id the firmware gives a republished external pad. Optional: when
 *    it is left empty, or it is the same id as the built-in pad, the built-in pad is told apart by
 *    name instead (a twin always has a real entry under its own name, the built-in pad never does).
 *  - [nintendoLayoutProductIds]: the built-in pad's product id(s) in a mode with the Nintendo face
 *    layout (A right, B bottom). A mirrored pad then gets A/B and X/Y swapped so each button acts as
 *    its label. Leave it empty when the handheld has no such mode, or it has not been measured.
 *
 * Nothing else is needed: whether a built-in id is reserved, which nodes are twins and which
 * vendor the mirror may hide are all derived from these facts.
 *
 * A handheld that is not listed still gets a best effort: see [inferredFirmwareVendors].
 */
internal data class HandheldProfile(
    val name: String,
    val vendorId: Int,
    val builtInPadProductIds: Set<Int>,
    val twinProductIds: Set<Int> = emptySet(),
    val nintendoLayoutProductIds: Set<Int> = emptySet(),
) {
    /**
     * True for a built-in id the firmware never gives a twin: it alone identifies the built-in node,
     * even when an external pad shares its name. The Odin's and the RP5's built-in pads are called
     * "Xbox Wireless Controller", as is every Xbox pad over Bluetooth. Asked per id: the Odin's pad
     * has one such id (Xbox mode) and shares the other with the twins (Nintendo mode).
     */
    fun reservesForBuiltInPad(vendorId: Int, productId: Int): Boolean =
        matchesBuiltInPad(vendorId, productId) && twinProductIds.isNotEmpty() && productId !in twinProductIds

    fun matchesBuiltInPad(vendorId: Int, productId: Int): Boolean =
        vendorId == this.vendorId && productId in builtInPadProductIds
}

/** Supported handhelds. Add one line here to support a new device. */
internal val HANDHELD_PROFILES: List<HandheldProfile> = listOf(
    HandheldProfile(
        "AYN Odin 2 / Portal",
        vendorId = 0x2020,
        builtInPadProductIds = setOf(0x0111, 0x0112),
        twinProductIds = setOf(0x0111),
        // 0x0111 is the pad's Nintendo mode, 0x0112 its Xbox mode.
        nintendoLayoutProductIds = setOf(0x0111),
    ),
    HandheldProfile("Retroid Pocket 5", vendorId = 0x2022, builtInPadProductIds = setOf(0x3002), twinProductIds = setOf(0x3001)),
    HandheldProfile("Retroid Pocket 6", vendorId = 0x2022, builtInPadProductIds = setOf(0x3001), twinProductIds = setOf(0x3001)),
)

/** Vendors whose firmware republishes external pads, from the profiles alone. */
internal val PROFILE_FIRMWARE_VENDOR_IDS: Set<Int> = HANDHELD_PROFILES.map { it.vendorId }.toSet()

/**
 * What one read of `/proc/bus/input/devices` says about the handheld it was taken on: which
 * vendors republish pads, and which profile identifies the built-in pad.
 *
 * [hiddenByMirror] are the nodes the app asked the running mirror to hide. They are out of /dev
 * because of us, not because of the firmware, so for telling a twin from a real pad they still count
 * as present: otherwise a hidden twin next to a live real pad reads exactly backwards.
 *
 * [learnedVendor] is a firmware vendor inferred on an earlier read and remembered, so an unlisted
 * handheld is still recognised with no external pad connected. It is dropped as soon as a read
 * contradicts it; see [learnedVendor].
 */
internal class HandheldSnapshot(
    entries: List<AndroidInputDeviceRepository.ProcInputEntry>,
    pathExists: (String) -> Boolean,
    hiddenByMirror: Set<String> = emptySet(),
    learnedVendor: Int? = null,
) {
    private val present: (String) -> Boolean = { pathExists(it) || it in hiddenByMirror }

    /** Vendors caught republishing a pad in this very read. */
    val inferredVendors: Set<Int> = inferredFirmwareVendors(entries, present)

    /** The remembered vendor after this read: confirmed, replaced, or dropped. */
    val learnedVendor: Int? = nextLearnedVendor(learnedVendor, inferredVendors, entries, present)

    private val unlistedVendors: Set<Int> = inferredVendors + listOfNotNull(this.learnedVendor)

    /** Every listed handheld's vendor, plus any vendor inferred now or remembered from before. */
    val firmwareVendors: Set<Int> = PROFILE_FIRMWARE_VENDOR_IDS + unlistedVendors

    private val profiles: List<HandheldProfile> = activeProfiles(entries) + unlistedVendors.map { vendor ->
        // An unlisted handheld: any of its vendor's nodes may be the built-in pad, told apart from
        // twins by name, which is the rule the listed shared-id handhelds use too.
        HandheldProfile(
            name = "Unlisted handheld %04x".format(vendor),
            vendorId = vendor,
            builtInPadProductIds = entries.filter { it.vendorId == vendor }.map { it.productId }.toSet(),
        )
    }

    fun builtInProfile(vendorId: Int, productId: Int): HandheldProfile? =
        profiles.firstOrNull { it.matchesBuiltInPad(vendorId, productId) }

    /** A node that can only be the built-in pad, whatever it is called. */
    fun isSurelyBuiltIn(vendorId: Int, productId: Int): Boolean =
        profiles.any { it.reservesForBuiltInPad(vendorId, productId) }

    fun isFirmwareVendor(vendorId: Int): Boolean = vendorId in firmwareVendors
}

/**
 * The listed handhelds this snapshot could have come from. Two handhelds of one vendor can use each
 * other's ids for different roles: 2022:3001 is the RP6's built-in pad but the RP5's twin and virtual
 * mouse. A profile whose built-in id is reserved settles it: if that id is present, this is that
 * handheld, and the vendor's shared-id profiles are dropped so an RP5 twin is never taken for an RP6
 * built-in pad.
 */
private fun activeProfiles(entries: List<AndroidInputDeviceRepository.ProcInputEntry>): List<HandheldProfile> {
    val present = HANDHELD_PROFILES.filter { profile ->
        entries.any { profile.matchesBuiltInPad(it.vendorId, it.productId) }
    }
    return present.groupBy { it.vendorId }.values.flatMap { sameVendor ->
        sameVendor.filter { profile ->
            entries.any { profile.reservesForBuiltInPad(it.vendorId, it.productId) }
        }.ifEmpty { sameVendor }
    }
}

/**
 * The firmware vendor to remember after one read. Listed handhelds never need it, so a listed vendor
 * is never kept. A read with exactly one inferred vendor is a clear real/twin pair and becomes the
 * answer. Otherwise the remembered vendor survives only if nothing contradicts it: a different set
 * of inferred vendors does, and so does seeing it on the REAL side of a pair (a pad of that vendor
 * whose node the firmware deleted), since a firmware never republishes its own pads.
 */
internal fun nextLearnedVendor(
    learned: Int?,
    inferred: Set<Int>,
    entries: List<AndroidInputDeviceRepository.ProcInputEntry>,
    present: (String) -> Boolean,
): Int? {
    if (inferred.size == 1) {
        return inferred.single()
    }
    if (learned == null || learned in PROFILE_FIRMWARE_VENDOR_IDS) {
        return null
    }
    if (inferred.isNotEmpty() && learned !in inferred) {
        return null
    }
    val seenAsRealPad = entries.groupBy { it.name.lowercase() }.values.any { sameName ->
        sameName.any { it.vendorId == learned && !present(it.path) } &&
            sameName.any { it.vendorId != learned && it.vendorId != 0 && present(it.path) }
    }
    return if (seenAsRealPad) null else learned
}

/**
 * Catches an unlisted handheld republishing a pad: two entries share a name, one on a real vendor
 * whose /dev node has been deleted, the other on a different vendor whose node is live. That is
 * exactly what the firmware leaves behind, and a phone with a Bluetooth pad never looks like it
 * (the pad's own node stays). Only seen while an external pad is connected, which is the only time
 * there is anything to tell apart.
 */
internal fun inferredFirmwareVendors(
    entries: List<AndroidInputDeviceRepository.ProcInputEntry>,
    present: (String) -> Boolean,
): Set<Int> =
    entries.groupBy { it.name.lowercase() }.values
        .filter { it.size >= 2 }
        .flatMap { sameName ->
            // `present` already counts what the mirror hid. A listed vendor is also never read as a
            // deleted real pad: a backstop for a hidden twin the app has lost track of (its settings
            // cleared mid-session), which would otherwise make the external pad the built-in one.
            val deletedReal = sameName.filter {
                it.vendorId != 0 && it.vendorId !in PROFILE_FIRMWARE_VENDOR_IDS && !present(it.path)
            }
            sameName.filter { twin ->
                twin.vendorId != 0 &&
                    twin.vendorId !in PROFILE_FIRMWARE_VENDOR_IDS &&
                    present(twin.path) &&
                    deletedReal.any { it.vendorId != twin.vendorId }
            }.map { it.vendorId }
        }
        .toSet()
