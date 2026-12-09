package it.farnararo.confluo.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockPolicyTest {
    @Test
    fun disabledNeverLocks() {
        assertFalse(
            AppLockPolicy.shouldLock(
                enabled = false,
                timeout = AppLockTimeout.IMMEDIATE,
                lastBackgroundAtMs = 0L,
                nowMs = 100_000L,
            ),
        )
    }

    @Test
    fun coldStartLocksWhenEnabled() {
        assertTrue(
            AppLockPolicy.shouldLock(
                enabled = true,
                timeout = AppLockTimeout.FIVE_MINUTES,
                lastBackgroundAtMs = 0L,
                nowMs = 100_000L,
            ),
        )
    }

    @Test
    fun respectsGracePeriod() {
        assertFalse(
            AppLockPolicy.shouldLock(
                enabled = true,
                timeout = AppLockTimeout.ONE_MINUTE,
                lastBackgroundAtMs = 100_000L,
                nowMs = 130_000L,
            ),
        )
        assertTrue(
            AppLockPolicy.shouldLock(
                enabled = true,
                timeout = AppLockTimeout.ONE_MINUTE,
                lastBackgroundAtMs = 100_000L,
                nowMs = 160_000L,
            ),
        )
    }
}
