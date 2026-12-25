package com.classcue.kexing.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun versionsAreComparedAsNumbers() {
        assertTrue(UpdateChecker.isNewer("0.3.3", "0.3.2"))
        assertTrue(UpdateChecker.isNewer("0.3.10", "0.3.9"))
        assertTrue(UpdateChecker.isNewer("0.4", "0.3.9"))
        assertTrue(UpdateChecker.isNewer("1.0.0", "0.9.9-debug"))
        assertFalse(UpdateChecker.isNewer("0.3.2", "0.3.2"))
        assertFalse(UpdateChecker.isNewer("0.3.2", "0.3.2-debug"))
        assertFalse(UpdateChecker.isNewer("0.3.2", "0.3.3"))
        assertFalse(UpdateChecker.isNewer("0.3", "0.3.0"))
    }

    @Test
    fun theVersionIsTakenFromTheRedirect() {
        assertEquals("0.3.3", UpdateChecker.versionIn("https://github.com/lu0973-cb02d/ClassCue/releases/tag/v0.3.3"))
        assertEquals("1.0", UpdateChecker.versionIn("https://github.com/lu0973-cb02d/ClassCue/releases/tag/1.0"))
        // Without a release GitHub leads to the empty list, and a portal to its own page.
        assertNull(UpdateChecker.versionIn("https://github.com/lu0973-cb02d/ClassCue/releases"))
        assertNull(UpdateChecker.versionIn("https://portal.example.edu/login"))
        assertNull(UpdateChecker.versionIn("https://github.com/lu0973-cb02d/ClassCue/releases/tag/latest"))
        assertNull(UpdateChecker.versionIn(null))
    }
}
