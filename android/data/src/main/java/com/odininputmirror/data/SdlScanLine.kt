package com.odininputmirror.data

import com.odininputmirror.domain.model.SdlPad

/**
 * One `pad` line of `input_mirror --scan` (and of the heartbeat): tab-separated
 * `pad <source> <vid:pid> <guid> <serial> <driver> <rumble 0|1> <syspath> <name>`. Null for anything
 * else, a line with missing fields included.
 */
internal fun parseSdlPadLine(line: String): SdlPad? {
    val fields = line.trimEnd('\n', '\r').split('\t')
    if (fields.size < 9 || fields[0] != "pad" || !fields[1].startsWith("sdl:")) return null
    return SdlPad(
        source = fields[1],
        vendorProduct = fields[2],
        guid = fields[3],
        serial = fields[4],
        driver = fields[5],
        canRumble = fields[6] == "1",
        syspath = fields[7],
        name = fields.subList(8, fields.size).joinToString(" "),
    )
}
