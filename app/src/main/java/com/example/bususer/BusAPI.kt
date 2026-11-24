package com.example.bususer

import android.location.Location
import androidx.core.net.toUri
import java.net.HttpURLConnection
import java.net.URL
import java.util.LinkedHashMap
import org.json.JSONObject

// 진주시 버스 API로 정류장, 노선, 실시간 정보를 조회한다.
object BusAPI {

    // 두 위·경도 사이의 직선거리를 미터 단위로 계산한다.
    fun distanceMeters(
        startLatitude: Double,
        startLongitude: Double,
        endLatitude: Double,
        endLongitude: Double
    ): Float {
        val results = FloatArray(1)
        Location.distanceBetween(
            startLatitude,
            startLongitude,
            endLatitude,
            endLongitude,
            results
        )
        return results[0]
    }

    data class NearbyBusStop(
        val id: String,
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val number: String = ""
    )

    data class BusArrivalInfo(
        val routeId: String,
        val busNumber: String,
        val arrivalSeconds: Int,
        val remainingStops: Int,
        val busType: String
    )

    data class BusRouteSearchResult(
        val id: String,
        val number: String,
        val type: String,
        val startStop: String,
        val endStop: String
    )

    data class RouteStop(
        val id: String,
        val name: String,
        val order: Int,
        val latitude: Double?,
        val longitude: Double?,
        val direction: String = ""
    )

    data class RouteBusLocation(
        val vehicleId: String,
        val nodeId: String,
        val nodeOrder: Int,
        val vehicleNumber: String,
        val lowPlate: Boolean,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val directionName: String = "",
        val updatedAt: String = ""
    )

    // 실시간 정보는 짧게, 거의 변하지 않는 노선 정보는 오래 저장해 API 호출을 줄인다.
    private const val ROUTE_CACHE_MS = 24 * 60 * 60 * 1000L
    private const val REALTIME_CACHE_MS = 30 * 1000L
    private const val MAX_RESPONSE_CACHE_ENTRIES = 128
    private const val MAX_DIRECTION_CACHE_ENTRIES = 256

    // 공공데이터포털 일반 인증키 (Decoding)
    private val API_KEY = BuildConfig.JINJU_BUS_API_KEY

    private const val BASE_URL = "https://apis.data.go.kr/5310000/jinjubus/"

