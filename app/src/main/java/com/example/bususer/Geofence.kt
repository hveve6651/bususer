package com.example.bususer

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import android.annotation.SuppressLint

// 예약 버튼을 누르는 시점에 승차 정류장 중심의 원형 범위를 검사한다.
class Geofence(private val activity: Activity) {
    companion object {
        // false로 바꾸면 위치 권한 요청과 100m 제한을 모두 건너뛴다.
        const val ENABLED = false
        const val RADIUS_METERS = 100f
        private const val REQUEST_LOCATION = 3001
        private const val TIMEOUT_MS = 20000L
        private const val MAX_AGE_MS = 10000L
        private const val MAX_ACCURACY_METERS = 50f

        // 현재 거리가 설정된 승차 허용 범위 안인지 확인한다.
        internal fun isWithinArea(distanceMeters: Float?, enabled: Boolean = ENABLED): Boolean =
            !enabled || (distanceMeters != null && distanceMeters.isFinite() &&
                distanceMeters >= 0f && distanceMeters <= RADIUS_METERS)
    }

    private val manager by lazy { activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager }
    private val handler = Handler(Looper.getMainLooper())
    private var listener: LocationListener? = null
    private var resultCallback: ((Boolean) -> Unit)? = null
    private var targetLatitude = Double.NaN
    private var targetLongitude = Double.NaN
    private val timeout = Runnable { finish(false, R.string.boarding_geofence_location_failed) }

    // 승차 정류장과의 거리를 확인한 뒤 결과를 전달한다.
    fun check(latitude: Double?, longitude: Double?, onResult: (Boolean) -> Unit) {
        cancel()
        if (!ENABLED) {
            onResult(true)
            return
        }
        if (latitude == null || longitude == null || !latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -90.0..90.0 || longitude !in -180.0..180.0
        ) {
            message(R.string.boarding_geofence_stop_missing)
            onResult(false)
            return
        }
        targetLatitude = latitude
        targetLongitude = longitude
        resultCallback = onResult
        if (!hasPrecisePermission()) {
            activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION), REQUEST_LOCATION)
        } else {
            requestLocation()
        }
    }

    // 사용자가 선택한 권한 허용 결과를 처리한다.
    fun onRequestPermissionsResult(requestCode: Int): Boolean {
        if (requestCode != REQUEST_LOCATION) return false
        if (resultCallback != null) {
            if (hasPrecisePermission()) requestLocation()
            else finish(false, R.string.boarding_geofence_permission_required)
        }
        return true
    }

    // 정확한 위치 사용 권한이 있는지 확인한다.
    private fun hasPrecisePermission() =
        activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    // 정확한 위치를 수신해 승차 가능 거리를 검사한다.
    private fun requestLocation() {
        try {
            if (!hasPrecisePermission()) {
                finish(false, R.string.boarding_geofence_permission_required)
                return
            }
            val providers = manager.getProviders(true).filter {
                it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER
            }
            if (providers.isEmpty()) {
                finish(false, R.string.boarding_geofence_enable_gps)
                return
            }
            message(R.string.boarding_geofence_checking)
            val locationListener = object : LocationListener {
                // 위치 제공자 활성화 알림을 받는다.
                override fun onProviderEnabled(provider: String) = Unit
                // 위치 제공자 비활성화 알림을 받는다.
                override fun onProviderDisabled(provider: String) = Unit

                // 이전 Android 버전의 위치 상태 알림을 받는다.
                @Deprecated("Deprecated in Android")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

                // 새로 받은 위치를 현재 작업에 반영한다.
                override fun onLocationChanged(location: Location) {
                    if (resultCallback == null) return
                    val ageMs = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1000000
                    // 오래되거나 부정확한 위치로 100m 이내라고 판단하지 않는다.
                    if (ageMs !in 0..MAX_AGE_MS || !location.hasAccuracy() ||
                        !location.accuracy.isFinite() || location.accuracy !in 0f..MAX_ACCURACY_METERS ||
                        !location.latitude.isFinite() || !location.longitude.isFinite() ||
                        location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0
                    ) return
                    val distance = FloatArray(1)
                    Location.distanceBetween(location.latitude, location.longitude,
                        targetLatitude, targetLongitude, distance)
                    val allowed = isWithinArea(distance[0])
                    finish(allowed, if (allowed) null else R.string.boarding_geofence_outside)
                }
            }
            listener = locationListener
            providers.forEach { manager.requestLocationUpdates(it, 1000L, 0f, locationListener, Looper.getMainLooper()) }
            handler.postDelayed(timeout, TIMEOUT_MS)
        } catch (_: SecurityException) {
            finish(false, R.string.boarding_geofence_permission_required)
        } catch (_: IllegalArgumentException) {
            finish(false, R.string.boarding_geofence_location_failed)
        }
    }

    // 위치 확인을 끝내고 결과와 안내 메시지를 전달한다.
    private fun finish(allowed: Boolean, messageRes: Int? = null) {
        val callback = resultCallback ?: return
        resultCallback = null
        handler.removeCallbacks(timeout)
        listener?.let {
            try { manager.removeUpdates(it) } catch (_: SecurityException) { }
        }
        listener = null
        if (messageRes != null) message(messageRes)
        callback(allowed)
    }

    // 화면을 나가면 위치 조회와 미완료 예약 요청을 함께 취소한다.
    fun cancel() = finish(false)

    // 위치 확인 안내 메시지를 표시한다.
    private fun message(resId: Int) {
        Toast.makeText(activity, resId, Toast.LENGTH_LONG).show()
    }
}

