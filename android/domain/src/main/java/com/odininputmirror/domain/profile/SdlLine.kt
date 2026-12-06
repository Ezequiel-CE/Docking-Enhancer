package com.odininputmirror.domain.profile

/**
 * A profile as a full GameControllerDB line: `<guid>,<name>,<mapping>,platform:Linux,`. The same
 * format SDL tools and the community database use, so a profile can be shared or contributed as is.
 */
fun exportLine(id: ControllerIdentity, mapping: SdlMapping): String =
    "${id.sdlGuid()},${id.name.replace(",", "")},${mapping.format()},platform:Linux,"

/**
 * The mapping of a pasted database line, or null when it is not one this app can use: not a line,
 * no roles it knows, or written for another platform (whose indices follow another numbering).
 */
fun importLine(line: String): SdlMapping? {
    val fields = line.trim().split(',')
    if (fields.size < 3 || fields[0].length != 32 || fields[0].any { it !in HEX }) return null
    val platform = fields.firstOrNull { it.trim().startsWith("platform:") }?.trim()?.removePrefix("platform:")
    if (platform != null && platform != "Linux") return null
    return SdlMapping.parseFields(fields.drop(2)).takeIf { it.entries.isNotEmpty() }
}

private const val HEX = "0123456789abcdefABCDEF"
