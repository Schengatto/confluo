package it.farnararo.confluo.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionRestoreGuardTest {

    @Test
    fun concurrentRestoresAttachASingleClient() = runTest {
        val clientMutex = Mutex()
        var attachedClients = 0
        val restore: suspend () -> Boolean = {
            delay(100)
            attachedClients++
            true
        }

        val results = List(2) {
            async { clientMutex.restoreUnlessAttached(isAttached = { attachedClients > 0 }, restore = restore) }
        }.awaitAll()

        assertEquals(listOf(true, true), results)
        assertEquals(1, attachedClients)
    }

    @Test
    fun skipsRestoreWhenAClientIsAlreadyAttached() = runTest {
        var restoreCalls = 0

        val restored = Mutex().restoreUnlessAttached(isAttached = { true }) {
            restoreCalls++
            true
        }

        assertTrue(restored)
        assertEquals(0, restoreCalls)
    }

    @Test
    fun returnsRestoreResultWhenNoClientIsAttached() = runTest {
        val restored = Mutex().restoreUnlessAttached(isAttached = { false }) { false }

        assertFalse(restored)
    }
}
