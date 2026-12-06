package com.odininputmirror.domain.model

/**
 * The standard gamepad's controls, named exactly as SDL's GameControllerDB names them.
 *
 * This is the vocabulary profiles and remaps speak: a profile says which of the pad's controls plays
 * each role, a remap says which role the user wants a role to act as. Neither mentions raw codes on
 * the target side, so both survive the target being a different handheld.
 */
enum class GamepadRole(val sdlName: String) {
    A("a"), B("b"), X("x"), Y("y"),
    BACK("back"), START("start"),
    LEFTSTICK("leftstick"), RIGHTSTICK("rightstick"),
    LEFTSHOULDER("leftshoulder"), RIGHTSHOULDER("rightshoulder"),
    DPUP("dpup"), DPDOWN("dpdown"), DPLEFT("dpleft"), DPRIGHT("dpright"),
    LEFTX("leftx"), LEFTY("lefty"), RIGHTX("rightx"), RIGHTY("righty"),
    LEFTTRIGGER("lefttrigger"), RIGHTTRIGGER("righttrigger"),
    ;

    /** A stick axis: its source is a whole axis, and it fills two direction slots. */
    val isStick: Boolean get() = this == LEFTX || this == LEFTY || this == RIGHTX || this == RIGHTY

    companion object {
        private val bySdl = entries.associateBy { it.sdlName }

        /** The role SDL calls [name], or null for one this app has no slot for (`guide`, `misc1`…). */
        fun fromSdl(name: String): GamepadRole? = bySdl[name]
    }
}
