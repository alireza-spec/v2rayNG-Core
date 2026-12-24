package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DataChangeBusTest {

    @Test
    fun notifyAdvancesRevisionWithReason() {
        val before = DataChangeBus.changes.value
        DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
        val afterServers = DataChangeBus.changes.value
        assertEquals(before.revision + 1, afterServers.revision)
        assertEquals(DataChangeBus.Reason.SERVERS, afterServers.reason)

        DataChangeBus.notify(DataChangeBus.Reason.SELECTION)
        val afterSelection = DataChangeBus.changes.value
        assertEquals(afterServers.revision + 1, afterSelection.revision)
        assertEquals(DataChangeBus.Reason.SELECTION, afterSelection.reason)
    }
}
