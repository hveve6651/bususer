package com.example.bususer

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// 전송 대기 변경을 먼저 반영한 뒤 서버 목록을 읽는다. 실패한 변경은 다음에 재시도한다.
object ReservationSync {
    private val executor = Executors.newSingleThreadExecutor()

    fun sync(context: Context, onComplete: ((String?) -> Unit)? = null) {
        val app = context.applicationContext
        val owner = runCatching { AuthAPI.reservationOwner(app) }.getOrNull()
        if (owner == null) {
            onComplete?.invoke("로그인 후 예약을 서버와 동기화할 수 있습니다.")
            return
        }
        executor.execute {
            val result = runCatching { synchronize(app, owner) }
            onComplete?.invoke(result.exceptionOrNull()?.message)
        }
    }

    private fun synchronize(context: Context, owner: String) {
        val preferences = context.getSharedPreferences(ReservationStore.storageName(owner), Context.MODE_PRIVATE)
        val server = BusRouteAPI.serverAddress(context.getSharedPreferences("destination_route", Context.MODE_PRIVATE)
            .getString("server", BusRouteAPI.DEFAULT_SERVER) ?: BusRouteAPI.DEFAULT_SERVER)
        val cookie = AuthAPI.sessionCookie(context, server)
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
