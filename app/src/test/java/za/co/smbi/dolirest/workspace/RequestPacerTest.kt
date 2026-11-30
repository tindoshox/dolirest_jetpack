package za.co.smbi.dolirest

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import za.co.smbi.dolirest.workspace.RequestPacer

class RequestPacerTest {
    @Test
    fun waitsAfterEachCompletedOrFailedRequest() {
        var clock = 0L
        val delays = mutableListOf<Long>()
        val pacer = RequestPacer(250, {}, { clock }, {
            delays.add(it)
            clock += it * 1_000_000
        })
        assertEquals("ok", pacer.run { "ok" })
        clock += 50_000_000
        try {
            pacer.run { throw IllegalStateException("failure") }
            fail("Expected failure")
        } catch (_: IllegalStateException) {
        }
        pacer.run { Unit }
        assertEquals(listOf(200L, 250L), delays)
    }

    @Test
    fun cancellationBeforeRequestDoesNotRunIt() {
        var active = true
        var ran = false
        val pacer =
            RequestPacer(250, { if (!active) throw CancellationException("cancelled") }, { 0L }, {
                active = false
            })
        pacer.run { Unit }
        try {
            pacer.run { ran = true }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
        }
        assertFalse(ran)
    }
}
