package com.example.bususer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ReservationAccountTest {
    // 계정과 서버에 따라 예약 저장소가 구분되는지 확인한다.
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

    // 소유자가 불명확한 이전 예약을 비회원에게 배정하지 않는지 확인한다.
    @Test
    fun unidentifiedLegacyBookingsAreNotAssignedToGuest() {
        assertNotEquals("local_reservations", ReservationStore.storageName(null))
    }
}
