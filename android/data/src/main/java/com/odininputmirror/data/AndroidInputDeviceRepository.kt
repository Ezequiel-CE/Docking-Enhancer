package com.odininputmirror.data

import android.view.InputDevice
import com.odininputmirror.domain.model.ControllerDevice
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.model.PadConnection
import com.odininputmirror.domain.model.PadFamily
import com.odininputmirror.domain.model.SdlPad
import com.odininputmirror.domain.model.TargetTraits
import com.odininputmirror.domain.profile.ControllerIdentity
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.SDL_LAYOUT
import com.odininputmirror.domain.repository.InputDeviceRepository
import java.io.File
import java.util.Locale

// The supervisor lists every 2.5 s with a mirror on and every 8 s at the slowest.
private const val RECENT_MS = 10_000L

internal class AndroidInputDeviceRepository(
    private val shell: MirrorShell = UnavailableShell,
    private val pathExists: (String) -> Boolean = { File(it).exists() },
    private val manualInternalGuidProvider: () -> String? = { null },
    // Path of the mirror source we may have hidden (its /dev node unlinked). Lets us re-materialise
    // it from /proc so the UI and auto-mirror logic still see the controller being mirrored.
    private val hiddenSourcePathProvider: () -> String? = { null },
    // True only while the mirror is actually running. Gates re-materialisation so a STALE persisted
    // source (from a prior session, e.g. a real node that never has a /dev entry) is never revived
    // when nothing is running — which would otherwise block restarting on the live node.
    private val mirrorRunningProvider: () -> Boolean = { false },
    private val keyLayouts: KeyLayoutFiles = KeyLayoutFiles(),
    // The nodes the app asked the mirror to hide. Out of /dev because of us, so the handheld
    // detection still counts them as present (see HandheldSnapshot).
    private val hiddenNodesProvider: () -> Set<String> = { emptySet() },
    // A firmware vendor inferred on an earlier read, remembered so an unlisted handheld is still
    // recognised with no external pad connected. Written back whenever a read changes it.
    private val learnedVendorProvider: () -> Int? = { null },
    private val onLearnedVendorChanged: (Int?) -> Unit = {},
    // `input_mirror --scan`'s output: the pads SDL can drive. "" when it cannot run (see sdlPadsFrom).
    private val sdlScan: () -> String = { "" },
    // The pad the running mirror holds through SDL, from its heartbeat: the scan leaves it unopened.
    private val openPadProvider: () -> SdlPad? = { null },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : InputDeviceRepository {
    private fun handheldSnapshot(entries: List<ProcInputEntry>): HandheldSnapshot =
        HandheldSnapshot(entries, pathExists, hiddenNodesProvider(), learnedVendorProvider())

    /**
     * What the internal pad can actually receive, straight from the running system: its capability
     * bitmasks out of /proc, and its Android key layout for what the codes mean.
     *
     * Taken from the last listing when it is recent. Listing can take three seconds, the Mapping screen
     * waits for this to open, and the supervisor makes a listing every few seconds while it is on.
     */
    override fun targetTraits(): TargetTraits? {
        val recent = recentInternal?.takeIf { nowMs() - it.first < RECENT_MS }?.second
        val entry = recent ?: run {
            getConnectedControllers()
            recentInternal?.second ?: return null
        }
        if (entry.keyBits.isEmpty() && entry.absBits.isEmpty()) {
            return null
        }
        val layout = keyLayouts.resolve(entry.vendorId, entry.productId)
        return TargetTraits(
            keys = entry.keyBits,
            axes = entry.absBits,
            keyLabels = layout.keyLabels,
            axisLabels = layout.axisLabels,
        )
    }

    // The built-in pad's entry in the last listing, and when that was. Null when it had none.
    @Volatile
    private var recentInternal: Pair<Long, ProcInputEntry>? = null

    internal fun rememberInternal(entries: List<ProcInputEntry>, devices: List<ControllerDevice>) {
        val path = devices.firstOrNull { it.isInternal }?.path
        recentInternal = entries.firstOrNull { it.path == path }?.let { nowMs() to it }
    }

    // The real pad keeps its /proc entry — bitmasks included — even while its /dev node is hidden,
    // which is exactly when seeding runs.
    override fun sourceTraits(key: MappingKey): TargetTraits? {
        val entries = readProcEntries()
        val firmwareVendors = handheldSnapshot(entries).firmwareVendors
        val entry = entries.firstOrNull {
            it.vendorId !in firmwareVendors &&
                it.vendorId != 0 &&
                MappingKey.of(it.vendorId, it.productId) == key
        } ?: return null
        if (entry.keyBits.isEmpty() && entry.absBits.isEmpty()) {
            return null
        }
        return TargetTraits(keys = entry.keyBits, axes = entry.absBits)
    }

    override fun twinTraits(key: MappingKey): TargetTraits? = twinTraits(key, readProcEntries())

    // The real pad's own /proc entry, which keeps its bus, version and name while its node is hidden.
    override fun identity(key: MappingKey): ControllerIdentity? {
        val entries = readProcEntries()
        val firmwareVendors = handheldSnapshot(entries).firmwareVendors
        val entry = entries.firstOrNull {
            it.vendorId !in firmwareVendors && it.vendorId != 0 && MappingKey.of(it.vendorId, it.productId) == key
        } ?: return null
        return ControllerIdentity(entry.bus, entry.vendorId, entry.productId, entry.version, entry.name)
    }

    // What the daemon actually reads: the twin when the firmware republished the pad, else the pad.
    override fun readNodeLayout(path: String): Layout? {
        // The daemon writes an SDL pad in SDL's fixed layout, whatever the pad.
        if (path.startsWith("sdl:")) return SDL_LAYOUT
        val entry = readProcEntries().firstOrNull { it.path == path } ?: return null
        if (entry.keyBits.isEmpty() && entry.absBits.isEmpty()) return null
        return Layout(keys = entry.keyBits, axes = entry.absBits)
    }

    // The twin is a firmware-vendor node under the real pad's name, and not the built-in pad. With
    // two pads of one name, the pairing by creation order says which twin is this pad's.
    internal fun twinTraits(key: MappingKey, entries: List<ProcInputEntry>): TargetTraits? {
        val handheld = handheldSnapshot(entries)
        val real = entries.firstOrNull {
            !handheld.isFirmwareVendor(it.vendorId) &&
                it.vendorId != 0 &&
                MappingKey.of(it.vendorId, it.productId) == key
        } ?: return null
        val twin = entries.firstOrNull { entry ->
            handheld.isFirmwareVendor(entry.vendorId) &&
                !handheld.isSurelyBuiltIn(entry.vendorId, entry.productId) &&
                entry.name.equals(real.name, ignoreCase = true) &&
                pairedRealEntry(entry, entries)?.path == real.path
        } ?: return null
        if (twin.keyBits.isEmpty() && twin.absBits.isEmpty()) {
            return null
        }
        return TargetTraits(keys = twin.keyBits, axes = twin.absBits)
    }

    private fun readProcEntries(): List<ProcInputEntry> = parseProcEntries(shell.read("cat /proc/bus/input/devices"))

    // /proc's input devices and the USB XInput interfaces, as one tick sees them.
    //
    // Two separate reads, on purpose. Chained onto the /proc read as one command, the scan made
    // PServer hand back nothing at all (the read ran fine from adb; through the service the whole
    // output was empty), and with it went every controller. Apart, a scan that fails costs only the
    // USB pads. The scan also runs from a script file, so what PServer is handed stays a short
    // command with no quoting of its own.
    internal fun readDeviceTables(): Pair<List<ProcInputEntry>, List<UsbXInputEntry>> =
        readProcEntries() to parseUsbXInputScan(shell.readScript(USB_SCAN_SCRIPT, USB_XINPUT_SCAN))

    private fun parseProcEntries(output: String): List<ProcInputEntry> =
        output.split(Regex("\\n\\s*\\n")).mapNotNull { parseProcInputBlock(it) }

    override fun getConnectedControllers(): List<ControllerDevice> {
        val (procEntries, usbEntries) = readDeviceTables()
        rememberLearnedVendor(procEntries)

        val mirroredNames = computeMirroredNames(procEntries)

        val candidates = InputDevice.getDeviceIds()
            .asSequence()
            .mapNotNull { id -> InputDevice.getDevice(id) }
            .filter { device -> isPhysicalGameController(device) }
            .map { it.toCandidate() }
            .toList()
        val framework = resolveControllerDevices(candidates, procEntries, mirroredNames)

        val kernel = withUsbXInputPads(
            (framework + hiddenSourceDevice(framework, procEntries)).sortedBy { it.controllerNumber },
            usbEntries,
            procEntries,
        )
        // A scan that fails costs only the SDL pads: the kernel's list stands.
        val scan = runCatching { sdlScan() }.getOrDefault("")
        val openPad = if (mirrorRunningProvider()) openPadProvider() else null
        val devices = withSdlPads(kernel, sdlPadsFrom(scan, openPad, procEntries), procEntries)

        return resolveInternalController(devices, manualInternalGuidProvider())
            .also { rememberInternal(procEntries, it) }
    }

    /**
     * The USB pads the daemon reads over usbfs (see xinput_usb.c), added after the framework's.
     *
     * A 360 pad the kernel cannot drive (the 8BitDo dongle in X-input) has no evdev node, so this is
     * the only way it is listed at all. One xpad does drive (a knock-off 360 dongle) is listed by the
     * framework too, through xpad's node or the firmware's twin of it; that entry is dropped (as is a
     * dongle's HID side interface the framework mistakes for a pad), since
     * xpad gives it no rumble on these handhelds and the usbfs entry has it. The usbfs entry's path
     * and identity do not depend on the driver, so the daemon detaching xpad changes nothing here.
     */
    internal fun withUsbXInputPads(
        devices: List<ControllerDevice>,
        usb: List<UsbXInputEntry>,
        procEntries: List<ProcInputEntry>,
    ): List<ControllerDevice> {
        if (usb.isEmpty()) {
            return devices
        }
        val handheld = handheldSnapshot(procEntries)
        // Anything on the same USB device: the XInput interface xpad drives, and the side interfaces
        // a dongle adds over HID (the 8BitDo's "Keyboard" and "Mouse"), which the framework may take
        // for a pad of their own. "/<port>:" matches that device's interfaces and no other port's.
        val driven = procEntries.filter { entry ->
            usb.any { entry.sysfs.contains("/${it.port}:") }
        }
        val kept = devices.filter { device ->
            if (device.isKnownInternal) {
                return@filter true
            }
            val entry = procEntries.firstOrNull { it.path == device.path } ?: return@filter true
            val real = if (handheld.isFirmwareVendor(entry.vendorId)) pairedRealEntry(entry, procEntries) else entry
            real == null || real !in driven
        }
        return kept + usb.map { it.toControllerDevice() }
    }

    /**
     * The pads in a scan's output, plus the one the running mirror holds (which the scan skips),
     * once each. Never the handheld's own pad or a firmware twin: those are the kernel's to list, and
     * the daemon leaves them out already.
     */
    internal fun sdlPadsFrom(scan: String, openPad: SdlPad?, procEntries: List<ProcInputEntry>): List<SdlPad> {
        val handheld = handheldSnapshot(procEntries)
        return (scan.lineSequence().mapNotNull { parseSdlPadLine(it) }.toList() + listOfNotNull(openPad))
            .distinctBy { it.source }
            .filter { pad ->
                val vendor = pad.vendorProduct.substringBefore(':').toIntOrNull(16) ?: return@filter false
                vendor != FIRMWARE_PAD_VENDOR && !handheld.isFirmwareVendor(vendor) && !pad.source.contains("/dev/input/")
            }
            // One order whichever pad the mirror holds (the scan lists that one last): with no
            // favourite the mirror takes the first pad, and an order that followed the held pad
            // switched it between two pads on every tick. USB topology first, then the slot.
            .sortedWith(compareBy({ it.syspath }, { it.source }))
    }

    /**
     * SDL's pads, added after the kernel's. Each replaces whatever the kernel lists for the same
     * device: entries whose real pad lies under the SDL pad's sysfs node (the framework may list the
     * firmware's twin of it, or a dongle's side interface) and a usb: entry on its port. The node
     * the replaced entry would hide is the one the SDL pad hides. A pad SDL has no driver for keeps
     * its kernel entry.
     */
    internal fun withSdlPads(
        devices: List<ControllerDevice>,
        pads: List<SdlPad>,
        procEntries: List<ProcInputEntry>,
    ): List<ControllerDevice> {
        if (pads.isEmpty()) {
            return devices
        }
        val handheld = handheldSnapshot(procEntries)
        fun owner(sysfs: String): SdlPad? = pads.firstOrNull { pad ->
            val node = pad.syspath.removePrefix("/sys")
            node.isNotEmpty() && (sysfs == node || sysfs.startsWith("$node/"))
        }
        // Per SDL pad, the firmware twin a replaced entry would hide. The pad's own nodes are the
        // daemon's to hide (it holds them); naming them here, as Android lists them one by one,
        // changed the hide set on every read and restarted the mirror each time.
        val hides = mutableMapOf<String, String>()
        // The firmware's twin, read from /proc: Android lists it seconds later, and a hide node that
        // shows up after the start restarts the mirror.
        for (entry in procEntries) {
            if (!handheld.isFirmwareVendor(entry.vendorId) ||
                handheld.isSurelyBuiltIn(entry.vendorId, entry.productId)
            ) {
                continue
            }
            val pad = pairedRealEntry(entry, procEntries)?.let { owner(it.sysfs) } ?: continue
            hides.putIfAbsent(pad.source, entry.path)
        }
        val kept = devices.filter { device ->
            if (device.isKnownInternal) {
                return@filter true
            }
            val pad = if (device.path.startsWith("usb:")) {
                val port = device.stableId?.substringAfter("/usb/", "").orEmpty()
                pads.firstOrNull { port.isNotEmpty() && "${it.syspath}/".contains("/$port/") }
            } else {
                val entry = procEntries.firstOrNull { it.path == device.path } ?: return@filter true
                val real = if (handheld.isFirmwareVendor(entry.vendorId)) pairedRealEntry(entry, procEntries) else entry
                real?.let { owner(it.sysfs) }
            } ?: return@filter true
            device.hideNodePath
                ?.takeIf { hide -> procEntries.any { it.path == hide && handheld.isFirmwareVendor(it.vendorId) } }
                ?.let { hides.putIfAbsent(pad.source, it) }
            false
        }
        return kept + pads.map { it.toControllerDevice(hides[it.source]) }
    }

    private fun SdlPad.toControllerDevice(hideNodePath: String?) = ControllerDevice(
        name = name,
        path = source,
        guid = guid,
        controllerNumber = 0,
        hideNodePath = hideNodePath,
        mappingKey = MappingKey("sdl:" + guidWithoutVersion(guid)),
        extrasKey = extrasKey(),
        stableId = stableId(),
        family = PadFamily.of(driver, vendorProduct),
        // SDL reads a pad over libusb (a source that is no /dev node) or through a HID node.
        connection = if (!source.startsWith("sdl:/dev/") || usbInterfaceOf(syspath) != null) {
            PadConnection.USB
        } else {
            PadConnection.BLUETOOTH
        },
    )

    // A serial (a Bluetooth MAC, a USB serial) follows the pad anywhere; without one, the USB port:
    // a libusb source names it, a hidraw node sits under it (its number changes with every
    // replug, so it is no identity), and a GameCube adapter adds the slot ("#1").
    private fun SdlPad.stableId(): String {
        if (serial.isNotEmpty()) return "$vendorProduct/sn/$serial"
        val device = source.removePrefix("sdl:")
        val port = if (device.startsWith("/dev/")) usbInterfaceOf(syspath) else null
        return "$vendorProduct/port/" + (port ?: device.removeSuffix("#0"))
    }

    // The version tells a pad passing as another model from the real one. Over Bluetooth SDL reports
    // none, which leaves only the pad's own identity to tell them apart.
    private fun SdlPad.extrasKey(): MappingKey =
        MappingKey(if (guid == guidWithoutVersion(guid)) "sdl:$guid@${stableId()}" else "sdl:$guid")

    // "1-1.2.2:1.0" from ".../1-1.2.2/1-1.2.2:1.0/0003:057E:2009.001A": the USB interface a HID node
    // belongs to. Null for a node with none (Bluetooth).
    private fun usbInterfaceOf(syspath: String): String? =
        syspath.split('/').lastOrNull { Regex("""\d+-[\d.]+:\d+\.\d+""").matches(it) }

    // An SDL guid carries the pad's firmware version at hex 24..27; a mapping outlives an update.
    private fun guidWithoutVersion(guid: String): String =
        if (guid.length == 32) guid.substring(0, 24) + "0000" + guid.substring(28) else guid

    internal fun parseUsbXInputScan(output: String): List<UsbXInputEntry> =
        output.lineSequence().mapNotNull { line ->
            val fields = line.trim().split('|', limit = 8)
            if (fields.size < 7) {
                return@mapNotNull null
            }
            UsbXInputEntry(
                interfaceName = fields[0].takeIf { it.contains(':') } ?: return@mapNotNull null,
                bus = fields[1].toIntOrNull() ?: return@mapNotNull null,
                dev = fields[2].toIntOrNull() ?: return@mapNotNull null,
                vendorId = fields[3].toIntOrNull(16) ?: return@mapNotNull null,
                productId = fields[4].toIntOrNull(16) ?: return@mapNotNull null,
                iface = fields[5].toIntOrNull(16) ?: return@mapNotNull null,
                driver = fields[6],
                product = fields.getOrNull(7).orEmpty(),
            )
        }.toList()

    private fun UsbXInputEntry.toControllerDevice() = ControllerDevice(
        name = usbPadName(product),
        path = String.format(Locale.US, "usb:%03d:%03d:%d", bus, dev, iface),
        guid = guidOf(vendorId, productId),
        controllerNumber = 0,
        mappingKey = MappingKey.of(vendorId, productId),
        // The port, not the bus/device number: those change on every replug, the port does not.
        stableId = String.format(Locale.US, "%04x:%04x/usb/%s", vendorId, productId, port),
        connection = PadConnection.USB,
    )

    // Once per poll: keep what this read says about an unlisted handheld's vendor. Read before
    // anything is resolved, so this very poll already uses it.
    internal fun rememberLearnedVendor(procEntries: List<ProcInputEntry>) {
        val learned = learnedVendorProvider()
        val next = handheldSnapshot(procEntries).learnedVendor
        if (next != learned) {
            onLearnedVendorChanged(next)
        }
    }

    // When the hide-external feature has unlinked the mirror source's /dev node, the framework drops
    // it from enumeration but its /proc entry persists. Rebuild a ControllerDevice from that entry so
    // the external is still shown and still treated as present (it hides itself, so hideNodePath is
    // its own path). Returns empty when the source isn't hidden (present in /dev, already resolved)
    // or its /proc entry is gone (controller actually disconnected).
    internal fun hiddenSourceDevice(
        resolved: List<ControllerDevice>,
        procEntries: List<ProcInputEntry>,
    ): List<ControllerDevice> {
        if (!mirrorRunningProvider()) {
            return emptyList()
        }
        val hiddenSource = hiddenSourcePathProvider() ?: return emptyList()
        if (resolved.any { it.path == hiddenSource } || pathExists(hiddenSource)) {
            return emptyList()
        }
        val entry = procEntries.firstOrNull { it.path == hiddenSource } ?: return emptyList()
        return listOf(
            ControllerDevice(
                name = entry.name,
                path = entry.path,
                guid = guidOf(entry.vendorId, entry.productId),
                controllerNumber = 0,
                handlers = entry.handlers,
                isInternal = false,
                isKnownInternal = false,
                hideNodePath = entry.path,
                // The mirror is running, so this is the path the wizard sees the pad through.
                mappingKey = resolveMappingKey(entry.name, procEntries),
                extrasKey = kernelExtrasKey(entry, procEntries),
                // Same answer the pad got before it was hidden: a favourite being mirrored must still
                // be recognised as the favourite, or the supervisor would stop it on the next tick.
                stableId = resolveStableId(entry, procEntries),
                family = familyOf(entry, procEntries),
                connection = connectionOf(entry, procEntries),
            ),
        )
    }

    // Decides which controller is the internal one:
    //  1. The user's manual pick wins, if its controller is connected — even over a recognised
    //     signature, so the auto-detection can always be overridden just in case.
    //  2. Otherwise the built-in pad of a listed (or inferred) handheld, see HandheldProfiles.kt.
    //  3. Otherwise the first detected controller, assumed to be the always-attached built-in.
    internal fun resolveInternalController(
        devices: List<ControllerDevice>,
        manualGuid: String?,
    ): List<ControllerDevice> {
        if (devices.isEmpty()) {
            return devices
        }

        val manualMatch = manualGuid?.let { guid -> devices.firstOrNull { it.guid == guid } }
        if (manualMatch != null) {
            return devices.map { device -> device.copy(isInternal = device.path == manualMatch.path) }
        }

        if (devices.any { it.isKnownInternal }) {
            return devices
        }

        val first = devices.first()
        return devices.map { device ->
            if (device.path == first.path) device.copy(isInternal = true) else device
        }
    }

    // Some handhelds (e.g. the Odin) re-expose any active controller as a virtual HID node
    // carrying the handheld's own vendor id, for game-compatibility reasons. Such a mirrored
    // node always has a "twin" proc entry with the same name on a real, non-quirk vendor id
    // (e.g. the actual Bluetooth identity). The genuine internal controller has no such twin,
    // so this distinguishes it from a mirrored external controller. Only relevant when a
    // mirroring-quirk device is actually present; otherwise there is nothing to disambiguate.
    internal fun computeMirroredNames(procEntries: List<ProcInputEntry>): Set<String> {
        val firmwareVendors = handheldSnapshot(procEntries).firmwareVendors
        val hasQuirkDevice = procEntries.any { it.vendorId in firmwareVendors }
        if (!hasQuirkDevice) {
            return emptySet()
        }
        return procEntries
            .filter { it.vendorId !in firmwareVendors }
            .map { it.name.lowercase() }
            .toSet()
    }

    /**
     * The identity a saved mapping is keyed on.
     *
     * The device we resolve for an external controller is the firmware's quirk twin, and every twin
     * carries the same vendor:product — so keying a mapping on it would hand the second pad the
     * first pad's mapping. The real controller keeps its own /proc entry under the same name (its
     * /dev node is gone, which is why it is filtered out everywhere else), and that entry has its
     * true vendor:product. Returns null when no such entry exists, which is the normal case for the
     * internal controller.
     */
    internal fun resolveMappingKey(name: String, entries: List<ProcInputEntry>): MappingKey? {
        val firmwareVendors = handheldSnapshot(entries).firmwareVendors
        val real = entries.firstOrNull { entry ->
            entry.vendorId !in firmwareVendors &&
                entry.vendorId != 0 &&
                entry.name.lowercase() == name.lowercase()
        } ?: return null
        return MappingKey.of(real.vendorId, real.productId)
    }

    /**
     * Resolve every framework candidate to its own /dev node.
     *
     * Two pads of the same model look identical to the framework and both match the same nodes by
     * name, so resolving each on its own handed both the first node and one of them vanished from
     * the list. Each node is given out once instead, in enumeration order on both sides.
     */
    internal fun resolveControllerDevices(
        candidates: List<ControllerCandidate>,
        entries: List<ProcInputEntry>,
        mirroredNames: Set<String>,
    ): List<ControllerDevice> {
        val taken = mutableSetOf<String>()
        return candidates.mapNotNull { candidate ->
            resolveControllerDevice(candidate, entries, mirroredNames, taken)
                ?.also { taken += it.path }
        }
    }

    /**
     * Which physical controller a node belongs to, for the favourite (see [ControllerDevice.stableId]).
     *
     * The node we mirror is usually the firmware's twin, which carries no MAC, serial or port of its
     * own, so the identity is read off the real pad's /proc entry behind it. Strongest first:
     *  - `uniq`: the Bluetooth MAC, or the USB serial for a pad that reports one. Kept WITHOUT the
     *    model: many pads change vendor:product with their mode switch (Switch / D-input / X-input),
     *    and a favourite must survive that. The MAC or serial alone already names the pad.
     *  - `phys`: the USB port path. What a 2.4 GHz dongle without a serial is left with — it tells two
     *    identical dongles apart, but moves with the port: plugged in elsewhere, it is a new pad.
     *  - the model and name: says nothing two identical pads would not share.
     */
    internal fun resolveStableId(source: ProcInputEntry, entries: List<ProcInputEntry>): String {
        val real = if (handheldSnapshot(entries).isFirmwareVendor(source.vendorId)) {
            pairedRealEntry(source, entries) ?: source
        } else {
            source
        }
        val model = String.format("%04x:%04x", real.vendorId, real.productId)
        return when {
            real.uniq.isNotBlank() -> "uniq/${real.uniq.lowercase()}"
            real.phys.isNotBlank() -> "$model/phys/${real.phys}"
            else -> "$model/name/${real.name.lowercase()}"
        }
    }

    // With the version, as for a pad SDL reads: it tells one passing as another model from the real one.
    internal fun kernelExtrasKey(source: ProcInputEntry, entries: List<ProcInputEntry>): MappingKey {
        val real = realEntryOf(source, entries)
        return MappingKey(String.format(Locale.US, "kernel:%04x:%04x:%04x", real.vendorId, real.productId, real.version))
    }

    // The twin's own vendor and bus are the firmware's: both questions are about the pad behind it.
    private fun realEntryOf(source: ProcInputEntry, entries: List<ProcInputEntry>): ProcInputEntry =
        if (handheldSnapshot(entries).isFirmwareVendor(source.vendorId)) {
            pairedRealEntry(source, entries) ?: source
        } else {
            source
        }

    private fun familyOf(source: ProcInputEntry, entries: List<ProcInputEntry>): PadFamily =
        PadFamily.of(null, String.format(Locale.US, "%04x", realEntryOf(source, entries).vendorId))

    private fun connectionOf(source: ProcInputEntry, entries: List<ProcInputEntry>): PadConnection? =
        when (realEntryOf(source, entries).bus) {
            BUS_USB -> PadConnection.USB
            BUS_BLUETOOTH -> PadConnection.BLUETOOTH
            else -> null
        }

    /**
     * The real pad behind a firmware twin.
     *
     * With one pad of a given name the answer is simply that pad. With several, the name cannot say
     * which is which; what can is that the firmware publishes a twin right after the pad it copies
     * (input69 -> input70), so each twin is paired with the latest real entry created before it.
     */
    internal fun pairedRealEntry(twin: ProcInputEntry, entries: List<ProcInputEntry>): ProcInputEntry? {
        val name = twin.name.lowercase()
        val handheld = handheldSnapshot(entries)
        val reals = entries.filter {
            !handheld.isFirmwareVendor(it.vendorId) && it.vendorId != 0 && it.name.lowercase() == name
        }
        if (reals.size <= 1) {
            return reals.firstOrNull()
        }
        val twins = entries
            .filter {
                handheld.isFirmwareVendor(it.vendorId) &&
                    !handheld.isSurelyBuiltIn(it.vendorId, it.productId) &&
                    it.name.lowercase() == name
            }
            .sortedBy { it.inputNumber }
        val unpaired = reals.sortedBy { it.inputNumber }.toMutableList()
        for (current in twins) {
            val match = unpaired.lastOrNull { it.inputNumber < current.inputNumber } ?: unpaired.firstOrNull()
            if (match != null) {
                unpaired.remove(match)
            }
            if (current.path == twin.path) {
                return match
            }
        }
        return null
    }

    internal fun resolveControllerDevice(
        candidate: ControllerCandidate,
        entries: List<ProcInputEntry>,
        mirroredNames: Set<String>,
        taken: Set<String> = emptySet(),
    ): ControllerDevice? {
        val normalizedName = candidate.name.lowercase()
        val handheld = handheldSnapshot(entries)
        val firmwareVendors = handheld.firmwareVendors
        fun ProcInputEntry.builtInProfile() = handheld.builtInProfile(vendorId, productId)
        // A reserved built-in id is never given to a twin by any listed handheld, so the candidate
        // carrying one is that built-in pad even if this /proc read raced its entry.
        val candidateHasDistinctInternalId = HANDHELD_PROFILES.any {
            it.reservesForBuiltInPad(candidate.vendorId, candidate.productId)
        }
        val candidates = entries.filter { entry ->
            if (entry.path in taken || !pathExists(entry.path)) {
                return@filter false
            }

            val sameIds = entry.vendorId == candidate.vendorId && entry.productId == candidate.productId
            // A reserved built-in ID identifies its node even when an external pad shares its name.
            if (candidateHasDistinctInternalId || handheld.isSurelyBuiltIn(entry.vendorId, entry.productId)) {
                return@filter sameIds
            }

            val sameVendorProduct =
                sameIds &&
                    candidate.vendorId != 0 &&
                    candidate.productId != 0 &&
                    candidate.vendorId !in firmwareVendors &&
                    entry.vendorId !in firmwareVendors
            val sameName = entry.name.lowercase() == normalizedName
            sameVendorProduct || sameName
        }

        return candidates
            .sortedWith(
                compareByDescending<ProcInputEntry> {
                    candidate.vendorId !in firmwareVendors &&
                        it.vendorId == candidate.vendorId &&
                        it.productId == candidate.productId
                }
                    .thenByDescending { it.bus == BUS_BLUETOOTH }
                    .thenByDescending { it.bus == BUS_USB && it.vendorId !in firmwareVendors }
                    .thenBy { it.builtInProfile() != null }
                    .thenBy { it.eventNumber }
            )
            .firstOrNull()
            ?.let { entry ->
                val profile = entry.builtInProfile()
                val isInternal = profile != null &&
                    (handheld.isSurelyBuiltIn(entry.vendorId, entry.productId) || entry.name.lowercase() !in mirroredNames)
                ControllerDevice(
                    name = entry.name,
                    path = entry.path,
                    guid = candidate.guid,
                    controllerNumber = candidate.controllerNumber,
                    handlers = entry.handlers,
                    isInternal = isInternal,
                    isKnownInternal = isInternal,
                    nintendoLayout = isInternal && profile?.nintendoLayoutProductIds?.contains(entry.productId) == true,
                    hideNodePath = if (isInternal) null else resolveHideNodePath(entry, normalizedName, entries, handheld),
                    // Only an external controller gets one: the internal pad IS the quirk vendor, so
                    // it has no separate real entry to point at, and it is never the one remapped.
                    mappingKey = if (isInternal) null else resolveMappingKey(entry.name, entries),
                    extrasKey = if (isInternal) null else kernelExtrasKey(entry, entries),
                    stableId = if (isInternal) null else resolveStableId(entry, entries),
                    family = if (isInternal) PadFamily.XBOX else familyOf(entry, entries),
                    connection = if (isInternal) null else connectionOf(entry, entries),
                )
            }
    }

    // Hide the firmware's copy: either the resolved source itself or its separate twin.
    private fun resolveHideNodePath(
        source: ProcInputEntry,
        normalizedName: String,
        entries: List<ProcInputEntry>,
        handheld: HandheldSnapshot,
    ): String? {
        if (handheld.isFirmwareVendor(source.vendorId)) {
            return source.path
        }
        val twins = entries.filter { entry ->
            handheld.isFirmwareVendor(entry.vendorId) &&
                !handheld.isSurelyBuiltIn(entry.vendorId, entry.productId) &&
                entry.name.lowercase() == normalizedName
        }
        twins.firstOrNull { pathExists(it.path) }?.let { return it.path }
        // A twin still in /proc but out of /dev is one the running mirror hid: it is still the node to
        // hide, and answering anything else would read as "hide something new" and restart the mirror.
        if (twins.isNotEmpty()) {
            return twins.first().path
        }
        // No twin: the firmware left this pad on its real node — the Odin republishes only one
        // external pad at a time, so with two connected the other keeps its own node. That node IS
        // what games list, so it is the one to hide. Only on a handheld that republishes pads at all:
        // elsewhere a pad's own node is simply how it is listed, and nothing would ever restore it.
        return if (entries.any { handheld.isFirmwareVendor(it.vendorId) }) source.path else null
    }

    internal fun parseProcInputBlock(block: String): ProcInputEntry? {
        val identityMatch = Regex("I: Bus=([0-9A-Fa-f]+) Vendor=([0-9A-Fa-f]+) Product=([0-9A-Fa-f]+)(?: Version=([0-9A-Fa-f]+))?")
            .find(block)
            ?: return null
        // Too long for a number is no device of the kernel's: a pad's name may hold a line break, and what
        // follows it reads as a block. It must not cost the user the real ones.
        val bus = identityMatch.groupValues[1].toIntOrNull(16) ?: return null
        val vendorId = identityMatch.groupValues[2].toIntOrNull(16) ?: return null
        val productId = identityMatch.groupValues[3].toIntOrNull(16) ?: return null
        val name = Regex("N: Name=\"(.+)\"").find(block)?.groupValues?.getOrNull(1) ?: return null
        val handlersLine = Regex("H: Handlers=(.+)").find(block)?.groupValues?.getOrNull(1) ?: return null
        val eventName = Regex("\\bevent\\d+\\b").find(handlersLine)?.value ?: return null
        // `[^\n]*`, not `.+`: an empty value is the normal case, and `\s*` would run on into the
        // next line and read that as the value.
        val phys = Regex("P: Phys=([^\\n]*)").find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val uniq = Regex("U: Uniq=([^\\n]*)").find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val sysfs = Regex("S: Sysfs=(\\S*)").find(block)?.groupValues?.getOrNull(1).orEmpty()
        val inputNumber = Regex("S: Sysfs=\\S*/input(\\d+)\\s*$", RegexOption.MULTILINE).find(block)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()

        return ProcInputEntry(
            name = name,
            handlers = handlersLine.split(Regex("\\s+")).filter { it.isNotBlank() },
            path = "/dev/input/$eventName",
            eventName = eventName,
            bus = bus,
            vendorId = vendorId,
            productId = productId,
            version = identityMatch.groupValues[4].toIntOrNull(16) ?: 0,
            keyBits = capabilityBits(block, "KEY"),
            absBits = capabilityBits(block, "ABS"),
            phys = phys,
            uniq = uniq,
            inputNumber = inputNumber ?: Int.MAX_VALUE,
            sysfs = sysfs,
        )
    }

    private fun capabilityBits(block: String, kind: String): Set<Int> =
        Regex("B: $kind=(.+)").find(block)?.groupValues?.getOrNull(1)
            ?.let(::parseCapabilityBits)
            ?: emptySet()

    private fun isPhysicalGameController(device: InputDevice?): Boolean {
        device ?: return false
        if (device.isVirtual) return false

        val sources = device.sources
        val hasControllerSource =
            sources.hasSource(InputDevice.SOURCE_GAMEPAD) ||
                sources.hasSource(InputDevice.SOURCE_JOYSTICK)
        if (!hasControllerSource) return false

        val hasControllerButtons = device.hasKeys(*CONTROLLER_BUTTONS).any { it }
        val hasControllerAxes = device.motionRanges.any { range ->
            CONTROLLER_AXES.contains(range.axis)
        }
        return hasControllerButtons || hasControllerAxes
    }

    internal data class ProcInputEntry(
        val name: String,
        val handlers: List<String>,
        val path: String,
        val eventName: String,
        val bus: Int,
        val vendorId: Int,
        val productId: Int,
        val version: Int = 0,
        val keyBits: Set<Int> = emptySet(),
        val absBits: Set<Int> = emptySet(),
        val phys: String = "",
        val uniq: String = "",
        // The N of the kernel's inputN, which only grows: the order the devices were created in.
        val inputNumber: Int = Int.MAX_VALUE,
        // The device's sysfs path, which for a USB pad runs through its interface ("…/1-1.2:1.0/…").
        val sysfs: String = "",
    ) {
        val eventNumber: Int
            get() = eventName.removePrefix("event").toIntOrNull() ?: Int.MAX_VALUE
    }

    // One XInput 360 interface (class ff/5d/01) as the sysfs scan reports it.
    internal data class UsbXInputEntry(
        val interfaceName: String,  // "1-1.2:1.0"
        val bus: Int,
        val dev: Int,
        val vendorId: Int,
        val productId: Int,
        val iface: Int,
        val driver: String,  // "" when no kernel driver holds it
        val product: String,
    ) {
        val port: String
            get() = interfaceName.substringBefore(':')
    }
}

// The pad's own USB product string, unless it says nothing ("Controller", as a knock-off 360 dongle
// does): every interface listed here speaks the 360 protocol, so that is what it is called.
private val GENERIC_USB_NAMES = setOf("", "controller", "gamepad", "game controller", "usb gamepad", "joystick")

internal fun usbPadName(product: String): String =
    if (product.trim().lowercase() in GENERIC_USB_NAMES) "Xbox 360 Controller" else product.trim()

private const val USB_SCAN_SCRIPT = "usb_xinput_scan.sh"

// The vendor the Odin's firmware gives its own pads; the daemon's scan leaves it out too.
private const val FIRMWARE_PAD_VENDOR = 0x2020

// Every XInput 360 interface, one line each: interface|busnum|devnum|vendor|product|ifnum|driver|name.
// The same class match the daemon makes (xinput_iface_matches).
private const val USB_XINPUT_SCAN =
    "for i in /sys/bus/usb/devices/*:*; do " +
        "[ \"\$(cat \$i/bInterfaceClass 2>/dev/null)\" = ff ] && " +
        "[ \"\$(cat \$i/bInterfaceSubClass 2>/dev/null)\" = 5d ] && " +
        "[ \"\$(cat \$i/bInterfaceProtocol 2>/dev/null)\" = 01 ] || continue; " +
        "d=\${i%:*}; drv=; [ -e \$i/driver ] && drv=\$(basename \$(readlink \$i/driver)); " +
        "echo \"\${i##*/}|\$(cat \$d/busnum)|\$(cat \$d/devnum)|\$(cat \$d/idVendor)|\$(cat \$d/idProduct)|" +
        "\$(cat \$i/bInterfaceNumber)|\$drv|\$(cat \$d/product 2>/dev/null)\"; " +
        "done"

internal data class ControllerCandidate(
    val name: String,
    val vendorId: Int,
    val productId: Int,
    val controllerNumber: Int,
    val guid: String,
)

private fun InputDevice.toCandidate(): ControllerCandidate = ControllerCandidate(
    name = name,
    vendorId = vendorId,
    productId = productId,
    controllerNumber = controllerNumber,
    guid = getGuid(),
)

private fun InputDevice.getGuid(): String = guidOf(vendorId, productId)

// Controller GUID from vendor + product only — matches InputDevice.getGuid() so a device
// re-materialised from /proc keeps the same identity the framework had assigned it.
internal fun guidOf(vendorId: Int, productId: Int): String = String.format("%016x%016x", productId, vendorId)

private fun Int.hasSource(source: Int): Boolean = this and source == source
