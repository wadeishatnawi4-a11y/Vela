package app.vela.service

import android.content.Context
import android.content.Intent
import app.vela.core.nav.NavSession

/**
 * Hongqi build: the drive's next turn for Hongqi OS, which shows it in its map window. An explicit
 * broadcast to the system app (`com.arabicar.voice`), sent when the turn card changes and once
 * more, with `on` false, when the drive ends. Nothing is sent when that app is not installed.
 */
internal object HongqiLink {
    private const val ACTION = "com.arabicar.voice.NAV"
    private const val TARGET = "com.arabicar.voice"

    fun send(c: Context, s: NavSession.State) {
        val m = s.route?.maneuvers?.getOrNull(s.nav.stepIndex)
        val i = Intent(ACTION).setPackage(TARGET)
            .putExtra("on", s.navigating && !s.arrived)
            .putExtra("arrived", s.arrived)
            .putExtra("type", NavNotifText.glyph(s)?.name ?: "")
            .putExtra("dist", s.nav.distanceToNextManeuver.toDouble())
            .putExtra("text", m?.instruction.orEmpty())
            .putExtra("road", m?.road.orEmpty())
            .putExtra("exit", m?.roundaboutExit ?: 0)
            .putExtra("eta", s.remainingDuration)
            .putExtra("left", s.remainingDistance)
        runCatching { c.sendBroadcast(i) }
    }

    fun off(c: Context) {
        runCatching { c.sendBroadcast(Intent(ACTION).setPackage(TARGET).putExtra("on", false)) }
    }
}
