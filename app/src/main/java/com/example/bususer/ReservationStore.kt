package com.example.bususer

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.security.MessageDigest

// 예약 탭에서 사용할 승하차 정보를 기기에 보관한다.
object ReservationStore {
    enum class BoardingStatus {
        PENDING, RESERVED, BOARDED, COMPLETED;

        fun next(): BoardingStatus? = when (this) {
            PENDING -> RESERVED
            RESERVED -> BOARDED
            BOARDED -> COMPLETED
            COMPLETED -> null
        }
    }

    data class Reservation(
        val routeId: String,
        val routeNumber: String,
        val boardingStopId: String,
        val boardingStopName: String,
        val alightingStopId: String,
        val alightingStopName: String,
        val id: String = UUID.randomUUID().toString(),
        val createdAt: Long = System.currentTimeMillis(),
        val routeKey: String = "",
        val routeTitle: String = "",
        val routeDetails: String = "",
        val routeSnapshot: String = "",
        // 도착지 검색 예약은 승차 예약 전, 정류장 선택 예약은 승차 예약 완료로 시작한다.
        val boardingStatus: BoardingStatus = if (routeKey.isNotBlank())
            BoardingStatus.PENDING else BoardingStatus.RESERVED,
        val boardingLatitude: Double? = null,
        val boardingLongitude: Double? = null,
        val rideRouteId: String = "",
        val rideVehicleId: String = "",
        val rideVehicleNumber: String = "",
        val completedRideLegs: Int = 0,
        val rideAlightingStopId: String = "",
        val rideAlightingStopName: String = "",
        val rideAlightingStopOrder: Int = -1
    )

