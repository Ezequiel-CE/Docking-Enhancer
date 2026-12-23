package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.CaptureResult
import com.odininputmirror.domain.model.ControlKind
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.SlotIcon
import kotlin.math.abs
import kotlin.math.max

/** Both sticks, each axis from -1 to 1; right and down are positive. */
data class StickPositions(val leftX: Float, val leftY: Float, val rightX: Float, val rightY: Float)

/**
 * Which of the internal pad's controls are being driven right now, from the events the daemon
 * echoes in monitor mode: what lights up in the test view.
 *
 * A slot lights once its axis is pushed its way by about a third of its travel. The daemon says how
 * far each axis goes ([range]); until it has, the first value is taken as rest and the largest swing
 * seen so far as the travel. A hat rests at 0 and a button at 0, always.
 */
class ForwardedTracker(private val slots: List<MappingSlot>) {
    private val keys = mutableMapOf<Int, Int>()
    private val axes = mutableMapOf<Int, Int>()
    private val rest = mutableMapOf<Int, Int>()
    private val swing = mutableMapOf<Int, Int>()
    private val ranges = mutableMapOf<Int, CaptureResult.AxisRange>()

    fun range(range: CaptureResult.AxisRange) {
        ranges[range.code] = range
    }

    fun feed(type: Int, code: Int, value: Int) {
        when (type) {
            EV_KEY -> keys[code] = value
            EV_ABS -> {
                axes[code] = value
                if (code !in ABS_HAT0X..ABS_HAT3Y) {
                    val base = rest.getOrPut(code) { value }
                    swing[code] = max(swing[code] ?: 0, abs(value - base))
                }
            }
        }
    }

    fun lit(): Set<SlotIcon> = slots.filter(::isDriven).map { it.icon }.toSet()

    /** Where both sticks are, or null while the daemon has not said how far they go. */
    fun sticks(): StickPositions? {
        return StickPositions(
            leftX = position(SlotIcon.LEFT_STICK_RIGHT) ?: return null,
            leftY = position(SlotIcon.LEFT_STICK_DOWN) ?: return null,
            rightX = position(SlotIcon.RIGHT_STICK_RIGHT) ?: return null,
            rightY = position(SlotIcon.RIGHT_STICK_DOWN) ?: return null,
        )
    }

    /** How far the axis of [icon] is pushed towards it: 1 all the way, -1 all the way the other way. */
    private fun position(icon: SlotIcon): Float? {
        val target = slots.firstOrNull { it.icon == icon }?.target ?: return null
        val range = ranges[target.code] ?: return null
        val pushed = travelled(range, axes[target.code] ?: range.rest)
        return if (target.direction < 0) 0f - pushed else pushed
    }

    private fun travelled(range: CaptureResult.AxisRange, value: Int): Float {
        val moved = value - range.rest
        val travel = if (moved < 0) range.rest - range.min else range.max - range.rest
        return if (travel <= 0) 0f else (moved.toFloat() / travel).coerceIn(-1f, 1f)
    }

    private fun isDriven(slot: MappingSlot): Boolean {
        val target = slot.target
        return when (target.kind) {
            ControlKind.BUTTON -> (keys[target.code] ?: 0) != 0
            ControlKind.HALF_AXIS, ControlKind.AXIS -> {
                val value = axes[target.code] ?: return false
                val direction = if (target.direction < 0) -1 else 1
                val range = ranges[target.code]
                if (target.code in ABS_HAT0X..ABS_HAT3Y) {
                    value * direction > 0
                } else if (range != null) {
                    travelled(range, value) * direction > LIGHT_FRACTION
                } else {
                    val travel = swing[target.code] ?: 0
                    val moved = (value - (rest[target.code] ?: value)) * direction
                    travel >= MIN_SWING && moved > travel * LIGHT_FRACTION
                }
            }
        }
    }

    private companion object {
        const val EV_KEY = 1
        const val EV_ABS = 3
        const val ABS_HAT0X = 0x10
        const val ABS_HAT3Y = 0x17
        const val MIN_SWING = 8
        const val LIGHT_FRACTION = 0.3
    }
}
