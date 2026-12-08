package dev.expensetracker.security

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppLockTest {
    private val t = 1_000_000L

    @Test fun offNeverLocks() {
        assertFalse(AppLock.shouldLock(enabled = false, firstStart = true, backgroundedAt = null, now = t, timeoutSec = 60))
    }

    @Test fun locksOnAppStart() {
        assertTrue(AppLock.shouldLock(enabled = true, firstStart = true, backgroundedAt = null, now = t, timeoutSec = 60))
    }

    @Test fun oneMinuteGracePeriod() {
        assertFalse(AppLock.shouldLock(true, false, backgroundedAt = t, now = t + 59_000, timeoutSec = 60))
        assertTrue(AppLock.shouldLock(true, false, backgroundedAt = t, now = t + 60_000, timeoutSec = 60))
    }

    @Test fun immediately() {
        assertTrue(AppLock.shouldLock(true, false, backgroundedAt = t, now = t + 1, timeoutSec = 0))
    }

    @Test fun stayingInTheAppDoesNotLock() {
        assertFalse(AppLock.shouldLock(true, false, backgroundedAt = null, now = t + 600_000, timeoutSec = 0))
    }
}
