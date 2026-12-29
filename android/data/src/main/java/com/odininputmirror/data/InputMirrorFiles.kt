package com.odininputmirror.data

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal class InputMirrorFiles(
    private val filesDir: File,
    // Injected for the same reason openBinaryAsset is: android.system.Os is a stub on the JVM, and
    // the file layout deserves to stay unit-testable without a device or Robolectric. Declared
    // ahead of openBinaryAsset so that stays the last parameter, and callers keep passing it as a
    // trailing lambda.
    private val makeFifo: (String) -> Unit = { path ->
        Os.mkfifo(path, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
    },
    private val isFifo: (String) -> Boolean = { path ->
        OsConstants.S_ISFIFO(Os.stat(path).st_mode)
    },
    private val openBinaryAsset: () -> InputStream,
) {
    constructor(context: Context) : this(
        filesDir = context.filesDir,
        openBinaryAsset = { context.assets.open(BINARY_ASSET_PATH) },
    )

    val pidFile: File
        get() = File(filesDir, "input_mirror.pid")

    val heartbeatFile: File
        get() = File(filesDir, "input_mirror.heartbeat")

    // Record of the /dev/input nodes the running daemon has hidden (path + device number). Survives
    // a crash so the daemon's --heal mode can restore an orphaned node the crash left behind.
    val hiddenStateFile: File
        get() = File(filesDir, "input_mirror.hidden")

    // The value of Settings.System vibrate_input_devices before the daemon set it to 1, written by the
    // daemon and restored (then deleted) by it on exit, or by --heal after a crash.
    val rumbleStateFile: File
        get() = File(filesDir, "input_mirror.rumble")

    // The USB pad SDL took from its kernel driver to read through libusb ("bus dev iface"),
    // handed back by the daemon on exit, or by --heal after a crash.
    val usbStateFile: File
        get() = File(filesDir, "input_mirror.usb")

    // The live options the daemon re-reads on demand, and the fifo it is told to re-read them on.
    val configFile: File
        get() = File(filesDir, "input_mirror.config.json")

    // Append-only log of what the daemon saw during a capture step.
    val captureFile: File
        get() = File(filesDir, "input_mirror.capture")

    // What happens in the quick menu, written by the daemon and emptied each time it opens.
    val menuFile: File
        get() = File(filesDir, "input_mirror.menu")

    val controlFifo: File
        get() = File(filesDir, "input_mirror.ctl")

    // The last `input_mirror --scan` answer, and what the devices looked like when it was taken.
    val sdlScanCacheFile: File
        get() = File(filesDir, "sdl_scan.cache")

    /**
     * Create the control fifo if it isn't already there.
     *
     * It lives in the app's own directory and is created by the app, which is the whole point: the
     * app owns the path so no privileged call is needed to make it, and the daemon — running as
     * root — can read it. That keeps every settings change off the PServer transaction queue, which
     * is serialized process-wide and would otherwise be in the path of a toggle.
     */
    fun ensureControlFifo(): File {
        val fifo = controlFifo
        // A leftover of the wrong kind (a plain file from an interrupted write, say) would make
        // mkfifo fail with EEXIST forever, so replace anything that is not already a fifo.
        val existingIsFifo = runCatching { isFifo(fifo.absolutePath) }.getOrDefault(false)
        if (existingIsFifo) {
            return fifo
        }
        fifo.delete()
        makeFifo(fifo.absolutePath)
        return fifo
    }

    /**
     * Replace the config the daemon reads, atomically.
     *
     * Written to a sibling temp file and renamed into place: rename within one filesystem is atomic,
     * so the daemon can never read a half-written document, and neither side needs a lock.
     */
    fun writeConfig(json: String) {
        val temp = File(filesDir, "${configFile.name}.tmp")
        temp.writeText(json)
        if (!temp.renameTo(configFile)) {
            temp.delete()
            throw IOException("Could not replace ${configFile.name}")
        }
    }

    // Where ensureBinaryInstalled puts the daemon.
    val installedBinary: File
        get() = File(File(filesDir, "bin"), "input_mirror")

    /**
     * The [bundledBinaryId] of the daemon last launched, written by the launch script when it really
     * launches one.
     *
     * After an app update the process restarts but the daemon, a root process of its own, keeps
     * running: this is what tells the supervisor that the mirror on screen is still the previous
     * version's. The installed copy cannot: healing, or a start that found that daemon alive, replaces
     * it while the old one runs on.
     */
    val launchedBinaryFile: File
        get() = File(filesDir, "input_mirror.launched")

    val bundledBinaryId: String
        get() = assetSha.joinToString("") { "%02x".format(it) }

    // The bundled asset cannot change while the app runs (an update restarts the process), so it is
    // hashed once. The installed copy is re-hashed only when its size or mtime moved.
    private val assetSha: ByteArray by lazy { openBinaryAsset().use { it.sha256() } }
    private var installedShaCache: Triple<Long, Long, ByteArray>? = null

    /**
     * Whether the installed daemon is the one this build bundles.
     *
     * It says nothing of the daemon that runs, which can be older than the copy: see [launchedBinaryFile].
     */
    @Synchronized
    fun isInstalledBinaryCurrent(): Boolean {
        val target = installedBinary
        if (!target.isFile) {
            return false
        }
        val size = target.length()
        val modified = target.lastModified()
        val cached = installedShaCache
        val installed = if (cached != null && cached.first == size && cached.second == modified) {
            cached.third
        } else {
            val sha = runCatching { target.inputStream().use { it.sha256() } }.getOrNull() ?: return false
            installedShaCache = Triple(size, modified, sha)
            sha
        }
        return installed.contentEquals(assetSha)
    }

    // One at a time: the supervisor and the screen's controller list can both get here, and shared the
    // temp file.
    @Synchronized
    fun ensureBinaryInstalled(): File {
        val binDir = File(filesDir, "bin")
        if (!binDir.exists()) {
            binDir.mkdirs()
        }

        val target = File(binDir, "input_mirror")

        // Reuse the installed copy only when its content hashes equal to the bundled asset. The
        // binary is executed AS ROOT, so a stale or tampered copy must never run: content hashing
        // (rather than an mtime-vs-package-update shortcut) re-extracts on any mismatch. Mirror
        // starts are rare (dock events), so hashing both sides is cheap.
        val assetSha = openBinaryAsset().use { it.sha256() }
        val installedSha = runCatching { target.inputStream().use { it.sha256() } }.getOrNull()
        if (assetSha.contentEquals(installedSha)) {
            return target
        }

        val temp = File(binDir, "input_mirror.tmp")
        openBinaryAsset().use { input ->
            temp.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        temp.setReadable(true, false)
        temp.setExecutable(true, false)
        // Over the old one, so there is a whole binary at this path at every moment.
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        installedShaCache = null
        return target
    }

    fun clearProcessFiles() {
        pidFile.delete()
        heartbeatFile.delete()
    }

    // Everything the daemon prints. It only ever writes to stderr on something worth knowing — a
    // node it could not open or grab, a source that went away — and that used to go to /dev/null,
    // which left a failed mirror on someone else's hardware with no explanation at all.
    val daemonLogFile: File
        get() = File(filesDir, "input_mirror.log")

    val previousDaemonLogFile: File
        get() = File(filesDir, "input_mirror.log.1")

    /**
     * Make the daemon log ready for a launch and mark where this launch begins.
     *
     * Created HERE, by the app, so the app owns it: the daemon runs as root and only appends, and an
     * appended file keeps its owner and mode, so the app can always read and rotate it. One previous
     * file is kept, so the launch that failed is still there after the retry that followed it.
     */
    fun prepareDaemonLog(header: String) {
        runCatching {
            val log = daemonLogFile
            if (log.length() > MAX_DAEMON_LOG_BYTES) {
                previousDaemonLogFile.delete()
                log.renameTo(previousDaemonLogFile)
            }
            log.appendText("$header\n")
        }
    }

    private companion object {
        const val BINARY_ASSET_PATH = "input_mirror/input_mirror"
        const val MAX_DAEMON_LOG_BYTES = 64 * 1024L
    }
}

private fun InputStream.sha256(): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest()
}
