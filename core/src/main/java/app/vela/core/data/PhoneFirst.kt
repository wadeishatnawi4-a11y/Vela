package app.vela.core.data

import app.vela.core.nav.RerouteDials
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A reroute over a downloaded region (SPEC 4.6, Rerouting): the open router has it to itself for a
 * short wait, then the first of the two that has a route is taken.
 */
object PhoneFirst {
    /** An open router silent this recently gets only the short wait on the next ask. */
    const val SILENT_KEEP_MS = 30_000L

    @Volatile private var silentAtMs = Long.MIN_VALUE

    /** What the open router's head start is now. */
    fun onlineWaitMs(nowMs: Long, full: Long = RerouteDials.onlineWaitMs()): Long =
        if (silentAtMs != Long.MIN_VALUE && nowMs - silentAtMs in 0..SILENT_KEEP_MS) minOf(full, RerouteDials.ONLINE_WAIT_SILENT_MS) else full

    /** Records which of the two a reroute took. */
    fun noted(onDevice: Boolean, nowMs: Long) {
        silentAtMs = if (onDevice) nowMs else Long.MIN_VALUE
    }

    /** [routes] from the phone when [onDevice], else the open router's; [openOut] says the open
     *  router had not answered yet. */
    class Pick<T>(val routes: List<T>, val onDevice: Boolean, val openOut: Boolean)

    /**
     * [open] alone for [onlineWaitMs], then whichever of [open] and [phone] has routes first, for
     * up to [phoneWaitMs] more. Null when neither had any in time.
     */
    suspend fun <T> pick(open: Deferred<List<T>>, phone: Deferred<List<T>>, onlineWaitMs: Long, phoneWaitMs: Long): Pick<T>? {
        withTimeoutOrNull(onlineWaitMs) { open.await() }?.takeIf { it.isNotEmpty() }?.let { return Pick(it, onDevice = false, openOut = false) }
        return withTimeoutOrNull(phoneWaitMs) {
            var openLeft = !(open.isCompleted && open.await().isEmpty())
            var phoneLeft = true
            var got: Pick<T>? = null
            while (got == null && (openLeft || phoneLeft)) {
                got = select<Pick<T>?> {
                    if (openLeft) open.onAwait { r -> openLeft = false; if (r.isEmpty()) null else Pick(r, onDevice = false, openOut = false) }
                    if (phoneLeft) phone.onAwait { r -> phoneLeft = false; if (r.isEmpty()) null else Pick(r, onDevice = true, openOut = openLeft) }
                }
            }
            got
        }
    }
}
