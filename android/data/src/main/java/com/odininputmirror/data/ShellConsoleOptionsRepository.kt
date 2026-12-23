package com.odininputmirror.data

import android.content.Context
import android.provider.Settings
import com.odininputmirror.domain.model.ConsoleOptions
import com.odininputmirror.domain.repository.ConsoleOptionsRepository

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
 * panel's backlight. Charging separation is a setting only the firmware's own switch acts on, by
 * writing two battery files; so the app writes the files and keeps the setting in step with them.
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
        // Only on arrival: switched off from the console's own menu mid-game, it stays off.
        if (arrived && store.wanted && support().charging) {
            separateForDock()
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
        const val BACKLIGHT = "/sys/class/backlight/panel0-backlight/bl_power"
        private const val BATTERY = "/sys/class/qcom-battery"

        // In the firmware's own order.
        const val SEPARATION_ON = "echo 1000000 > $BATTERY/restrict_cur; echo 0 > $BATTERY/restrict_chg; " +
            "settings put system $CHARGING_SEPARATION 1"
        const val SEPARATION_OFF = "echo 0 > $BATTERY/restrict_cur; echo 1 > $BATTERY/restrict_chg; " +
            "settings put system $CHARGING_SEPARATION 0"

        // The screen setting is absent until first used, so AYN's settings app counts as well. Some
        // models light the panel through another file instead: there the change waits for the next dock.
        const val PROBE = "if [ -d /system/app/OdinSettings ] || " +
            "[ \"\$(settings get system $SCREEN_OFF)\" != null ]; then echo screen; fi; " +
            "if [ -e $BACKLIGHT ] && [ ! -e /sys/class/sn3112l/led/vled_enable ] && " +
            "[ ! -e /sys/class/gpio5_pwm2/en_backlight ]; then echo backlight; fi; " +
            "if [ -e $BATTERY/restrict_chg ] && [ -e $BATTERY/restrict_cur ]; then echo charging; fi; echo done"
    }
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
