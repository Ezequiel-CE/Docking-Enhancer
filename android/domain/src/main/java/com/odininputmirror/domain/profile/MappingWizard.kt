package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.SlotIcon

/** One step of the guided mapping: which role, what to tell the user, and what to highlight. */
data class WizardStep(val role: GamepadRole, val prompt: String, val icon: SlotIcon)

/** What the last press did. */
enum class WizardVerdict { ACCEPTED, REFUSED, IGNORED }

data class WizardState(
    val index: Int = 0,
    val captured: Map<GamepadRole, SdlSource> = emptyMap(),
    /** Why the last press was refused, for the screen. */
    val notice: String? = null,
    val total: Int = 0,
    /** Roles pressed in THIS session, as opposed to pre-filled from the profile in force. */
    val fresh: Set<GamepadRole> = emptySet(),
) {
    val done: Boolean get() = index >= total

    /** False until something was pressed: a pre-fill skipped through is not worth saving. */
    val changed: Boolean get() = fresh.isNotEmpty()
}

data class WizardOutcome(
    val state: WizardState,
    val verdict: WizardVerdict,
    /** For a press refused because this session already set it for another role: that role. */
    val repeatOf: GamepadRole? = null,
)

// The order the controls sit on a pad, so the user's hand moves across it once.
private val STEP_ORDER = listOf(
    GamepadRole.A, GamepadRole.B, GamepadRole.X, GamepadRole.Y,
    GamepadRole.LEFTSHOULDER, GamepadRole.RIGHTSHOULDER, GamepadRole.LEFTTRIGGER, GamepadRole.RIGHTTRIGGER,
    GamepadRole.DPUP, GamepadRole.DPDOWN, GamepadRole.DPLEFT, GamepadRole.DPRIGHT,
    GamepadRole.LEFTX, GamepadRole.LEFTY, GamepadRole.RIGHTX, GamepadRole.RIGHTY,
    GamepadRole.BACK, GamepadRole.START, GamepadRole.LEFTSTICK, GamepadRole.RIGHTSTICK,
)

/** What the role is called on screen, in prompts and in "already used" notices. */
fun roleLabel(role: GamepadRole): String = when (role) {
    GamepadRole.A -> "A"
    GamepadRole.B -> "B"
    GamepadRole.X -> "X"
    GamepadRole.Y -> "Y"
    GamepadRole.BACK -> "View"
    GamepadRole.START -> "Menu"
    GamepadRole.LEFTSTICK -> "Left stick click"
    GamepadRole.RIGHTSTICK -> "Right stick click"
    GamepadRole.LEFTSHOULDER -> "Left bumper"
    GamepadRole.RIGHTSHOULDER -> "Right bumper"
    GamepadRole.DPUP -> "D-pad up"
    GamepadRole.DPDOWN -> "D-pad down"
    GamepadRole.DPLEFT -> "D-pad left"
    GamepadRole.DPRIGHT -> "D-pad right"
    GamepadRole.LEFTX -> "Left stick left/right"
    GamepadRole.LEFTY -> "Left stick up/down"
    GamepadRole.RIGHTX -> "Right stick left/right"
    GamepadRole.RIGHTY -> "Right stick up/down"
    GamepadRole.LEFTTRIGGER -> "Left trigger"
    GamepadRole.RIGHTTRIGGER -> "Right trigger"
}

/**
 * One step per role this target has a slot for, in pad order. A stick axis is one step, asked as a
 * push toward its positive end (right, down), so the sign of what moves gives its orientation.
 */
fun wizardSteps(slots: List<MappingSlot>): List<WizardStep> {
    val byRole = slots.groupBy { it.role }
    return STEP_ORDER.mapNotNull { role ->
        val roleSlots = byRole[role] ?: return@mapNotNull null
        if (role.isStick) {
            val positive = roleSlots.firstOrNull { it.roleDirection > 0 } ?: return@mapNotNull null
            val stick = if (role == GamepadRole.LEFTX || role == GamepadRole.LEFTY) "left" else "right"
            val way = if (role == GamepadRole.LEFTX || role == GamepadRole.RIGHTX) "right" else "down"
            WizardStep(role, "Push the $stick stick $way", positive.icon)
        } else {
            WizardStep(role, "Press ${roleLabel(role)}", roleSlots.first().icon)
        }
    }
}

