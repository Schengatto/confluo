package it.farnararo.confluo.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal suspend fun Mutex.restoreUnlessAttached(
    isAttached: () -> Boolean,
    restore: suspend () -> Boolean,
): Boolean = withLock {
    if (isAttached()) true else restore()
}
