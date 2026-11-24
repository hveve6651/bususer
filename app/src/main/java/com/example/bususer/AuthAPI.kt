package com.example.bususer

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// 서버의 세션 쿠키로 로그인 상태를 유지한다. 비밀번호는 저장하지 않는다.
object AuthAPI {
    class LoginRequiredException : Exception("로그인이 필요합니다.")

    // 저장된 로그인 정보가 현재 서버에 해당하는지 확인한다.
    fun hasSession(context: Context): Boolean {
        return try {
            reservationOwner(context) != null
        } catch (_: Exception) {
            false
        }
    }

    private const val SESSION_PREFS = "auth_session"

    data class User(val name: String, val loginId: String, val role: String)

    // 로그인한 서버와 주소가 같은 요청에만 세션 쿠키를 전달한다.
    fun sessionCookie(context: Context, server: String): String {
        val preferences = context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
        val address = RouteAPI.serverAddress(server)
        if (preferences.getString("server", "") != address) {
            return ""
        }
        return preferences.getString("cookie", "").orEmpty()
    }

    // 서버와 회원 ID를 함께 사용해 다른 계정의 예약 저장소와 구분한다.
    fun reservationOwner(context: Context): String? {
        val server = RouteAPI.serverAddress(context)
        if (sessionCookie(context, server).isBlank()) return null
        val preferences = context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
        val userId = preferences.getLong("user_id", 0L)
        check(userId > 0L) { "내 정보 탭에서 로그인 상태를 다시 확인해 주세요." }
        return "$server|$userId"
    }

    // 서버에 요청을 보내고 응답을 읽는다.
    fun request(context: Context, action: String, body: JSONObject? = null): User? {
        val server = RouteAPI.serverAddress(context)
        val preferences = context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
        val cookie = sessionCookie(context, server)
        val connection = URL("$server/api/auth/$action").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            connection.instanceFollowRedirects = false
            connection.requestMethod = if (action == "me") "GET" else "POST"
            connection.setRequestProperty("Accept", "application/json")
            if (cookie.isNotBlank()) connection.setRequestProperty("Cookie", cookie)
            if (action != "me") {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write((body ?: JSONObject()).toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            if (action == "me" && status == 401) {
                preferences.edit { clear() }
                return null
            }
            if (status >= 500) throw java.io.IOException("인증 서비스 응답 오류: $status")
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val result = try {
                JSONObject(text)
            } catch (error: org.json.JSONException) {
                throw java.io.IOException("인증 응답 형식 오류", error)
            }
            check(status in 200..299) {
                result.optJSONObject("error")?.optString("message") ?: "인증 요청 실패 (HTTP $status)"
            }
            if (action == "logout") {
                preferences.edit { clear() }
                return null
            }
            val user = result.getJSONObject("user")
            val userId = user.getLong("id")
            check(userId > 0L) { "서버의 회원 정보를 확인할 수 없습니다." }
            val newCookie = connection.getHeaderField("Set-Cookie")?.substringBefore(';')
            preferences.edit {
                putString("server", server)
                putLong("user_id", userId)
                if (newCookie?.startsWith("bus_session=") == true) putString("cookie", newCookie)
            }
            return User(user.getString("name"), user.getString("login_id"), user.getString("role"))
        } finally {
            connection.disconnect()
        }
    }
}
