package app.vela.offline

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A region that came inside the APK (SPEC 7.6), for a build sold on a device that may never see a
 * network: routing, offline search, the map and its label fonts work on the first start.
 *
 * `assets/region/region.json` names it: `id`, `name`, `bbox` `[s, w, n, e]`, and `obf`, `pack` and
 * `basemap`, each `{file, rev}`, and `fonts`, a zip. A build without that file does nothing here.
 * Each part goes into the store a download would have put it in, under the same id, so Offline
 * maps lists, updates and deletes it like any other. A part deleted there stays deleted.
 */
@Singleton
class BundledRegion @Inject constructor(
    @ApplicationContext private val context: Context,
    private val obfStore: ObfStore,
    private val poiPackStore: PoiPackStore,
    private val basemapStore: BasemapTileStore,
) {
    private val mutex = Mutex()
    private val prefs get() = context.getSharedPreferences("vela_bundled_region", Context.MODE_PRIVATE)

    /** Installs what is missing or older than the bundle. True when anything was installed. */
    suspend fun install(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val info = runCatching { JSONObject(context.assets.open("$DIR/region.json").bufferedReader().use { it.readText() }) }.getOrNull()
                ?: return@withLock false
            runCatching {
                val id = info.getString("id")
                val b = info.getJSONArray("bbox")
                val box = DoubleArray(4) { b.getDouble(it) }
                var any = false
                any = part(info, "obf", id in obfStore.installedIds(), obfStore.installedRev(id)) { f, rev -> obfStore.installFile(id, f, box, rev) } || any
                any = part(info, "pack", id in poiPackStore.installedIds(), poiPackStore.installedRev(id)) { f, rev -> poiPackStore.installFile(id, f, rev) } || any
                any = part(info, "basemap", id in basemapStore.installedIds(), basemapStore.installedRev(id)) { f, rev -> basemapStore.installFile(id, f, box, rev) } || any
                val fonts = info.optString("fonts")
                if (fonts.isNotEmpty() && !GlyphPackStore.installed(context)) {
                    any = GlyphPackStore.installFrom(context) { context.assets.open("$DIR/$fonts") } || any
                }
                any
            }.getOrElse { Log.w(TAG, "bundled region failed", it); false }
        }
    }

    private suspend fun part(info: JSONObject, kind: String, installed: Boolean, installedRev: Int, put: suspend (File, Int) -> Boolean): Boolean {
        val p = info.optJSONObject(kind) ?: return false
        val rev = p.getInt("rev")
        if (!wanted(installed, installedRev, rev, prefs.getInt(kind, 0))) return false
        val name = p.getString("file")
        val dir = StorageLocation.root(context).apply { mkdirs() }
        val tmp = File(dir, "bundled-$kind.tmp")
        val ok = runCatching {
            open(name).use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            put(tmp, rev)
        }.getOrElse { Log.w(TAG, "$kind: ${it.message}"); false }
        tmp.delete()
        if (ok) prefs.edit().putInt(kind, rev).apply()
        Log.i(TAG, "$kind rev $rev: ${if (ok) "installed" else "failed"}")
        return ok
    }

    /** The asset itself, or the one file inside it when it is a zip. */
    private fun open(name: String): InputStream {
        val raw = context.assets.open("$DIR/$name")
        if (!name.endsWith(".zip")) return raw
        val zip = ZipInputStream(raw.buffered())
        while (true) {
            val e = zip.nextEntry ?: break
            if (!e.isDirectory) return zip
        }
        zip.close()
        error("$name is empty")
    }

    companion object {
        private const val TAG = "VelaRegion"
        private const val DIR = "region"

        /** Whether a bundled part of revision [rev] is put in: not over one as new, and not again
         *  after the part it once put in ([doneRev]) was deleted. */
        internal fun wanted(installed: Boolean, installedRev: Int, rev: Int, doneRev: Int): Boolean =
            if (installed) installedRev < rev else doneRev < rev
    }
}
