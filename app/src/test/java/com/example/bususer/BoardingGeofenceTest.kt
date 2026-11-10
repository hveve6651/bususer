package com.example.bususer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardingGeofenceTest {
    @Test
    fun allowsCenterAndExactly100Meters() {
        assertTrue(BoardingGeofence.isWithinArea(0f, enabled = true))
        assertTrue(BoardingGeofence.isWithinArea(100f, enabled = true))
    }

    @Test
    fun rejectsOutsideAndUnavailableLocation() {
        assertFalse(BoardingGeofence.isWithinArea(100.01f, enabled = true))
        assertFalse(BoardingGeofence.isWithinArea(null, enabled = true))
        assertFalse(BoardingGeofence.isWithinArea(Float.NaN, enabled = true))
        assertFalse(BoardingGeofence.isWithinArea(Float.POSITIVE_INFINITY, enabled = true))
        assertFalse(BoardingGeofence.isWithinArea(-1f, enabled = true))
    }

    @Test
    fun disabledCheckAllowsReservationWithoutLocation() {
        assertTrue(BoardingGeofence.isWithinArea(null, enabled = false))
        assertTrue(BoardingGeofence.isWithinArea(1000f, enabled = false))
    }
}
