package com.example.bususer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import com.skt.Tmap.TMapPoint
import com.skt.Tmap.TMapPolyLine
import com.skt.Tmap.TMapView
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

    // 좌표를 TMAP에 보내 동 단위 주소를 조회한다.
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
    fun getRoadPath(points: List<RouteAPI.Point>): List<List<RouteAPI.Point>> {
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
            val paths = mutableListOf<List<RouteAPI.Point>>()
            for (i in 0 until features.length()) {
                val geometry = features.getJSONObject(i).optJSONObject("geometry") ?: continue
                if (geometry.optString("type") != "LineString") continue
                val coordinates = geometry.getJSONArray("coordinates")
                val path = mutableListOf<RouteAPI.Point>()
                for (j in 0 until coordinates.length()) {
                    val pair = coordinates.getJSONArray(j)
                    val lng = pair.optDouble(0, Double.NaN)
                    val lat = pair.optDouble(1, Double.NaN)
                    if (lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0) {
                        path.add(RouteAPI.Point(lat, lng))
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

// 경로 좌표를 지도에 표시할 선으로 변환한다.
internal fun TMapView.addRouteLine(id: String, points: List<RouteAPI.Point>, color: Int, width: Float) {
    val line = TMapPolyLine().apply {
        lineColor = color
        lineWidth = width
        points.forEach { addLinePoint(TMapPoint(it.latitude, it.longitude)) }
    }
    addTMapPolyLine(id, line)
}


// 추천 경로와 탑승 화면에서 같은 크기의 글자 마커를 만든다.
internal fun Context.createMapMarkerIcon(label: String, color: Int): Bitmap {
    val bitmap = createBitmap(dp(48), dp(30))
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    val radius = dp(8).toFloat()
    canvas.drawRoundRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), radius, radius, paint)
    paint.color = Color.WHITE
    paint.textSize = dp(12).toFloat()
    paint.textAlign = Paint.Align.CENTER
    val baseline = bitmap.height / 2f - (paint.ascent() + paint.descent()) / 2f
    canvas.drawText(label, bitmap.width / 2f, baseline, paint)
    return bitmap
}


// 좌표 범위의 가운데로 지도를 이동하고, 확대 수준 계산에 쓸 범위를 반환한다.
// 좌표가 없으면 지도를 이동하지 않는다.
internal fun TMapView.centerOnPoints(points: List<TMapPoint>): Double? {
    if (points.isEmpty()) return null

    val minLatitude = points.minOf { it.latitude }
    val maxLatitude = points.maxOf { it.latitude }
    val minLongitude = points.minOf { it.longitude }
    val maxLongitude = points.maxOf { it.longitude }

    val centerLatitude = (minLatitude + maxLatitude) / 2.0
    val centerLongitude = (minLongitude + maxLongitude) / 2.0
    setCenterPoint(centerLongitude, centerLatitude)

    val latitudeRange = maxLatitude - minLatitude
    val longitudeRange = maxLongitude - minLongitude
    return maxOf(latitudeRange, longitudeRange)
}

// 노선·탑승 지도에 같은 기준으로 중심과 확대 수준을 적용한다.
internal fun TMapView.showRoutePoints(points: List<TMapPoint>) {
    val span = centerOnPoints(points) ?: return
    setZoomLevel(when {
        span > 0.20 -> 10
        span > 0.10 -> 11
        span > 0.05 -> 12
        span > 0.02 -> 13
        else -> 14
    })
}
