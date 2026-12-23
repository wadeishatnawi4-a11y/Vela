package app.vela.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import app.vela.car.CarFraming
import app.vela.car.CarRouteCut
import app.vela.car.CarStyle
import app.vela.car.FrontClip
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.destinationPoint
import app.vela.core.nav.NavSession
import app.vela.core.nav.RouteProjection
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.snapshotter.MapSnapshot
import org.maplibre.android.snapshotter.MapSnapshotter
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import org.maplibre.android.geometry.LatLng as MLLatLng

/**
 * Hongqi build: the drive's own map, drawn off screen the way the car screen draws it (the Vela
 * style and palette, tilted and heading-up, the route line and the arrow) and handed to Hongqi OS
 * as a JPEG for its map window. One frame at a time, at most once a second, while a drive runs.
 */
internal object HongqiMapFeed {
    private const val OS_DRAWS_FROM = 6770 // 6.76
    private const val W = 800
    private const val H = 520
    private const val TILT_DEG = 50.0
    private const val PUCK_DOWN = 0.64 // above the arrival bar Hongqi OS lays over the bottom

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var snap: MapSnapshotter? = null
    private var ids: List<String> = emptyList()
    private var themedNight: Boolean? = null
    private var busy = false
    private var route: Route? = null
    private var cum = DoubleArray(0)
    private var puck: Bitmap? = null

