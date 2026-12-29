package com.odininputmirror.data

import java.io.File

/**
 * Runs `input_mirror --scan` for the controller list, which is read on every supervisor tick.
 *
 * A scan starts SDL and lists each pad it finds, for about a second, so it runs only when something
 * that could change its answer has: the hidraw nodes and the device behind each (a pad switching
 * mode keeps its node's name), the USB devices and their numbers, the pad the mirror holds or
 * the binary; otherwise the last answer is read from [cacheFile]. Each change is scanned once more on
 * the next read: a pad slower to answer than one scan waits would else stay missing. The pad a running mirror holds is
 * skipped (`--skip`: opening it again would send it SDL's init a second time) and its line kept
 * from the previous answer, so the list never loses it.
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

    // Shell `$` is written `¤` below, so Kotlin's templates stay out of it; the paths go in last.
    private fun script(binary: String, cache: String, heartbeat: String): String = """
        B='@B@'; C='@C@'; HB='@HB@'
        # The running mirror: an input_mirror that is neither a scan nor a heal. Its argv goes through
        # cat: toybox tr, fed a /proc file whose process exits after the open, spins forever.
        P=
        for p in ¤(pidof input_mirror); do
          case "¤(cat /proc/¤p/cmdline 2>/dev/null | tr '\0' '\n' | sed -n 2p)" in
            --scan|--heal) ;;
            *) P=¤p; break ;;
          esac
        done
        # The pad the running mirror drives through SDL is skipped, and its line carried over. Its
        # heartbeat names it (an evdev source SDL drives under auto too); before the first beat, an
        # sdl: source is on its command line.
        skip=
        if [ -n "¤P" ]; then
          skip=¤(grep '^pad' "¤HB" 2>/dev/null | head -1 | cut -f2 | sed -n 's/^sdl:\(.*\)#[0-9]*¤/\1/p')
          [ -z "¤skip" ] && skip=¤(cat /proc/¤P/cmdline 2>/dev/null | tr '\0' '\n' | sed -n 2p | sed -n 's/^sdl:\(.*\)#[0-9]*¤/\1/p')
        fi
        # The held pad, not the mirror's pid: a restart on the same pad changes nothing a scan answers.
        # printf, not echo, which here would read the backslashes a pad's name may hold.
        sig="¤(ls -l /sys/class/hidraw 2>/dev/null | tr '\n' ' ')|¤(ls /sys/bus/usb/devices 2>/dev/null | tr '\n' ' ')|¤(cat /sys/bus/usb/devices/*/devnum 2>/dev/null | tr '\n' ' ')|¤skip|¤(ls -l "¤B" 2>/dev/null)"
        old="¤(cat "¤C.sig" 2>/dev/null)"
        if [ "¤sig" != "¤old" ]; then
          # Not settled yet: the next read scans again and records it as final.
          [ "¤sig again" != "¤old" ] && sig="¤sig again"
          held=
          [ -n "¤skip" ] && held=¤( (grep -F "	sdl:¤skip#" "¤C"; grep '^pad' "¤HB") 2>/dev/null | head -1)
          if "¤B" --scan ¤{skip:+--skip "¤skip"} > "¤C.tmp" 2>/dev/null; then
            [ -n "¤held" ] && printf '%s\n' "¤held" >> "¤C.tmp"
            mv "¤C.tmp" "¤C"; printf '%s\n' "¤sig" > "¤C.sig"
          else
            rm -f "¤C.tmp"
          fi
        fi
        cat "¤C" 2>/dev/null
    """.trimIndent()
        .replace('¤', '$')
        .replace("@B@", binary)
        .replace("@C@", cache)
        .replace("@HB@", heartbeat)

    private companion object {
        const val SCRIPT_NAME = "sdl_scan.sh"
    }
}