    // 기존의 계정 미지정 예약 파일은 그대로 보존하고 새 저장소부터 분리한다.
    internal fun storageName(owner: String?): String {
        if (owner == null) return "local_reservations_guest"
        val digest = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray(Charsets.UTF_8))
        return "local_reservations_" + digest.joinToString("") { "%02x".format(it) }
    }

    internal fun preferences(context: Context) = context.getSharedPreferences(
        storageName(AuthAPI.reservationOwner(context)), Context.MODE_PRIVATE
    )

    fun getAll(context: Context): List<Reservation> {
        val preferences = preferences(context)
        val items = JSONArray(preferences.getString("items", "[]"))
        return (0 until items.length()).map { index ->
            val item = items.getJSONObject(index)
            Reservation(
                routeId = item.getString("routeId"),
                routeNumber = item.getString("routeNumber"),
                boardingStopId = item.getString("boardingStopId"),
                boardingStopName = item.getString("boardingStopName"),
                alightingStopId = item.getString("alightingStopId"),
                alightingStopName = item.getString("alightingStopName"),
                id = item.getString("id"),
                createdAt = item.getLong("createdAt"),
                routeKey = item.optString("routeKey"),
                routeTitle = item.optString("routeTitle"),
                routeDetails = item.optString("routeDetails"),
                routeSnapshot = item.optString("routeSnapshot"),
                boardingStatus = readBoardingStatus(item),
                boardingLatitude = item.optDouble("boardingLatitude", Double.NaN).takeIf { it.isFinite() },
                boardingLongitude = item.optDouble("boardingLongitude", Double.NaN).takeIf { it.isFinite() },
                rideRouteId = item.optString("rideRouteId"),
                rideVehicleId = item.optString("rideVehicleId"),
                rideVehicleNumber = item.optString("rideVehicleNumber"),
                completedRideLegs = item.optInt("completedRideLegs", 0),
                rideAlightingStopId = item.optString("rideAlightingStopId"),
                rideAlightingStopName = item.optString("rideAlightingStopName"),
                rideAlightingStopOrder = item.optInt("rideAlightingStopOrder", -1)
            )
        }.sortedByDescending { it.createdAt }
    }

    private fun readBoardingStatus(item: JSONObject): BoardingStatus {
        val saved = item.optString("boardingStatus")
        val defaultStatus = if (item.optString("routeKey").isNotBlank())
            BoardingStatus.PENDING else BoardingStatus.RESERVED
        return BoardingStatus.entries.firstOrNull { it.name == saved } ?: defaultStatus
    }

    fun boardingPoint(reservation: Reservation): BusRouteAPI.Point? {
        val lat = reservation.boardingLatitude
        val lng = reservation.boardingLongitude
        if (lat != null && lng != null && lat.isFinite() && lng.isFinite() &&
            lat in -90.0..90.0 && lng in -180.0..180.0
        ) return BusRouteAPI.Point(lat, lng)
        // 기존 추천 예약은 저장된 경로의 첫 버스 승차 지점으로 보완한다.
        return runCatching {
            readRouteSnapshot(reservation.routeSnapshot).route.segments.firstOrNull { it.type == "BUS" }?.start
        }.getOrNull()
    }

    @Synchronized
    fun advanceBoarding(context: Context, id: String, expected: BoardingStatus): Boolean {
        val saved = getAll(context)
        val current = saved.firstOrNull { it.id == id } ?: return false
        // 이전 카드의 중복 클릭으로 한 번에 두 단계가 진행되지 않도록 확인한다.
        if (current.boardingStatus != expected) return false
        val next = current.boardingStatus.next() ?: return false
        save(context, saved.map { if (it.id == id) it.copy(boardingStatus = next) else it })
        return true
    }

    data class RideLeg(val routeNumber: String, val from: String, val to: String)

    fun rideLegs(reservation: Reservation): List<RideLeg> {
        if (reservation.routeSnapshot.isNotBlank()) {
            return readRouteSnapshot(reservation.routeSnapshot).route.segments
                .filter { it.type == "BUS" }.map { RideLeg(BusAPI.normalizeRouteNumber(it.busNumber), it.from, it.to) }
        }
        require(!reservation.routeNumber.contains("→")) {
            "환승 구간 정보가 없습니다. 예약 상세에서 경로 정보를 먼저 불러와 주세요."
        }
        return listOf(RideLeg(BusAPI.normalizeRouteNumber(reservation.routeNumber),
            reservation.boardingStopName, reservation.alightingStopName))
    }

    @Synchronized
    fun boardVehicle(context: Context, id: String, routeId: String, vehicleId: String,
                     vehicleNumber: String, legIndex: Int): Boolean {
        val saved = getAll(context)
        val current = saved.firstOrNull { it.id == id } ?: return false
        if (current.completedRideLegs != legIndex ||
            (current.boardingStatus != BoardingStatus.RESERVED &&
             !(current.boardingStatus == BoardingStatus.BOARDED && current.rideVehicleId.isBlank()))) return false
        require(routeId.isNotBlank() && vehicleId.isNotBlank())
        save(context, saved.map { if (it.id == id) it.copy(
            boardingStatus = BoardingStatus.BOARDED, rideRouteId = routeId,
            rideVehicleId = vehicleId, rideVehicleNumber = vehicleNumber
        ) else it })
        return true
    }

    @Synchronized
    fun reserveAlighting(context: Context, id: String, vehicleId: String,
                         stop: BusAPI.RouteStop): Boolean {
        val saved = getAll(context)
        val current = saved.firstOrNull { it.id == id } ?: return false
        if (current.boardingStatus != BoardingStatus.BOARDED || current.rideVehicleId != vehicleId ||
            current.rideAlightingStopId.isNotBlank()) return false
        save(context, saved.map { if (it.id == id) it.copy(
            rideAlightingStopId = stop.id, rideAlightingStopName = stop.name,
            rideAlightingStopOrder = stop.order
        ) else it })
        return true
    }

    @Synchronized
    fun alightVehicle(context: Context, id: String, expectedVehicleId: String,
                      totalLegs: Int, early: Boolean): Boolean {
        val saved = getAll(context)
        val current = saved.firstOrNull { it.id == id } ?: return false
        if (current.boardingStatus != BoardingStatus.BOARDED ||
            current.rideVehicleId != expectedVehicleId || expectedVehicleId.isBlank() ||
            current.rideAlightingStopId.isNotBlank() != early) return false
        val completed = current.completedRideLegs + 1
        save(context, saved.map { if (it.id == id) it.copy(
            boardingStatus = if (!early && completed < totalLegs) BoardingStatus.RESERVED else BoardingStatus.COMPLETED,
            completedRideLegs = completed, rideRouteId = "", rideVehicleId = "", rideVehicleNumber = "",
            rideAlightingStopId = "", rideAlightingStopName = "", rideAlightingStopOrder = -1
        ) else it })
        return true
    }

    // 같은 노선의 같은 승하차 구간은 중복으로 추가하지 않는다.
    @Synchronized
    fun add(context: Context, reservation: Reservation): Boolean {
        val saved = getAll(context)
        val duplicate = saved.firstOrNull {
                if (reservation.routeKey.isNotBlank() || it.routeKey.isNotBlank()) {
                    reservation.routeKey.isNotBlank() && it.routeKey == reservation.routeKey
                } else it.routeId == reservation.routeId &&
                    it.boardingStopId == reservation.boardingStopId &&
                    it.alightingStopId == reservation.alightingStopId
            }
        if (duplicate != null) {
            // 이전 버전에서 지도 없이 저장한 예약도 새 경로 데이터로 보완한다.
            if (duplicate.routeSnapshot.isBlank() && reservation.routeSnapshot.isNotBlank()) {
                save(context, saved.map { if (it.id == duplicate.id)
                    it.copy(routeSnapshot = reservation.routeSnapshot) else it })
            }
            return false
        }
        save(context, listOf(reservation) + saved)
        return true
    }

    @Synchronized
    fun cancel(context: Context, reservationId: String): Boolean {
        val saved = getAll(context)
        // 화면 순서가 바뀌어도 예약 ID에 해당하는 내역만 삭제한다.
        val remaining = saved.filterNot { it.id == reservationId }
        if (remaining.size == saved.size) return false
        save(context, remaining)
        return true
    }

    data class SavedRoute(val start: BusRouteAPI.Place, val end: BusRouteAPI.Place, val route: BusRouteAPI.Route)

    fun routeKey(start: BusRouteAPI.Place, end: BusRouteAPI.Place, route: BusRouteAPI.Route): String {
        val key = JSONArray().put(start.latitude).put(start.longitude).put(end.latitude).put(end.longitude)
        route.segments.forEach { segment ->
            key.put(JSONArray().put(segment.type).put(segment.busNumber)
                .put(segment.from).put(segment.to).put(JSONArray(segment.stops)))
        }
        return key.toString()
    }

    fun createRouteSnapshot(start: BusRouteAPI.Place, end: BusRouteAPI.Place, route: BusRouteAPI.Route): String {
        fun placeJson(place: BusRouteAPI.Place) = JSONObject().put("name", place.name)
            .put("lat", place.latitude).put("lng", place.longitude)
        return JSONObject().put("start", placeJson(start)).put("end", placeJson(end))
            .put("route", BusRouteAPI.routeToJson(route)).toString()
    }

    fun readRouteSnapshot(text: String): SavedRoute {
        val json = JSONObject(text)
        fun readPlace(key: String): BusRouteAPI.Place {
            val place = json.getJSONObject(key)
            val lat = place.getDouble("lat")
            val lng = place.getDouble("lng")
            require(lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0)
            return BusRouteAPI.Place(place.getString("name"), lat, lng)
        }
        return SavedRoute(readPlace("start"), readPlace("end"), BusRouteAPI.parseRoute(json.getJSONObject("route")))
    }

    @Synchronized
    fun updateRouteSnapshot(context: Context, id: String, snapshot: String) {
        val saved = getAll(context)
        save(context, saved.map { if (it.id == id) it.copy(routeSnapshot = snapshot) else it })
    }

    private fun save(context: Context, reservations: List<Reservation>) {
        val items = JSONArray()
        for (item in reservations) {
            items.put(JSONObject()
                .put("id", item.id)
                .put("routeId", item.routeId)
                .put("routeNumber", item.routeNumber)
                .put("boardingStopId", item.boardingStopId)
                .put("boardingStopName", item.boardingStopName)
                .put("alightingStopId", item.alightingStopId)
                .put("alightingStopName", item.alightingStopName)
                .put("routeKey", item.routeKey)
                .put("routeTitle", item.routeTitle)
                .put("routeDetails", item.routeDetails)
                .put("routeSnapshot", item.routeSnapshot)
                .put("boardingStatus", item.boardingStatus.name)
                .put("rideRouteId", item.rideRouteId)
                .put("rideVehicleId", item.rideVehicleId)
                .put("rideVehicleNumber", item.rideVehicleNumber)
                .put("completedRideLegs", item.completedRideLegs)
                .put("rideAlightingStopId", item.rideAlightingStopId)
                .put("rideAlightingStopName", item.rideAlightingStopName)
                .put("rideAlightingStopOrder", item.rideAlightingStopOrder)
                .put("boardingLatitude", item.boardingLatitude ?: JSONObject.NULL)
                .put("boardingLongitude", item.boardingLongitude ?: JSONObject.NULL)
                .put("createdAt", item.createdAt))
        }
        val preferences = preferences(context)
        val pending = JSONObject(preferences.getString("pending", "{}") ?: "{}")
        val before = JSONArray(preferences.getString("items", "[]"))
        val currentIds = (0 until items.length()).map { items.getJSONObject(it).getString("id") }.toSet()
        for (index in 0 until before.length()) {
            val id = before.getJSONObject(index).getString("id")
            if (id !in currentIds) pending.put(id, JSONObject.NULL)
        }
        for (index in 0 until items.length()) {
            val item = items.getJSONObject(index)
            val id = item.getString("id")
            val previous = (0 until before.length()).map { before.getJSONObject(it) }
                .firstOrNull { it.getString("id") == id }
            if (previous == null || previous.toString() != item.toString()) pending.put(id, item)
        }
        preferences.edit {
            putString("items", items.toString())
            putString("pending", pending.toString())
        }
        ReservationSync.sync(context)
    }
}
