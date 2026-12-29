package com.odininputmirror.data

import com.odininputmirror.domain.model.isFavorite
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.MappingKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ODIN_VENDOR = 0x2020

class AndroidInputDeviceRepositoryTest {
    private val repository = AndroidInputDeviceRepository(pathExists = { true })

    // -- parseProcInputBlock -------------------------------------------------

    @Test
    fun parseProcInputBlockExtractsIdentityNameAndEventPath() {
        val block = """
            I: Bus=0003 Vendor=2020 Product=0112 Version=0000
            N: Name="Xbox Wireless Controller"
            P: Phys=
            S: Sysfs=/devices/virtual/input/input55
            U: Uniq=
            H: Handlers=event7 cpufreq
        """.trimIndent()

        val entry = repository.parseProcInputBlock(block)

        assertEquals("Xbox Wireless Controller", entry?.name)
        assertEquals("/dev/input/event7", entry?.path)
        assertEquals(0x0003, entry?.bus)
        assertEquals(0x2020, entry?.vendorId)
        assertEquals(0x0112, entry?.productId)
    }

    @Test
    fun parseProcInputBlockReadsVersion() {
        val block = """
            I: Bus=0005 Vendor=2dc8 Product=301c Version=0111
            N: Name="8BitDo Ultimate 2C Wireless"
            H: Handlers=event9
        """.trimIndent()

        assertEquals(0x0111, repository.parseProcInputBlock(block)?.version)
    }

    @Test
    fun parseProcInputBlockReturnsNullWhenIdentityLineMissing() {
        val block = """
            N: Name="Orphan device"
            H: Handlers=event3
        """.trimIndent()

        assertNull(repository.parseProcInputBlock(block))
    }

    // A pad's name may hold a line break, so what follows it can look like an entry of its own.
    @Test
    fun anImpossibleIdentityCostsOnlyItsOwnEntry() {
        val block = "I: Bus=ffffffffff Vendor=ffffffffff Product=1\nN: Name=\"x\"\nH: Handlers=event3"

        assertNull(repository.parseProcInputBlock(block))
    }

    @Test
    fun aNameMayHoldQuotes() {
        val block = "I: Bus=0003 Vendor=045e Product=028e\nN: Name=\"The \"Pro\" pad\"\nH: Handlers=event3"

        assertEquals("The \"Pro\" pad", repository.parseProcInputBlock(block)?.name)
    }

    @Test
    fun parseProcInputBlockReturnsNullWhenNoEventHandler() {
        val block = """
            I: Bus=0003 Vendor=2020 Product=0112 Version=0000
            N: Name="No event handler"
            H: Handlers=cpufreq kgsl
        """.trimIndent()

        assertNull(repository.parseProcInputBlock(block))
    }

    // -- computeMirroredNames -------------------------------------------------

