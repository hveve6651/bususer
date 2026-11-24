package com.example.bususer

import android.content.Context
import androidx.core.net.toUri
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

// 로그인 세션으로 서버가 추천 순서로 정렬한 경로를 받아 온다.
object RouteAPI {
    const val DEFAULT_SERVER = "https://busgil.xyz"
    private const val OLD_DEFAULT_SERVER = "http://10.0.2.2:3000"

    data class Place(val name: String, val latitude: Double, val longitude: Double)
    data class Point(val latitude: Double, val longitude: Double)
    data class Segment(
        val type: String, val busNumber: String, val from: String, val to: String,
        val seconds: Int, val distance: Int, val stops: List<String>,
        val steps: List<String>, val paths: List<List<Point>>,
        val start: Point? = null, val end: Point? = null,
        val stopCount: Int = 0, val alternatives: List<String> = emptyList()
    )
    data class Route(
        val recommended: Boolean, val seconds: Int, val fare: Int,
        val transfers: Int, val walkDistance: Int, val segments: List<Segment>
    )

    // 저장된 서버 주소를 읽고, 설정이 없으면 기본 주소를 사용한다.
    fun serverAddress(context: Context): String {
        val settings = context.getSharedPreferences("destination_route", Context.MODE_PRIVATE)
        val saved = settings.getString("server", null)
        if (!settings.getBoolean("server_default_migrated", false)) {
            val edit = settings.edit().putBoolean("server_default_migrated", true)
            val useNewDefault = saved?.trim()?.trimEnd('/') == OLD_DEFAULT_SERVER
            if (useNewDefault) edit.remove("server")
            edit.apply()
            if (useNewDefault) return DEFAULT_SERVER
        }
        return serverAddress(saved ?: DEFAULT_SERVER)
    }

    // 서버 주소 형식을 검사하고 끝의 슬래시를 정리한다.
    fun serverAddress(value: String): String {
        val address = value.trim().trimEnd('/')
        val uri = address.toUri()
        require(uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.path.orEmpty().isEmpty() &&
                uri.query == null && uri.fragment == null) {
            "서버 주소를 확인해 주세요. 예: https://busgil.xyz"
        }
        return address
    }

