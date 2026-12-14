package com.openminis.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoUpdatePolicyTest {
    @Test fun disabledNeverChecks() {
        assertFalse(AutoUpdatePolicy.shouldCheck(false, 0, -1, 42, 100))
    }

    @Test fun firstRunAndVersionChangeCheckImmediately() {
        assertTrue(AutoUpdatePolicy.shouldCheck(true, 0, -1, 42, 100))
        assertTrue(AutoUpdatePolicy.shouldCheck(true, 90, 41, 42, 100))
    }

    @Test fun checksAtMostOncePerDay() {
        assertFalse(AutoUpdatePolicy.shouldCheck(true, 100, 42, 42, 100 + AutoUpdatePolicy.CHECK_INTERVAL_MS - 1))
        assertTrue(AutoUpdatePolicy.shouldCheck(true, 100, 42, 42, 100 + AutoUpdatePolicy.CHECK_INTERVAL_MS))
    }

    @Test fun clockMovingBackDoesNotDisableChecksForever() {
        assertTrue(AutoUpdatePolicy.shouldCheck(true, 200, 42, 42, 199))
    }
}
