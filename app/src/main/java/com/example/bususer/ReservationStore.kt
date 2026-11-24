package com.example.bususer

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.security.MessageDigest
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// 예약 탭에서 사용할 승하차 정보를 기기에 보관한다.
object ReservationStore {
    enum class BoardingStatus {
        PENDING, RESERVED, BOARDED, COMPLETED;

        // 현재 승차 상태의 다음 단계를 반환한다.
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
        val pendingPaymentLeg: Int = 0,
        val rideAlightingStopId: String = "",
        val rideAlightingStopName: String = "",
        val rideAlightingStopOrder: Int = -1,
        val rideAlightingLatitude: Double? = null,
        val rideAlightingLongitude: Double? = null,
        val originalAlightingStopId: String = "",
        val originalAlightingStopName: String = ""
    ) {
        // 현재 탑승 차량을 확인하고 중도 하차 정류장을 예약 목적지로 반영한다.
        fun withEarlyAlighting(vehicleId: String, stop: BusAPI.RouteStop, restorePlanned: Boolean = false): Reservation? {
            if (boardingStatus != BoardingStatus.BOARDED || vehicleId.isBlank() ||
                rideVehicleId != vehicleId ||
                stop.id.isBlank() || stop.name.isBlank()) return null
            if (restorePlanned) {
                // 최초 목적지를 복원하면 기존 환승 경로를 계속 이용한다.
                if (rideAlightingStopId.isNotBlank() && originalAlightingStopName.isBlank()) return null
                return copy(
                    alightingStopId = if (originalAlightingStopName.isNotBlank()) originalAlightingStopId else alightingStopId,
                    alightingStopName = originalAlightingStopName.ifBlank { alightingStopName },
                    rideAlightingStopId = "", rideAlightingStopName = "", rideAlightingStopOrder = -1,
                    rideAlightingLatitude = null, rideAlightingLongitude = null
                )
            }
            return copy(
                originalAlightingStopId = if (rideAlightingStopId.isBlank() && originalAlightingStopName.isBlank()) alightingStopId else originalAlightingStopId,
                originalAlightingStopName = originalAlightingStopName.ifBlank {
                    if (rideAlightingStopId.isBlank()) alightingStopName else ""
                },
                alightingStopId = stop.id, alightingStopName = stop.name,
                rideAlightingStopId = stop.id, rideAlightingStopName = stop.name,
                rideAlightingStopOrder = stop.order,
                rideAlightingLatitude = stop.latitude, rideAlightingLongitude = stop.longitude
            )
        }
    }

