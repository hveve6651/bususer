package com.example.bususer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ReservationAccountTest {
    @Test
    fun switchingAccountsAndServersUsesDifferentStorage() {
        val accountA = ReservationStore.storageName("http://10.0.2.2:3000|1")
        val accountB = ReservationStore.storageName("http://10.0.2.2:3000|2")
        val otherServer = ReservationStore.storageName("https://example.com|1")
        assertNotEquals(accountA, accountB)
        assertNotEquals(accountA, otherServer)
        assertNotEquals(accountA, ReservationStore.storageName(null))
        assertEquals(accountA, ReservationStore.storageName("http://10.0.2.2:3000|1"))
    }

    @Test
    fun unidentifiedLegacyBookingsAreNotAssignedToGuest() {
        assertNotEquals("local_reservations", ReservationStore.storageName(null))
    }
}
