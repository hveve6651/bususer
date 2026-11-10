package com.example.bususer

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

// 순환 노선의 같은 정류장도 운행 방향을 확인해 다음 정류장을 계산한다.
object RideTracking {
    fun currentStopIndex(stops: List<BusAPI.RouteStop>, bus: BusAPI.RouteBusLocation,
                         previousOrder: Int = -1): Int {
        var indices = stops.indices.filter { stops[it].id == bus.nodeId }
        if (indices.isEmpty()) return -1
        val directions = stops.groupBy { it.direction }.filterValues {
            it.lastOrNull()?.name?.trim() == bus.directionName.trim()
        }.keys
        if (directions.size == 1) {
            indices = indices.filter { stops[it].direction in directions }
        }
        if (indices.size == 1) return indices.first()
        // 방향을 확정할 수 없으면 임의의 다음 정류장을 안내하지 않는다.
        if (previousOrder > 0) {
            return indices.filter { stops[it].order >= previousOrder }.minByOrNull { stops[it].order } ?: -1
        }
        return -1
    }

    fun nextStop(stops: List<BusAPI.RouteStop>, index: Int): BusAPI.RouteStop? {
        val current = stops.getOrNull(index) ?: return null
        return stops.getOrNull(index + 1)?.takeIf { it.direction == current.direction }
    }

    fun isFresh(updatedAt: String, now: Long = System.currentTimeMillis()): Boolean {
        val time = runCatching {
            val format = SimpleDateFormat("yyyyMMddHHmmss", Locale.KOREA).apply {
                timeZone = TimeZone.getTimeZone("Asia/Seoul")
                isLenient = false
            }
            if (!updatedAt.matches(Regex("\\d{14}"))) return false
            format.parse(updatedAt)?.time
        }.getOrNull() ?: return false
        return now - time in -60_000L..120_000L
    }
}