    private val casing = stroke("#0B3A8C", 24f)
    private val line = stroke("#1F6FEB", 17f)
    private val driven = stroke("#7B8494", 15f)
    private val pinFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EA4335") }
    private val pinRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 4f }

    private fun stroke(hex: String, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(hex); style = Paint.Style.STROKE; strokeWidth = w
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    /** Navi itself is on screen: Hongqi OS's window cannot be seen, so nothing is drawn for it. */
    @Volatile var appOnScreen = false

    fun frame(c: Context, s: NavSession.State, here: LatLng, brg: Double, kmh: Double, send: (ByteArray) -> Unit) {
        if (appOnScreen) return
        val app = c.applicationContext
        if (drawsItself(app)) return
        main.post { runCatching { start(app, s, here, brg, kmh, send) }.onFailure { busy = false } }
    }

    private var osDraws: Boolean? = null

    /** Hongqi OS from [OS_DRAWS_FROM] draws the road and the route itself, from the positions
     *  [HongqiLink] sends, and does not read the picture: drawing one a second for it would only
     *  slow the screen down. */
    private fun drawsItself(c: Context): Boolean = osDraws ?: runCatching {
        @Suppress("DEPRECATION")
        c.packageManager.getPackageInfo("com.arabicar.voice", 0).versionCode >= OS_DRAWS_FROM
    }.getOrDefault(false).also { osDraws = it }

    fun stop() {
        main.post { runCatching { snap?.cancel() }; snap = null; busy = false; themedNight = null; route = null }
    }

    /** The look Hongqi OS asked for (its theme), or null to follow Vela's own map setting. */
    @Volatile var osDark: Boolean? = null

    private fun night(c: Context): Boolean {
        osDark?.let { return it }
        val look = app.vela.ui.MapLook.style.value
        if (!look.painted) return look.darkLook
        val t = app.vela.ui.theme.AppTheme
        val drive = t.navDayNight.value
        app.vela.ui.theme.mapDarkOwn(t.mapMode.value, drive) { t.night.value }?.let { return it }
        return when (t.mode.value) {
            app.vela.ui.theme.ThemeMode.LIGHT -> false
            app.vela.ui.theme.ThemeMode.DARK, app.vela.ui.theme.ThemeMode.AMOLED -> true
            app.vela.ui.theme.ThemeMode.AUTO -> t.night.value
            app.vela.ui.theme.ThemeMode.SYSTEM ->
                (c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun snapshotter(c: Context): MapSnapshotter? {
        snap?.let { return it }
        MapLibre.getInstance(c)
        runCatching { app.vela.offline.LocalBasemapTiles.installIntoMapLibre() }
        val look = app.vela.ui.MapLook.style.value
        val eff = app.vela.ui.map.MapFonts.effective(look.uri)
        val json = if (eff.startsWith("file://")) {
            runCatching { java.io.File(eff.removePrefix("file://")).readText() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?.let { CarStyle.inject(it, app.vela.core.config.CalibrationStore.latest.trafficTileUrl, twins = look.painted) }
        } else null
        ids = runCatching {
            val j = json ?: c.assets.open("styles/liberty-roboto.json").bufferedReader().use { it.readText() }
            val layers = org.json.JSONObject(j).getJSONArray("layers")
            (0 until layers.length()).map { layers.getJSONObject(it).getString("id") }
        }.getOrDefault(emptyList())
        val opts = MapSnapshotter.Options(W, H)
            .let { if (json != null) it.withStyleJson(json) else it.withStyle(look.uri) }
            .withPixelRatio(1.0f)
            .withLogo(false)
        themedNight = null
        return QuietFeedSnapshotter(c, opts).also { snap = it }
    }

    private fun theme(c: Context, s: MapSnapshotter) {
        val dark = night(c)
        val host = app.vela.ui.map.SnapshotterHost(s, ids)
        runCatching {
            if (app.vela.ui.MapLook.style.value.painted) app.vela.ui.map.applyMapTheme(host, dark = dark, amoled = false)
            else app.vela.ui.map.applyLookTheme(host, dark = dark)
            app.vela.ui.map.applyPoiTierFilters(host, fuelOnly = true)
        }
        themedNight = dark
    }

    private fun start(c: Context, st: NavSession.State, here: LatLng, brg: Double, kmh: Double, send: (ByteArray) -> Unit) {
        if (busy) return
        val s = snapshotter(c) ?: return
        val themed = themedNight
        if (themed != null && themed != night(c)) theme(c, s)
        busy = true
        val zoom = CarFraming.navZoom(kmh)
        val tilt = app.vela.ui.map.NavFraming.tiltAt(zoom, TILT_DEG)
        val mpp = 78271.517 * cos(Math.toRadians(here.lat)) / 2.0.pow(zoom)
        val (aheadPx, _) = CarFraming.targetOffset(H * PUCK_DOWN - H / 2.0, 0.0, tilt, H.toDouble())
        val target = here.destinationPoint(aheadPx * mpp, brg)
        val cam = CameraPosition.Builder().target(MLLatLng(target.lat, target.lng)).zoom(zoom).bearing(brg).tilt(tilt).build()
        val clip = FrontClip(target.lat, target.lng, brg, CarFraming.behindLimitPx(tilt, H.toDouble()) * mpp)
        s.setSize(W, H)
        s.setCameraPosition(cam)
        s.start({ result ->
            busy = false
            // A new start from inside this callback throws ("already started") and the library
            // clears the callback after it returns: the next frame goes out on a later turn.
            if (themedNight == null) {
                runCatching { theme(c, s) }
                main.post { runCatching { start(c, st, here, brg, kmh, send) }.onFailure { busy = false } }
                return@start
            }
            val bmp = runCatching { draw(result, st, here, clip) }.getOrNull() ?: return@start
            io.execute {
                runCatching {
                    val out = ByteArrayOutputStream(64 * 1024)
                    bmp.compress(Bitmap.CompressFormat.JPEG, 74, out)
                    bmp.recycle()
                    send(out.toByteArray())
                }
            }
        }, { busy = false })
    }

    private fun draw(snapshot: MapSnapshot, st: NavSession.State, here: LatLng, clip: FrontClip): Bitmap {
        val bmp = snapshot.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(bmp)
        var at = here
        val r = st.route
        if (r != null && r.polyline.size >= 2) {
            if (r !== route) { route = r; cum = RouteProjection.cumulative(r.polyline) }
            val poly = r.polyline
            val cut = CarRouteCut.at(poly, cum, here, st.nav)
            at = cut.puck ?: here
            if (cut.meters > 0.0) canvas.drawPath(path(snapshot, poly, 0, cut.end, clip, last = cut.point), driven)
            if (cut.meters < cum.last()) {
                val ahead = path(snapshot, poly, cut.end - 1, poly.lastIndex, clip, first = cut.point)
                canvas.drawPath(ahead, casing)
                canvas.drawPath(ahead, line)
            }
            project(snapshot, poly.last(), clip)?.let { (x, y) ->
                canvas.drawCircle(x, y - 22f, 16f, pinFill); canvas.drawCircle(x, y - 22f, 16f, pinRing)
                canvas.drawCircle(x, y - 22f, 5f, Paint().apply { color = Color.WHITE; isAntiAlias = true })
            }
        }
        project(snapshot, at, clip)?.let { (x, y) ->
            val px = (H / 7f * app.vela.ui.PuckStyle.scale()).toInt().coerceIn(40, 160)
            val p = puck?.takeIf { it.width == px } ?: Bitmap.createScaledBitmap(app.vela.ui.map.navPuckBitmap(scale = 1f), px, px, true).also { puck = it }
            canvas.drawBitmap(p, x - px / 2f, y - px / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return bmp
    }

    private fun project(s: MapSnapshot, p: LatLng, clip: FrontClip): Pair<Float, Float>? {
        if (!clip.inFront(p.lat, p.lng)) return null
        val pt = runCatching { s.pixelForLatLng(MLLatLng(p.lat, p.lng)) }.getOrNull() ?: return null
        if (abs(pt.x) > W * 6 || abs(pt.y) > H * 6) return null
        return pt.x to pt.y
    }

    /** The line through [from]..[to], the pen lifted over points the camera cannot show. */
    private fun path(s: MapSnapshot, poly: List<LatLng>, from: Int, to: Int, clip: FrontClip, first: LatLng? = null, last: LatLng? = null): Path {
        val out = Path()
        var down = false
        for (i in from.coerceAtLeast(0)..to) {
            val q = when { i == from && first != null -> first; i == to && last != null -> last; else -> poly[i] }
            val pt = project(s, q, clip)
            if (pt == null) { down = false; continue }
            if (down) out.lineTo(pt.first, pt.second) else { out.moveTo(pt.first, pt.second); down = true }
        }
        return out
    }
}

/** No logo or attribution stamped on the bitmap (as the car renderer's snapshotter). */
private class QuietFeedSnapshotter(context: Context, options: Options) : MapSnapshotter(context, options) {
    override fun addOverlay(mapSnapshot: MapSnapshot) {}
}
