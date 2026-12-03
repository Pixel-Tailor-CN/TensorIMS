package app.mystery0.ims.tensor.privilege

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationCoordinatorTimeoutTest {
    @Test
    fun tryExclusiveWithTimeoutAcquiresImmediatelyWhenIdle() = runBlocking {
        val before = OperationCoordinator.completionVersion.value
        val result = OperationCoordinator.tryExclusiveWithTimeout(200L) { "ok" }
        assertEquals("ok", result)
        assertTrue(OperationCoordinator.completionVersion.value > before)
    }

    @Test
    fun tryExclusiveWithTimeoutReturnsNullWhenLockRemainsHeld() = runBlocking {
        val acquired = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            OperationCoordinator.serialized {
                acquired.complete(Unit)
                release.await()
            }
        }
        acquired.await()
        try {
            val result = OperationCoordinator.tryExclusiveWithTimeout(80L) { "unexpected" }
            assertNull(result)
        } finally {
            release.complete(Unit)
            holder.join()
        }
    }

    @Test
    fun tryExclusiveWithTimeoutSucceedsWhenLockReleasesBeforeDeadline() = runBlocking {
        val acquired = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            OperationCoordinator.serialized {
                acquired.complete(Unit)
                kotlinx.coroutines.delay(60L)
            }
        }
        acquired.await()
        val result = OperationCoordinator.tryExclusiveWithTimeout(500L) { "acquired" }
        holder.join()
        assertEquals("acquired", result)
    }
}
