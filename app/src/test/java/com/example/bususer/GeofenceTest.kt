package com.example.bususer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeofenceTest {
    // 승차 지점과 정확히 100미터인 위치를 허용하는지 확인한다.
    @Test
    fun allowsCenterAndExactly100Meters() {
        assertTrue(Geofence.isWithinArea(0f, enabled = true))
        assertTrue(Geofence.isWithinArea(100f, enabled = true))
    }

    // 범위 밖이거나 위치를 알 수 없을 때 거절하는지 확인한다.
    @Test
    fun rejectsOutsideAndUnavailableLocation() {
        assertFalse(Geofence.isWithinArea(100.01f, enabled = true))
        assertFalse(Geofence.isWithinArea(null, enabled = true))
        assertFalse(Geofence.isWithinArea(Float.NaN, enabled = true))
        assertFalse(Geofence.isWithinArea(Float.POSITIVE_INFINITY, enabled = true))
        assertFalse(Geofence.isWithinArea(-1f, enabled = true))
    }

    // 거리 검사 기능을 끄면 위치 없이 예약할 수 있는지 확인한다.
    @Test
    fun disabledCheckAllowsReservationWithoutLocation() {
        assertTrue(Geofence.isWithinArea(null, enabled = false))
        assertTrue(Geofence.isWithinArea(1000f, enabled = false))
    }
}
