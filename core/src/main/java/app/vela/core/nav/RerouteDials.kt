package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * How long a reroute waits, and for what (SPEC 4.6, Rerouting), as the fleet runs it: compiled
 * defaults, each overridable from the signed calibration's `tuning` map (SPEC 11) and clamped.
 */
object RerouteDials {
    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** With a downloaded region under the trip, how long the open router has the reroute to itself. */
    const val ONLINE_WAIT_MS = 900L
    /** The same after an open router that was silent a moment ago ([app.vela.core.data.PhoneFirst]). */
    const val ONLINE_WAIT_SILENT_MS = 200L
    /** How long a reroute waits for Google's traffic once the open router has answered. */
    const val GOOGLE_WAIT_MS = 1_500L

    /** Dial `reroutePhoneWaitMs`, 100 to 6000. */
    fun onlineWaitMs(c: Calibration = CalibrationStore.latest): Long = c.dial("reroutePhoneWaitMs", ONLINE_WAIT_MS.toDouble()).coerceIn(100.0, 6_000.0).toLong()

    /** Dial `rerouteGoogleWaitMs`, 300 to 5000. */
    fun googleWaitMs(c: Calibration = CalibrationStore.latest): Long = c.dial("rerouteGoogleWaitMs", GOOGLE_WAIT_MS.toDouble()).coerceIn(300.0, 5_000.0).toLong()

    /** Dial `rerouteCooldownMs`, 3000 to 30000. */
    fun cooldownMs(c: Calibration = CalibrationStore.latest): Long = c.dial("rerouteCooldownMs", NavSession.REROUTE_COOLDOWN_MS.toDouble()).coerceIn(3_000.0, 30_000.0).toLong()

    /** Dial `rerouteBackAsks`, 0 (a route that turns the car round is taken at once) to 3. */
    fun backAsks(c: Calibration = CalibrationStore.latest): Int = c.dial("rerouteBackAsks", NavSession.BACK_ASKS.toDouble()).toInt().coerceIn(0, 3)

    /** Dial `rerouteBackWaitMs`, 500 to 5000. */
    fun backWaitMs(c: Calibration = CalibrationStore.latest): Long = c.dial("rerouteBackWaitMs", NavSession.BACK_ASK_WAIT_MS.toDouble()).coerceIn(500.0, 5_000.0).toLong()
}
