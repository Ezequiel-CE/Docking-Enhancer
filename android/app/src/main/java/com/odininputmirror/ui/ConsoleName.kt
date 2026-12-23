package com.odininputmirror.ui

/** What the console is called on screen, from the model its firmware reports. */
internal data class ConsoleName(
    /** "Odin 2 Portal". */
    val full: String,
    /** How a sentence calls it: "the Odin". */
    val inSentence: String,
) {
    companion object {
        fun of(model: String?): ConsoleName {
            // AYN writes "Odin2 Portal" and "Odin2_Mini".
            val full = model.orEmpty().replace('_', ' ')
                .replace(Regex("""\bOdin(?=\d)""", RegexOption.IGNORE_CASE), "Odin ")
                .trim()
            return when {
                full.isEmpty() || full.equals("unknown", ignoreCase = true) -> ConsoleName("This console", "the console")
                full.contains("odin", ignoreCase = true) -> ConsoleName(full, "the Odin")
                full.contains("retroid", ignoreCase = true) -> ConsoleName(full, "the Retroid")
                else -> ConsoleName(full, "the console")
            }
        }
    }
}
