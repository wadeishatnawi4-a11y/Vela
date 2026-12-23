package app.vela.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a region inside the APK is put in ([BundledRegion.wanted]). */
class BundledRegionTest {
    @Test fun `a first start puts it in`() = assertTrue(BundledRegion.wanted(installed = false, installedRev = 0, rev = 5, doneRev = 0))

    @Test fun `one as new, or newer, is left alone`() {
        assertFalse(BundledRegion.wanted(installed = true, installedRev = 5, rev = 5, doneRev = 5))
        assertFalse(BundledRegion.wanted(installed = true, installedRev = 9, rev = 5, doneRev = 0))
    }

    @Test fun `an older one is replaced`() = assertTrue(BundledRegion.wanted(installed = true, installedRev = 4, rev = 5, doneRev = 4))

    @Test fun `one the user deleted stays deleted until a newer build`() {
        assertFalse(BundledRegion.wanted(installed = false, installedRev = 0, rev = 5, doneRev = 5))
        assertTrue(BundledRegion.wanted(installed = false, installedRev = 0, rev = 6, doneRev = 5))
    }
}
