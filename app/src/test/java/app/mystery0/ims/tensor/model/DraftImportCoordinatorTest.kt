package app.mystery0.ims.tensor.model

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.ai.fv
import app.mystery0.ims.tensor.model.Feature.*
import app.mystery0.ims.tensor.model.DraftImportStatus.*
import app.mystery0.ims.tensor.privilege.*

class DraftImportCoordinatorTest {

    private val request = pending()
    private val fresh = ImsEditorState(17, listOf(baselineCard()))
    private val backend = BackendStatus(BackendMode.EMBEDDED, ConnectionState.READY, 9)
    private var valid = true
    private var claimed = false
    private val queue = DraftImportCoordinator({ if (claimed) false else { claimed = true; true } }, { valid })
    private val status get() = queue.draftImportStatus.value
    private fun start(): Int {
        assertEquals(PENDING, queue.enqueue(request, fresh, backend))
        queue.selection(17, true, false)
        return queue.advance()
    }

    @Test
    fun requiresConfirmationBeforeDiscardingEdits() {
        for (id in listOf(17, 42)) {
            val old = fresh.copy(subId = id, edits = mapOf(VT to fv(true)))
            assertEquals(CONFLICT, queue.enqueue(request, old, backend))
            assertFalse(claimed)
            assertFalse(queue.importing)
            assertEquals(mapOf(VT to fv(true)), old.edits)
        }
    }

    @Test
    fun queuesConfirmedImportDuringLoading() {
        val old = queue.advance()
        assertEquals(PENDING, queue.enqueue(request, fresh.copy(subId = 42, loading = true, edits = mapOf(VT to fv(true))), backend, true))
        assertNull(queue.consume(old, fresh.copy(subId = 42), backend))
        assertTrue(queue.importing)
        val token = queue.advance()
        assertEquals(request.targets, queue.consume(token, fresh, backend)!!.edits)
        assertEquals(LOADED, status)
    }

    @Test
    fun consumesImportExactlyOnce() {
        val token = start()
        assertEquals(request.targets, queue.consume(token, fresh, backend)!!.edits)
        assertFalse(queue.importing)
        assertTrue(queue.consume(queue.advance(), fresh, backend)!!.edits.isEmpty())
        assertEquals(EXPIRED, queue.enqueue(request, fresh, backend))
    }

    @Test
    fun cancelsPendingImportOnSelectionChange() {
        val token = start()
        queue.selection(42, true, false)
        assertEquals(WRONG_SIM, status)
        assertNull(queue.consume(token, fresh, backend))
        assertFalse(queue.importing)
    }

    @Test
    fun clearsPendingImportAfterReadException() {
        val token = start()
        queue.failed(token)
        assertEquals(READ_FAILED, status)
        assertTrue(queue.consume(queue.advance(), fresh, backend)!!.edits.isEmpty())
        assertFalse(queue.importing)
    }

    @Test
    fun invalidatesPendingImportAfterSessionClear() {
        val token = start()
        valid = false
        assertTrue(queue.consume(token, fresh, backend)!!.edits.isEmpty())
        assertEquals(EXPIRED, status)
        assertFalse(queue.importing)
    }
}