    // 검색 조건에 맞는 결과를 서버에서 가져온다.
    fun search(context: Context, server: String, start: Place, end: Place): List<Route> {
        val cookie = AuthAPI.sessionCookie(context, server)
        if (cookie.isBlank()) throw AuthAPI.LoginRequiredException()
        val address = (serverAddress(server) + "/api/routes").toUri().buildUpon()
            .appendQueryParameter("startLat", start.latitude.toString())
            .appendQueryParameter("startLng", start.longitude.toString())
            .appendQueryParameter("endLat", end.latitude.toString())
            .appendQueryParameter("endLng", end.longitude.toString()).build().toString()
        val connection = URL(address).openConnection() as HttpURLConnection
        var connected = false
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cookie", cookie)
            // 서버에 연결하는 단계와 연결 후 응답을 기다리는 단계를 구분한다.
            connection.connect()
            connected = true
            val status = connection.responseCode
            if (status == 401) throw AuthAPI.LoginRequiredException()
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream.readResponseText()
            val json = try { JSONObject(text) } catch (_: Exception) {
                throw Exception("서버 응답을 읽을 수 없습니다. 서버 주소를 확인해 주세요. (HTTP $status)")
            }
            if (status !in 200..299) {
                val error = json.optJSONObject("error")
                when {
                    error?.optString("code") == "KEY_MISSING" -> throw Exception(
                        "서버의 최상위 .env에 TMAP_API_KEY를 설정하고 서버를 다시 실행해 주세요."
                    )
                    error?.optInt("upstreamStatus") in listOf(401, 403) -> throw Exception(
                        "TMAP 키 인증이 거부되었습니다. 서버 키의 대중교통 경로 API 사용 권한을 확인해 주세요."
                    )
                }
                val message = error?.optString("message")
                throw Exception(message?.takeIf { it.isNotBlank() } ?: "서버 오류: HTTP $status")
            }
            val routes = json.getJSONArray("routes")
            return (0 until routes.length()).map { parseRoute(routes.getJSONObject(it)) }
        } catch (e: java.net.SocketTimeoutException) {
            val message = if (connected) {
                "서버에 연결했지만 경로 응답이 늦어지고 있습니다. 서버 터미널과 TMAP 연결을 확인해 주세요."
            } else {
                "서버 연결 시간이 초과되었습니다. 서버 실행 상태와 연결 주소($server)를 확인해 주세요."
            }
            throw Exception(message, e)
        } finally {
            connection.disconnect()
        }
    }

    // 서버 JSON에서 추천 경로 정보를 읽는다.
    internal fun parseRoute(json: JSONObject): Route {
        val segments = json.getJSONArray("segments")
        return Route(
            json.optBoolean("recommended"), json.getInt("totalTime"), json.getInt("totalFare"),
            json.getInt("transferCount"), json.getInt("totalWalkDistance"),
            (0 until segments.length()).map { parseSegment(segments.getJSONObject(it)) }
        )
    }

    // 예약 당시의 경로선과 상세 구간을 그대로 복원할 수 있도록 저장한다.
    internal fun routeToJson(route: Route): JSONObject {
        val segments = JSONArray()
        for (segment in route.segments) {
            val paths = JSONArray()
            segment.paths.forEach { path -> paths.put(JSONArray(path.map { pointToJson(it) })) }
            segments.put(JSONObject()
                .put("type", segment.type).put("busNumber", segment.busNumber)
                .put("from", segment.from).put("to", segment.to)
                .put("time", segment.seconds).put("distance", segment.distance)
                .put("stops", JSONArray(segment.stops.map { JSONObject().put("name", it) }))
                .put("steps", JSONArray(segment.steps)).put("paths", paths)
                .put("start", segment.start?.let { pointToJson(it) } ?: JSONObject.NULL)
                .put("end", segment.end?.let { pointToJson(it) } ?: JSONObject.NULL)
                .put("stopCount", segment.stopCount).put("alternatives", JSONArray(segment.alternatives)))
        }
        return JSONObject().put("recommended", route.recommended)
            .put("totalTime", route.seconds).put("totalFare", route.fare)
            .put("transferCount", route.transfers).put("totalWalkDistance", route.walkDistance)
            .put("segments", segments)
    }

    // 위도와 경도를 JSON으로 바꾼다.
    private fun pointToJson(point: Point) = JSONObject().put("lat", point.latitude).put("lng", point.longitude)

    // 경로 JSON에서 이동 구간 정보를 읽는다.
    private fun parseSegment(json: JSONObject): Segment {
        val stops = json.optJSONArray("stops") ?: JSONArray()
        val steps = json.optJSONArray("steps") ?: JSONArray()
        val paths = json.optJSONArray("paths") ?: JSONArray()
        val alternatives = json.optJSONArray("alternatives") ?: JSONArray()
        return Segment(
            json.getString("type"), if (json.isNull("busNumber")) "" else json.optString("busNumber"),
            json.optString("from"), json.optString("to"), json.optInt("time"), json.optInt("distance"),
            (0 until stops.length()).map { stops.getJSONObject(it).optString("name") },
            (0 until steps.length()).map { steps.getString(it) },
            (0 until paths.length()).map { index ->
                val points = paths.getJSONArray(index)
                (0 until points.length()).mapNotNull { i ->
                    val point = points.getJSONObject(i)
                    val lat = point.optDouble("lat", Double.NaN)
                    val lng = point.optDouble("lng", Double.NaN)
                    if (isValidCoordinate(lat, lng))
                        Point(lat, lng) else null
                }
            },
            start = parsePoint(json.optJSONObject("start")),
            end = parsePoint(json.optJSONObject("end")),
            stopCount = json.optInt("stopCount", (stops.length() - 1).coerceAtLeast(0)),
            alternatives = (0 until alternatives.length()).map { alternatives.getString(it) }
        )
    }

    // JSON에서 유효한 좌표를 읽는다.
    private fun parsePoint(json: JSONObject?): Point? {
        val lat = json?.optDouble("lat", Double.NaN) ?: return null
        val lng = json.optDouble("lng", Double.NaN)
        return if (isValidCoordinate(lat, lng))
            Point(lat, lng) else null
    }
}

// 응답을 UTF-8 문자열로 읽고 스트림을 닫는다.
internal fun InputStream?.readResponseText(): String =
    this?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

// JSON 요청 본문을 전송하고 스트림을 닫는다.
internal fun HttpURLConnection.writeJsonBody(body: JSONObject) {
    outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
}