/**
 * The guided mapping, as pure state transitions: the screen feeds it presses from the daemon's
 * capture and shows the state it returns. Captures arrive as codes on the node the daemon reads and
 * are kept as SDL indices over that node's [read] layout, so the result is a profile in the same
 * format as a database entry, fingerprinted with the same layout.
 */
class MappingWizard(
    val steps: List<WizardStep>,
    private val read: Layout,
    private val startFrom: SdlMapping? = null,
) {
    private val stepRoles = steps.map { it.role }.toSet()

    fun start(): WizardState = WizardState(
        captured = startFrom?.entries?.filterKeys { it in stepRoles }.orEmpty(),
        total = steps.size,
    )

    fun accept(state: WizardState, result: CaptureResult): WizardOutcome {
        val step = steps.getOrNull(state.index) ?: return WizardOutcome(state, WizardVerdict.IGNORED)
        val source = toSource(step.role, result)
            ?: return if (result is CaptureResult.Forwarded || result is CaptureResult.AxisRange || result is CaptureResult.Stick) {
                WizardOutcome(state, WizardVerdict.IGNORED)
            } else {
                WizardOutcome(state.copy(notice = "That control isn't one this controller reports here"), WizardVerdict.REFUSED)
            }
        // A control pressed for another role in this session is refused: silently moving it would
        // leave a hole the user never sees. One only pre-filled from the profile is taken instead —
        // that pre-fill is exactly what the user is here to correct (two swapped buttons could
        // otherwise never be fixed, each refused for holding the other's control).
        val owner = state.captured.entries.firstOrNull { (role, taken) -> role != step.role && sameControl(taken, source) }
        if (owner != null && owner.key in state.fresh) {
            return WizardOutcome(state.copy(notice = "That control is already ${roleLabel(owner.key)}"), WizardVerdict.REFUSED, owner.key)
        }
        val captured = (if (owner != null) state.captured - owner.key else state.captured) + (step.role to source)
        return WizardOutcome(
            state.copy(index = state.index + 1, captured = captured, notice = null, fresh = state.fresh + step.role),
            WizardVerdict.ACCEPTED,
        )
    }

    fun skip(state: WizardState): WizardState = state.copy(index = (state.index + 1).coerceAtMost(steps.size), notice = null)

    fun back(state: WizardState): WizardState = state.copy(index = (state.index - 1).coerceAtLeast(0), notice = null)

    /** The profile so far. Roles never captured are simply absent: forwarded as the pad reports. */
    fun finish(state: WizardState): SdlMapping = SdlMapping(state.captured)

    private fun toSource(role: GamepadRole, result: CaptureResult): SdlSource? = when (result) {
        is CaptureResult.Button -> SdlJoystickIndex.buttonIndexOf(result.code, read.keys)?.let { SdlSource.Button(it) }
        is CaptureResult.AxisButton -> when {
            result.code in ABS_HAT0X..ABS_HAT3Y && result.code in read.axes -> hat(result.code, result.sign)
            else -> SdlJoystickIndex.axisIndexOf(result.code, read.axes)?.let { index ->
                if (role.isStick) SdlSource.Axis(index, inverted = result.sign < 0) else SdlSource.Axis(index, half = result.sign)
            }
        }
        is CaptureResult.Stick, is CaptureResult.Forwarded, is CaptureResult.AxisRange, is CaptureResult.Chord, CaptureResult.ChordAxis -> null
    }

    // SDL hat masks: 1 up, 2 right, 4 down, 8 left; evdev counts hat Y downward.
    private fun hat(code: Int, sign: Int): SdlSource.Hat {
        val offset = code - ABS_HAT0X
        val isY = offset % 2 == 1
        val mask = when {
            isY && sign < 0 -> 1
            isY -> 4
            sign < 0 -> 8
            else -> 2
        }
        return SdlSource.Hat(offset / 2, mask)
    }

    // A whole axis (a stick role) is one control whichever way it is pushed, and it covers both of
    // its halves. Two halves are two controls: a d-pad on -a1/+a1, or triggers sharing one axis.
    private fun sameControl(a: SdlSource, b: SdlSource): Boolean = when {
        a is SdlSource.Axis && b is SdlSource.Axis ->
            a.index == b.index && (a.half == 0 || b.half == 0 || a.half == b.half)
        else -> a == b
    }

    private companion object {
        const val ABS_HAT0X = 0x10
        const val ABS_HAT3Y = 0x17
    }
}
