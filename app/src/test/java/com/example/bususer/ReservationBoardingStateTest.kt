package com.example.bususer

import com.example.bususer.ReservationStore.BoardingStatus
import com.example.bususer.ReservationStore.Reservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReservationBoardingStateTest {
    // 테스트에 사용할 예약 정보를 만든다.
    private fun reservation(routeKey: String = "") = Reservation(
        routeId = "route1", routeNumber = "140",
        boardingStopId = "start", boardingStopName = "승차 정류장",
        alightingStopId = "end", alightingStopName = "하차 정류장",
        routeKey = routeKey
    )

    // 정류장 선택 예약의 초기 승차 상태를 확인한다.
    @Test
    fun stopSelectionStartsReadyForBoardingConfirmation() {
        val saved = reservation()
        assertEquals(BoardingStatus.RESERVED, saved.boardingStatus)
        assertEquals(BoardingStatus.BOARDED, saved.boardingStatus.next())
        assertEquals(BoardingStatus.COMPLETED, saved.boardingStatus.next()?.next())
    }

    // 목적지 경로 예약에서 승차 예약을 먼저 요구하는지 확인한다.
    @Test
    fun destinationRouteRequiresBoardingReservationFirst() {
        val saved = reservation("recommended-route")
        assertEquals(BoardingStatus.PENDING, saved.boardingStatus)
        assertEquals(BoardingStatus.RESERVED, saved.boardingStatus.next())
        assertEquals(BoardingStatus.BOARDED, saved.boardingStatus.next()?.next())
        assertEquals(BoardingStatus.COMPLETED, saved.boardingStatus.next()?.next()?.next())
    }

    // 완료된 예약의 상태가 다시 진행되지 않는지 확인한다.
    @Test
    fun completedTripDoesNotAdvanceAgain() {
        assertNull(BoardingStatus.COMPLETED.next())
    }

    // 지도 정보 갱신 시 승차 상태가 유지되는지 확인한다.
    @Test
    fun updatingMapSnapshotKeepsBoardingState() {
        val saved = reservation("recommended-route").copy(boardingStatus = BoardingStatus.BOARDED)
        assertEquals(BoardingStatus.BOARDED, saved.copy(routeSnapshot = "updated-map").boardingStatus)
    }

    // 중도 하차 예약은 탑승 상태와 환승 진행을 유지하고 목적 정류장을 변경한다.
    @Test
    fun earlyAlightingUpdatesDestinationAndPreservesBoarding() {
        val original = reservation("recommended-route").copy(
            boardingStatus = BoardingStatus.BOARDED, rideVehicleId = "vehicle-1",
            completedRideLegs = 1
        )
        val stop = BusAPI.RouteStop("early-stop", "중도 하차", 5, 35.1, 128.1, "1")
        val updated = original.withEarlyAlighting("vehicle-1", stop)!!
        assertEquals(BoardingStatus.BOARDED, updated.boardingStatus)
        assertEquals(1, updated.completedRideLegs)
        assertEquals("vehicle-1", updated.rideVehicleId)
        assertEquals("early-stop", updated.alightingStopId)
        assertEquals("중도 하차", updated.alightingStopName)
        assertEquals("early-stop", updated.rideAlightingStopId)
        assertEquals(35.1, updated.rideAlightingLatitude!!, 0.0)
        assertEquals(128.1, updated.rideAlightingLongitude!!, 0.0)
        assertEquals(updated, updated.withEarlyAlighting("vehicle-1", stop))
    }

    // 다른 차량이나 완료된 탑승에서는 중도 하차 예약을 변경하지 못한다.
    @Test
    fun earlyAlightingRejectsWrongVehicleAndCompletedRide() {
        val boarded = reservation().copy(boardingStatus = BoardingStatus.BOARDED, rideVehicleId = "vehicle-1")
        val stop = BusAPI.RouteStop("early-stop", "중도 하차", 5, null, null, "1")
        assertNull(boarded.withEarlyAlighting("vehicle-2", stop))
        assertNull(boarded.copy(boardingStatus = BoardingStatus.COMPLETED).withEarlyAlighting("vehicle-1", stop))
    }
    // 여러 번 변경해도 최초 목적지를 복원하고 환승 진행 상태를 유지한다.
    @Test
    fun restoringPlannedStopPreservesOriginalDestinationAndTransfer() {
        val boarded = reservation().copy(
            boardingStatus = BoardingStatus.BOARDED, rideVehicleId = "vehicle-1",
            completedRideLegs = 1
        )
        val first = BusAPI.RouteStop("first", "첫 변경", 5, null, null, "1")
        val second = BusAPI.RouteStop("second", "두 번째 변경", 6, null, null, "1")
        val planned = BusAPI.RouteStop("transfer", "기존 환승 정류장", 8, null, null, "1")
        val changed = boarded.withEarlyAlighting("vehicle-1", first)!!
            .withEarlyAlighting("vehicle-1", second)!!
        val restored = changed.withEarlyAlighting("vehicle-1", planned, restorePlanned = true)!!
        assertEquals("end", restored.alightingStopId)
        assertEquals("하차 정류장", restored.alightingStopName)
        assertEquals("", restored.rideAlightingStopId)
        assertNull(restored.rideAlightingLatitude)
        assertEquals(BoardingStatus.BOARDED, restored.boardingStatus)
        assertEquals(1, restored.completedRideLegs)
        assertNull(changed.withEarlyAlighting("wrong-vehicle", planned, restorePlanned = true))
    }

    // 추천 경로의 비어 있는 정류장 ID도 변경 후 원래대로 복원한다.
    @Test
    fun restoringRecommendedDestinationKeepsEmptyOriginalId() {
        val boarded = reservation("recommended").copy(
            alightingStopId = "", boardingStatus = BoardingStatus.BOARDED, rideVehicleId = "vehicle-1"
        )
        val stop = BusAPI.RouteStop("changed", "변경 정류장", 5, null, null, "1")
        val changed = boarded.withEarlyAlighting("vehicle-1", stop)!!
        val restored = changed.withEarlyAlighting("vehicle-1", stop, restorePlanned = true)!!
        assertEquals("", restored.alightingStopId)
        assertEquals("하차 정류장", restored.alightingStopName)
        assertEquals("", restored.rideAlightingStopId)
    }
}
