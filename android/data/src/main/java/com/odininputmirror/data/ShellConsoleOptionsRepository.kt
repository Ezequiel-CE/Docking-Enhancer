package com.odininputmirror.data

import android.content.Context
import android.provider.Settings
import com.odininputmirror.domain.model.ConsoleOptions
import com.odininputmirror.domain.repository.ConsoleOptionsRepository
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What the app remembers about charging separation between runs. */
internal interface ChargingSeparationStore {
    /** The user wants it on whenever the console is docked. */
    var wanted: Boolean

    /** The app switched it on for this dock, so leaving the dock has to switch it off again. */
    var restoreOff: Boolean
}

/**
 * The console options, as the AYN firmware implements them.
 *
 * Screen off is a plain system setting: the firmware reads it when a display connects and cuts the
 * panel's backlight. Charging separation belongs to the firmware's quick-settings tile, which writes
 * one battery file and keeps the setting for itself; so the app writes the file and the setting both.
 * The tile goes by the setting from then on: it writes the file again as the battery level changes.
 *
 * AYN's settings app has a second switch for it, over `restrict_chg` and `restrict_cur`. On an Odin 2
 * Portal those files hold that switch's "on" values while the battery charges, so they are left alone.
 */
internal class ShellConsoleOptionsRepository(
    private val shell: MirrorShell,
    private val readSetting: (String) -> String?,
    private val store: ChargingSeparationStore,
) : ConsoleOptionsRepository {

    private data class Support(val screen: Boolean, val backlight: Boolean, val charging: Boolean)

    // Asked once: the firmware does not grow options while it runs. Not kept when the read failed.
    private var support: Support? = null
    private var dockedBefore = false

    // Ticks left to switch the separation on for this dock; 0 once done, given up or not wanted.
    private var triesLeft = 0

    private fun support(): Support {
        support?.let { return it }
        val lines = shell.read(PROBE).lines().map { it.trim() }
        val found = Support(
            screen = "screen" in lines,
            backlight = "backlight" in lines,
            charging = "charging" in lines,
        )
        if ("done" in lines) {
            support = found
        }
        return found
    }

    private fun isOn(setting: String) = readSetting(setting) == "1"

    @Synchronized
    override fun options(docked: Boolean): ConsoleOptions {
        val support = support()
        return ConsoleOptions(
            screenOff = if (support.screen) isOn(SCREEN_OFF) else null,
            // Out of the dock the switch says what docking will do; in it, what is in force.
            chargingSeparation = if (support.charging) {
                isOn(CHARGING_SEPARATION) || (!docked && store.wanted)
            } else {
                null
            },
        )
    }

    override fun brightness(shown: Int?): Int? {
        val set = readSetting(BRIGHTNESS)?.toIntOrNull() ?: return null
        return shown?.takeIf { brightnessSetting(it) == set } ?: brightnessPercent(set)
    }

    override fun setBrightness(percent: Int) = deliver("settings put system $BRIGHTNESS ${brightnessSetting(percent)}")

    @Synchronized
    override fun setScreenOff(enabled: Boolean, docked: Boolean) {
        val support = support()
        if (!support.screen) return
        val value = if (enabled) 1 else 0
        // The firmware only looks at the setting when a display connects. One already connected needs
        // the backlight switched here.
        val now = if (docked && support.backlight) "; echo $value > $BACKLIGHT" else ""
        deliver("settings put system $SCREEN_OFF $value$now")
    }

    @Synchronized
    override fun setChargingSeparation(enabled: Boolean, docked: Boolean) {
        if (!support().charging) return
        if (!enabled) {
            if (isOn(CHARGING_SEPARATION)) {
                deliver(SEPARATION_OFF)
            }
            store.wanted = false
            store.restoreOff = false
            triesLeft = 0
            return
        }
        store.wanted = true
        if (docked) {
            separateForDock()
        }
    }

    @Synchronized
    override fun followDock(docked: Boolean) {
        val arrived = docked && !dockedBefore
        dockedBefore = docked
        // Only on arrival: switched off from the console's own menu mid-game, it stays off. A try that
        // did not land is made again on the next ticks, or one busy moment cost the whole dock.
        if (arrived) {
            triesLeft = MAX_TRIES
        }
        if (!docked) {
            triesLeft = 0
        }
        if (triesLeft > 0 && store.wanted) {
            triesLeft--
            val charging = support().charging
            if (charging) {
                separateForDock()
            }
            if (charging || support != null) {
                triesLeft = 0
            }
        }
        if (!docked && store.restoreOff && support().charging) {
            deliver(SEPARATION_OFF)
            store.restoreOff = false
        }
    }

    private fun separateForDock() {
        if (isOn(CHARGING_SEPARATION)) return
        // Recorded first: dying in between costs a harmless "off", never a battery that stays unplugged.
        store.restoreOff = true
        deliver(SEPARATION_ON)
    }

    private fun deliver(command: String) = check(shell.exec(command)) { "The console did not take the change" }

    internal companion object {
        const val SCREEN_OFF = "close_screen_when_output_video"
        const val CHARGING_SEPARATION = "is_charging_separation"
        private const val BRIGHTNESS = "screen_brightness"
        private const val MAX_TRIES = 5
        const val BACKLIGHT = "/sys/class/backlight/panel0-backlight/bl_power"

        // 0 stops the battery charging while the charger goes on powering the console, 1 charges it.
        // Measured on an Odin 2 Portal: 1.5 A into the battery, then none, then 1.5 A again.
        private const val CHARGE_NOW = "/sys/class/qcom-battery/usb_charge_now"
        const val SEPARATION_ON = "echo 0 > $CHARGE_NOW; settings put system $CHARGING_SEPARATION 1"
        const val SEPARATION_OFF = "echo 1 > $CHARGE_NOW; settings put system $CHARGING_SEPARATION 0"

        // The screen setting is absent until first used, so AYN's settings app counts as well. Some
        // models light the panel through another file instead: there the change waits for the next dock.
        const val PROBE = "if [ -d /system/app/OdinSettings ] || " +
            "[ \"\$(settings get system $SCREEN_OFF)\" != null ]; then echo screen; fi; " +
            "if [ -e $BACKLIGHT ] && [ ! -e /sys/class/sn3112l/led/vled_enable ] && " +
            "[ ! -e /sys/class/gpio5_pwm2/en_backlight ]; then echo backlight; fi; " +
            "if [ -e $CHARGE_NOW ]; then echo charging; fi; echo done"
    }
}

