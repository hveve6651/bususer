package com.example.bususer

import com.example.bususer.ReservationStore.BoardingStatus
import com.example.bususer.ReservationStore.Reservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReservationBoardingStateTest {
    private fun reservation(routeKey: String = "") = Reservation(
        routeId = "route1", routeNumber = "140",
        boardingStopId = "start", boardingStopName = "승차 정류장",
        alightingStopId = "end", alightingStopName = "하차 정류장",
        routeKey = routeKey
    )

    @Test
    fun stopSelectionStartsReadyForBoardingConfirmation() {
        val saved = reservation()
        assertEquals(BoardingStatus.RESERVED, saved.boardingStatus)
        assertEquals(BoardingStatus.BOARDED, saved.boardingStatus.next())
        assertEquals(BoardingStatus.COMPLETED, saved.boardingStatus.next()?.next())
    }

    @Test
    fun destinationRouteRequiresBoardingReservationFirst() {
        val saved = reservation("recommended-route")
        assertEquals(BoardingStatus.PENDING, saved.boardingStatus)
        assertEquals(BoardingStatus.RESERVED, saved.boardingStatus.next())
        assertEquals(BoardingStatus.BOARDED, saved.boardingStatus.next()?.next())
        assertEquals(BoardingStatus.COMPLETED, saved.boardingStatus.next()?.next()?.next())
    }

    @Test
    fun completedTripDoesNotAdvanceAgain() {
        assertNull(BoardingStatus.COMPLETED.next())
    }

    @Test
    fun updatingMapSnapshotKeepsBoardingState() {
        val saved = reservation("recommended-route").copy(boardingStatus = BoardingStatus.BOARDED)
        assertEquals(BoardingStatus.BOARDED, saved.copy(routeSnapshot = "updated-map").boardingStatus)
    }
}