    // 기존의 계정 미지정 예약 파일은 그대로 보존하고 새 저장소부터 분리한다.
    internal fun storageName(owner: String?): String {
        if (owner == null) return "local_reservations_guest"
        val digest = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray(Charsets.UTF_8))
        return "local_reservations_" + digest.joinToString("") { "%02x".format(it) }
    }

    // 현재 계정의 예약 저장소를 연다.
    internal fun preferences(context: Context) = context.getSharedPreferences(
        storageName(AuthAPI.reservationOwner(context)), Context.MODE_PRIVATE
    )

    // 저장된 예약 목록을 읽는다.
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
                pendingPaymentLeg = item.optInt("pendingPaymentLeg", 0),
                originalAlightingStopId = item.optString("originalAlightingStopId"),
                originalAlightingStopName = item.optString("originalAlightingStopName").ifBlank {
                    // 이전 버전 예약은 남아 있는 원래 경로에서 최종 하차 정류장을 복원한다.
                    if (item.optString("rideAlightingStopId").isBlank()) "" else runCatching {
                        readRouteSnapshot(item.optString("routeSnapshot")).route.segments
                            .lastOrNull { it.type == "BUS" }?.to.orEmpty()
                    }.getOrDefault("")
                },
                rideAlightingStopId = item.optString("rideAlightingStopId"),
                rideAlightingStopName = item.optString("rideAlightingStopName"),
                rideAlightingStopOrder = item.optInt("rideAlightingStopOrder", -1),
                rideAlightingLatitude = item.optDouble("rideAlightingLatitude", Double.NaN).takeIf { it.isFinite() },
                rideAlightingLongitude = item.optDouble("rideAlightingLongitude", Double.NaN).takeIf { it.isFinite() }
            )
        }.sortedByDescending { it.createdAt }
    }

    // 예약 데이터에서 승차 상태를 읽는다.
    private fun readBoardingStatus(item: JSONObject): BoardingStatus {
        val saved = item.optString("boardingStatus")
        val defaultStatus = if (item.optString("routeKey").isNotBlank())
            BoardingStatus.PENDING else BoardingStatus.RESERVED
        return BoardingStatus.entries.firstOrNull { it.name == saved } ?: defaultStatus
    }

    // 예약의 승차 위치 좌표를 찾는다.
    fun boardingPoint(reservation: Reservation): RouteAPI.Point? {
        val lat = reservation.boardingLatitude
        val lng = reservation.boardingLongitude
        if (lat != null && lng != null && lat.isFinite() && lng.isFinite() &&
            lat in -90.0..90.0 && lng in -180.0..180.0
        ) return RouteAPI.Point(lat, lng)
        // 기존 추천 예약은 저장된 경로의 첫 버스 승차 지점으로 보완한다.
        return runCatching {
            readRouteSnapshot(reservation.routeSnapshot).route.segments.firstOrNull { it.type == "BUS" }?.start
        }.getOrNull()
    }

    // 현재 상태를 확인하고 예약을 다음 승차 단계로 변경한다.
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

    // 예약 경로에서 실제 버스를 타는 구간들을 읽는다.
    fun rideLegs(reservation: Reservation): List<RideLeg> {
        if (reservation.routeSnapshot.isNotBlank()) {
            return readRouteSnapshot(reservation.routeSnapshot).route.segments
                .filter { it.type == "BUS" }.map { RideLeg(BusAPI.normalizeRouteNumber(it.busNumber), it.from, it.to) }
        }
        require(!reservation.routeNumber.contains("→")) {
            "환승 구간 정보가 없습니다. 예약 상세에서 경로 정보를 먼저 불러와 주세요."
        }
        return listOf(RideLeg(BusAPI.normalizeRouteNumber(reservation.routeNumber),
            reservation.boardingStopName, reservation.originalAlightingStopName.ifBlank { reservation.alightingStopName }))
    }

    // 선택한 차량에 탑승한 상태를 저장한다.
    @Synchronized
    fun boardVehicle(context: Context, id: String, routeId: String, vehicleId: String,
                     vehicleNumber: String, legIndex: Int): Boolean {
        val saved = getAll(context)
        if (saved.any { it.id != id && it.boardingStatus == BoardingStatus.BOARDED }) return false
        val current = saved.firstOrNull { it.id == id } ?: return false
        if (current.pendingPaymentLeg > 0 || current.completedRideLegs != legIndex ||
            (current.boardingStatus != BoardingStatus.RESERVED &&
             !(current.boardingStatus == BoardingStatus.BOARDED && current.rideVehicleId.isBlank()))) return false
        require(routeId.isNotBlank() && vehicleId.isNotBlank())
        save(context, saved.map { if (it.id == id) it.copy(
            boardingStatus = BoardingStatus.BOARDED, rideRouteId = routeId,
            rideVehicleId = vehicleId, rideVehicleNumber = vehicleNumber
        ) else it })
        return true
    }

    // 현재 계정의 예약 중 탑승 화면으로 복원할 수 있는 예약을 찾는다.
    fun activeRide(context: Context): Reservation? {
        return getAll(context).firstOrNull {
            it.boardingStatus == BoardingStatus.BOARDED &&
                it.rideVehicleId.isNotBlank() && it.rideRouteId.isNotBlank() &&
                rideLegs(it).getOrNull(it.completedRideLegs) != null
        }
    }

    // 현재 차량의 하차 예약 정보를 저장한다.
    @Synchronized
    fun reserveAlighting(context: Context, id: String, vehicleId: String,
                         stop: BusAPI.RouteStop, restorePlanned: Boolean = false, onSynced: ((String?) -> Unit)? = null): Boolean {
        val saved = getAll(context)
        val current = saved.firstOrNull { it.id == id } ?: return false
        val updated = current.withEarlyAlighting(vehicleId, stop, restorePlanned) ?: return false
        save(context, saved.map { if (it.id == id) updated else it }, onSynced)
        return true
    }

    // 하차 결과를 반영하고 다음 구간 또는 완료 상태로 변경한다.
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
            completedRideLegs = completed, pendingPaymentLeg = completed, rideRouteId = "", rideVehicleId = "", rideVehicleNumber = "",
            // 중도 하차 기록은 하차 완료 후에도 서버에 반영할 수 있도록 보존한다.
            rideAlightingStopId = if (early) current.rideAlightingStopId else "",
            rideAlightingStopName = if (early) current.rideAlightingStopName else "",
            rideAlightingStopOrder = if (early) current.rideAlightingStopOrder else -1,
            rideAlightingLatitude = if (early) current.rideAlightingLatitude else null,
            rideAlightingLongitude = if (early) current.rideAlightingLongitude else null
        ) else it })
        return true
    }

    // 서버 승인 확인 후 해당 하차 구간의 결제 대기를 해제한다.
    @Synchronized
    fun markPaymentComplete(context: Context, id: String, leg: Int): Boolean {
        val saved = getAll(context)
        val current = saved.firstOrNull { it.id == id } ?: return false
        if (current.pendingPaymentLeg == 0 && current.completedRideLegs == leg) return true
        if (current.pendingPaymentLeg != leg) return false
        save(context, saved.map { if (it.id == id) it.copy(pendingPaymentLeg = 0) else it })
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

    // 선택한 예약을 삭제하고 서버 동기화에 반영한다.
    @Synchronized
    fun cancel(context: Context, reservationId: String): Boolean {
        val saved = getAll(context)
        // 결제할 하차 기록이 남아 있으면 삭제하지 않는다.
        if (saved.any { it.id == reservationId && it.pendingPaymentLeg > 0 }) return false
        // 화면 순서가 바뀌어도 예약 ID에 해당하는 내역만 삭제한다.
        val remaining = saved.filterNot { it.id == reservationId }
        if (remaining.size == saved.size) return false
        save(context, remaining)
        return true
    }

    data class SavedRoute(val start: RouteAPI.Place, val end: RouteAPI.Place, val route: RouteAPI.Route)

    // 동일한 경로 예약을 구분할 식별 문자열을 만든다.
    fun routeKey(start: RouteAPI.Place, end: RouteAPI.Place, route: RouteAPI.Route): String {
        val key = JSONArray().put(start.latitude).put(start.longitude).put(end.latitude).put(end.longitude)
        route.segments.forEach { segment ->
            key.put(JSONArray().put(segment.type).put(segment.busNumber)
                .put(segment.from).put(segment.to).put(JSONArray(segment.stops)))
        }
        return key.toString()
    }

    // 출발지와 도착지 및 경로 정보를 JSON으로 저장한다.
    fun createRouteSnapshot(start: RouteAPI.Place, end: RouteAPI.Place, route: RouteAPI.Route): String {
        // 장소 이름과 좌표를 JSON으로 바꾼다.
        fun placeJson(place: RouteAPI.Place) = JSONObject().put("name", place.name)
            .put("lat", place.latitude).put("lng", place.longitude)
        return JSONObject().put("start", placeJson(start)).put("end", placeJson(end))
            .put("route", RouteAPI.routeToJson(route)).toString()
    }

    // 저장된 JSON에서 경로 정보를 복원한다.
    fun readRouteSnapshot(text: String): SavedRoute {
        val json = JSONObject(text)
        // 저장되거나 전달된 데이터에서 장소 정보를 읽는다.
        fun readPlace(key: String): RouteAPI.Place {
            val place = json.getJSONObject(key)
            val lat = place.getDouble("lat")
            val lng = place.getDouble("lng")
            require(lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0)
            return RouteAPI.Place(place.getString("name"), lat, lng)
        }
        return SavedRoute(readPlace("start"), readPlace("end"), RouteAPI.parseRoute(json.getJSONObject("route")))
    }

    // 예약의 상세 경로 데이터를 갱신한다.
    @Synchronized
    fun updateRouteSnapshot(context: Context, id: String, snapshot: String) {
        val saved = getAll(context)
        save(context, saved.map { if (it.id == id) it.copy(routeSnapshot = snapshot) else it })
    }

    // 예약 목록과 서버 전송 대기 변경 사항을 저장한다.
    private fun save(context: Context, reservations: List<Reservation>, onSynced: ((String?) -> Unit)? = null) {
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
                .put("pendingPaymentLeg", item.pendingPaymentLeg)
                .put("originalAlightingStopId", item.originalAlightingStopId)
                .put("originalAlightingStopName", item.originalAlightingStopName)
                .put("rideAlightingStopId", item.rideAlightingStopId)
                .put("rideAlightingStopName", item.rideAlightingStopName)
                .put("rideAlightingStopOrder", item.rideAlightingStopOrder)
                .put("rideAlightingLatitude", item.rideAlightingLatitude ?: JSONObject.NULL)
                .put("rideAlightingLongitude", item.rideAlightingLongitude ?: JSONObject.NULL)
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
        ReservationSync.sync(context, onSynced)
    }
}

