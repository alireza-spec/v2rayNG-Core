package com.v2ray.ang.ui.main

import com.v2ray.ang.ui.mobile.main.MainTestRequests
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MainTestRequestsTest {
    @Test
    fun onlyTheLatestCurrentRequestCanFinishOnce() {
        val requests = MainTestRequests()
        assertFalse(requests.isTesting)
        assertFalse(requests.completeCurrent(""))
        val first = requests.beginCurrent()
        val second = requests.beginCurrent()
        assertNotEquals(first, second)
        assertFalse(requests.completeCurrent(first))
        assertTrue(requests.isTesting)
        assertTrue(requests.completeCurrent(second))
        assertFalse(requests.completeCurrent(second))
        assertFalse(requests.isTesting)
    }

    @Test
    fun stopAndRestartInvalidateThePreviousConnectionRequest() {
        val requests = MainTestRequests()
        val stopped = requests.beginCurrent()
        requests.invalidateCurrent()
        assertFalse(requests.completeCurrent(stopped))
        val restarted = requests.beginCurrent()
        assertFalse(requests.completeCurrent(stopped))
        assertTrue(requests.completeCurrent(restarted))
    }

    @Test
    fun bulkCancellationAndReplacementRejectLateCompletionEvenInTheSameGroup() {
        val requests = MainTestRequests()
        val cancelled = requests.beginBulk("group")
        requests.cancelBulk()
        assertNull(requests.completeBulk(cancelled.id))
        val replaced = requests.beginBulk("group")
        val current = requests.beginBulk("group")
        assertNull(requests.completeBulk(replaced.id))
        assertEquals(current, requests.bulk)
        assertEquals(current, requests.completeBulk(current.id))
        assertNull(requests.completeBulk(current.id))
        assertFalse(requests.isTesting)
    }

    @Test
    fun parallelBatchesForDifferentGroupsNeverCancelEachOther() {
        // User tests subscription A, then subscription B while A is
        // still running: both batches stay live, finishing one
        // leaves the other untouched.
        val requests = MainTestRequests()
        val a = requests.beginBulk("sub-a", total = 10, guids = listOf("a1"))
        val b = requests.beginBulk("sub-b", total = 20, guids = listOf("b1"))
        val c = requests.beginBulk("sub-c", total = 30)
        assertEquals(3, requests.bulkCount)
        assertEquals(a, requests.bulkByGroup("sub-a"))
        assertEquals(b, requests.bulkById(b.id))
        assertEquals(b, requests.completeBulk(b.id))
        assertEquals(2, requests.bulkCount)
        assertTrue(requests.isTesting)
        assertEquals(a, requests.bulkByGroup("sub-a"))
        assertEquals(c, requests.completeBulk(c.id))
        assertEquals(a, requests.completeBulk(a.id))
        assertFalse(requests.isTesting)
    }

    @Test
    fun retestingSameGroupSupersedesOnlyThatGroup() {
        val requests = MainTestRequests()
        val other = requests.beginBulk("sub-b")
        val first = requests.beginBulk("sub-a")
        val second = requests.beginBulk("sub-a")
        assertNull(requests.completeBulk(first.id))
        assertEquals(other, requests.bulkByGroup("sub-b"))
        assertEquals(second, requests.bulkByGroup("sub-a"))
        assertEquals(2, requests.bulkCount)
    }

    @Test
    fun currentResultDoesNotFinishAnIndependentBulkTest() {
        val requests = MainTestRequests()
        val bulk = requests.beginBulk("") // All servers is a valid group ID.
        val current = requests.beginCurrent()
        assertTrue(requests.completeCurrent(current))
        assertTrue(requests.isTesting)
        assertEquals(bulk, requests.completeBulk(bulk.id))
        assertFalse(requests.isTesting)
    }
}
