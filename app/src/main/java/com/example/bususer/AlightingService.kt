package com.example.bususer

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import java.util.concurrent.Executors

// 탑승 중에만 화면과 독립적으로 위치를 확인하고, 하차가 의심되면 확인 알림을 보낸다.
class AlightingService : Service() {
    companion object {
        private const val TRACKING_CHANNEL = "ride_tracking"
        private const val QUESTION_CHANNEL = "ride_alighting_question"
        private const val TRACKING_ID = 5101
        private const val QUESTION_ID = 5102
        private const val REFRESH_MS = 5_000L
        var statusRes: Int = R.string.ride_auto_waiting
            private set

        // 다른 차량, 환승 구간, 하차 정류장의 감지 결과를 구분한다.
        internal fun rideKey(ride: ReservationStore.Reservation): String =
            listOf(ride.id, ride.rideVehicleId, ride.completedRideLegs,
                ride.rideAlightingStopId, ride.rideAlightingStopOrder).joinToString(":")

        // 현재 탑승에 해당하는 미확인 감지 결과만 화면에 전달한다.
        fun pendingStop(context: Context, ride: ReservationStore.Reservation): String? {
            val prefs = ReservationStore.preferences(context)
            if (prefs.getString("alighting_pending_key", null) != rideKey(ride)) return null
            return prefs.getString("alighting_pending_stop", null)
        }

        // 사용자가 확인한 질문을 지우되 같은 정류장의 반복 알림은 막는다.
        fun dismissQuestion(context: Context) {
            ReservationStore.preferences(context).edit {
                remove("alighting_pending_key")
                remove("alighting_pending_stop")
            }
            context.getSystemService(NotificationManager::class.java).cancel(QUESTION_ID)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val detector = AlightingDetector()
    private val manager by lazy { getSystemService(LocationManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var wakeLock: PowerManager.WakeLock? = null
    private var userLocation: Location? = null
    private var lastLocationTime = -1L
    private var currentKey = ""
    private var owner: String? = null
    private var routeId = ""
    private var stops: List<BusAPI.RouteStop> = emptyList()
    private var previousOrder = -1
    private var started = false
    private var destroyed = false
    private val locationListener = object : LocationListener {
        // 화면이 꺼져 있어도 서비스가 최신 사용자 위치를 보관한다.
        override fun onLocationChanged(location: Location) { userLocation = location }
    }
    private val refresh = object : Runnable {
        // 요청이 끝난 뒤 다음 조회를 예약해 중복 요청을 막는다.
        override fun run() { loadVehicle() }
    }

    // 알림 채널을 준비한다.
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notifications.createNotificationChannel(NotificationChannel(
                TRACKING_CHANNEL, getString(R.string.ride_tracking_channel), NotificationManager.IMPORTANCE_LOW))
            notifications.createNotificationChannel(NotificationChannel(
                QUESTION_CHANNEL, getString(R.string.ride_question_channel), NotificationManager.IMPORTANCE_HIGH))
        }
    }

    // 화면이 보일 때 시작하며, 같은 서비스 시작 요청은 중복 처리하지 않는다.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ride = runCatching { ReservationStore.activeRide(this) }.getOrNull()
        if (!AlightingDetector.ENABLED || ride == null ||
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(TRACKING_ID, notification(ride, false))
            if (!started) {
                owner = AuthAPI.reservationOwner(this)
                startLocation()
                started = true
                handler.post(refresh)
            }
        } catch (_: RuntimeException) {
            statusRes = R.string.ride_service_failed
            stopSelf()
        }
        return START_STICKY
    }

    // 위치 갱신과 화면 꺼짐 중 필요한 CPU 사용을 탑승 시간에만 유지한다.
    @SuppressLint("MissingPermission")
    private fun startLocation() {
        for (provider in manager.allProviders) {
            if (provider == LocationManager.GPS_PROVIDER || provider == LocationManager.NETWORK_PROVIDER) {
                manager.requestLocationUpdates(provider, 2000L, 0f, locationListener)
            }
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:alighting").apply {
                setReferenceCounted(false)
                acquire(10 * 60_000L)
            }
    }

    // 현재 계정과 탑승 상태를 확인하고 실제 버스 위치를 조회한다.
    private fun loadVehicle() {
        val ride = runCatching { ReservationStore.activeRide(this) }.getOrNull()
        if (ride == null || runCatching { AuthAPI.reservationOwner(this) }.getOrNull() != owner) {
            stopSelf()
            return
        }
        // 장시간 탑승도 지원하되, 서비스가 멈추면 잠금이 자동 만료된다.
        wakeLock?.acquire(10 * 60_000L)
        val key = rideKey(ride)
        if (key != currentKey) {
            val prefs = ReservationStore.preferences(this)
            if (prefs.getString("alighting_target_key", null) != key) {
                dismissQuestion(this)
                prefs.edit {
                    putString("alighting_target_key", key)
                    remove("alighting_prompted_key")
                }
            }
            currentKey = key
            detector.reset()
            lastLocationTime = -1L
            previousOrder = -1
        }
        executor.execute {
            val result = runCatching {
                val currentStops = if (routeId == ride.rideRouteId && stops.isNotEmpty()) stops
                    else BusAPI.getRouteStops(ride.rideRouteId)
                val bus = BusAPI.getRouteBusLocations(ride.rideRouteId, forceRefresh = true)
                    .firstOrNull { it.vehicleId == ride.rideVehicleId }
                currentStops to bus
            }
            handler.post {
                if (destroyed) return@post
                val current = runCatching { ReservationStore.activeRide(this) }.getOrNull()
                if (current == null || runCatching { AuthAPI.reservationOwner(this) }.getOrNull() != owner) {
                    stopSelf()
                    return@post
                }
                // 조회 중 정류장을 변경했거나 하차했다면 이전 결과를 버린다.
                if (rideKey(current) == key) {
                    result.fold({ (currentStops, bus) ->
                        routeId = ride.rideRouteId
                        stops = currentStops
                        detectAlighting(current, bus)
                    }, {
                        detector.reset()
                        statusRes = R.string.ride_auto_waiting
                    })
                }
                handler.postDelayed(refresh, REFRESH_MS)
            }
        }
    }

    // 신선하고 정확한 사용자·버스 위치만 비교해 하차 후보를 찾는다.
    private fun detectAlighting(ride: ReservationStore.Reservation, bus: BusAPI.RouteBusLocation?) {
        val index = if (bus == null) -1 else RideTracking.currentStopIndex(stops, bus, previousOrder)
        if (index >= 0) previousOrder = stops[index].order
        val target = RideTracking.alightingTarget(ride, stops, index)
        val user = userLocation
        val busTime = RideTracking.parseBusTime(bus?.updatedAt.orEmpty())
        val userAge = if (user == null) Long.MAX_VALUE else
            (SystemClock.elapsedRealtimeNanos() - user.elapsedRealtimeNanos) / 1_000_000
        val busAge = if (busTime == null) Long.MAX_VALUE else System.currentTimeMillis() - busTime
        if (user == null || bus == null || target?.latitude == null || target.longitude == null ||
            bus.latitude == null || bus.longitude == null || busTime == null ||
            !user.hasAccuracy() || !user.accuracy.isFinite() || user.accuracy !in 0f..30f ||
            userAge !in 0..15_000 || busAge !in 0..30_000 || kotlin.math.abs(user.time - busTime) > 20_000 ||
            !validPoint(user.latitude, user.longitude) || !validPoint(bus.latitude, bus.longitude) ||
            !validPoint(target.latitude, target.longitude)) {
            detector.reset()
            statusRes = R.string.ride_auto_waiting
            return
        }
        statusRes = R.string.ride_auto_active
        if (user.elapsedRealtimeNanos <= lastLocationTime) return
        lastLocationTime = user.elapsedRealtimeNanos
        val prefs = ReservationStore.preferences(this)
        val key = rideKey(ride)
        if (prefs.getString("alighting_prompted_key", null) == key) return
        val detected = detector.update(
            BusAPI.distanceMeters(user.latitude, user.longitude, target.latitude, target.longitude),
            BusAPI.distanceMeters(bus.latitude, bus.longitude, target.latitude, target.longitude),
            BusAPI.distanceMeters(user.latitude, user.longitude, bus.latitude, bus.longitude),
            SystemClock.elapsedRealtime(), busTime)
        if (!detected) return
        prefs.edit {
            putString("alighting_prompted_key", key)
            putString("alighting_pending_key", key)
            putString("alighting_pending_stop", target.name)
        }
        // 알림을 허용하지 않았어도 앱 복귀 시 저장된 확인 질문을 표시한다.
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notifications.notify(QUESTION_ID, notification(ride, true))
        }
    }

