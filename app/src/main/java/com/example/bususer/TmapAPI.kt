package com.example.bususer

import androidx.core.net.toUri
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

object TmapAPI {

    // true이면 발표·테스트용 고정 좌표를, false이면 기기의 실제 GPS를 사용한다.
    internal const val USE_TEST_LOCATION = true
    internal const val TEST_LATITUDE = 35.162356
    internal const val TEST_LONGITUDE = 128.107108

    // 주변 지도와 운행 경로 지도가 함께 사용하는 Tmap 인증키이다.
    internal val TMAP_API_KEY = BuildConfig.TMAP_API_KEY

    fun getDongAddress(
        latitude: Double,
        longitude: Double
    ): String {
        val urlString =
            "https://apis.openapi.sk.com/tmap/geo/reversegeocoding"
                .toUri()
                .buildUpon()
                .appendQueryParameter("version", "1")
                .appendQueryParameter("lat", latitude.toString())
                .appendQueryParameter("lon", longitude.toString())
                .appendQueryParameter("coordType", "WGS84GEO")
                .appendQueryParameter("addressType", "A10")
                .build()
                .toString()

        // 역지오코딩은 위·경도 좌표를 사람이 읽을 수 있는 주소로 바꾸는 기능이다.
        val connection = URL(urlString).openConnection() as HttpURLConnection

        try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("appKey", TMAP_API_KEY)
            connection.setRequestProperty("Accept", "application/json")
            connection.connectTimeout = 10000
            connection.readTimeout = 10000

            if (connection.responseCode != 200) {
                throw Exception("TMAP 주소 조회 오류: ${connection.responseCode}")
            }

            val response = connection.inputStream
                .bufferedReader()
                .use { it.readText() }

            val info = JSONObject(response)
                .getJSONObject("addressInfo")

            val district = info.optString("gu_gun")
            val town = info.optString("eup_myun")
            val dong = info.optString("legalDong")
                .ifBlank { info.optString("adminDong") }

            return listOf(district, town, dong)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" ")
                .ifBlank { "주소 정보 없음" }
        } finally {
            connection.disconnect()
        }
    }

    // 자동차 도로 길찾기로 출발·경유·도착 정류장을 순서대로 연결한다.
    // 경유지는 최대 5개이므로 한 번에 출발·도착을 포함해 7개 지점을 받는다.
    fun getRoadPath(points: List<BusRouteAPI.Point>): List<List<BusRouteAPI.Point>> {
        require(points.size in 2..7) { "도로 조회에는 2~7개 지점이 필요합니다." }
        val first = points.first()
        val last = points.last()
        val body = JSONObject()
            .put("startX", first.longitude).put("startY", first.latitude)
            .put("endX", last.longitude).put("endY", last.latitude)
            .put("reqCoordType", "WGS84GEO").put("resCoordType", "WGS84GEO")
            .put("searchOption", 10)
        if (points.size > 2) {
            body.put("passList", points.subList(1, points.lastIndex)
                .joinToString("_") { "${it.longitude},${it.latitude}" })
        }
        val connection = URL("https://apis.openapi.sk.com/tmap/routes?version=1")
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.setRequestProperty("appKey", TMAP_API_KEY)
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = JSONObject(response)
            if (status !in 200..299) {
                val message = json.optJSONObject("error")?.optString("message").orEmpty()
                throw Exception("도로 조회 오류: HTTP $status $message")
            }
            val features = json.optJSONArray("features")
                ?: throw Exception("도로 경로 좌표가 없습니다.")
            val paths = mutableListOf<List<BusRouteAPI.Point>>()
            for (i in 0 until features.length()) {
                val geometry = features.getJSONObject(i).optJSONObject("geometry") ?: continue
                if (geometry.optString("type") != "LineString") continue
                val coordinates = geometry.getJSONArray("coordinates")
                val path = mutableListOf<BusRouteAPI.Point>()
                for (j in 0 until coordinates.length()) {
                    val pair = coordinates.getJSONArray(j)
                    val lng = pair.optDouble(0, Double.NaN)
                    val lat = pair.optDouble(1, Double.NaN)
                    if (lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0) {
                        path.add(BusRouteAPI.Point(lat, lng))
                    }
                }
                if (path.size >= 2) paths.add(path)
            }
            check(paths.isNotEmpty()) { "도로 경로를 찾지 못했습니다." }
            return paths
        } finally {
            connection.disconnect()
        }
    }

}
