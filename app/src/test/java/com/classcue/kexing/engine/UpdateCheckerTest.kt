package com.classcue.kexing.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun theVersionIsTakenFromTheTag() {
        assertEquals("0.3.3", UpdateChecker.versionOf("""{"tag_name":"v0.3.3","name":"课醒 0.3.3","assets":[]}"""))
    }
}
