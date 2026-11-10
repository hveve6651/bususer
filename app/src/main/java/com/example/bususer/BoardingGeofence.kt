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

// 예약 버튼을 누르는 시점에 승차 정류장 중심의 원형 범위를 검사한다.
class BoardingGeofence(private val activity: Activity) {
    companion object {
        // false로 바꾸면 위치 권한 요청과 100m 제한을 모두 건너뛴다.
        const val ENABLED = false
        const val RADIUS_METERS = 100f
        private const val REQUEST_LOCATION = 3001
        private const val TIMEOUT_MS = 20000L
        private const val MAX_AGE_MS = 10000L
        private const val MAX_ACCURACY_METERS = 50f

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

    fun onRequestPermissionsResult(requestCode: Int): Boolean {
        if (requestCode != REQUEST_LOCATION) return false
        if (resultCallback != null) {
            if (hasPrecisePermission()) requestLocation()
            else finish(false, R.string.boarding_geofence_permission_required)
        }
        return true
    }

    private fun hasPrecisePermission() =
        activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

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
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit

                @Deprecated("Deprecated in Android")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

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

    private fun message(resId: Int) {
        Toast.makeText(activity, resId, Toast.LENGTH_LONG).show()
    }
}
