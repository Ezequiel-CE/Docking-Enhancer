package com.odininputmirror

/**
 * Decides what to do when the running daemon has not adopted the options the user saved.
 *
 * A push is a config write plus a "reload" on the control fifo, and the fifo reports delivery, not
 * adoption: a daemon that cannot parse the document keeps its old options and simply never echoes
 * the new generation. Pushing again every tick did nothing but repeat that, forever, with the toggle
 * on screen showing a value the pad was not using.
 *
 * So each generation gets [maxPushes] pushes, then one restart — a fresh daemon also receives the
 * options as command-line flags, which it falls back to when the config file is unusable, so the
 * user's change still lands. If even that daemon does not echo the generation, the watch holds: more
 * restarts would release the grab and flash the pad visible on every round, for a change that a
 * restart has already delivered as best it can. A newer generation starts the count over.
 */
internal class LiveSettingsWatch(private val maxPushes: Int = 3) {
    enum class Action { Push, Restart, Hold }

    private var generation: Long? = null
    private var pushes = 0
    private var restarted = false

    /** What to do about a daemon that has not yet adopted [target]. */
    fun next(target: Long): Action {
        if (target != generation) {
            generation = target
            pushes = 0
            restarted = false
        }
        if (pushes < maxPushes) {
            pushes++
            return Action.Push
        }
        if (!restarted) {
            restarted = true
            return Action.Restart
        }
        return Action.Hold
    }
}
