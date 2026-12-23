package app.vela.core.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which router a reroute over a downloaded region takes, and when ([PhoneFirst]). */
class PhoneFirstTest {
    @Test fun `the open router inside its wait wins over a phone that is ready`() = runBlocking {
        val open = async { delay(30); listOf("open") }
        val p = PhoneFirst.pick(open, CompletableDeferred(listOf("phone")), 1_000, 1_000)!!
        assertEquals(listOf("open"), p.routes)
        assertFalse(p.onDevice)
    }

    @Test fun `past the wait the phone's route is taken and the open router is not waited for`() = runBlocking {
        val open = CompletableDeferred<List<String>>()
        val p = PhoneFirst.pick(open, CompletableDeferred(listOf("phone")), 50, 1_000)!!
        assertTrue(p.onDevice)
        assertTrue(p.openOut)
    }

    @Test fun `a slow phone does not hold back an open router that answers late`() = runBlocking {
        val open = async { delay(120); listOf("open") }
        val phone = CompletableDeferred<List<String>>()
        val p = PhoneFirst.pick(open, phone, 30, 5_000)!!
        assertFalse(p.onDevice)
        assertEquals(listOf("open"), p.routes)
    }

    @Test fun `an empty open router waits for the phone, and two empty answers are none`() = runBlocking {
        val phone = async { delay(60); listOf("phone") }
        val p = PhoneFirst.pick(CompletableDeferred(emptyList()), phone, 500, 5_000)!!
        assertTrue(p.onDevice)
        assertFalse(p.openOut)
        assertNull(PhoneFirst.pick(CompletableDeferred(emptyList<String>()), CompletableDeferred(emptyList()), 50, 5_000))
    }

    @Test fun `an open router that was silent gets the short wait until it answers or time passes`() {
        PhoneFirst.noted(onDevice = true, nowMs = 10_000)
        assertEquals(200L, PhoneFirst.onlineWaitMs(15_000, full = 900))
        assertEquals(900L, PhoneFirst.onlineWaitMs(10_000 + PhoneFirst.SILENT_KEEP_MS + 1, full = 900))
        PhoneFirst.noted(onDevice = false, nowMs = 16_000)
        assertEquals(900L, PhoneFirst.onlineWaitMs(17_000, full = 900))
    }
}
