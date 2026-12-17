package com.odininputmirror.data

import java.io.File

/**
 * Runs `input_mirror --scan` for the controller list, which is read on every supervisor tick.
 *
 * A scan starts SDL and opens each pad it finds, for about a second, so it runs only when something
 * that could change its answer has: the hidraw nodes, the USB devices, the mirror's pid (the pad it
 * holds is skipped, see `--skip`) or the binary. Otherwise the last answer is read from [cacheFile].
 * The script runs as root, so the cache is written where the daemon's own files are.
 */
internal class SdlScanner(
    private val shell: MirrorShell,
    // The daemon to run, or null when none usable is installed (a scan then lists nothing).
    private val binary: () -> File?,
    private val cacheFile: File,
    private val heartbeatFile: File,
) {
    fun scan(): String {
        val daemon = binary() ?: return ""
        return shell.readScript(SCRIPT_NAME, script(daemon.invariantSeparatorsPath, cacheFile.invariantSeparatorsPath, heartbeatFile.invariantSeparatorsPath))
    }

    private fun script(binary: String, cache: String, heartbeat: String): String = """
        B='$binary'; C='$cache'; HB='$heartbeat'
        P=${'$'}(pidof input_mirror)
        sig="${'$'}(ls /sys/class/hidraw 2>/dev/null | tr '\n' ' ')|${'$'}(ls /sys/bus/usb/devices 2>/dev/null | tr '\n' ' ')|${'$'}P|${'$'}(ls -l "${'$'}B" 2>/dev/null)"
        if [ "${'$'}sig" != "${'$'}(cat "${'$'}C.sig" 2>/dev/null)" ]; then
          skip=
          [ -n "${'$'}P" ] && skip=${'$'}(grep '^pad' "${'$'}HB" 2>/dev/null | cut -f2 | sed 's/^sdl://; s/#[0-9]*${'$'}//')
          if '$binary' --scan ${'$'}{skip:+--skip "${'$'}skip"} > "${'$'}C.tmp" 2>/dev/null; then
            mv "${'$'}C.tmp" "${'$'}C"; echo "${'$'}sig" > "${'$'}C.sig"
          else
            rm -f "${'$'}C.tmp"
          fi
        fi
        cat "${'$'}C" 2>/dev/null
    """.trimIndent()

    private companion object {
        const val SCRIPT_NAME = "sdl_scan.sh"
    }
}