    @Test
    fun computeMirroredNamesIncludesOnlyNonQuirkVendorEntries() {
        val entries = listOf(
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_BLUETOOTH, vendorId = 0x2dc8, productId = 0x301b),
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111),
            procEntry(name = "Odin Controller", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111),
        )

        val mirroredNames = repository.computeMirroredNames(entries)

        assertEquals(setOf("8bitdo ultimate 2c wireless"), mirroredNames)
    }

    @Test
    fun computeMirroredNamesIsEmptyWhenNoMirroringQuirkDevicePresent() {
        // A generic handheld (no Odin-style mirroring quirk): nothing to disambiguate.
        val entries = listOf(
            procEntry(name = "Retro Pad", bus = BUS_USB, vendorId = 0x1234, productId = 0x5678),
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_BLUETOOTH, vendorId = 0x2dc8, productId = 0x301b),
        )

        assertTrue(repository.computeMirroredNames(entries).isEmpty())
    }

    // -- resolveControllerDevice: recognised Odin signature ------------------

    @Test
    fun internalControllerInXboxModeIsClassifiedAsInternal() {
        // The internal Odin controller reports a vendor/product that matches a known signature,
        // even though in Xbox mode its proc name is "Xbox Wireless Controller".
        val candidate = ControllerCandidate(
            name = "Xbox Wireless Controller",
            vendorId = ODIN_VENDOR,
            productId = 0x0112,
            controllerNumber = 1,
            guid = "guid-xbox-mode",
        )
        val entries = listOf(
            procEntry(name = "Xbox Wireless Controller", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0112),
        )

        val result = repository.resolveControllerDevice(candidate, entries, mirroredNames = emptySet())

        assertTrue(result?.isInternal == true)
    }

    @Test
    fun internalControllerInOdinModeIsClassifiedAsInternal() {
        val candidate = ControllerCandidate(
            name = "Odin Controller",
            vendorId = ODIN_VENDOR,
            productId = 0x0111,
            controllerNumber = 1,
            guid = "guid-odin-mode",
        )
        val entries = listOf(
            procEntry(name = "Odin Controller", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111),
            // The mouse HID Odin also exposes shares the same vendor/product id but a different name.
            procEntry(name = "ODIN Station Virtual Mouse", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111),
        )

        val result = repository.resolveControllerDevice(candidate, entries, mirroredNames = emptySet())

        assertTrue(result?.isInternal == true)
        assertEquals("Odin Controller", result?.name)
    }

    @Test
    fun externalControllerMirroredUnderQuirkVendorIdIsNotClassifiedAsInternal() {
        // Odin re-exposes a connected external controller as a virtual node carrying its own
        // vendor/product id. The mirroredNames guard keeps it from being seen as the internal pad.
        val candidate = ControllerCandidate(
            name = "8BitDo Ultimate 2C Wireless",
            vendorId = ODIN_VENDOR,
            productId = 0x0111,
            controllerNumber = 3,
            guid = "guid-8bitdo",
        )
        val entries = listOf(
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111),
        )
        val mirroredNames = setOf("8bitdo ultimate 2c wireless")

        val result = repository.resolveControllerDevice(candidate, entries, mirroredNames)

        assertFalse(result?.isInternal == true)
    }

    @Test
    fun externalControllerWithDistinctVendorIsNotClassifiedAsInternal() {
        val candidate = ControllerCandidate(
            name = "8BitDo Ultimate 2C Wireless",
            vendorId = 0x2dc8,
            productId = 0x301b,
            controllerNumber = 3,
            guid = "guid-8bitdo-bt",
        )
        val entries = listOf(
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_BLUETOOTH, vendorId = 0x2dc8, productId = 0x301b),
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111),
        )
        val mirroredNames = repository.computeMirroredNames(entries)

        val result = repository.resolveControllerDevice(candidate, entries, mirroredNames)

        assertFalse(result?.isInternal == true)
        assertEquals(BUS_BLUETOOTH, entries.first { it.path == result?.path }.bus)
    }

    @Test
    fun externalControllerResolvesItsOdinQuirkTwinPath() {
        // Real BT node + the Odin re-exposed twin. The resolved device is the real node; its twin
        // (quirk vendor 0x2020, same name) is what the hide-external feature unlinks.
        val candidate = ControllerCandidate(
            name = "8BitDo Ultimate 2C Wireless",
            vendorId = 0x2dc8,
            productId = 0x301b,
            controllerNumber = 3,
            guid = "guid-8bitdo-bt",
        )
        val entries = listOf(
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_BLUETOOTH, vendorId = 0x2dc8, productId = 0x301b, eventName = "event9"),
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111, eventName = "event10"),
        )
        val mirroredNames = repository.computeMirroredNames(entries)

        val result = repository.resolveControllerDevice(candidate, entries, mirroredNames)

        assertEquals("/dev/input/event9", result?.path)
        assertEquals("/dev/input/event10", result?.hideNodePath)
    }

    @Test
    fun externalWithoutRealDevNodeHidesTheReExposedNodeItself() {
        // The firmware exposes only the Odin re-exposed node in /dev (the real BT node has no /dev
        // entry). The mirror source IS the quirk node, and that same node is the hide target.
        val repoNoRealDev = AndroidInputDeviceRepository(pathExists = { it != "/dev/input/event9" })
        val candidate = ControllerCandidate(
            name = "8BitDo Ultimate 2C Wireless",
            vendorId = ODIN_VENDOR,
            productId = 0x0111,
            controllerNumber = 3,
            guid = "guid-8bitdo",
        )
        val entries = listOf(
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_BLUETOOTH, vendorId = 0x2dc8, productId = 0x301b, eventName = "event9"),
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111, eventName = "event10"),
        )
        val mirroredNames = repoNoRealDev.computeMirroredNames(entries)

        val result = repoNoRealDev.resolveControllerDevice(candidate, entries, mirroredNames)

        assertEquals("/dev/input/event10", result?.path)
        assertEquals("/dev/input/event10", result?.hideNodePath)
        assertFalse(result?.isInternal == true)
    }

    @Test
    fun aTwinTheMirrorAlreadyHidStaysTheNodeToHide() {
        // Real pad in /dev, its twin unlinked by the running mirror. Answering the real node instead
        // would read as "hide something new" every tick and restart the mirror in a loop.
        val repo = AndroidInputDeviceRepository(
            pathExists = { it != "/dev/input/event10" },
            hiddenNodesProvider = { setOf("/dev/input/event10") },
        )
        val candidate = ControllerCandidate(
            name = "8BitDo Ultimate 2C Wireless",
            vendorId = 0x2dc8,
            productId = 0x301b,
            controllerNumber = 3,
            guid = "guid-8bitdo",
        )
        val entries = listOf(
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_BLUETOOTH, vendorId = 0x2dc8, productId = 0x301b, eventName = "event9"),
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111, eventName = "event10"),
        )

        val result = repo.resolveControllerDevice(candidate, entries, repo.computeMirroredNames(entries))

        assertEquals("/dev/input/event9", result?.path)
        assertEquals("/dev/input/event10", result?.hideNodePath)
    }

    // -- hiddenSourceDevice (re-materialise a hidden mirror source from /proc) -----------

    @Test
    fun hiddenSourceIsRematerialisedWhenRunningAndItsDevNodeIsGone() {
        val repo = AndroidInputDeviceRepository(
            pathExists = { false }, // the source's /dev node was unlinked (hidden)
            hiddenSourcePathProvider = { "/dev/input/event10" },
            mirrorRunningProvider = { true },
        )
        val entries = listOf(
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111, eventName = "event10"),
        )

        val result = repo.hiddenSourceDevice(resolved = emptyList(), procEntries = entries)

        assertEquals(1, result.size)
        assertEquals("/dev/input/event10", result[0].path)
        assertEquals("/dev/input/event10", result[0].hideNodePath)
        assertEquals(guidOf(ODIN_VENDOR, 0x0111), result[0].guid)
        assertFalse(result[0].isInternal)
    }

    @Test
    fun hiddenSourceNotRematerialisedWhenMirrorNotRunning() {
        // A stale persisted source (its /dev node absent) must NOT be revived while nothing runs —
        // otherwise it blocks restarting on the live node after a reconnect.
        val repo = AndroidInputDeviceRepository(
            pathExists = { false },
            hiddenSourcePathProvider = { "/dev/input/event10" },
            mirrorRunningProvider = { false },
        )
        val entries = listOf(
            procEntry(name = "8BitDo Ultimate 2C Wireless", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111, eventName = "event10"),
        )

        assertTrue(repo.hiddenSourceDevice(resolved = emptyList(), procEntries = entries).isEmpty())
    }

    @Test
    fun hiddenSourceNotRematerialisedWhenDevNodeStillPresent() {
        val repo = AndroidInputDeviceRepository(
            pathExists = { true }, // node present → not hidden, framework already has it
            hiddenSourcePathProvider = { "/dev/input/event10" },
            mirrorRunningProvider = { true },
        )
        val entries = listOf(
            procEntry(name = "Pad", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111, eventName = "event10"),
        )

        assertTrue(repo.hiddenSourceDevice(resolved = emptyList(), procEntries = entries).isEmpty())
    }

    @Test
    fun hiddenSourceNotRematerialisedWhenAlreadyResolved() {
        val repo = AndroidInputDeviceRepository(
            pathExists = { false },
            hiddenSourcePathProvider = { "/dev/input/event10" },
            mirrorRunningProvider = { true },
        )
        val entries = listOf(
            procEntry(name = "Pad", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111, eventName = "event10"),
        )
        val already = listOf(ControllerDevice(name = "Pad", path = "/dev/input/event10", guid = "g", controllerNumber = 1))

        assertTrue(repo.hiddenSourceDevice(resolved = already, procEntries = entries).isEmpty())
    }

    @Test
    fun internalControllerHasNoQuirkTwinPath() {
        // The chosen node is itself the quirk-vendor one → there is no separate twin to hide.
        val candidate = ControllerCandidate(
            name = "Xbox Wireless Controller",
            vendorId = ODIN_VENDOR,
            productId = 0x0112,
            controllerNumber = 1,
            guid = "guid-xbox",
        )
        val entries = listOf(
            procEntry(name = "Xbox Wireless Controller", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0112, eventName = "event7"),
        )

        val result = repository.resolveControllerDevice(candidate, entries, mirroredNames = emptySet())

        assertNull(result?.hideNodePath)
    }

    @Test
    fun unknownHandheldInternalPadIsNotClassifiedAsInternalBySignature() {
        // A non-Odin handheld: its built-in pad uses an unrecognised vendor, so no signature
        // matches and it is NOT auto-flagged internal. Such devices rely on manual selection.
        val candidate = ControllerCandidate(
            name = "Anbernic Gamepad",
            vendorId = 0x1234,
            productId = 0x0001,
            controllerNumber = 1,
            guid = "guid-anbernic",
        )
        val entries = listOf(
            procEntry(name = "Anbernic Gamepad", bus = BUS_USB, vendorId = 0x1234, productId = 0x0001),
        )

        val result = repository.resolveControllerDevice(candidate, entries, mirroredNames = emptySet())

        assertEquals("Anbernic Gamepad", result?.name)
        assertFalse(result?.isInternal == true)
    }

    @Test
    fun resolveControllerDeviceReturnsNullWhenNoCandidateMatches() {
        val candidate = ControllerCandidate(
            name = "Unknown Pad",
            vendorId = 0x9999,
            productId = 0x5678,
            controllerNumber = 2,
            guid = "guid-unknown",
        )
        val entries = listOf(
            procEntry(name = "Odin Controller", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111),
        )

        val result = repository.resolveControllerDevice(candidate, entries, mirroredNames = emptySet())

        assertNull(result)
    }

    // -- resolveInternalController -------------------------------------------

    @Test
    fun internalDefaultsToFirstDetectedControllerOnUnknownDeviceWithNoManualPick() {
        // Non-Odin handheld: the first detected controller is assumed to be the built-in one.
        val devices = listOf(
            device(name = "Anbernic Gamepad", guid = "guid-builtin"),
            device(name = "8BitDo", guid = "guid-external"),
        )

        val result = repository.resolveInternalController(devices, manualGuid = null)

        assertTrue(result.first { it.guid == "guid-builtin" }.isInternal)
        assertFalse(result.first { it.guid == "guid-external" }.isInternal)
    }

    @Test
    fun manualPickOverridesTheDefaultFirstControllerOnUnknownDevice() {
        val devices = listOf(
            device(name = "Anbernic Gamepad", guid = "guid-builtin"),
            device(name = "8BitDo", guid = "guid-external"),
        )

        val result = repository.resolveInternalController(devices, manualGuid = "guid-external")

        assertTrue(result.first { it.guid == "guid-external" }.isInternal)
        assertFalse(result.first { it.guid == "guid-builtin" }.isInternal)
    }

    @Test
    fun manualPickFallsBackToFirstWhenChosenControllerIsDisconnected() {
        val devices = listOf(device(name = "Anbernic Gamepad", guid = "guid-builtin"))

        val result = repository.resolveInternalController(devices, manualGuid = "guid-gone")

        assertTrue(result.single().isInternal)
    }

    @Test
    fun signatureInternalIsUsedWhenNoManualPick() {
        // On Odin the signature internal is the default when the user has not overridden it.
        val devices = listOf(
            device(name = "Odin Controller", guid = "guid-odin", isInternal = true, isKnownInternal = true),
            device(name = "8BitDo", guid = "guid-external"),
        )

        val result = repository.resolveInternalController(devices, manualGuid = null)

        assertEquals(devices, result)
    }

    @Test
    fun manualPickOverridesEvenARecognisedSignatureInternal() {
        // The user can override auto-detection on Odin too, just in case it picked wrong.
        val devices = listOf(
            device(name = "Odin Controller", guid = "guid-odin", isInternal = true, isKnownInternal = true),
            device(name = "8BitDo", guid = "guid-external"),
        )

        val result = repository.resolveInternalController(devices, manualGuid = "guid-external")

        assertTrue(result.first { it.guid == "guid-external" }.isInternal)
        assertFalse(result.first { it.guid == "guid-odin" }.isInternal)
    }

    private fun device(
        name: String,
        guid: String,
        isInternal: Boolean = false,
        isKnownInternal: Boolean = false,
    ) = ControllerDevice(
        name = name,
        path = "/dev/input/$guid",
        guid = guid,
        controllerNumber = 0,
        handlers = emptyList(),
        isInternal = isInternal,
        isKnownInternal = isKnownInternal,
    )

    @Test
    fun mappingKeyComesFromTheRealDeviceNotTheFirmwaresTwin() {
        // The firmware republishes the pad as a 0x2020 twin and deletes the original node. Both
        // entries carry the same name; only the real one carries an identity worth keying on.
        val entries = listOf(
            procEntry("8BitDo Ultimate 2C Wireless", BUS_BLUETOOTH, 0x2dc8, 0x301b),
            procEntry("8BitDo Ultimate 2C Wireless", BUS_USB, 0x2020, 0x0111),
        )

        assertEquals(
            MappingKey("2dc8:301b"),
            repository.resolveMappingKey("8BitDo Ultimate 2C Wireless", entries),
        )
    }

    @Test
    fun twoDifferentPadsGetDifferentMappingKeysDespiteSharingAGuid() {
        // The regression this exists to prevent: both twins are 2020:0111, so keying on the twin
        // would hand the second pad the first pad's mapping.
        val entries = listOf(
            procEntry("8BitDo Ultimate 2C Wireless", BUS_BLUETOOTH, 0x2dc8, 0x301b),
            procEntry("8BitDo Ultimate 2C Wireless", BUS_USB, 0x2020, 0x0111),
            procEntry("Xbox Wireless Controller", BUS_BLUETOOTH, 0x045e, 0x0b13),
            procEntry("Xbox Wireless Controller", BUS_USB, 0x2020, 0x0111),
        )

        val first = repository.resolveMappingKey("8BitDo Ultimate 2C Wireless", entries)
        val second = repository.resolveMappingKey("Xbox Wireless Controller", entries)

        assertEquals(MappingKey("2dc8:301b"), first)
        assertEquals(MappingKey("045e:0b13"), second)
    }

    @Test
    fun mappingKeyIsNullWhenOnlyTheQuirkEntryExists() {
        // The internal controller IS the quirk vendor: there is no real device behind it to key on,
        // and it is never the controller being remapped.
        val entries = listOf(procEntry("Xbox Wireless Controller", BUS_USB, 0x2020, 0x0112))

        assertNull(repository.resolveMappingKey("Xbox Wireless Controller", entries))
    }

    // -- Retroid Pocket 5 ------------------------------------------------------
    // /proc/bus/input/devices as captured on an RP5 with a Switch Pro pad connected over Bluetooth.
    // The original node (event10) has been deleted by the firmware; only its 2022:3001 twin remains.

    private val rp5Entries = listOf(
        procEntry("Xbox Wireless Controller", BUS_USB, 0x2022, 0x3002, eventName = "event8"),
        procEntry("Retroid Pocket Virtual Mouse", BUS_USB, 0x2022, 0x3001, eventName = "event9"),
        procEntry("Nintendo Switch Pro Controller", BUS_BLUETOOTH, 0x057e, 0x2009, eventName = "event10"),
        procEntry("Nintendo Switch Pro Controller", BUS_USB, 0x2022, 0x3001, eventName = "event11"),
    )
    private val rp5Repository = AndroidInputDeviceRepository(pathExists = { it != "/dev/input/event10" })

    @Test
    fun rp5ExternalPadResolvesToItsTwinNotTheVirtualMouseSharingItsId() {
        val candidate = ControllerCandidate(
            name = "Nintendo Switch Pro Controller",
            vendorId = 0x2022,
            productId = 0x3001,
            controllerNumber = 2,
            guid = guidOf(0x2022, 0x3001),
        )

        val result = rp5Repository.resolveControllerDevice(
            candidate,
            rp5Entries,
            rp5Repository.computeMirroredNames(rp5Entries),
        )

        assertEquals("/dev/input/event11", result?.path)
        assertEquals("Nintendo Switch Pro Controller", result?.name)
        assertFalse(result!!.isInternal)
        assertEquals("/dev/input/event11", result.hideNodePath)
        assertEquals(MappingKey("057e:2009"), result.mappingKey)
    }

    @Test
    fun rp5BuiltInPadIsRecognisedAsInternal() {
        val candidate = ControllerCandidate(
            name = "Xbox Wireless Controller",
            vendorId = 0x2022,
            productId = 0x3002,
            controllerNumber = 1,
            guid = guidOf(0x2022, 0x3002),
        )

        val result = rp5Repository.resolveControllerDevice(
            candidate,
            rp5Entries,
            rp5Repository.computeMirroredNames(rp5Entries),
        )

        assertEquals("/dev/input/event8", result?.path)
        assertTrue(result!!.isInternal)
        assertTrue(result.isKnownInternal)
    }

    private val rp5XboxName = "Xbox Wireless Controller"
    private val rp5XboxEntries = rp5Entries.take(2) + listOf(
        procEntry(rp5XboxName, BUS_BLUETOOTH, 0x045e, 0x0b13, eventName = "event10"),
        procEntry(rp5XboxName, BUS_USB, 0x2022, 0x3001, eventName = "event11"),
    )

    @Test
    fun rp5BuiltInPadKeepsItsNodeWhenXboxPadHasTheSameName() {
        val result = rp5Repository.resolveControllerDevice(
            rp5XboxCandidate(0x2022, 0x3002, controllerNumber = 1),
            rp5XboxEntries,
            rp5Repository.computeMirroredNames(rp5XboxEntries),
        )

        assertEquals("/dev/input/event8", result?.path)
        assertTrue(result!!.isKnownInternal)
        assertNull(result.hideNodePath)
        assertNull(result.mappingKey)
    }

    @Test
    fun rp5XboxTwinHidesItselfInsteadOfTheSameNameBuiltInPad() {
        val result = rp5Repository.resolveControllerDevice(
            rp5XboxCandidate(0x2022, 0x3001, controllerNumber = 2),
            rp5XboxEntries,
            rp5Repository.computeMirroredNames(rp5XboxEntries),
        )

        assertEquals("/dev/input/event11", result?.path)
        assertFalse(result!!.isInternal)
        assertEquals("/dev/input/event11", result.hideNodePath)
        assertEquals(MappingKey("045e:0b13"), result.mappingKey)
    }

    @Test
    fun rp5XboxOriginalHidesItsTwinInsteadOfTheSameNameBuiltInPad() {
        val result = repository.resolveControllerDevice(
            rp5XboxCandidate(0x045e, 0x0b13, controllerNumber = 2),
            rp5XboxEntries,
            repository.computeMirroredNames(rp5XboxEntries),
        )

        assertEquals("/dev/input/event10", result?.path)
        assertEquals("/dev/input/event11", result?.hideNodePath)
    }

    @Test
    fun rp5XboxOriginalHidesItsOwnNodeNotTheBuiltInPadWhenTheTwinIsAbsent() {
        // Untwinned on a handheld that republishes pads: its own node is what games list. The
        // built-in pad shares its name and must never be the answer.
        val entries = rp5XboxEntries.dropLast(1)
        val result = repository.resolveControllerDevice(
            rp5XboxCandidate(0x045e, 0x0b13, controllerNumber = 2),
            entries,
            repository.computeMirroredNames(entries),
        )

        assertEquals("/dev/input/event10", result?.path)
        assertEquals("/dev/input/event10", result?.hideNodePath)
    }

    @Test
    fun untwinnedPadOnAPlainPhoneIsNotHidden() {
        // No handheld vendor anywhere: a pad's own node is simply how it is listed.
        val entries = listOf(procEntry("8BitDo Ultimate 2C Wireless", BUS_BLUETOOTH, 0x2dc8, 0x301b, eventName = "event5"))
        val result = repository.resolveControllerDevice(
            ControllerCandidate("8BitDo Ultimate 2C Wireless", 0x2dc8, 0x301b, 1, "guid-8bitdo"),
            entries,
            repository.computeMirroredNames(entries),
        )

        assertEquals("/dev/input/event5", result?.path)
        assertNull(result?.hideNodePath)
    }

    // -- unlisted handhelds: hidden nodes and the remembered vendor ---------------------

    // A handheld no profile lists (vendor 0x3333) with an 8BitDo connected: the firmware deleted the
    // pad's real node (event9) and published a 0x3333 twin (event10).
    private val acmeVendor = 0x3333
    private val acmeEntries = listOf(
        procEntry("Acme Gamepad", BUS_USB, 0x3333, 0x0001, eventName = "event4"),
        procEntry("8BitDo Ultimate 2C Wireless", BUS_BLUETOOTH, 0x2dc8, 0x301b, eventName = "event9"),
        procEntry("8BitDo Ultimate 2C Wireless", BUS_USB, 0x3333, 0x0002, eventName = "event10"),
    )
    private val acmeBuiltIn = ControllerCandidate("Acme Gamepad", 0x3333, 0x0001, 1, guidOf(0x3333, 0x0001))
    private val acmeTwin = ControllerCandidate("8BitDo Ultimate 2C Wireless", 0x3333, 0x0002, 2, guidOf(0x3333, 0x0002))

    private fun acmeRepo(
        dev: Set<String>,
        hidden: Set<String> = emptySet(),
        learned: Int? = null,
        onLearned: (Int?) -> Unit = {},
    ) = AndroidInputDeviceRepository(
        pathExists = { it in dev },
        hiddenNodesProvider = { hidden },
        learnedVendorProvider = { learned },
        onLearnedVendorChanged = onLearned,
    )

    @Test
    fun anUnlistedHandheldIsInferredFromTheFirmwaresTwin() {
        val repo = acmeRepo(dev = setOf("/dev/input/event4", "/dev/input/event10"))

        val builtIn = repo.resolveControllerDevice(acmeBuiltIn, acmeEntries, repo.computeMirroredNames(acmeEntries))
        val twin = repo.resolveControllerDevice(acmeTwin, acmeEntries, repo.computeMirroredNames(acmeEntries))

        assertTrue(builtIn!!.isKnownInternal)
        assertFalse(twin!!.isInternal)
        assertEquals("/dev/input/event10", twin.hideNodePath)
    }

    @Test
    fun aTwinTheMirrorHidStillCountsWhenInferring() {
        // Mirror running: the firmware deleted the real node and the mirror hid the twin, so neither
        // is in /dev. Knowing what the mirror hid is what keeps the twin in the picture.
        val repo = acmeRepo(dev = setOf("/dev/input/event4"), hidden = setOf("/dev/input/event10"))

        val result = repo.resolveControllerDevice(acmeBuiltIn, acmeEntries, repo.computeMirroredNames(acmeEntries))

        assertTrue(result!!.isKnownInternal)
    }

    @Test
    fun aHiddenTwinNextToALiveRealPadIsNotReadBackwards() {
        // The firmware left the real node and the mirror hid the twin. Without knowing that, the
        // pattern reads as the 8BitDo's vendor republishing a 0x3333 pad: the 8BitDo would become
        // the built-in pad.
        val dev = setOf("/dev/input/event4", "/dev/input/event9")
        val repo = acmeRepo(dev = dev, hidden = setOf("/dev/input/event10"))
        val real = ControllerCandidate("8BitDo Ultimate 2C Wireless", 0x2dc8, 0x301b, 2, guidOf(0x2dc8, 0x301b))

        val snapshot = HandheldSnapshot(acmeEntries, { it in dev }, setOf("/dev/input/event10"))
        val result = repo.resolveControllerDevice(real, acmeEntries, repo.computeMirroredNames(acmeEntries))

        assertFalse(0x2dc8 in snapshot.firmwareVendors)
        assertFalse(result!!.isInternal)
    }

    @Test
    fun theInferredVendorIsRemembered() {
        var stored: Int? = null
        val repo = acmeRepo(dev = setOf("/dev/input/event4", "/dev/input/event10"), onLearned = { stored = it })

        repo.rememberLearnedVendor(acmeEntries)

        assertEquals(acmeVendor, stored)
    }

    @Test
    fun aRememberedVendorRecognisesTheBuiltInPadWithNoExternalConnected() {
        val alone = acmeEntries.take(1)
        val repo = acmeRepo(dev = setOf("/dev/input/event4"), learned = acmeVendor)

        val result = repo.resolveControllerDevice(acmeBuiltIn, alone, repo.computeMirroredNames(alone))

        assertTrue(result!!.isKnownInternal)
    }

    @Test
    fun withoutARememberedVendorAnUnlistedBuiltInPadIsNotRecognised() {
        val alone = acmeEntries.take(1)
        val repo = acmeRepo(dev = setOf("/dev/input/event4"))

        val result = repo.resolveControllerDevice(acmeBuiltIn, alone, repo.computeMirroredNames(alone))

        assertFalse(result!!.isKnownInternal)
    }

    @Test
    fun aRememberedVendorSeenOnARealPadIsDropped() {
        // A 0x3333 pad whose node was deleted next to a live same-name node of another vendor: here
        // 0x3333 is the republished pad, so it cannot be the firmware's vendor.
        val entries = listOf(
            procEntry("Acme Pad", BUS_BLUETOOTH, 0x3333, 0x0009, eventName = "event9"),
            procEntry("Acme Pad", BUS_USB, 0x4444, 0x0001, eventName = "event10"),
        )
        var stored: Int? = acmeVendor
        val repo = acmeRepo(dev = setOf("/dev/input/event10"), learned = acmeVendor, onLearned = { stored = it })

        repo.rememberLearnedVendor(entries)

        // The clear pair now names 0x4444 instead.
        assertEquals(0x4444, stored)
    }

    @Test
    fun aListedVendorIsNeverRemembered() {
        assertEquals(null, nextLearnedVendor(ODIN_VENDOR, emptySet(), emptyList(), { true }))
    }

    @Test
    fun aRememberedVendorContradictedByOtherInferredVendorsIsDropped() {
        assertEquals(null, nextLearnedVendor(acmeVendor, setOf(0x4444, 0x5555), emptyList(), { true }))
    }

    // -- twinTraits ------------------------------------------------------------------------

    // Bits from the real Odin capture with an 8BitDo Ultimate 2C connected (2026-12-04).
    private val odinPadKeys = setOf(0x66, 0x72, 0x73, 0x9e) + (0x130..0x13e) + setOf(0x220, 0x221, 0x222, 0x223, 0x244)
    private val odinPadAxes = setOf(0x00, 0x01, 0x02, 0x05, 0x09, 0x0a, 0x10, 0x11)
    private val eightBitDoKeys = (0x130..0x13f).toSet()

    private fun AndroidInputDeviceRepository.ProcInputEntry.bits(keys: Set<Int>, axes: Set<Int> = odinPadAxes) = copy(keyBits = keys, absBits = axes)

    @Test
    fun theOdinTwinOfAn8BitDoCarriesTheInternalPadsBits() {
        val entries = listOf(
            procEntry("Xbox Wireless Controller", BUS_USB, ODIN_VENDOR, 0x0112, eventName = "event7").bits(odinPadKeys),
            procEntry("8BitDo Ultimate 2C Wireless", BUS_BLUETOOTH, 0x2dc8, 0x301b, eventName = "event9").bits(eightBitDoKeys),
            procEntry("8BitDo Ultimate 2C Wireless", BUS_USB, ODIN_VENDOR, 0x0111, eventName = "event10").bits(odinPadKeys),
        )
        val repo = AndroidInputDeviceRepository(pathExists = { it != "/dev/input/event9" })

        val twin = repo.twinTraits(MappingKey.of(0x2dc8, 0x301b), entries)

        assertEquals(odinPadKeys, twin?.keys)
        assertEquals(odinPadAxes, twin?.axes)
    }

    @Test
    fun theRp6TwinIsFoundAndNotConfusedWithTheBuiltInPad() {
        // RP6: built-in pad and every twin share 2022:3001, so the twin is told apart by name.
        val builtIn = setOf(0x130, 0x131, 0x133, 0x134, 0x136, 0x137)
        val entries = listOf(
            procEntry("Retroid Pocket Controller", BUS_USB, 0x2022, 0x3001, eventName = "event5").bits(builtIn),
            procEntry("Pro Controller", BUS_BLUETOOTH, 0x057e, 0x2009, eventName = "event9").bits(eightBitDoKeys),
            procEntry("Pro Controller", BUS_USB, 0x2022, 0x3001, eventName = "event10").bits(builtIn),
        )
        val repo = AndroidInputDeviceRepository(pathExists = { it != "/dev/input/event9" })

        assertEquals(builtIn, repo.twinTraits(MappingKey.of(0x057e, 0x2009), entries)?.keys)
    }

    @Test
    fun aPadWithoutATwinHasNoTwinTraits() {
        val entries = listOf(
            procEntry("8BitDo Ultimate 2C Wireless", BUS_BLUETOOTH, 0x2dc8, 0x301b, eventName = "event5").bits(eightBitDoKeys),
        )

        assertNull(repository.twinTraits(MappingKey.of(0x2dc8, 0x301b), entries))
    }

    // -- Nintendo layout -----------------------------------------------------------

    private fun odinBuiltIn(productId: Int) = repository.resolveControllerDevice(
        ControllerCandidate("Xbox Wireless Controller", ODIN_VENDOR, productId, 1, guidOf(ODIN_VENDOR, productId)),
        listOf(procEntry("Xbox Wireless Controller", BUS_USB, ODIN_VENDOR, productId, eventName = "event7")),
        emptySet(),
    )

    @Test
    fun odinBuiltInPadInNintendoModeAsksForTheSwap() {
        val result = odinBuiltIn(0x0111)

        assertTrue(result!!.isInternal)
        assertTrue(result.nintendoLayout)
    }

    @Test
    fun odinBuiltInPadInXboxModeDoesNotSwap() {
        val result = odinBuiltIn(0x0112)

        assertTrue(result!!.isInternal)
        assertFalse(result.nintendoLayout)
    }

    @Test
    fun rp5BuiltInPadHasNoNintendoLayout() {
        val result = rp5Repository.resolveControllerDevice(
            rp5XboxCandidate(0x2022, 0x3002, controllerNumber = 1),
            rp5XboxEntries,
            rp5Repository.computeMirroredNames(rp5XboxEntries),
        )

        assertTrue(result!!.isInternal)
        assertFalse(result.nintendoLayout)
    }

    @Test
    fun anOdinTwinWithTheNintendoIdIsNotMarkedNintendoLayout() {
        // The twin carries 0x0111 too, but it is never the target: only the built-in pad asks.
        val entries = listOf(
            procEntry("Xbox Wireless Controller", BUS_USB, ODIN_VENDOR, 0x0112, eventName = "event7"),
            procEntry("8BitDo Ultimate 2C Wireless", BUS_BLUETOOTH, 0x2dc8, 0x301b, eventName = "event9"),
            procEntry("8BitDo Ultimate 2C Wireless", BUS_USB, ODIN_VENDOR, 0x0111, eventName = "event10"),
        )
        val repo = AndroidInputDeviceRepository(pathExists = { it != "/dev/input/event9" })
        val result = repo.resolveControllerDevice(
            ControllerCandidate("8BitDo Ultimate 2C Wireless", ODIN_VENDOR, 0x0111, 2, guidOf(ODIN_VENDOR, 0x0111)),
            entries,
            repo.computeMirroredNames(entries),
        )

        assertFalse(result!!.isInternal)
        assertFalse(result.nintendoLayout)
    }

    @Test
    fun rp5BuiltInPadDoesNotFallBackToTheSameNameXboxPad() {
        val entries = rp5XboxEntries.drop(1)
        val result = rp5Repository.resolveControllerDevice(
            rp5XboxCandidate(0x2022, 0x3002, controllerNumber = 1),
            entries,
            rp5Repository.computeMirroredNames(entries),
        )

        assertNull(result)
    }

    // -- stable identity (favourite) -------------------------------------------

    // Captured from an Odin 2 Portal with an 8BitDo Ultimate 2C on its 2.4 GHz dongle, through a hub.
    private val dongleBlocks = listOf(
        """
            I: Bus=0003 Vendor=2dc8 Product=301c Version=0111
            N: Name="8BitDo 8BitDo Ultimate 2C Wireless Controller"
            P: Phys=usb-xhci-hcd.2.auto-1.2.1/input0
            S: Sysfs=/devices/platform/soc/a600000.ssusb/xhci-hcd.2.auto/usb1/1-1/1-1.2/1-1.2.1/1-1.2.1:1.0/0003:2DC8:301C.002B/input/input240
            U: Uniq=E4AA8FA3BA
            H: Handlers=event9 cpufreq
        """.trimIndent(),
        """
            I: Bus=0003 Vendor=2020 Product=0111 Version=0000
            N: Name="8BitDo 8BitDo Ultimate 2C Wireless Controller"
            P: Phys=
            S: Sysfs=/devices/virtual/input/input241
            U: Uniq=
            H: Handlers=event10 cpufreq
        """.trimIndent(),
    )

    @Test
    fun parseProcInputBlockReadsUniqPhysAndInputNumber() {
        val (real, twin) = dongleBlocks.map { repository.parseProcInputBlock(it)!! }

        assertEquals("E4AA8FA3BA", real.uniq)
        assertEquals("usb-xhci-hcd.2.auto-1.2.1/input0", real.phys)
        assertEquals(240, real.inputNumber)
        assertEquals("", twin.uniq)
        assertEquals("", twin.phys)
        assertEquals(241, twin.inputNumber)
    }

    @Test
    fun stableIdOfATwinIsTheRealPadsSerial() {
        val entries = dongleBlocks.map { repository.parseProcInputBlock(it)!! }

        assertEquals("uniq/e4aa8fa3ba", repository.resolveStableId(entries[1], entries))
    }

    @Test
    fun stableIdFallsBackToThePortThenToTheModel() {
        val noSerial = stableEntry("Pad", 0x1234, 0x0001, input = 10, phys = "usb-1.2/input0")
        val nothing = stableEntry("Pad", 0x1234, 0x0001, input = 12)

        assertEquals("1234:0001/phys/usb-1.2/input0", repository.resolveStableId(noSerial, listOf(noSerial)))
        assertEquals("1234:0001/name/pad", repository.resolveStableId(nothing, listOf(nothing)))
    }

    @Test
    fun twoIdenticalPadsEachGetTheirOwnRealPadsIdentity() {
        val entries = listOf(
            stableEntry("Pro Controller", 0x057e, 0x2009, input = 69, uniq = "aa:aa"),
            stableEntry("Pro Controller", ODIN_VENDOR, 0x0111, input = 70),
            stableEntry("Pro Controller", 0x057e, 0x2009, input = 71, uniq = "bb:bb"),
            stableEntry("Pro Controller", ODIN_VENDOR, 0x0111, input = 72),
        )

        assertEquals("uniq/aa:aa", repository.resolveStableId(entries[1], entries))
        assertEquals("uniq/bb:bb", repository.resolveStableId(entries[3], entries))
    }

    @Test
    fun twoIdenticalPadsResolveToTwoDevicesInsteadOfOne() {
        val entries = listOf(
            stableEntry("Pro Controller", 0x057e, 0x2009, input = 69, uniq = "aa:aa", event = "event20"),
            stableEntry("Pro Controller", ODIN_VENDOR, 0x0111, input = 70, event = "event21"),
            stableEntry("Pro Controller", 0x057e, 0x2009, input = 71, uniq = "bb:bb", event = "event22"),
            stableEntry("Pro Controller", ODIN_VENDOR, 0x0111, input = 72, event = "event23"),
        )
        // As on the Odin: the real pads' nodes are gone, only the twins are in /dev.
        val repo = AndroidInputDeviceRepository(pathExists = { it.endsWith("event21") || it.endsWith("event23") })
        val candidates = listOf(2, 3).map {
            ControllerCandidate("Pro Controller", ODIN_VENDOR, 0x0111, it, guidOf(ODIN_VENDOR, 0x0111))
        }

        val devices = repo.resolveControllerDevices(candidates, entries, repo.computeMirroredNames(entries))

        assertEquals(listOf("/dev/input/event21", "/dev/input/event23"), devices.map { it.path })
        assertEquals(listOf("uniq/aa:aa", "uniq/bb:bb"), devices.map { it.stableId })
    }

    // Measured with an 8BitDo and a GameSir connected: the firmware twinned only the GameSir and left
    // the 8BitDo on its real node, which games then listed despite the mirror reading it.
    @Test
    fun anUntwinnedPadOnTheOdinHidesItsOwnRealNode() {
        val entries = listOf(
            stableEntry("Xbox Wireless Controller", ODIN_VENDOR, 0x0112, input = 7, event = "event7"),
            stableEntry("GameSir-Tegenaria Lite", ODIN_VENDOR, 0x0111, input = 287, event = "event9"),
            stableEntry("8BitDo Ultimate 2C", 0x2dc8, 0x301c, input = 292, uniq = "e4aa8fa3ba", event = "event13"),
        )
        val candidate = ControllerCandidate("8BitDo Ultimate 2C", 0x2dc8, 0x301c, 2, guidOf(0x2dc8, 0x301c))

        val result = repository.resolveControllerDevice(candidate, entries, repository.computeMirroredNames(entries))

        assertEquals("/dev/input/event13", result?.path)
        assertEquals("/dev/input/event13", result?.hideNodePath)
    }

    private fun stableEntry(
        name: String,
        vendorId: Int,
        productId: Int,
        input: Int,
        uniq: String = "",
        phys: String = "",
        event: String = "event$input",
    ) = AndroidInputDeviceRepository.ProcInputEntry(
        name = name,
        handlers = listOf(event),
        path = "/dev/input/$event",
        eventName = event,
        bus = BUS_USB,
        vendorId = vendorId,
        productId = productId,
        phys = phys,
        uniq = uniq,
        inputNumber = input,
    )

    private fun rp5XboxCandidate(vendorId: Int, productId: Int, controllerNumber: Int) =
        ControllerCandidate(rp5XboxName, vendorId, productId, controllerNumber, guidOf(vendorId, productId))


    // -- Retroid Pocket 6 ------------------------------------------------------
    // /proc/bus/input/devices captured on a real RP6 (eng.RP6.20260616) with an Xbox pad over
    // Bluetooth. The built-in pad is "Retroid Pocket Controller" on 2022:3001, the SAME id as the
    // virtual mouse and the republished twin of the external pad (the event9 original is deleted).

    private val rp6Entries = listOf(
        procEntry("Retroid Pocket Virtual Mouse", BUS_USB, 0x2022, 0x3001, eventName = "event8"),
        procEntry("Retroid Pocket Controller", BUS_USB, 0x2022, 0x3001, eventName = "event7"),
        procEntry("Xbox Wireless Controller", BUS_BLUETOOTH, 0x045e, 0x02e0, eventName = "event9"),
        procEntry("Xbox Wireless Controller", BUS_USB, 0x2022, 0x3001, eventName = "event10"),
    )
    private val rp6Repository = AndroidInputDeviceRepository(pathExists = { it != "/dev/input/event9" })

    private fun rp6Resolve(name: String, vendorId: Int, productId: Int, controllerNumber: Int) =
        rp6Repository.resolveControllerDevice(
            ControllerCandidate(name, vendorId, productId, controllerNumber, guidOf(vendorId, productId)),
            rp6Entries,
            rp6Repository.computeMirroredNames(rp6Entries),
        )

    @Test
    fun rp6BuiltInPadIsRecognisedAsInternalDespiteSharingItsIdWithTheTwin() {
        val result = rp6Resolve("Retroid Pocket Controller", 0x2022, 0x3001, controllerNumber = 2)

        assertEquals("/dev/input/event7", result?.path)
        assertTrue(result!!.isKnownInternal)
        assertNull(result.hideNodePath)
    }

    @Test
    fun rp6ExternalTwinIsNotInternalAndHidesItself() {
        val result = rp6Resolve("Xbox Wireless Controller", 0x2022, 0x3001, controllerNumber = 1)

        assertEquals("/dev/input/event10", result?.path)
        assertFalse(result!!.isInternal)
        assertEquals("/dev/input/event10", result.hideNodePath)
        assertEquals(MappingKey("045e:02e0"), result.mappingKey)
    }

    @Test
    fun rp6InternalPadStaysInternalWhenAndroidNumbersTheExternalPadFirst() {
        val internal = rp6Resolve("Retroid Pocket Controller", 0x2022, 0x3001, controllerNumber = 2)!!
        val external = rp6Resolve("Xbox Wireless Controller", 0x2022, 0x3001, controllerNumber = 1)!!

        val resolved = rp6Repository.resolveInternalController(listOf(external, internal), null)

        assertEquals("/dev/input/event7", resolved.single { it.isInternal }.path)
    }

    // -- Profiles from one table ----------------------------------------------

    @Test
    fun rp5TwinIsNotTakenForAnRp6BuiltInPadEvenWithoutARealNamesake() {
        // 2022:3001 is the RP6's built-in id but an RP5 twin. Should the real entry's name differ
        // from the twin's, the RP6 name rule alone would call the twin built-in. The RP5's reserved
        // 3002 being present says which handheld this is, so the twin is not.
        val entries = listOf(
            procEntry("Xbox Wireless Controller", BUS_USB, 0x2022, 0x3002, eventName = "event8"),
            procEntry("Pro Controller", BUS_BLUETOOTH, 0x057e, 0x2009, eventName = "event10"),
            procEntry("Nintendo Switch Pro Controller", BUS_USB, 0x2022, 0x3001, eventName = "event11"),
        )
        val result = rp5Repository.resolveControllerDevice(
            ControllerCandidate("Nintendo Switch Pro Controller", 0x2022, 0x3001, 2, guidOf(0x2022, 0x3001)),
            entries,
            rp5Repository.computeMirroredNames(entries),
        )

        assertEquals("/dev/input/event11", result?.path)
        assertFalse(result!!.isInternal)
    }

    @Test
    fun everyProfileDescribesTheBuiltInPadOfOneVendor() {
        HANDHELD_PROFILES.forEach { profile ->
            assertTrue(profile.name, profile.vendorId != 0)
            assertTrue(profile.name, profile.builtInPadProductIds.isNotEmpty())
        }
        fun reserved(handheld: String) = HANDHELD_PROFILES.single { it.name.startsWith(handheld) }
            .let { profile -> profile.builtInPadProductIds.filter { profile.reservesForBuiltInPad(profile.vendorId, it) } }
        assertEquals(listOf(0x3002), reserved("Retroid Pocket 5"))
        assertEquals(emptyList<Int>(), reserved("Retroid Pocket 6"))
        assertEquals(listOf(0x0112), reserved("AYN Odin"))
    }

    // -- Unlisted handheld ----------------------------------------------------
    // A handheld with no profile that behaves like the others: it republishes the external pad under
    // its own vendor (0x1234 here) and deletes the original node.

    private val unlistedEntries = listOf(
        procEntry("Anbernic Gamepad", BUS_USB, 0x1234, 0x0001, eventName = "event5"),
        procEntry("8BitDo Ultimate 2C Wireless", BUS_BLUETOOTH, 0x2dc8, 0x301b, eventName = "event6"),
        procEntry("8BitDo Ultimate 2C Wireless", BUS_USB, 0x1234, 0x0001, eventName = "event7"),
    )
    private val unlistedRepository = AndroidInputDeviceRepository(pathExists = { it != "/dev/input/event6" })

    @Test
    fun unlistedHandheldRepublishingAPadIsInferred() {
        assertEquals(setOf(0x1234), inferredFirmwareVendors(unlistedEntries) { it != "/dev/input/event6" })
    }

    @Test
    fun aPhoneWithABluetoothPadIsNotTakenForAHandheld() {
        // Same names, but the pad's own node is still there: nothing was republished.
        assertTrue(inferredFirmwareVendors(unlistedEntries) { true }.isEmpty())
    }

    @Test
    fun unlistedHandheldBuiltInPadIsDetectedWhenAPadIsRepublished() {
        val mirrored = unlistedRepository.computeMirroredNames(unlistedEntries)
        val internal = unlistedRepository.resolveControllerDevice(
            ControllerCandidate("Anbernic Gamepad", 0x1234, 0x0001, 2, guidOf(0x1234, 0x0001)),
            unlistedEntries,
            mirrored,
        )!!
        val external = unlistedRepository.resolveControllerDevice(
            ControllerCandidate("8BitDo Ultimate 2C Wireless", 0x1234, 0x0001, 1, guidOf(0x1234, 0x0001)),
            unlistedEntries,
            mirrored,
        )!!

        assertTrue(internal.isKnownInternal)
        assertFalse(external.isInternal)
        assertEquals("/dev/input/event7", external.path)
        assertEquals(MappingKey("2dc8:301b"), external.mappingKey)
        // Android numbered the external pad first; the built-in pad is still the internal one.
        val resolved = unlistedRepository.resolveInternalController(listOf(external, internal), null)
        assertEquals("/dev/input/event5", resolved.single { it.isInternal }.path)
    }


    // -- USB XInput pads read over usbfs -------------------------------------

    private val odinPad = ControllerDevice(
        name = "Odin Controller",
        path = "/dev/input/event2",
        guid = "odin",
        controllerNumber = 1,
        isInternal = true,
        isKnownInternal = true,
    )

    private fun usbEntry(driver: String = "") = AndroidInputDeviceRepository.UsbXInputEntry(
        interfaceName = "1-1.2:1.0",
        bus = 1,
        dev = 7,
        vendorId = 0x045e,
        productId = 0x028e,
        iface = 0,
        driver = driver,
        product = "Controller",
    )

    @Test
    fun parseUsbXInputScanReadsEachInterface() {
        val output = "1-1.2:1.0|1|7|045e|028e|00|xpad|Controller\n" +
            "1-1:1.0|1|3|2dc8|310a|00||\n" +
            "garbage line\n"

        val entries = repository.parseUsbXInputScan(output)

        assertEquals(listOf(usbEntry(driver = "xpad")), entries.take(1))
        assertEquals(2, entries.size)
        assertEquals(0x2dc8, entries[1].vendorId)
        assertEquals("", entries[1].driver)
        assertEquals("1-1", entries[1].port)
    }

    // PServer ran the plain /proc read fine but returned nothing for it once the USB scan was
    // chained onto the same command: every controller, the built-in pad included, vanished. The scan
    // must never be able to take the /proc read down with it.
    @Test
    fun aFailingUsbScanKeepsTheControllers() {
        val proc = """
            I: Bus=0003 Vendor=2020 Product=0112 Version=0000
            N: Name="Xbox Wireless Controller"
            H: Handlers=event12
        """.trimIndent()
        val shell = object : MirrorShell {
            override val isAvailable = true
            override fun exec(command: String) = true
            override fun read(command: String) = if (command == "cat /proc/bus/input/devices") proc else ""
            override fun launchDaemon(command: String) = true
        }

        val (entries, usb) = AndroidInputDeviceRepository(shell = shell, pathExists = { true }).readDeviceTables()

        assertEquals(listOf("/dev/input/event12"), entries.map { it.path })
        assertTrue(usb.isEmpty())
    }

    @Test
    fun usbXInputPadIsListed() {
        val listed = repository.withUsbXInputPads(listOf(odinPad), listOf(usbEntry()), emptyList())

        assertEquals(2, listed.size)
        val pad = listed[1]
        assertEquals("usb:001:007:0", pad.path)
        assertEquals("Xbox 360 Controller", pad.name)
        assertFalse(pad.isInternal)
        assertNull(pad.hideNodePath)
        assertEquals(MappingKey.of(0x045e, 0x028e), pad.mappingKey)
        assertEquals("045e:028e/usb/1-1.2", pad.stableId)
        assertEquals(guidOf(0x045e, 0x028e), pad.guid)
    }

    @Test
    fun xpadBoundPadListedOnce() {
        // xpad drives the pad (no rumble on the Odin's build), and the firmware republishes it: the
        // framework lists the twin. The usbfs entry, which can rumble, replaces it.
        val real = procEntry(name = "Microsoft X-Box 360 pad", bus = BUS_USB, vendorId = 0x045e, productId = 0x028e)
            .copy(sysfs = "/devices/platform/xhci-hcd.0.auto/usb1/1-1/1-1.2/1-1.2:1.0/input/input70")
        val twin = procEntry(name = "Microsoft X-Box 360 pad", bus = BUS_USB, vendorId = ODIN_VENDOR, productId = 0x0111)
        val twinDevice = ControllerDevice(
            name = twin.name,
            path = twin.path,
            guid = "twin",
            controllerNumber = 2,
        )

        val listed = repository.withUsbXInputPads(
            listOf(odinPad, twinDevice),
            listOf(usbEntry(driver = "xpad")),
            listOf(real, twin),
        )

        assertEquals(listOf("/dev/input/event2", "usb:001:007:0"), listed.map { it.path })
    }

    // The 8BitDo dongle exposes a keyboard and a mouse over HID next to its XInput interface; the
    // framework took the "Keyboard" node for a pad and automatic mode mirrored it. The usbfs entry
    // stands for the whole dongle.
    @Test
    fun aDongleSideInterfaceIsNotListed() {
        val keyboard = procEntry(name = "8BitDo 8BitDo Ultimate 2C Wireless (WUKONG) Keyboard", bus = BUS_USB, vendorId = 0x2dc8, productId = 0x310a)
            .copy(sysfs = "/devices/platform/xhci-hcd.0.auto/usb1/1-1/1-1.2/1-1.2.3/1-1.2.3:1.1/0003:2DC8:310A.0042/input/input80")
        val keyboardDevice = ControllerDevice(name = keyboard.name, path = keyboard.path, guid = "kb", controllerNumber = 2)
        val dongle = usbEntry().copy(interfaceName = "1-1.2.3:1.0", dev = 31, vendorId = 0x2dc8, productId = 0x310a)
        // Another pad on the hub's neighbouring port must stay.
        val neighbour = procEntry(name = "Performance Designed Products Controller", bus = BUS_USB, vendorId = 0x054c, productId = 0x09cc)
            .copy(sysfs = "/devices/platform/xhci-hcd.0.auto/usb1/1-1/1-1.2/1-1.2.1/1-1.2.1:1.0/0003:054C:09CC.0040/input/input70")
        val neighbourDevice = ControllerDevice(name = neighbour.name, path = neighbour.path, guid = "pdp", controllerNumber = 3)

        val listed = repository.withUsbXInputPads(
            listOf(odinPad, keyboardDevice, neighbourDevice),
            listOf(dongle),
            listOf(keyboard, neighbour),
        )

        assertEquals(listOf("/dev/input/event2", neighbour.path, "usb:001:031:0"), listed.map { it.path })
    }

    // A knock-off 360 dongle calls itself just "Controller"; xpad used to list it as an X-Box 360 pad.
    @Test
    fun aGenericUsbNameReadsAsA360Controller() {
        for (generic in listOf("Controller", "gamepad", "", "  ")) {
            val pad = repository.withUsbXInputPads(listOf(odinPad), listOf(usbEntry().copy(product = generic)), emptyList())[1]
            assertEquals("Xbox 360 Controller", pad.name)
            assertEquals("045e:028e/usb/1-1.2", pad.stableId)  // a saved pick still matches
        }
        val named = repository.withUsbXInputPads(
            listOf(odinPad),
            listOf(usbEntry().copy(product = "8BitDo Ultimate 2C Wireless (WUKONG)")),
            emptyList(),
        )[1]
        assertEquals("8BitDo Ultimate 2C Wireless (WUKONG)", named.name)
    }

    @Test
    fun usbPadListingSurvivesTheDetach() {
        // Before: xpad bound, its evdev node and twin listed. After the daemon claims the interface:
        // no driver, no evdev. The pad must read as the same controller both times.
        val before = repository.withUsbXInputPads(listOf(odinPad), listOf(usbEntry(driver = "xpad")), emptyList())
        val after = repository.withUsbXInputPads(listOf(odinPad), listOf(usbEntry()), emptyList())

        assertEquals(before, after)
    }

    // -- SDL pads (input_mirror --scan) ---------------------------------------

    private val hub = "/devices/platform/soc/a600000.ssusb/a600000.dwc3/xhci-hcd.2.auto/usb1/1-1/1-1.2"

    private fun sdlLine(
        source: String,
        vidPid: String,
        guid: String,
        serial: String,
        driver: String,
        syspath: String,
        name: String,
    ) = listOf("pad", source, vidPid, guid, serial, driver, "1", syspath, name).joinToString("\t")

    private val gameSirLine = sdlLine(
        "sdl:/dev/hidraw2#0", "054c:09cc", "03008fe54c050000cc09000079016800", "8c-41-f2-0c-05-f0", "ps4",
        "/sys$hub/1-1.2.4/1-1.2.4:1.0/0003:054C:09CC.0004", "PS4 Controller",
    )

    @Test
    fun sdlPadReplacesItsKernelEntry() {
        // The firmware republished the GameSir: the framework lists its twin, which is what we hide.
        val real = procEntry("Wireless Controller", BUS_USB, 0x054c, 0x09cc)
            .copy(sysfs = "$hub/1-1.2.4/1-1.2.4:1.0/0003:054C:09CC.0004/input/input98")
        val twin = procEntry("Wireless Controller", BUS_USB, ODIN_VENDOR, 0x0111)
        val twinDevice = ControllerDevice(
            name = twin.name, path = twin.path, guid = "twin", controllerNumber = 2,
            hideNodePath = twin.path, stableId = "old",
        )

        val listed = repository.withSdlPads(
            listOf(odinPad, twinDevice),
            repository.sdlPadsFrom(gameSirLine + "\n", null, listOf(real, twin)),
            listOf(real, twin),
        )

        assertEquals(listOf("/dev/input/event2", "sdl:/dev/hidraw2#0"), listed.map { it.path })
        val pad = listed[1]
        assertEquals("PS4 Controller", pad.name)
        assertEquals("03008fe54c050000cc09000079016800", pad.guid)
        // The key leaves out the firmware version (0x0179 here): a pad's update must not lose its mapping.
        assertEquals(MappingKey("sdl:03008fe54c050000cc09000000006800"), pad.mappingKey)
        // The version is what tells the GameSir from the DualShock 4 it passes as.
        assertEquals(MappingKey("sdl:03008fe54c050000cc09000079016800"), pad.extrasKey)
        assertEquals("054c:09cc/sn/8c-41-f2-0c-05-f0", pad.stableId)
        assertEquals(twin.path, pad.hideNodePath)
        assertFalse(pad.isInternal)
    }

    // Read off an Odin with an Xbox One S pad paired over Bluetooth: the built-in pad, the external one
    // and its twin all carry one name.
    private val xboxBlock = listOf(
        procEntry("Xbox Wireless Controller", BUS_USB, ODIN_VENDOR, 0x0112, eventName = "event9")
            .copy(sysfs = "/devices/virtual/input/input868", inputNumber = 868),
        procEntry("Xbox Wireless Controller", BUS_BLUETOOTH, 0x045e, 0x02fd, eventName = "event7")
            .copy(sysfs = "/devices/virtual/misc/uhid/0005:045E:02FD.0093/input/input1021", inputNumber = 1021),
        procEntry("Xbox Wireless Controller", BUS_USB, ODIN_VENDOR, 0x0111, eventName = "event8")
            .copy(sysfs = "/devices/virtual/input/input1022", inputNumber = 1022),
    )

    @Test
    fun aPadNamedLikeTheOdinsOwnKeepsItsTwin() {
        val (_, real, twin) = xboxBlock

        assertEquals(real, repository.pairedRealEntry(twin, xboxBlock))
    }

    @Test
    fun theOdinsPadStaysInternalNextToAPadOfItsName() {
        // The firmware deleted the real pad's node.
        val repository = AndroidInputDeviceRepository(pathExists = { it != "/dev/input/event7" })
        val devices = repository.resolveControllerDevices(
            listOf(
                ControllerCandidate("Xbox Wireless Controller", ODIN_VENDOR, 0x0111, 2, "twin"),
                ControllerCandidate("Xbox Wireless Controller", ODIN_VENDOR, 0x0112, 1, "own"),
            ),
            xboxBlock,
            repository.computeMirroredNames(xboxBlock),
        )

        assertEquals(listOf("/dev/input/event8" to false, "/dev/input/event9" to true), devices.map { it.path to it.isKnownInternal })
    }

    @Test
    fun anSdlPadNamedLikeTheOdinsOwnHidesItsTwin() {
        val line = sdlLine(
            "sdl:/dev/hidraw0#0", "045e:02fd", "050018dc5e040000fd02000000006800", "aa-bb-cc-dd-ee-ff", "xboxone",
            "/sys/devices/virtual/misc/uhid/0005:045E:02FD.0093", "Xbox One S Controller",
        )

        val listed = repository.withSdlPads(listOf(odinPad), repository.sdlPadsFrom(line, null, xboxBlock), xboxBlock)

        assertEquals("/dev/input/event8", listed[1].hideNodePath)
    }

    // A DualShock the firmware did not republish: the framework lists its touchpad, motion sensors or
    // pad, one at a time as it notices them. The daemon hides the pad's own nodes itself; naming one
    // here changed the hide set on every read and restarted the mirror each time. Only a firmware
    // twin, which the daemon cannot know, is the app's to name.
    @Test
    fun anSdlPadLeavesItsOwnNodesToTheDaemon() {
        val base = "$hub/1-1.2.4/1-1.2.4:1.0/0003:054C:09CC.0004/input"
        val touchpad = procEntry("Wireless Controller Touchpad", BUS_USB, 0x054c, 0x09cc)
            .copy(sysfs = "$base/input284", keyBits = setOf(0x110, 0x14a))
        val pad = procEntry("Wireless Controller", BUS_USB, 0x054c, 0x09cc)
            .copy(sysfs = "$base/input283", keyBits = (0x130..0x13d).toSet())
        val touchDevice = ControllerDevice(name = touchpad.name, path = touchpad.path, guid = "t", controllerNumber = 2, hideNodePath = touchpad.path)
        val padDevice = ControllerDevice(name = pad.name, path = pad.path, guid = "p", controllerNumber = 3, hideNodePath = pad.path)

        for (order in listOf(listOf(touchDevice, padDevice), listOf(padDevice, touchDevice))) {
            val listed = repository.withSdlPads(
                listOf(odinPad) + order,
                repository.sdlPadsFrom(gameSirLine, null, listOf(touchpad, pad)),
                listOf(touchpad, pad),
            )
            assertEquals(listOf("/dev/input/event2", "sdl:/dev/hidraw2#0"), listed.map { it.path })
            assertNull(listed[1].hideNodePath)
        }
    }

    @Test
    fun sdlPadsKeepOneOrderWhicheverTheMirrorHolds() {
        // The scan skips the pad the mirror holds, and its line is carried over at the end. With no
        // favourite the mirror takes the first pad, so an order that followed the held pad sent the
        // mirror back and forth between two pads forever, buzzing each one on every start.
        val gameSir = sdlLine(
            "sdl:/dev/hidraw1#0", "057e:2009", "0300d71f7e0500000920000079016803", "", "switchpro",
            "/sys$hub/1-1.2.2/1-1.2.2:1.0/0003:057E:2009.001A", "GameSir (Switch)",
        )
        val eightBitDo = sdlLine(
            "sdl:1-1.2.1:1.0#0", "2dc8:310a", "03006594c82d00000a31000014016800", "E4AA8FA3BA", "xboxone",
            "/sys$hub/1-1.2.1", "8BitDo Ultimate 2C Wireless (Xbox)",
        )

        val holdingGameSir = repository.sdlPadsFrom(eightBitDo + "\n" + gameSir, null, emptyList())
        val holding8BitDo = repository.sdlPadsFrom(gameSir + "\n" + eightBitDo, null, emptyList())

        assertEquals(holdingGameSir.map { it.source }, holding8BitDo.map { it.source })
    }

    @Test
    fun hidPadWithoutASerialIsKnownByItsUsbPort() {
        // A Switch-mode pad reports no USB serial. Its hidraw number changes with every replug, so
        // the id is the USB port the hidraw node sits under, as the kernel list saved it ("usb/").
        val line = sdlLine(
            "sdl:/dev/hidraw1#0", "057e:2009", "0300d71f7e0500000920000079016803", "", "switchpro",
            "/sys$hub/1-1.2.2/1-1.2.2:1.0/0003:057E:2009.001A", "GameSir (Switch)",
        )

        val pad = repository.withSdlPads(listOf(odinPad), repository.sdlPadsFrom(line, null, emptyList()), emptyList())[1]

        assertEquals("057e:2009/port/1-1.2.2:1.0", pad.stableId)
        assertTrue(pad.isFavorite("057e:2009/usb/1-1.2.2"))
    }

    @Test
    fun gamecubeAdapterListsOnePadPerPort() {
        val adapter = "/sys$hub/1-1.2.1"
        val scan = (0..2).joinToString("\n") { n ->
            sdlLine("sdl:1-1.2.1:1.0#$n", "057e:0337", "gc$n", "", "gamecube", adapter, "Nintendo GameCube Controller")
        }

        val listed = repository.withSdlPads(listOf(odinPad), repository.sdlPadsFrom(scan, null, emptyList()), emptyList())

        assertEquals(
            listOf("057e:0337/port/1-1.2.1:1.0", "057e:0337/port/1-1.2.1:1.0#1", "057e:0337/port/1-1.2.1:1.0#2"),
            listed.drop(1).map { it.stableId },
        )
        assertEquals(3, listed.drop(1).map { it.path }.toSet().size)
    }

    @Test
    fun aPadSdlCannotDriveStaysOnTheKernelList() {
        val other = procEntry("Some Arcade Stick", BUS_USB, 0x0f0d, 0x00c1)
            .copy(sysfs = "$hub/1-1.2.5/1-1.2.5:1.0/0003:0F0D:00C1.0009/input/input120")
        val otherDevice = ControllerDevice(name = other.name, path = other.path, guid = "stick", controllerNumber = 3)

        val listed = repository.withSdlPads(
            listOf(odinPad, otherDevice),
            repository.sdlPadsFrom(gameSirLine, null, listOf(other)),
            listOf(other),
        )

        assertEquals(listOf("/dev/input/event2", other.path, "sdl:/dev/hidraw2#0"), listed.map { it.path })
    }

    @Test
    fun aFailedScanKeepsTheKernelList() {
        val devices = listOf(odinPad, ControllerDevice(name = "Pad", path = "/dev/input/event5", guid = "p", controllerNumber = 2))
        for (output in listOf("", "input_mirror: unknown option --scan\n", "pad\tsdl:x#0\tshort")) {
            val pads = repository.sdlPadsFrom(output, null, emptyList())
            assertTrue(pads.isEmpty())
            assertEquals(devices, repository.withSdlPads(devices, pads, emptyList()))
        }
    }

    @Test
    fun theRunningPadIsListedFromTheHeartbeat() {
        // The scan skips the pad the mirror holds; the heartbeat reports it in the same format.
        val held = parseSdlPadLine(gameSirLine)!!
        val eightBitDo = sdlLine(
            "sdl:1-1.2.3:1.0#0", "2dc8:310a", "8bd", "E4AA8FA3BA", "xboxone", "/sys$hub/1-1.2.3", "8BitDo Ultimate 2C",
        )

        val pads = repository.sdlPadsFrom(eightBitDo, held, emptyList())
        assertEquals(listOf("sdl:1-1.2.3:1.0#0", "sdl:/dev/hidraw2#0"), pads.map { it.source })
        // Listed by both (a scan from before the start): once.
        assertEquals(1, repository.sdlPadsFrom(gameSirLine, held, emptyList()).size)
    }

    @Test
    fun internalPadAndTwinsNeverComeFromTheScan() {
        val internal = procEntry("Xbox Wireless Controller", BUS_USB, ODIN_VENDOR, 0x0112)
        val scan = listOf(
            sdlLine("sdl:/dev/hidraw0#0", "2020:0112", "odin", "", "xbox360", "/sys/devices/virtual/x", "Odin"),
            sdlLine("sdl:/dev/input/event7#0", "2020:0111", "twin", "", "standard", "", "Twin"),
            gameSirLine,
        ).joinToString("\n")

        val listed = repository.withSdlPads(listOf(odinPad), repository.sdlPadsFrom(scan, null, listOf(internal)), listOf(internal))

        assertEquals(listOf("/dev/input/event2", "sdl:/dev/hidraw2#0"), listed.map { it.path })
        assertTrue(listed[0].isKnownInternal)
    }

    @Test
    fun anSdlPadReplacesTheUsbEntryOfItsPort() {
        val dongle = usbEntry().copy(interfaceName = "1-1.2.3:1.0", dev = 10, vendorId = 0x2dc8, productId = 0x310a)
        val withUsb = repository.withUsbXInputPads(listOf(odinPad), listOf(dongle), emptyList())
        val eightBitDo = sdlLine(
            "sdl:1-1.2.3:1.0#0", "2dc8:310a", "8bd", "E4AA8FA3BA", "xboxone", "/sys$hub/1-1.2.3", "8BitDo Ultimate 2C",
        )

        val listed = repository.withSdlPads(withUsb, repository.sdlPadsFrom(eightBitDo, null, emptyList()), emptyList())

        assertEquals(listOf("/dev/input/event2", "sdl:1-1.2.3:1.0#0"), listed.map { it.path })
        assertEquals("2dc8:310a/sn/E4AA8FA3BA", listed[1].stableId)
    }

    // The scan lists an Xbox One pad its kernel driver still holds. Reading it through SDL is what gives
    // it rumble, so it takes the place of the twin Android lists, which is the node to hide.
    @Test
    fun aScannedXboxOnePadReplacesTheTwinOfItsKernelPad() {
        val real = procEntry("Microsoft Xbox One S pad", BUS_USB, 0x045e, 0x02ea)
            .copy(sysfs = "$hub/1-1.2/1-1.2:1.0/input/input98")
        val twin = procEntry("Microsoft Xbox One S pad", BUS_USB, ODIN_VENDOR, 0x0111)
        val twinDevice = ControllerDevice(
            name = twin.name, path = twin.path, guid = "twin", controllerNumber = 2, hideNodePath = twin.path,
        )
        val line = sdlLine(
            "sdl:1-1.2:1.0#0", "045e:02ea", "030000005e040000ea02000001036800", "", "xboxone", "/sys$hub/1-1.2",
            "Xbox One S Controller",
        )

        val listed = repository.withSdlPads(
            listOf(odinPad, twinDevice), repository.sdlPadsFrom(line, null, listOf(real, twin)), listOf(real, twin),
        )

        assertEquals(listOf("/dev/input/event2", "sdl:1-1.2:1.0#0"), listed.map { it.path })
        assertEquals("045e:02ea/port/1-1.2:1.0", listed[1].stableId)
        assertEquals(twin.path, listed[1].hideNodePath)
    }

    // Android lists the firmware's twin a few seconds after /proc has it. Read from /proc, the node to
    // hide is known on the first tick, so the mirror never starts without it and restarts to add it.
    @Test
    fun sdlPadHidesItsTwinBeforeAndroidListsIt() {
        val real = procEntry("Wireless Controller", BUS_USB, 0x054c, 0x09cc)
            .copy(sysfs = "$hub/1-1.2.4/1-1.2.4:1.0/0003:054C:09CC.0004/input/input98")
        val twin = procEntry("Wireless Controller", BUS_USB, ODIN_VENDOR, 0x0111)
        val listed = repository.withSdlPads(
            listOf(odinPad),
            repository.sdlPadsFrom(gameSirLine, null, listOf(real, twin)),
            listOf(real, twin),
        )
        assertEquals(listOf("/dev/input/event2", "sdl:/dev/hidraw2#0"), listed.map { it.path })
        assertEquals(twin.path, listed[1].hideNodePath)
    }

    private fun procEntry(
        name: String,
        bus: Int,
        vendorId: Int,
        productId: Int,
        eventName: String = "event${entrySequence++}",
    ) = AndroidInputDeviceRepository.ProcInputEntry(
        name = name,
        handlers = listOf(eventName),
        path = "/dev/input/$eventName",
        eventName = eventName,
        bus = bus,
        vendorId = vendorId,
        productId = productId,
    )

    private var entrySequence = 0

    // The mapping wizard captures an SDL pad in the daemon's SDL layout, so that is the layout its
    // profile is saved against.
    @Test
    fun sdlCaptureIsSavedUnderSdl() {
        assertEquals(com.odininputmirror.domain.profile.SDL_LAYOUT, repository.readNodeLayout("sdl:/dev/hidraw0#0"))
        assertEquals(com.odininputmirror.domain.profile.SDL_LAYOUT, repository.readNodeLayout("sdl:1-1.2.1:1.0#0"))
    }
}
