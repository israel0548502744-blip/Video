package com.vidzy.app.engine

/**
 * When to pause for cooling between diffusion steps, and when to go on. Pure, so it is unit-tested.
 *
 * Pause: battery at 42 °C (40 °C while charging), the 10-second headroom forecast at 0.95
 * (1.0 = severe throttling), or Android's thermal status SEVERE or worse.
 * Resume: only once the battery is below 39 °C, the forecast below 0.85 and the status below
 * SEVERE. The gap between the two keeps it from flipping on and off.
 * Stop: thermal status CRITICAL or worse (the phone itself is about to cut performance hard).
 */
object ThermalGuard {
    const val PAUSE_BATTERY_C = 42f
    const val PAUSE_BATTERY_CHARGING_C = 40f
    const val RESUME_BATTERY_C = 39f
    const val PAUSE_HEADROOM = 0.95f
    const val RESUME_HEADROOM = 0.85f
    /** PowerManager.THERMAL_STATUS_SEVERE / _CRITICAL. */
    const val STATUS_SEVERE = 3
    const val STATUS_CRITICAL = 4
    /** Charging warning in the UI from this battery temperature. */
    const val WARN_CHARGING_C = 38f

    enum class Action { RUN, PAUSE, STOP }

    data class Reading(val batteryC: Float, val charging: Boolean, val headroom: Float, val status: Int)

    /** [paused]: whether we are already waiting (resume thresholds apply then). NaN headroom = unknown. */
    fun decide(r: Reading, paused: Boolean): Action {
        if (r.status >= STATUS_CRITICAL) return Action.STOP
        val head = r.headroom.takeUnless { it.isNaN() }
        return if (!paused) {
            val hot = r.batteryC >= (if (r.charging) PAUSE_BATTERY_CHARGING_C else PAUSE_BATTERY_C) ||
                (head != null && head >= PAUSE_HEADROOM) || r.status >= STATUS_SEVERE
            if (hot) Action.PAUSE else Action.RUN
        } else {
            val cool = r.batteryC < RESUME_BATTERY_C && (head == null || head < RESUME_HEADROOM) && r.status < STATUS_SEVERE
            if (cool) Action.RUN else Action.PAUSE
        }
    }

    /** Hebrew reason for a pause, for the progress line and the log. */
    fun reason(r: Reading): String = buildList {
        if (r.batteryC >= (if (r.charging) PAUSE_BATTERY_CHARGING_C else PAUSE_BATTERY_C)) add("הסוללה ב-%.1f מעלות".format(r.batteryC))
        if (!r.headroom.isNaN() && r.headroom >= PAUSE_HEADROOM) add("הטלפון קרוב להאטה")
        if (r.status >= STATUS_SEVERE) add("חום גבוה")
    }.ifEmpty { listOf("מתקרר") }.joinToString(", ")

    fun chargingWarning(batteryC: Float, charging: Boolean) = charging && batteryC >= WARN_CHARGING_C
}
