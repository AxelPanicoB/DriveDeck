package dev.caraalink.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun newerVersionsAreOffered() {
        assertTrue(UpdateChecker.isNewer("2.1.2", "2.1.1"))
        assertTrue(UpdateChecker.isNewer("2.1.10", "2.1.9"))
        assertTrue(UpdateChecker.isNewer("3.0", "2.9.9"))
    }

    @Test
    fun sameOrOlderVersionsAreNot() {
        assertFalse(UpdateChecker.isNewer("2.1.1", "2.1.1"))
        assertFalse(UpdateChecker.isNewer("2.1.1", "2.1.2"))
        assertFalse(UpdateChecker.isNewer("2.1", "2.1.0"))
    }
}
