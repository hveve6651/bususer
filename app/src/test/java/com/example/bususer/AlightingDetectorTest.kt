package com.example.bususer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlightingDetectorTest {
    // 함께 접근한 뒤 새 위치에서 10초 이상 떨어져 있어야 하차 후보가 된다.
    @Test
    fun arrivalThenSustainedSeparationDetectsAlighting() {
        val detector = AlightingDetector()
        assertFalse(detector.update(20f, 30f, 10f, 0L, 100L))
        assertFalse(detector.update(30f, 200f, 180f, 5_000L, 200L))
        assertFalse(detector.update(35f, 240f, 210f, 10_000L, 300L))
        assertTrue(detector.update(40f, 300f, 270f, 15_000L, 400L))
    }

    // 버스가 도착한 기록이 없거나 사용자도 버스와 이동하면 하차로 판단하지 않는다.
    @Test
    fun arrivalIsRequiredAndRidingTogetherDoesNotTrigger() {
        val detector = AlightingDetector()
        assertFalse(detector.update(30f, 300f, 280f, 0L, 100L))
        assertFalse(detector.update(30f, 40f, 10f, 5_000L, 200L))
        assertFalse(detector.update(200f, 210f, 10f, 10_000L, 300L))
        assertFalse(detector.update(30f, 300f, 280f, 20_000L, 400L))
    }

    // 같은 버스 데이터의 반복과 오래 끊긴 위치 정보로는 확인창을 띄우지 않는다.
    @Test
    fun duplicateAndInterruptedSamplesDoNotConfirm() {
        val detector = AlightingDetector()
        detector.update(20f, 30f, 10f, 0L, 100L)
        detector.update(20f, 200f, 180f, 5_000L, 200L)
        assertFalse(detector.update(20f, 200f, 180f, 15_000L, 200L))
        assertFalse(detector.update(20f, 300f, 280f, 40_000L, 300L))
    }

    // 목적지 변경과 위치 오류가 발생하면 앞서 감지한 접근 기록을 버린다.
    @Test
    fun resetAndInvalidDistancesDiscardArrival() {
        val detector = AlightingDetector()
        detector.update(20f, 30f, 10f, 0L, 100L)
        detector.reset()
        assertFalse(detector.update(20f, 300f, 280f, 5_000L, 200L))
        detector.update(20f, 30f, 10f, 10_000L, 300L)
        assertFalse(detector.update(Float.NaN, 200f, 180f, 15_000L, 400L))
        assertFalse(detector.update(20f, 300f, 280f, 25_000L, 500L))
    }
}