// 전송 대기 변경을 먼저 반영한 뒤 서버 목록을 읽는다. 실패한 변경은 다음에 재시도한다.
object ReservationSync {
    private val executor = Executors.newSingleThreadExecutor()

    // 예약 동기화 작업을 실행하고 완료 결과를 전달한다.
    fun sync(context: Context, onComplete: ((String?) -> Unit)? = null) {
        val app = context.applicationContext
        val owner = try {
            AuthAPI.reservationOwner(app)
        } catch (_: Exception) {
            null
        }
        if (owner == null) {
            onComplete?.invoke("로그인 후 예약을 서버와 동기화할 수 있습니다.")
            return
        }
        executor.execute {
            // 서버 통신은 작업 스레드에서 실행하고, 실패하면 오류 내용을 전달한다.
            val errorMessage = try {
                synchronize(app, owner)
                null
            } catch (error: Exception) {
                error.message
            }
            onComplete?.invoke(errorMessage)
        }
    }

    // 기기의 변경 사항을 서버에 보내고 최신 예약을 가져온다.
    private fun synchronize(context: Context, owner: String) {
        val preferences = context.getSharedPreferences(ReservationStore.storageName(owner), Context.MODE_PRIVATE)
        val server = RouteAPI.serverAddress(context)
        val cookie = AuthAPI.sessionCookie(context, server)
        // 서버에 요청을 보내고 응답을 읽는다.
        fun request(body: JSONObject? = null): JSONObject {
            check(AuthAPI.reservationOwner(context) == owner) { "계정이 변경되어 동기화를 중단했습니다." }
            val connection = URL("$server/api/mobile/reservations").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10000
                connection.readTimeout = 15000
                connection.instanceFollowRedirects = false
                connection.requestMethod = if (body == null) "GET" else "POST"
                connection.setRequestProperty("Cookie", cookie)
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                check(status in 200..299) {
                    if (status == 401) "로그인이 만료되었습니다. 내 정보에서 다시 로그인해 주세요."
                    else "예약 동기화 실패 (HTTP $status). 다음에 다시 시도합니다."
                }
                return JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            } finally { connection.disconnect() }
        }
        val changes = synchronized(ReservationStore) {
            val pending = JSONObject(preferences.getString("pending", "{}") ?: "{}")
            // 업데이트 전 이 계정의 기기에 저장된 예약도 최초 한 번 서버로 보낸다.
            if (!preferences.getBoolean("sync_initialized", false)) {
                val local = JSONArray(preferences.getString("items", "[]"))
                for (index in 0 until local.length()) {
                    val item = local.getJSONObject(index)
                    if (!pending.has(item.getString("id"))) pending.put(item.getString("id"), item)
                }
                preferences.edit { putString("pending", pending.toString()); putBoolean("sync_initialized", true) }
            }
            pending
        }
        for (id in changes.keys()) {
            val sent = changes.get(id) ?: JSONObject.NULL
            request(JSONObject().put("id", id).put("reservation", sent))
            synchronized(ReservationStore) {
                val pending = JSONObject(preferences.getString("pending", "{}") ?: "{}")
                // 통신 중 같은 예약을 다시 수정했다면 새 변경은 전송 대기 상태로 남긴다.
                if (pending.opt(id)?.toString() == sent.toString()) pending.remove(id)
                preferences.edit { putString("pending", pending.toString()) }
            }
        }
        val remote = request().getJSONArray("reservations")
        synchronized(ReservationStore) {
            check(AuthAPI.reservationOwner(context) == owner) { "계정이 변경되었습니다." }
            val merged = linkedMapOf<String, JSONObject>()
            for (index in 0 until remote.length()) {
                val item = remote.getJSONObject(index)
                merged[item.getString("id")] = item
            }
            val pending = JSONObject(preferences.getString("pending", "{}") ?: "{}")
            for (id in pending.keys()) {
                if (pending.isNull(id)) merged.remove(id) else merged[id] = pending.getJSONObject(id)
            }
            preferences.edit { putString("items", JSONArray(merged.values.toList()).toString()) }
        }
    }
}
