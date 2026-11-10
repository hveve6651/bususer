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

    @Test
    fun repeatedStopUsesVehicleDirection() {
        val bus = BusAPI.RouteBusLocation("1", "shared", -1, "1", false, directionName = "서쪽")
        val index = RideTracking.currentStopIndex(stops, bus)
        assertEquals("west", RideTracking.nextStop(stops, index)?.id)
    }

    @Test
    fun terminalDoesNotJumpToOtherDirection() {
        assertNull(RideTracking.nextStop(stops, 1))
    }

    @Test
    fun ambiguousStopWithoutDirectionHasNoNextStop() {
        val bus = BusAPI.RouteBusLocation("1", "shared", -1, "1", false)
        assertNull(RideTracking.nextStop(stops, RideTracking.currentStopIndex(stops, bus)))
    }

    @Test
    fun outdatedOrInvalidVehicleUpdatesAreRejected() {
        assertFalse(RideTracking.isFresh("20200101090000", now = 1_600_000_000_000L))
        assertFalse(RideTracking.isFresh("20261301090000"))
    }
}
