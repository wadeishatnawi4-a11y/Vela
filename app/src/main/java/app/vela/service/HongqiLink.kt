package app.vela.service

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavSession
import app.vela.core.nav.RouteProjection

/**
 * Hongqi build: the drive for Hongqi OS, which shows it in its map window. An explicit broadcast to
 * the system app (`com.arabicar.voice`) at most once a second while driving: the next turn, where
 * the arrow is on the route and which way it points, and the road still ahead as a line of at most
 * [MAX_POINTS] points. One more, with `on` false, goes out when the drive ends. Nothing is sent
 * when that app is not installed.
 */
internal object HongqiLink {
    private const val ACTION = "com.arabicar.voice.NAV"
    private const val TARGET = "com.arabicar.voice"
    private const val LOOK = "app.vela.hongqi.LOOK"
    private const val MAX_POINTS = 400
    private const val EVERY_MS = 1000L

    private var lastAt = 0L
    private var speedFrom: LatLng? = null
    private var speedAt = 0L
    private var kmh = 0.0
    private var route: Route? = null
    private var cum = DoubleArray(0)

    private var lookReceiver: android.content.BroadcastReceiver? = null

    /** Hongqi OS says whether its screen is light or dark, so the map it shows matches it. */
    private fun listen(c: Context) {
        if (lookReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: Context?, i: Intent?) {
                if (i != null && i.hasExtra("dark")) HongqiMapFeed.osDark = i.getBooleanExtra("dark", true)
            }
        }
        runCatching { androidx.core.content.ContextCompat.registerReceiver(c.applicationContext, r, android.content.IntentFilter(LOOK), androidx.core.content.ContextCompat.RECEIVER_EXPORTED) }.onSuccess { lookReceiver = r }
    }

    fun send(c: Context, s: NavSession.State, session: NavSession? = null) {
        listen(c)
        val now = SystemClock.elapsedRealtime()
        val on = s.navigating && !s.arrived
        if (on && now - lastAt < EVERY_MS) return
        lastAt = now
        val r = s.route
        val m = r?.maneuvers?.getOrNull(s.nav.stepIndex)
        val i = Intent(ACTION).setPackage(TARGET)
            .putExtra("on", on)
            .putExtra("arrived", s.arrived)
            .putExtra("type", NavNotifText.glyph(s)?.name ?: "")
            .putExtra("dist", s.nav.distanceToNextManeuver)
            .putExtra("text", m?.instruction.orEmpty())
            .putExtra("road", m?.road.orEmpty())
            .putExtra("exit", m?.roundaboutExit ?: 0)
            .putExtra("eta", s.remainingDuration)
            .putExtra("left", s.remainingDistance)
        if (on && r != null && r.polyline.size >= 2) {
            if (r !== route) { route = r; cum = RouteProjection.cumulative(r.polyline) }
            val poly = r.polyline
            val at = s.nav.traveledM.coerceIn(0.0, cum.last())
            val onLine = RouteProjection.pointAt(poly, cum, at)
            val here = session?.lastFix ?: onLine
            val brg = session?.lastCourse ?: RouteProjection.bearingAt(poly, cum, at)
            speedFrom?.let { from -> val dt = (now - speedAt) / 1000.0; if (dt in 0.5..10.0) kmh = kmh * 0.5 + from.distanceTo(here) / dt * 3.6 * 0.5 }
            speedFrom = here; speedAt = now
            i.putExtra("lat", here.lat).putExtra("lng", here.lng).putExtra("brg", brg)
                .putExtra("path", ahead(poly, RouteProjection.segmentEnd(cum, at), onLine.lat, onLine.lng))
            HongqiMapFeed.frame(c, s, here, brg, kmh) { jpeg ->
                runCatching { c.sendBroadcast(Intent(ACTION).setPackage(TARGET).putExtra("on", true).putExtra("img", jpeg)) }
            }
        }
        runCatching { c.sendBroadcast(i) }
        if (!on) HongqiMapFeed.stop()
    }

    fun off(c: Context) {
        route = null
        HongqiMapFeed.stop()
        runCatching { c.sendBroadcast(Intent(ACTION).setPackage(TARGET).putExtra("on", false)) }
    }

    /** "lat,lng;lat,lng;…" from the arrow to the end, thinned to [MAX_POINTS]. */
    private fun ahead(poly: List<app.vela.core.model.LatLng>, from: Int, lat: Double, lng: Double): String {
        val n = poly.size - from
        val step = maxOf(1, (n + MAX_POINTS - 1) / MAX_POINTS)
        val sb = StringBuilder(n / step * 22 + 24)
        fun add(a: Double, b: Double) { if (sb.isNotEmpty()) sb.append(';'); sb.append(String.format(java.util.Locale.US, "%.5f,%.5f", a, b)) }
        add(lat, lng)
        var k = from
        while (k < poly.size - 1) { add(poly[k].lat, poly[k].lng); k += step }
        add(poly.last().lat, poly.last().lng)
        return sb.toString()
    }
}
