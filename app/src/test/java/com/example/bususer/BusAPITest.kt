package com.example.bususer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BusAPITest {
    @Test
    fun tmapRouteLabelsMatchJinjuNumbers() {
        assertEquals("120", BusAPI.normalizeRouteNumber("일반:120"))
        assertEquals("151-1", BusAPI.normalizeRouteNumber("일반:151-1"))
        assertEquals("150", BusAPI.normalizeRouteNumber("150"))
        assertEquals("150", BusAPI.normalizeRouteNumber(" 150번 "))
    }

    @Test
    fun supportRoutesKeepSeparateIdsAndRequestParameters() {
        val main = BusAPI.routeId("2-1", "0")
        val support = BusAPI.routeId("2-1", "4")
        assertNotEquals(main, support)
        assertEquals(mapOf("routeNo" to "2-1", "suptNo" to "4"), BusAPI.routeParams(support))
    }

    @Test(expected = IllegalArgumentException::class)
    fun oldRouteIdCannotBeSentToJinjuApi() {
        BusAPI.getRouteStops("JJB_OLD_ROUTE")
    }

    @Test(expected = IllegalArgumentException::class)
    fun oldStopIdCannotBeSentToJinjuApi() {
        BusAPI.getBusArrivals("JJB_OLD_STOP")
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingSupportNumberCannotBeSentToJinjuApi() {
        BusAPI.getRouteBusLocations("jinju:150:")
    }

    @Test
    fun invalidCoordinatesDoNotRequestNearbyStops() {
        assertEquals(emptyList<BusAPI.NearbyBusStop>(), BusAPI.getNearbyStops(Double.NaN, 128.0))
        assertEquals(emptyList<BusAPI.NearbyBusStop>(), BusAPI.getNearbyStops(91.0, 128.0))
    }
}