// Android's brightness bar follows the eye and not the setting: half the bar is a twelfth of the light. This
// is the curve of its BrightnessUtils, over the 1 to 255 of the setting.
private const val CURVE_R = 0.5
private const val CURVE_A = 0.17883277
private const val CURVE_B = 0.28466892
private const val CURVE_C = 0.55991073

private fun brightnessPercent(setting: Int): Int {
    val light = (setting.coerceIn(1, 255) - 1) / 254.0 * 12
    val bar = if (light <= 1) sqrt(light) * CURVE_R else CURVE_A * ln(light - CURVE_B) + CURVE_C
    return (bar * 100).roundToInt().coerceIn(0, 100)
}

private fun brightnessSetting(percent: Int): Int {
    val bar = percent.coerceIn(0, 100) / 100.0
    val light = if (bar <= CURVE_R) (bar / CURVE_R).pow(2) else exp((bar - CURVE_C) / CURVE_A) + CURVE_B
    return 1 + (light.coerceAtMost(12.0) / 12 * 254).roundToInt()
}

/** A system setting, read as the app, or through [shell] on a firmware that keeps it from apps. */
internal fun systemSettingReader(context: Context, shell: MirrorShell): (String) -> String? = { name ->
    try {
        Settings.System.getString(context.contentResolver, name)
    } catch (_: SecurityException) {
        shell.read("settings get system $name").trim().takeUnless { it.isEmpty() || it == "null" }
    }
}

internal class PrefsChargingSeparationStore(context: Context) : ChargingSeparationStore {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override var wanted: Boolean
        get() = prefs.getBoolean(KEY_SEPARATE_CHARGING_IN_DOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_SEPARATE_CHARGING_IN_DOCK, value).apply()

    override var restoreOff: Boolean
        get() = prefs.getBoolean(KEY_SEPARATE_CHARGING_RESTORE_OFF, false)
        // Written through: losing it would leave the battery not charging after the dock.
        set(value) {
            prefs.edit().putBoolean(KEY_SEPARATE_CHARGING_RESTORE_OFF, value).commit()
        }
}