    // 잘못된 좌표가 거리 계산에 들어가지 않도록 검사한다.
    private fun validPoint(lat: Double, lng: Double) =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0

    // 잠금 화면에서는 알림만 표시하고, 사용자가 누르면 탑승 화면에서 확인한다.
    private fun notification(ride: ReservationStore.Reservation, question: Boolean): Notification {
        val intent = RideActivity.createIntent(this, ride.id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pendingIntent = PendingIntent.getActivity(this, 5100, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, if (question) QUESTION_CHANNEL else TRACKING_CHANNEL)
            .setSmallIcon(R.drawable.ic_ride_notification)
            .setContentTitle(getString(if (question) R.string.ride_auto_question else R.string.ride_tracking_title))
            .setContentText(getString(if (question) R.string.ride_question_notification else R.string.ride_tracking_message))
            .setContentIntent(pendingIntent)
            .setOngoing(!question)
            .setAutoCancel(question)
            .setOnlyAlertOnce(true)
            .setPriority(if (question) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setCategory(if (question) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
    }

    // 이 서비스는 화면 연결 없이 시작과 종료 요청만 받는다.
    override fun onBind(intent: Intent?): IBinder? = null

    // 하차하거나 서비스가 종료되면 위치·작업·알림·CPU 잠금을 모두 정리한다.
    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        runCatching { manager.removeUpdates(locationListener) }
        wakeLock?.let { if (it.isHeld) it.release() }
        notifications.cancel(QUESTION_ID)
        stopForeground(STOP_FOREGROUND_REMOVE)
        statusRes = R.string.ride_auto_waiting
        super.onDestroy()
    }
}
