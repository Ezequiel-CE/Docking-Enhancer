package com.odininputmirror.data

import com.odininputmirror.domain.profile.ControllerIdentity
import com.odininputmirror.domain.profile.SdlMapping

/**
 * SDL_GameControllerDB, as the profile of a pad the user has not described themselves.
 *
 * An entry says which of the pad's controls plays each standard role (`a:b0`, `dpup:h0.1`,
 * `leftx:a0`), as SDL joystick indices over the REAL pad's capabilities. Turning that into codes is
 * [SdlMapping.resolve]'s job, and only once resolution has checked the layout it would apply to.
 */
internal class GameControllerDb(private val lines: Sequence<String>) {

    /**
     * This controller's entry, found the way SDL finds one, loosening one step per pass: the exact
     * GUID, then without the name CRC, then also without the version, then by vendor:product on the
     * same bus, then on any bus. First line wins within a pass. Only `platform:Linux` lines count:
     * their indices follow the Linux walk the profile is resolved with; Android's do not.
     */
    fun lookup(id: ControllerIdentity): DbEntry? {
        val candidates = lines.mapNotNull(::parseLine).toList()
        val exact = id.sdlGuid()
        val noCrc = id.sdlGuid(withCrc = false)
        val noVersion = id.sdlGuid(withCrc = false, withVersion = false)
        val passes: List<Pair<DbMatch, (String) -> Boolean>> = listOf(
            DbMatch.EXACT to { guid -> guid == exact },
            DbMatch.NO_CRC to { guid -> withoutCrc(guid) == noCrc },
            DbMatch.NO_VERSION to { guid -> withoutVersion(withoutCrc(guid)) == noVersion },
            DbMatch.VID_PID_SAME_BUS to { guid ->
                guidWord(guid, 0) == id.bus && guidWord(guid, 4) == id.vendor && guidWord(guid, 8) == id.product
            },
            DbMatch.VID_PID_ANY_BUS to { guid -> guidWord(guid, 4) == id.vendor && guidWord(guid, 8) == id.product },
        )
        for ((match, accepts) in passes) {
            val hit = candidates.firstOrNull { accepts(it.guid) } ?: continue
            return DbEntry(hit.name, SdlMapping.parseFields(hit.fields), match)
        }
        return null
    }

    private class Line(val guid: String, val name: String, val fields: List<String>)

    private fun parseLine(raw: String): Line? {
        val line = raw.trim()
        if (line.startsWith("#")) return null
        val fields = line.split(',')
        if (fields.size < 3 || fields[0].length != 32) return null
        if (fields.none { it.trim() == "platform:Linux" }) return null
        return Line(fields[0].lowercase(), fields[1], fields.drop(2))
    }

    // Bytes 2-3 hold the name CRC, 12-13 the version.
    private fun withoutCrc(guid: String) = guid.substring(0, 4) + "0000" + guid.substring(8)
    private fun withoutVersion(guid: String) = guid.substring(0, 24) + "0000" + guid.substring(28)

    // The GUID packs little-endian u16s at fixed byte offsets: bus, crc, VENDOR, 0, PRODUCT, 0,
    // version, 0. Two hex chars per byte, low byte first.
    private fun guidWord(guid: String, byteOffset: Int): Int? {
        val at = byteOffset * 2
        if (at + 4 > guid.length) return null
        val low = guid.substring(at, at + 2).toIntOrNull(16) ?: return null
        val high = guid.substring(at + 2, at + 4).toIntOrNull(16) ?: return null
        return high shl 8 or low
    }
}

/** How loosely a database entry matched: the [GameControllerDb.lookup] pass that found it. */
internal enum class DbMatch { EXACT, NO_CRC, NO_VERSION, VID_PID_SAME_BUS, VID_PID_ANY_BUS }

/** A database entry for one controller, and how it was found. */
internal data class DbEntry(val name: String, val mapping: SdlMapping, val match: DbMatch)
