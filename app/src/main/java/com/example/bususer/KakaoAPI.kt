package com.example.bususer

import androidx.core.net.toUri
import com.example.bususer.RouteAPI.Place
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

// 웹과 같이 주소 검색 결과와 장소명 검색 결과를 합쳐 사용한다.
object KakaoAPI {
    data class SearchResult(val place: Place, val address: String)

    // 검색 조건에 맞는 결과를 서버에서 가져온다.
    fun search(query: String): List<SearchResult> {
        check(BuildConfig.KAKAO_REST_API_KEY.isNotBlank()) {
            "카카오 REST API 키가 없습니다. local.properties에 KAKAO_REST_API_KEY를 설정한 뒤 다시 빌드해 주세요."
        }
        val addresses = request("address", query)
        val places = request("keyword", query)
        return (parseResults(addresses, false) + parseResults(places, true)).distinctBy {
            String.format(Locale.US, "%.6f,%.6f", it.place.latitude, it.place.longitude)
        }
    }

    // 서버에 요청을 보내고 응답을 읽는다.
    private fun request(type: String, query: String): JSONObject {
        val address = "https://dapi.kakao.com/v2/local/search/$type.json".toUri().buildUpon()
            .appendQueryParameter("query", query)
            .appendQueryParameter("size", "15").build().toString()
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            connection.setRequestProperty("Authorization", "KakaoAK ${BuildConfig.KAKAO_REST_API_KEY}")
            val status = connection.responseCode
            check(status in 200..299) {
                when (status) {
                    401, 403 -> "카카오 검색 인증이 거부되었습니다. REST API 키와 카카오맵 사용 설정을 확인해 주세요."
                    429 -> "카카오 검색 요청 한도를 초과했습니다. 잠시 후 다시 검색해 주세요."
                    else -> "카카오 검색 오류가 발생했습니다. (HTTP $status)"
                }
            }
            return JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    // 검색 응답에서 유효한 장소와 주소를 읽는다.
    private fun parseResults(response: JSONObject, keyword: Boolean): List<SearchResult> {
        val documents = response.getJSONArray("documents")
        val results = mutableListOf<SearchResult>()
        // 검색 결과를 하나씩 검사하고, 좌표와 이름이 있는 장소만 추가한다.
        for (index in 0 until documents.length()) {
            val item = documents.getJSONObject(index)
            val lat = item.optString("y").toDoubleOrNull()
            val lng = item.optString("x").toDoubleOrNull()
            if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite() ||
                lat !in -90.0..90.0 || lng !in -180.0..180.0
            ) continue
            val name = item.optString(if (keyword) "place_name" else "address_name")
            if (name.isBlank()) continue
            val address = if (keyword) {
                item.optString("road_address_name").ifBlank { item.optString("address_name") }
            } else {
                item.optJSONObject("road_address")?.optString("address_name").orEmpty()
                    .ifBlank { item.optJSONObject("address")?.optString("address_name").orEmpty() }
                    .ifBlank { name }
            }
            val place = Place(name, lat, lng)
            results.add(SearchResult(place, address))
        }
        return results
    }
}