// 위치 권한을 확인하고 없으면 사용자에게 요청한다.
internal fun Activity.ensureLocationPermission(requestCode: Int): Boolean {
    val permissions = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )
    if (permissions.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) return true

    requestPermissions(permissions, requestCode)
    return false
}

// 호출 화면에서 권한을 확인한 뒤, 활성 위치 제공자의 마지막 기록 중 가장 최근 값을 사용한다.
@SuppressLint("MissingPermission")
internal fun LocationManager.latestKnownLocation(): Location? =
    getProviders(true).mapNotNull { getLastKnownLocation(it) }.maxByOrNull { it.time }

// 정류장 접근 후 사용자와 버스가 떨어지는 상태를 여러 번 확인한다.
internal class AlightingDetector {
    companion object {
        const val ENABLED = true
        const val ARRIVAL_METERS = 100f
        const val USER_STOP_METERS = 120f
        const val BUS_DEPARTURE_METERS = 180f
        const val SEPARATION_METERS = 150f
        const val CONFIRM_TIME_MS = 10_000L
        const val MAX_GAP_MS = 30_000L
        const val ARRIVAL_TIMEOUT_MS = 180_000L
    }

    private var arrivalTime: Long? = null
    private var separationTime: Long? = null
    private var lastSampleTime: Long? = null
    private var lastBusTime = -1L

    // 위치 정보가 끊기거나 목적지가 바뀌면 이전 판단을 버린다.
    fun reset() {
        arrivalTime = null
        separationTime = null
        lastSampleTime = null
        lastBusTime = -1L
    }

    // 새 버스 위치만 사용해 접근과 분리 상태가 지속되는지 확인한다.
    fun update(userToStop: Float, busToStop: Float, userToBus: Float, now: Long, busTime: Long): Boolean {
        if (listOf(userToStop, busToStop, userToBus).any { !it.isFinite() || it < 0 }) {
            reset()
            return false
        }
        val previous = lastSampleTime
        if (previous != null && (now < previous || now - previous > MAX_GAP_MS)) reset()
        if (busTime <= lastBusTime) return false
        lastBusTime = busTime
        lastSampleTime = now

        if (userToStop <= ARRIVAL_METERS && busToStop <= ARRIVAL_METERS && userToBus <= ARRIVAL_METERS) {
            arrivalTime = now
            separationTime = null
            return false
        }
        val arrival = arrivalTime ?: return false
        if (now - arrival > ARRIVAL_TIMEOUT_MS || userToStop > USER_STOP_METERS) {
            reset()
            return false
        }
        if (busToStop < BUS_DEPARTURE_METERS || userToBus < SEPARATION_METERS) {
            separationTime = null
            return false
        }
        val separated = separationTime
        if (separated == null) {
            separationTime = now
            return false
        }
        return now - separated >= CONFIRM_TIME_MS
    }
}
