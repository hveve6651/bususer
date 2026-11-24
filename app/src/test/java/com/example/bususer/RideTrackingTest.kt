package com.example.bususer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RideTrackingTest {
    private val stops = listOf(
        BusAPI.RouteStop("shared", "중앙", 1, null, null, "1"),
        BusAPI.RouteStop("east", "동쪽", 2, null, null, "1"),
        BusAPI.RouteStop("shared", "중앙", 3, null, null, "2"),
        BusAPI.RouteStop("west", "서쪽", 4, null, null, "2")
    )

    // 이름이 겹치는 정류장을 차량 운행 방향으로 구분하는지 확인한다.
    @Test
    fun repeatedStopUsesVehicleDirection() {
        val bus = BusAPI.RouteBusLocation("1", "shared", -1, "1", false, directionName = "서쪽")
        val index = RideTracking.currentStopIndex(stops, bus)
        assertEquals("west", RideTracking.nextStop(stops, index)?.id)
    }

    // 종점에서 반대 방향 정류장을 안내하지 않는지 확인한다.
    @Test
    fun terminalDoesNotJumpToOtherDirection() {
        assertNull(RideTracking.nextStop(stops, 1))
    }

    // 방향을 알 수 없는 정류장에서 다음 정류장을 확정하지 않는지 확인한다.
    @Test
    fun ambiguousStopWithoutDirectionHasNoNextStop() {
        val bus = BusAPI.RouteBusLocation("1", "shared", -1, "1", false)
        assertNull(RideTracking.nextStop(stops, RideTracking.currentStopIndex(stops, bus)))
    }

    // 오래되거나 잘못된 차량 갱신 시간을 거르는지 확인한다.
    @Test
    fun outdatedOrInvalidVehicleUpdatesAreRejected() {
        assertFalse(RideTracking.isFresh("20200101090000", now = 1_600_000_000_000L))
        assertFalse(RideTracking.isFresh("20261301090000"))
    }

    // 한국 시간 변환과 잘못된 날짜·불완전한 시각의 거부를 확인한다.
    @Test
    fun busTimeUsesKoreanTimezoneAndRejectsMalformedValues() {
        assertEquals(0L, RideTracking.parseBusTime("19700101090000"))
        assertNull(RideTracking.parseBusTime("20260230090000"))
        assertNull(RideTracking.parseBusTime("20261118090000extra"))
        assertNull(RideTracking.parseBusTime("2026111809000"))
        assertNull(RideTracking.parseBusTime(""))
        assertEquals(true, RideTracking.isFresh("19700101090000", now = 120_000L))
        assertFalse(RideTracking.isFresh("19700101090000", now = 120_001L))
    }

    // 바로 다음 정류장과 반대 방향의 정류장은 변경 후보에서 제외한다.
    @Test
    fun changeableStopsSkipNextAndStopAtDirectionBoundary() {
        val route = (0..4).map { index ->
            BusAPI.RouteStop("$index", "정류장 $index", index, null, null, if (index < 4) "1" else "2")
        }
        assertEquals(listOf("2", "3"), RideTracking.changeableStops(route, 0).map { it.id })
        assertEquals(emptyList<BusAPI.RouteStop>(), RideTracking.changeableStops(route, 2))
        assertEquals(emptyList<BusAPI.RouteStop>(), RideTracking.changeableStops(route, -1))
    }
    // 상행과 하행에 같은 정류장이 있어도 현재 방향의 예약 구간만 선택한다.
    @Test
    fun rideSectionUsesOnlyBoardingToAlightingInCurrentDirection() {
        val route = listOf(
            BusAPI.RouteStop("a", "출발", 1, 35.0, 128.0, "1"),
            BusAPI.RouteStop("b", "중간", 2, 35.001, 128.0, "1"),
            BusAPI.RouteStop("c", "도착", 3, 35.002, 128.0, "1"),
            BusAPI.RouteStop("d", "종점", 4, 35.003, 128.0, "1"),
            BusAPI.RouteStop("a", "출발", 5, 35.0, 128.0, "2"),
            BusAPI.RouteStop("c", "도착", 6, 35.002, 128.0, "2")
        )
        assertEquals(listOf(1, 2, 3),
            RideTracking.rideSection(route, "1", "a", "", "c", "").map { it.order })
        assertEquals(emptyList<BusAPI.RouteStop>(),
            RideTracking.rideSection(route, null, "a", "", "c", ""))
        assertEquals(listOf(1, 2, 3, 4),
            RideTracking.rideSection(route, "1", "a", "", "d", "", 4).map { it.order })
        assertEquals(listOf(2, 3),
            RideTracking.rideSection(route, "1", "", "중간", "", "도착").map { it.order })
        assertEquals(emptyList<BusAPI.RouteStop>(),
            RideTracking.rideSection(route, "1", "c", "", "a", ""))
    }

    // 노선 앞뒤의 도로 좌표는 제외하고 변경한 목적지까지 잘라낸다.
    @Test
    fun sectionPathExcludesPointsOutsideReservedStops() {
        val path = (0..6).map { RouteAPI.Point(35.0 + it * 0.001, 128.0) }
        val route = path.mapIndexed { index, point ->
            BusAPI.RouteStop("$index", "$index", index, point.latitude, point.longitude, "1")
        }
        assertEquals(path.subList(1, 5),
            RideTracking.sectionPath(path, route, route.subList(1, 5)))
        assertEquals(path.subList(1, 4),
            RideTracking.sectionPath(path, route, route.subList(1, 4)))
        assertEquals(path.subList(1, 6),
            RideTracking.sectionPath(path, route, route.subList(1, 6)))
        val missing = route.map { if (it.order == 1) it.copy(latitude = null) else it }
        assertEquals(emptyList<RouteAPI.Point>(),
            RideTracking.sectionPath(path, missing, missing.subList(1, 5)))
    }

    // 순환 노선의 도착 좌표가 기점과 같아도 한 바퀴 진행한 위치까지 표시한다.
    @Test
    fun sectionPathKeepsLoopOrder() {
        val path = listOf(
            RouteAPI.Point(35.0, 128.0), RouteAPI.Point(35.001, 128.0),
            RouteAPI.Point(35.001, 128.001), RouteAPI.Point(35.0, 128.001),
            RouteAPI.Point(35.0, 128.0)
        )
        val route = path.mapIndexed { index, point ->
            BusAPI.RouteStop("$index", "$index", index, point.latitude, point.longitude, "1")
        }
        assertEquals(path.subList(1, 5),
            RideTracking.sectionPath(path, route, route.subList(1, 5)))
        val far = route.map { it.copy(latitude = 37.0) }
        assertEquals(emptyList<RouteAPI.Point>(), RideTracking.sectionPath(path, far, far))
    }
    // 화면과 서비스가 같은 방향의 목적지를 선택하고 변경된 하차 순번을 우선한다.
    @Test
    fun alightingTargetUsesDirectionAndChangedStopOrder() {
        val ride = ReservationStore.Reservation(
            routeId = "route", routeNumber = "140", boardingStopId = "shared",
            boardingStopName = "중앙", alightingStopId = "east", alightingStopName = "동쪽",
            boardingStatus = ReservationStore.BoardingStatus.BOARDED, rideVehicleId = "bus"
        )
        assertEquals("east", RideTracking.alightingTarget(ride, stops, 0)?.id)
        assertNull(RideTracking.alightingTarget(ride, stops, 2))
        val changed = ride.withEarlyAlighting("bus", stops[0])!!
        assertEquals(1, RideTracking.alightingTarget(changed, stops, 0)?.order)
        assertEquals("east", RideTracking.alightingTarget(changed, stops, 0, plannedOnly = true)?.id)
    }

    // 차량·환승·목적지가 바뀌면 이전 하차 알림을 재사용하지 않는다.
    @Test
    fun pendingQuestionKeyChangesWithRideAndDestination() {
        val ride = ReservationStore.Reservation(
            routeId = "route", routeNumber = "140", boardingStopId = "start",
            boardingStopName = "출발", alightingStopId = "end", alightingStopName = "도착",
            boardingStatus = ReservationStore.BoardingStatus.BOARDED, rideVehicleId = "bus"
        )
        val key = AlightingService.rideKey(ride)
        assertFalse(key == AlightingService.rideKey(ride.copy(rideVehicleId = "another")))
        assertFalse(key == AlightingService.rideKey(ride.copy(completedRideLegs = 1)))
        assertFalse(key == AlightingService.rideKey(ride.copy(rideAlightingStopId = "changed", rideAlightingStopOrder = 3)))
    }
}
