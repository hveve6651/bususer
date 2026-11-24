package com.example.bususer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BusAPITest {
    // TMAP 노선 표기가 진주 버스 번호로 정리되는지 확인한다.
    @Test
    fun tmapRouteLabelsMatchJinjuNumbers() {
        assertEquals("120", BusAPI.normalizeRouteNumber("일반:120"))
        assertEquals("151-1", BusAPI.normalizeRouteNumber("일반:151-1"))
        assertEquals("150", BusAPI.normalizeRouteNumber("150"))
        assertEquals("150", BusAPI.normalizeRouteNumber(" 150번 "))
    }

    // 보조 노선의 식별자와 요청 항목이 구분되는지 확인한다.
    @Test
    fun supportRoutesKeepSeparateIdsAndRequestParameters() {
        val main = BusAPI.routeId("2-1", "0")
        val support = BusAPI.routeId("2-1", "4")
        assertNotEquals(main, support)
        assertEquals(mapOf("routeNo" to "2-1", "suptNo" to "4"), BusAPI.routeParams(support))
    }

    // 이전 형식의 노선 ID를 요청에서 거르는지 확인한다.
    @Test(expected = IllegalArgumentException::class)
    fun oldRouteIdCannotBeSentToJinjuApi() {
        BusAPI.getRouteStops("JJB_OLD_ROUTE")
    }

    // 이전 형식의 정류장 ID를 요청에서 거르는지 확인한다.
    @Test(expected = IllegalArgumentException::class)
    fun oldStopIdCannotBeSentToJinjuApi() {
        BusAPI.getBusArrivals("JJB_OLD_STOP")
    }

    // 보조 번호가 빠진 노선 요청을 거르는지 확인한다.
    @Test(expected = IllegalArgumentException::class)
    fun missingSupportNumberCannotBeSentToJinjuApi() {
        BusAPI.getRouteBusLocations("jinju:150:")
    }

    // 잘못된 좌표로 주변 정류장 조회를 하지 않는지 확인한다.
    @Test
    fun invalidCoordinatesDoNotRequestNearbyStops() {
        assertEquals(emptyList<BusAPI.NearbyBusStop>(), BusAPI.getNearbyStops(Double.NaN, 128.0))
        assertEquals(emptyList<BusAPI.NearbyBusStop>(), BusAPI.getNearbyStops(91.0, 128.0))
    }
}
