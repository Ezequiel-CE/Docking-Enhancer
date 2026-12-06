package com.odininputmirror.domain.profile

import com.odininputmirror.domain.model.ControlKind
import com.odininputmirror.domain.model.MappingSlot
import com.odininputmirror.domain.model.SlotIcon
import kotlin.math.abs
import kotlin.math.max

/**
 * Which of the internal pad's controls are being driven right now, from the events the daemon
 * echoes in monitor mode: what lights up in the test view.
 *
 * The app does not know the target's axis ranges, so an analog control is judged against what has
 * been seen: the first value is taken as rest, and a slot lights once its axis is pushed its way by
 * more than a third of the largest swing seen so far. A hat rests at 0 and a button at 0, always.
 */
class ForwardedTracker(private val slots: List<MappingSlot>) {
    private val keys = mutableMapOf<Int, Int>()
    private val axes = mutableMapOf<Int, Int>()
    private val rest = mutableMapOf<Int, Int>()
    private val swing = mutableMapOf<Int, Int>()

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

    private fun isDriven(slot: MappingSlot): Boolean {
        val target = slot.target
        return when (target.kind) {
            ControlKind.BUTTON -> (keys[target.code] ?: 0) != 0
            ControlKind.HALF_AXIS, ControlKind.AXIS -> {
                val value = axes[target.code] ?: return false
                val direction = if (target.direction < 0) -1 else 1
                if (target.code in ABS_HAT0X..ABS_HAT3Y) {
                    value * direction > 0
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