    // 정류장 비고에 제공되는 방면을 저장한다.
    private val directionCache =
        object : LinkedHashMap<String, String>(32, 0.75f, true) {
            // 저장 개수 제한을 넘으면 가장 오래된 항목을 제거한다.
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, String>?
            ): Boolean = size > MAX_DIRECTION_CACHE_ENTRIES
        }

    private data class CacheEntry(
        val value: Any,
        val expiresAt: Long
    )

    // 캐시가 128개를 넘으면 가장 오래 사용하지 않은 응답부터 자동으로 제거한다.
    private val responseCache =
        object : LinkedHashMap<String, CacheEntry>(32, 0.75f, true) {
            // 저장 개수 제한을 넘으면 가장 오래된 항목을 제거한다.
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CacheEntry>?
            ): Boolean = size > MAX_RESPONSE_CACHE_ENTRIES
        }
    private val requestLocks = Array(16) { Any() }

    // 유효 시간이 남은 응답만 반환하며, 시간이 지난 응답은 삭제하고 다시 조회한다.
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> cachedValue(key: String): T? =
        synchronized(responseCache) {
            val entry = responseCache[key] ?: return@synchronized null

            if (entry.expiresAt <= System.currentTimeMillis()) {
                responseCache.remove(key)
                null
            } else {
                entry.value as? T
            }
        }

    // 저장 결과를 재사용하고 필요하면 새로 조회한다.
    private fun <T : Any> cached(
        key: String,
        ttlMs: Long,
        loader: () -> T
    ): T {
        if (ttlMs <= 0L) return loader()

        cachedValue<T>(key)?.let { return it }

        // 같은 내용의 요청이 동시에 들어오면 첫 요청만 실행하고 나머지는 그 결과를 공유한다.
        val requestLock = requestLocks[
            (key.hashCode() and Int.MAX_VALUE) % requestLocks.size
        ]

        return synchronized(requestLock) {
            cachedValue<T>(key) ?: loader().also { value ->
                synchronized(responseCache) {
                    responseCache[key] = CacheEntry(
                        value = value,
                        expiresAt = System.currentTimeMillis() + ttlMs
                    )
                }
            }
        }
    }

    // 진주시 API는 페이지 없이 전체 목록을 반환하며, 성공 코드는 200이다.
    private fun request(
        endpoint: String,
        params: Map<String, String> = emptyMap(),
        ttlMs: Long = ROUTE_CACHE_MS
    ): JSONObject {
        val cacheKey = endpoint + params.toSortedMap().toString()
        return cached(cacheKey, ttlMs) {
            val builder = (BASE_URL + endpoint).toUri().buildUpon()
                .appendQueryParameter("serviceKey", API_KEY)
            params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
            val connection = URL(builder.build().toString()).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                val status = connection.responseCode
                check(status == 200) { "진주시 버스 API HTTP 오류: $status" }
                val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                // 인증 오류가 XML로 반환되는 경우 JSON 파싱 오류 대신 원인을 안내한다.
                check(text.trimStart().startsWith("{")) {
                    "진주시 버스 API 응답을 확인할 수 없습니다. 인증키와 활용신청 승인을 확인해 주세요."
                }
                val response = JSONObject(text)
                check(response.optString("resultCode") == "200") {
                    "진주시 버스 API 오류: ${response.text("resultMsg")} (${response.text("resultCode")})"
                }
                response
            } finally {
                connection.disconnect()
            }
        }
    }

    // null을 글자 "null"로 표시하지 않도록 문자열 변환을 한곳에서 처리한다.
    private fun JSONObject.text(key: String): String =
        if (isNull(key)) "" else optString(key).trim()

    // JSON 항목들을 객체 목록으로 읽는다.
    private fun JSONObject.items(key: String): List<JSONObject> {
        val array = optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    // 전체 정류장 정보를 조회하고 임시 저장한다.
    private fun getAllStops(): List<NearbyBusStop> = cached("stops", ROUTE_CACHE_MS) {
        request("getBstaList").items("bstaAll").mapNotNull { item ->
            val id = item.text("bstaSrvcId")
            val name = item.text("bstaNm")
            val latitude = item.text("lttd").toDoubleOrNull()
            val longitude = item.text("lgtd").toDoubleOrNull()
            if (id.isBlank() || name.isBlank() || latitude == null || longitude == null ||
                !latitude.isFinite() || !longitude.isFinite() ||
                latitude !in -90.0..90.0 || longitude !in -180.0..180.0
            ) {
                null
            } else {
                synchronized(directionCache) {
                    directionCache[id] = item.text("rmrk").let {
                        if (it.isBlank()) "방면 정보 없음" else "$it 방면"
                    }
                }
                NearbyBusStop(id, name, latitude, longitude, number = id)
            }
        }.distinctBy { it.id }
    }

    // 전체 정류장 목록을 재사용하고, 현재 위치에서 300m 이내인 정류장만 반환한다.
    fun getNearbyStops(latitude: Double, longitude: Double): List<NearbyBusStop> {
        if (!latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -90.0..90.0 || longitude !in -180.0..180.0
        ) return emptyList()
        return getAllStops().map { stop ->
            stop to distanceMeters(latitude, longitude, stop.latitude, stop.longitude)
        }.filter { it.second <= 300f }.sortedBy { it.second }.map { it.first }
    }

    // 검색어가 일치하는 정류장을 찾는다.
    fun searchStops(keyword: String): List<NearbyBusStop> {
        val query = keyword.trim()
        if (query.isEmpty()) return emptyList()
        return getAllStops().filter {
            if (query.all { char -> char.isDigit() }) it.number.contains(query)
            else it.name.contains(query, ignoreCase = true)
        }
    }

    // 같은 버스 번호에 여러 지원 노선이 있으므로 두 번호를 함께 보관한다.
    // TMAP의 "일반:151-1" 표기를 진주시 노선 번호 "151-1"로 바꾼다.
    internal fun normalizeRouteNumber(value: String): String =
        value.substringAfterLast(':').trim().removeSuffix("번").trim()

    // 노선 번호와 보조 번호로 식별자를 만든다.
    internal fun routeId(routeNo: String, suptNo: String) = "jinju:$routeNo:$suptNo"

    // 노선 식별자를 API 요청 항목으로 바꾼다.
    internal fun routeParams(id: String): Map<String, String> {
        val parts = id.split(':')
        require(parts.size == 3 && parts[0] == "jinju" &&
            parts[1].isNotBlank() && parts[2].isNotBlank()) {
            "이전 API의 노선 정보입니다. 홈에서 버스와 정류장을 다시 선택해 주세요."
        }
        return mapOf("routeNo" to parts[1], "suptNo" to parts[2])
    }

    // 검색어에 맞는 버스 노선을 조회한다.
    fun searchRoutes(keyword: String): List<BusRouteSearchResult> {
        val query = keyword.trim()
        if (query.isEmpty()) return emptyList()
        return request("getRouteList").items("routeAll").mapNotNull { item ->
            val number = item.text("routeNo")
            val support = item.text("suptNo")
            if (!number.contains(query, ignoreCase = true) || support.isBlank()) null
            else BusRouteSearchResult(
                id = routeId(number, support), number = number,
                type = item.text("routeType") + if (support == "0") "" else " · 지원 $support",
                startStop = item.text("stptNm"), endStop = item.text("edpntNm")
            )
        }.distinctBy { it.id }
    }

    // 버스 번호에 해당하는 노선 식별자를 찾는다.
    fun getRouteId(routeNumber: String = "150"): String {
        val number = routeNumber.trim()
        require(number.isNotEmpty()) { "버스 번호를 입력하세요." }
        val matches = searchRoutes(number).filter { it.number == number }
        return (matches.firstOrNull { it.id == routeId(number, "0") } ?: matches.firstOrNull())?.id
            ?: throw IllegalArgumentException("${number}번 버스 노선을 찾지 못했습니다.")
    }

    // 노선의 정류장을 운행 순서대로 조회한다.
    fun getRouteStops(routeId: String): List<RouteStop> {
        if (routeId.isBlank()) return emptyList()
        val response = request("getRouteBsta", routeParams(routeId))
        val stops = response.optJSONObject("routeBsta")?.items("bsta").orEmpty()
        // 상행과 하행은 순번이 각각 1부터 시작하므로 방향, 순번으로 정렬한다.
        return stops.sortedWith(compareBy<JSONObject> { it.text("drct").toIntOrNull() ?: 0 }
            .thenBy { it.optInt("sqno", 0) }).mapIndexedNotNull { index, item ->
            val id = item.text("bstaSrvcId")
            val name = item.text("bstaNm")
            if (id.isBlank() || name.isBlank()) null
            else RouteStop(
                id = id, name = name, order = index + 1,
                latitude = item.text("lttd").toDoubleOrNull()?.takeIf { it.isFinite() && it in -90.0..90.0 },
                longitude = item.text("lgtd").toDoubleOrNull()?.takeIf { it.isFinite() && it in -180.0..180.0 },
                direction = item.text("drct")
            )
        }
    }

    // 노선에서 운행 중인 차량 정보를 가져온다.
    fun getRouteBusLocations(routeId: String, forceRefresh: Boolean = false): List<RouteBusLocation> {
        if (routeId.isBlank()) return emptyList()
        val response = request("getBusLoc", routeParams(routeId), if (forceRefresh) 0L else REALTIME_CACHE_MS)
        return response.optJSONObject("busLoc")?.items("bus").orEmpty().mapNotNull { item ->
            val vehicle = item.text("vhno")
            val stop = item.text("pasgBstaSrvcId")
            if (vehicle.isBlank() || stop.isBlank()) null
            else RouteBusLocation(
                vehicleId = vehicle, nodeId = stop, nodeOrder = -1,
                vehicleNumber = vehicle, lowPlate = item.text("lfbusYn") == "Y",
                latitude = item.text("lttd").toDoubleOrNull()?.takeIf { it.isFinite() && it in -90.0..90.0 },
                longitude = item.text("lgtd").toDoubleOrNull()?.takeIf { it.isFinite() && it in -180.0..180.0 },
                directionName = item.text("drctNm"), updatedAt = item.text("altrDtm")
            )
        }.distinctBy { it.vehicleId }
    }

    // 정류장 직선 연결 대신 진주시가 제공하는 실제 노선 경로를 지도에 표시한다.
    fun getRoutePath(routeId: String): Map<String, List<RouteAPI.Point>> {
        val response = request("getRoutePath", routeParams(routeId))
        return response.optJSONObject("routePath")?.items("path").orEmpty()
            .groupBy { it.text("drct") }.mapValues { (_, section) ->
                section.sortedBy { it.optInt("sqno") }.mapNotNull { item ->
                    val lat = item.text("lttd").toDoubleOrNull()
                    val lng = item.text("lgtd").toDoubleOrNull()
                    if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite() ||
                        lat !in -90.0..90.0 || lng !in -180.0..180.0) null
                    else RouteAPI.Point(lat, lng)
                }
            }.filterValues { it.size >= 2 }
    }

    // 정류장의 대표 운행 방면을 조회한다.
    fun getStopDirection(nodeId: String): String {
        val id = nodeId.trim()
        if (id.isEmpty()) return "방면 정보 없음"
        synchronized(directionCache) { directionCache[id]?.let { return it } }
        // 캐시에 없는 정류장도 비고를 직접 찾아 불필요한 노선별 조회를 피한다.
        val item = request("getBstaList").items("bstaAll").firstOrNull { it.text("bstaSrvcId") == id }
        val next = item?.text("rmrk").orEmpty()
        return (if (next.isBlank()) "방면 정보 없음" else "$next 방면").also {
            synchronized(directionCache) { directionCache[id] = it }
        }
    }

    // 정류장에 도착할 버스 목록을 조회한다.
    fun getBusArrivals(nodeId: String): List<BusArrivalInfo> {
        val id = nodeId.trim()
        if (id.isEmpty()) return emptyList()
        require(id.toIntOrNull() != null) {
            "이전 API의 정류장 정보입니다. 홈에서 정류장을 다시 선택해 주세요."
        }
        return request("getBstaArrival", mapOf("bstaSrvcId" to id), REALTIME_CACHE_MS)
            .items("bstaArrival").mapNotNull { item ->
                val number = item.text("routeNo")
                val support = item.text("suptNo")
                if (number.isBlank() || support.isBlank()) null
                else BusArrivalInfo(
                    routeId = routeId(number, support), busNumber = number,
                    arrivalSeconds = item.optInt("resdlTime", -1),
                    remainingStops = item.optInt("resdlBstaCnt", -1),
                    busType = if (item.text("lfbusYn") == "Y") "저상버스" else "일반버스"
                )
            }.distinctBy { it.routeId to it.arrivalSeconds }
            .sortedBy { if (it.arrivalSeconds < 0) Int.MAX_VALUE else it.arrivalSeconds }
    }
}
