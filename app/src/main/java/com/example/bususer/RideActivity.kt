package com.example.bususer

import android.Manifest
import android.content.pm.PackageManager
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.example.bususer.ReservationStore.BoardingStatus
import com.skt.Tmap.TMapMarkerItem
import com.skt.Tmap.TMapPoint
import com.skt.Tmap.TMapView
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

// 승차 중에는 화면 이동 메뉴 없이 선택한 차량의 위치와 하차 동작만 보여준다.
class RideActivity : AppCompatActivity() {
    companion object {
        private const val EXTRA_RESERVATION = "reservationId"
        private const val REFRESH_MS = 5_000L
        // 이 화면으로 이동할 때 전달할 정보를 만든다.
        fun createIntent(context: Context, id: String) =
            Intent(context, RideActivity::class.java).putExtra(EXTRA_RESERVATION, id)
    }

    private var locationPermissionAsked = false
    private var notificationPermissionAsked = false
    private var alightingDialog: AlertDialog? = null

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var reservation: ReservationStore.Reservation
    private lateinit var status: TextView
    private lateinit var nextText: TextView
    private lateinit var alightButton: Button
    private lateinit var plannedButton: Button
    private var plannedStopName = ""
    private var boardingStopName = ""
    private var routePaths: Map<String, List<RouteAPI.Point>> = emptyMap()
    private var displayedSection = ""
    private var map: TMapView? = null
    private var mapCentered = false
    private val busIcon by lazy { createMapMarkerIcon(getString(R.string.ride_bus_marker), Color.rgb(33, 99, 197)) }
    private val stopIcon by lazy { createMapMarkerIcon(getString(R.string.ride_stop_marker), Color.rgb(174, 73, 45)) }
    private var stops: List<BusAPI.RouteStop> = emptyList()
    private var nextStop: BusAPI.RouteStop? = null
    private var currentStopIndex = -1
    private var previousOrder = -1
    private var changingStop = false
    private var loading = false
    private var active = false
    private var generation = 0
    private var totalLegs = 1
    private var loadedRoute = false
    private val refresh = object : Runnable {
        // 예약된 주기에 맞춰 실시간 정보를 갱신한다.
        override fun run() {
            if (!active) return
            showAlightingQuestion()
            loadVehicle()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    // 화면을 생성하고 데이터와 버튼 동작을 준비한다.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationPermissionAsked = savedInstanceState?.getBoolean("notification_permission_asked") ?: false
        locationPermissionAsked = savedInstanceState?.getBoolean("location_permission_asked") ?: false
        setContentView(R.layout.activity_ride)
        status = findViewById(R.id.rideStatus)
        nextText = findViewById(R.id.rideNextStop)
        alightButton = findViewById(R.id.rideAlight)
        plannedButton = findViewById(R.id.rideConfirmPlanned)
        try {
            val id = intent.getStringExtra(EXTRA_RESERVATION)
            reservation = ReservationStore.getAll(this).firstOrNull { it.id == id }
                ?: error(getString(R.string.local_reservation_detail_missing))
            check(reservation.pendingPaymentLeg > 0 ||
                (reservation.boardingStatus == BoardingStatus.BOARDED && reservation.rideVehicleId.isNotBlank()))
            val legs = ReservationStore.rideLegs(reservation)
            totalLegs = legs.size
            val leg = legs.getOrNull(if (reservation.pendingPaymentLeg > 0) reservation.pendingPaymentLeg - 1 else reservation.completedRideLegs) ?: error(getString(R.string.ride_leg_missing))
            findViewById<TextView>(R.id.rideTitle).text = getString(R.string.ride_title, leg.routeNumber)
            findViewById<TextView>(R.id.rideVehicle).text = getString(R.string.ride_vehicle, reservation.rideVehicleNumber)
            boardingStopName = leg.from
            plannedStopName = leg.to
            findViewById<TextView>(R.id.ridePlan).text = getString(R.string.ride_plan, leg.from, leg.to)
        } catch (_: Exception) {
            showMessage(R.string.local_reservation_state_changed)
            finish()
            return
        }
        try {
            map = TMapView(this).also {
                it.setSKTMapApiKey(TmapAPI.TMAP_API_KEY)
                it.setZoomLevel(15)
                findViewById<FrameLayout>(R.id.rideMap).addView(it)
            }
        } catch (_: Exception) {
            findViewById<TextView>(R.id.rideMapNotice).setText(R.string.destination_map_error)
        }
        alightButton.setOnClickListener { handleAlighting() }
        updateAlighting()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // 탑승 중에는 먼저 하차 처리를 하도록 안내한다.
            override fun handleOnBackPressed() {
                if (reservation.boardingStatus == BoardingStatus.BOARDED) showMessage(R.string.ride_finish_first)
                else finish()
            }
        })
    }

    // 화면이 보일 때 실시간 정보 갱신을 시작한다.
    override fun onStart() {
        super.onStart()
        if (!::reservation.isInitialized || isFinishing) return
        active = reservation.boardingStatus == BoardingStatus.BOARDED
        if (!active) {
            showPaymentButton()
            return
        }
        // 이전에 전송하지 못한 중도 하차 예약은 앱으로 돌아왔을 때 다시 전송한다.
        ReservationSync.sync(this)
        handler.post(refresh)
    }

    // 화면이 보이지 않을 때 진행 중인 갱신이나 위치 확인을 정리한다.
    override fun onStop() {
        active = false
        alightingDialog?.dismiss()
        alightingDialog = null
        generation++
        loading = false
        handler.removeCallbacks(refresh)
        super.onStop()
    }

    // 탑승 차량의 최신 위치와 정류장 정보를 조회한다.
    private fun loadVehicle() {
        if (loading) return
        loading = true
        val requestGeneration = generation
        findViewById<View>(R.id.rideProgress).visibility = View.VISIBLE
        executor.execute {
            val result = runCatching {
                val currentStops = if (loadedRoute) stops else BusAPI.getRouteStops(reservation.rideRouteId)
                val paths = if (loadedRoute) routePaths else runCatching {
                    BusAPI.getRoutePath(reservation.rideRouteId)
                }.getOrDefault(emptyMap())
                val bus = BusAPI.getRouteBusLocations(reservation.rideRouteId, forceRefresh = true)
                    .firstOrNull { it.vehicleId == reservation.rideVehicleId }
                Triple(currentStops, paths, bus)
            }
            runOnUiThread {
                if (!active || isDestroyed || isFinishing || generation != requestGeneration) return@runOnUiThread
                loading = false
                findViewById<View>(R.id.rideProgress).visibility = View.GONE
                result.fold({ (currentStops, paths, bus) ->
                    stops = currentStops
                    routePaths = paths
                    loadedRoute = currentStops.isNotEmpty() && paths.isNotEmpty()
                    showVehicle(bus)
                }, { error ->
                    clearLiveLocation()
                    status.text = getString(R.string.ride_location_error, error.message.orEmpty())
                    updateAlighting()
                })
            }
        }
    }

    // 현재 버스의 승차부터 하차 예정 정류장까지 운행 방향에 맞춰 표시한다.
    private fun drawRideSection() {
        val view = map ?: return
        val changed = reservation.rideAlightingStopId.isNotBlank()
        val destinationName = if (changed) reservation.rideAlightingStopName else plannedStopName
        findViewById<TextView>(R.id.ridePlan).text =
            getString(R.string.ride_plan, boardingStopName, destinationName)
        val section = RideTracking.rideSection(
            stops, stops.getOrNull(currentStopIndex)?.direction,
            if (reservation.routeSnapshot.isBlank()) reservation.boardingStopId else "", boardingStopName,
            if (changed) reservation.rideAlightingStopId
            else if (reservation.routeSnapshot.isBlank())
                reservation.originalAlightingStopId.ifBlank { reservation.alightingStopId } else "",
            destinationName, if (changed) reservation.rideAlightingStopOrder else -1
        )
        val direction = section.firstOrNull()?.direction
        val points = if (direction == null) emptyList() else RideTracking.sectionPath(
            routePaths[direction].orEmpty(), stops.filter { it.direction == direction }, section
        )
        val key = section.joinToString { it.order.toString() } + ":" + points.hashCode()
        try {
            // 정류장이나 경로가 바뀔 때만 선을 다시 그린다.
            if (displayedSection != key) {
                view.removeAllTMapPolyLine()
                if (points.size >= 2) {
                    view.addRouteLine("ride_route", points, Color.rgb(33, 99, 197), 6f)
                    view.showRoutePoints(points.map { TMapPoint(it.latitude, it.longitude) })
                    mapCentered = true
                }
                displayedSection = key
            }
            findViewById<TextView>(R.id.rideMapNotice).setText(
                if (points.size < 2) R.string.ride_map_points_only else R.string.ride_map_legend)
            // 실시간 마커를 지워도 승하차 위치는 다시 표시한다.
            view.removeMarkerItem("ride_start")
            view.removeMarkerItem("ride_end")
            section.firstOrNull()?.let { stop ->
                if (stop.latitude != null && stop.longitude != null)
                    addMarker("ride_start", stop.latitude, stop.longitude,
                        getString(R.string.ride_boarding_marker, stop.name))
            }
            section.lastOrNull()?.let { stop ->
                if (stop.latitude != null && stop.longitude != null)
                    addMarker("ride_end", stop.latitude, stop.longitude,
                        getString(R.string.ride_alighting_marker, stop.name))
            }
        } catch (_: Exception) {
            findViewById<TextView>(R.id.rideMapNotice).setText(R.string.destination_map_error)
        }
    }

    // 탑승 차량의 위치와 다음 정류장을 표시한다.
    private fun showVehicle(bus: BusAPI.RouteBusLocation?) {
        if (bus == null || !RideTracking.isFresh(bus.updatedAt) || bus.latitude == null || bus.longitude == null) {
            clearLiveLocation()
            drawRideSection()
            status.setText(R.string.ride_location_unavailable)
            updateAlighting()
            return
        }
        val index = RideTracking.currentStopIndex(stops, bus, previousOrder)
        currentStopIndex = index
        nextStop = RideTracking.nextStop(stops, index)
        if (index >= 0) previousOrder = stops[index].order
        status.text = getString(R.string.ride_live_status, bus.directionName, bus.updatedAt,
            stops.getOrNull(index)?.name ?: getString(R.string.ride_stop_unknown))
        try {
            map?.let { view ->
                view.removeAllMarkerItem()
                addMarker("ride_bus", bus.latitude, bus.longitude,
                    getString(R.string.ride_vehicle, bus.vehicleNumber))
                drawRideSection()
                // 처음에만 차량 위치로 이동해, 이후에는 지도 위에서 마커가 움직이도록 한다.
                if (!mapCentered) {
                    view.setCenterPoint(bus.longitude, bus.latitude)
                    mapCentered = true
                }
                val displayStop = if (reservation.rideAlightingStopId.isNotBlank()) {
                    stops.firstOrNull { it.order == reservation.rideAlightingStopOrder }
                } else nextStop
                displayStop?.let { stop ->
                    if (stop.latitude != null && stop.longitude != null)
                        addMarker("ride_next", stop.latitude, stop.longitude, getString(
                            if (reservation.rideAlightingStopId.isNotBlank()) R.string.ride_reserved_stop else R.string.ride_next_stop,
                            stop.name
                        ))
                }
                view.invalidate()
            }
        } catch (_: Exception) {
            findViewById<TextView>(R.id.rideMapNotice).setText(R.string.destination_map_error)
        }
        updateAlighting()
        showAlightingQuestion()
    }

    // 차량이나 정류장 마커를 지도에 추가한다.
    private fun addMarker(id: String, lat: Double, lng: Double, title: String) {
        map?.addMarkerItem(id, TMapMarkerItem().apply {
            setTMapPoint(TMapPoint(lat, lng))
            setName(title)
            setIcon(if (id == "ride_bus") busIcon else stopIcon)
            setPosition(0.5f, 0.5f)
            setVisible(TMapMarkerItem.VISIBLE)
            setCanShowCallout(true)
            setCalloutTitle(title)
        })
    }

    // 오래된 실시간 위치 표시를 지운다.
    private fun clearLiveLocation() {
        nextStop = null
        findViewById<TextView>(R.id.rideAutoStatus).setText(R.string.ride_auto_waiting)
        currentStopIndex = -1
        runCatching { map?.removeAllMarkerItem() }
    }

    // 현재 위치에 맞게 하차 안내와 버튼 상태를 갱신한다.
    private fun updateAlighting() {
        if (reservation.boardingStatus != BoardingStatus.BOARDED) {
            showPaymentButton()
            return
        }
        val reserved = reservation.rideAlightingStopId.isNotBlank()
        nextText.text = if (reserved) getString(R.string.ride_reserved_stop, reservation.rideAlightingStopName)
            else nextStop?.let { getString(R.string.ride_next_stop, it.name) } ?: getString(R.string.ride_next_unknown)
        alightButton.setText(R.string.ride_reserve_alighting)
        plannedButton.visibility = View.VISIBLE
        plannedButton.setOnClickListener {
            alightingDialog?.dismiss()
            alightingDialog = null
            val name = if (reserved) reservation.rideAlightingStopName else plannedStopName
            AlertDialog.Builder(this)
                .setMessage(getString(R.string.ride_confirm_planned_message, name))
                .setPositiveButton(R.string.ride_confirm_alighting) { _, _ -> completeAlighting(early = reserved) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        alightButton.isEnabled = !changingStop && RideTracking.changeableStops(stops, currentStopIndex).isNotEmpty()
    }

    // 다다음 정류장부터 같은 운행 방향의 하차 정류장을 선택한다.
    private fun handleAlighting() {
        val candidates = RideTracking.changeableStops(stops, currentStopIndex)
        if (candidates.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(R.string.ride_reserve_alighting)
            .setItems(candidates.map { stop ->
                val remaining = stops.indexOf(stop) - currentStopIndex
                val current = detectionTarget()
                val selected = current?.id == stop.id && current.order == stop.order
                getString(R.string.ride_stop_choice, stop.name, remaining) +
                    if (selected) getString(R.string.ride_stop_current) else ""
            }.toTypedArray()) { _, selected ->
                val stop = candidates[selected]
                val planned = plannedAlightingStop()
                val restore = planned?.id == stop.id && planned.order == stop.order
                val message = if (restore) R.string.ride_restore_plan
                    else if (reservation.completedRideLegs + 1 < totalLegs) R.string.ride_change_ends_transfer
                    else R.string.ride_change_confirm
                AlertDialog.Builder(this)
                    .setMessage(getString(message, stop.name))
                    .setPositiveButton(android.R.string.ok) { _, _ -> changeAlightingStop(stop, restore) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // 선택 중 버스가 이동했을 수 있으므로 최신 위치로 선택 가능 여부를 다시 검사한다.
    private fun changeAlightingStop(stop: BusAPI.RouteStop, restorePlanned: Boolean) {
        if (changingStop) return
        changingStop = true
        plannedButton.isEnabled = false
        alightButton.isEnabled = false
        executor.execute {
            val result = runCatching {
                val bus = BusAPI.getRouteBusLocations(reservation.rideRouteId, forceRefresh = true)
                    .firstOrNull { it.vehicleId == reservation.rideVehicleId }
                    ?: error(getString(R.string.ride_location_unavailable))
                check(RideTracking.isFresh(bus.updatedAt)) { getString(R.string.ride_location_unavailable) }
                val index = RideTracking.currentStopIndex(stops, bus, previousOrder)
                check(RideTracking.changeableStops(stops, index).any { it.id == stop.id && it.order == stop.order }) {
                    getString(R.string.ride_stop_too_close)
                }
                check(ReservationStore.reserveAlighting(this, reservation.id, reservation.rideVehicleId, stop, restorePlanned) { error ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) showMessage(
                            if (error == null) R.string.ride_alighting_synced else R.string.ride_alighting_sync_pending)
                    }
                })
                ReservationStore.getAll(this).first { it.id == reservation.id }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                changingStop = false
                plannedButton.isEnabled = true
                result.fold({ updated ->
                    reservation = updated
                    runCatching { map?.removeMarkerItem("ride_next") }
                    drawRideSection()
                    AlightingService.dismissQuestion(this)
                    alightingDialog?.dismiss()
                    alightingDialog = null
                    showMessage(R.string.ride_alighting_reserved)
                }, { error -> showMessage(error.message ?: getString(R.string.local_reservation_state_failed)) })
                updateAlighting()
            }
        }
    }

    // 하차를 기록하고 다음 이동 단계로 진행한다.
    private fun completeAlighting(early: Boolean) {
        try {
            check(ReservationStore.alightVehicle(this, reservation.id, reservation.rideVehicleId, totalLegs, early))
            AlightingService.dismissQuestion(this)
            stopService(Intent(this, AlightingService::class.java))
            reservation = ReservationStore.getAll(this).first { it.id == reservation.id }
            active = false
            generation++
            handler.removeCallbacks(refresh)
            showMessage(R.string.local_reservation_alighting_confirmed)
            showPaymentButton()
        } catch (_: Exception) {
            showMessage(R.string.local_reservation_state_failed)
            updateAlighting()
        }
    }

    // 하차 기록 후에는 위치 감지 대신 결제 또는 다음 구간 버튼을 표시한다.
    private fun showPaymentButton() {
        findViewById<View>(R.id.rideProgress).visibility = View.GONE
        findViewById<View>(R.id.rideAutoStatus).visibility = View.GONE
        alightButton.visibility = View.GONE
        nextText.setText(R.string.local_reservation_alighting_done)
        status.setText(if (reservation.pendingPaymentLeg > 0) R.string.payment_after_alighting else R.string.payment_complete)
        plannedButton.isEnabled = true
        plannedButton.setText(when {
            reservation.pendingPaymentLeg > 0 -> R.string.payment_open
            reservation.boardingStatus == BoardingStatus.RESERVED -> R.string.payment_next_bus
            else -> R.string.payment_finish
        })
        plannedButton.setOnClickListener {
            if (reservation.pendingPaymentLeg > 0) PaymentActivity.open(this, reservation, plannedButton)
            else {
                if (reservation.boardingStatus == BoardingStatus.RESERVED)
                    startActivity(BusRouteActivity.createBoardingIntent(this, reservation.id))
                finish()
            }
        }
    }

    // 화면이 사용자에게 보일 때 위치 서비스를 시작한다.
    override fun onResume() {
        super.onResume()
        if (!::reservation.isInitialized || isFinishing) return
        reservation = ReservationStore.getAll(this).firstOrNull { it.id == reservation.id } ?: run {
            finish()
            return
        }
        if (reservation.boardingStatus != BoardingStatus.BOARDED) {
            showPaymentButton()
            return
        }
        startAlightingService()
        showAlightingQuestion()
    }

    // 위치와 알림 권한을 차례로 요청하고 탑승 중 위치 서비스를 시작한다.
    private fun startAlightingService() {
        if (!AlightingDetector.ENABLED) return
        val label = findViewById<TextView>(R.id.rideAutoStatus)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            label.setText(R.string.ride_auto_permission)
            if (!locationPermissionAsked) {
                locationPermissionAsked = true
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION), 4201)
            }
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !notificationPermissionAsked) {
            notificationPermissionAsked = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4202)
            return
        }
        try {
            val intent = Intent(this, AlightingService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        } catch (_: RuntimeException) {
            label.setText(R.string.ride_service_failed)
        }
    }

    // 권한 선택을 마치면 화면이 열려 있는 동안 서비스를 시작한다.
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if ((requestCode == 4201 || requestCode == 4202) && active) startAlightingService()
    }

    // 현재 진행 방향에서 목적 정류장을 하나로 특정할 수 있을 때만 감지한다.
    private fun detectionTarget(): BusAPI.RouteStop? {
        return RideTracking.alightingTarget(reservation, stops, currentStopIndex)
    }

    // 변경 전 경로의 하차 정류장을 같은 운행 방향에서 찾는다.
    private fun plannedAlightingStop(): BusAPI.RouteStop? {
        return RideTracking.alightingTarget(reservation, stops, currentStopIndex, plannedOnly = true)
    }

    // 서비스가 보관한 감지 결과를 앱 화면에서 한 번 확인한다.
    private fun showAlightingQuestion() {
        if (!active || changingStop || !::reservation.isInitialized) return
        val label = findViewById<TextView>(R.id.rideAutoStatus)
        label.setText(when {
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ->
                R.string.ride_auto_permission
            !NotificationManagerCompat.from(this).areNotificationsEnabled() -> R.string.ride_notification_permission
            else -> AlightingService.statusRes
        })
        if (alightingDialog != null) return
        val stopName = AlightingService.pendingStop(this, reservation) ?: return
        alightingDialog = AlertDialog.Builder(this)
            .setTitle(R.string.ride_auto_question)
            .setMessage(getString(R.string.ride_auto_message, stopName))
            .setPositiveButton(R.string.ride_confirm_alighting) { _, _ ->
                completeAlighting(reservation.rideAlightingStopId.isNotBlank())
            }
            .setNegativeButton(R.string.ride_auto_no) { _, _ -> AlightingService.dismissQuestion(this) }
            .setOnCancelListener { AlightingService.dismissQuestion(this) }
            .setOnDismissListener { alightingDialog = null }
            .show()
    }

    // 화면 회전 시 같은 권한 요청을 반복하지 않도록 저장한다.
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("notification_permission_asked", notificationPermissionAsked)
        outState.putBoolean("location_permission_asked", locationPermissionAsked)
        super.onSaveInstanceState(outState)
    }

    // 화면 종료 시 작업과 콜백을 정리한다.
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        super.onDestroy()
    }
}

// 순환 노선의 같은 정류장도 운행 방향을 확인해 다음 정류장을 계산한다.
object RideTracking {
    // 화면과 서비스가 같은 운행 방향 및 변경 정류장을 기준으로 판단한다.
    fun alightingTarget(ride: ReservationStore.Reservation, stops: List<BusAPI.RouteStop>,
                        currentIndex: Int, plannedOnly: Boolean = false): BusAPI.RouteStop? {
        if (!plannedOnly && ride.rideAlightingStopId.isNotBlank()) {
            return stops.singleOrNull {
                it.id == ride.rideAlightingStopId && it.order == ride.rideAlightingStopOrder
            }
        }
        if (ride.routeSnapshot.isBlank() && ride.rideAlightingStopId.isNotBlank() &&
            ride.originalAlightingStopName.isBlank()) return null
        val direction = stops.getOrNull(currentIndex)?.direction ?: return null
        val plannedName = runCatching {
            ReservationStore.rideLegs(ride).getOrNull(ride.completedRideLegs)?.to
        }.getOrNull() ?: return null
        return stops.filter { it.direction == direction }.singleOrNull {
            if (ride.routeSnapshot.isBlank()) it.id == ride.originalAlightingStopId.ifBlank { ride.alightingStopId }
            else it.name.trim() == plannedName.trim()
        }
    }

    // 방향과 정류장 ID를 우선 사용하고, 구간이 하나로 정해질 때만 반환한다.
    fun rideSection(stops: List<BusAPI.RouteStop>, direction: String?,
                    boardingId: String, boardingName: String,
                    alightingId: String, alightingName: String,
                    alightingOrder: Int = -1): List<BusAPI.RouteStop> {
        val starts = stops.indices.filter { index ->
            val stop = stops[index]
            (direction == null || stop.direction == direction) &&
                if (boardingId.isNotBlank()) stop.id == boardingId else stop.name.trim() == boardingName.trim()
        }
        val ends = stops.indices.filter { index ->
            val stop = stops[index]
            (alightingOrder < 0 || stop.order == alightingOrder) &&
                if (alightingId.isNotBlank()) stop.id == alightingId else stop.name.trim() == alightingName.trim()
        }
        val matches = starts.flatMap { start ->
            ends.filter { end -> end > start &&
                stops.subList(start, end + 1).all { it.direction == stops[start].direction }
            }.map { end -> start..end }
        }
        val range = matches.singleOrNull() ?: return emptyList()
        return stops.slice(range)
    }

    // 순환 노선도 정류장 순서대로 도로 좌표를 찾은 뒤 탑승 구간만 잘라낸다.
    fun sectionPath(path: List<RouteAPI.Point>, directionStops: List<BusAPI.RouteStop>,
                    section: List<BusAPI.RouteStop>): List<RouteAPI.Point> {
        if (path.size < 2 || section.size < 2) return emptyList()
        var previousIndex = 0
        var startIndex = -1
        for (stop in directionStops) {
            val lat = stop.latitude
            val lng = stop.longitude
            if (lat == null || lng == null) {
                if (stop == section.first() || stop == section.last()) return emptyList()
                continue
            }
            // 경도 간격은 위도에 따라 달라지므로 미터로 환산해 비교한다.
            val longitudeScale = kotlin.math.cos(Math.toRadians(lat))
            fun distanceSquared(point: RouteAPI.Point): Double {
                val dy = (point.latitude - lat) * 111_320
                val dx = (point.longitude - lng) * 111_320 * longitudeScale
                return dx * dx + dy * dy
            }
            val index = (previousIndex until path.size).minByOrNull { distanceSquared(path[it]) }
                ?: return emptyList()
            // 도로 좌표와 크게 떨어진 정류장이 있으면 잘못된 선을 표시하지 않는다.
            if (distanceSquared(path[index]) > 300.0 * 300.0) return emptyList()
            previousIndex = index
            if (stop == section.first()) startIndex = index
            if (stop == section.last()) {
                return if (startIndex >= 0 && index > startIndex) path.subList(startIndex, index + 1)
                    else emptyList()
            }
        }
        return emptyList()
    }

    // 현재 정류장 다음 두 번째 정류장부터 같은 방향의 후보를 반환한다.
    fun changeableStops(stops: List<BusAPI.RouteStop>, currentIndex: Int): List<BusAPI.RouteStop> {
        val current = stops.getOrNull(currentIndex) ?: return emptyList()
        return stops.drop(currentIndex + 1).takeWhile { it.direction == current.direction }.drop(1)
    }

    // 차량 위치와 운행 방향으로 현재 정류장 순서를 찾는다.
    fun currentStopIndex(stops: List<BusAPI.RouteStop>, bus: BusAPI.RouteBusLocation,
                         previousOrder: Int = -1): Int {
        var indices = stops.indices.filter { stops[it].id == bus.nodeId }
        if (indices.isEmpty()) return -1
        // 각 운행 방향의 마지막 정류장 이름을 버스가 알려 준 방면과 비교한다.
        val stopsByDirection = stops.groupBy { it.direction }
        val directions = mutableListOf<String>()
        for ((direction, directionStops) in stopsByDirection) {
            val lastStopName = directionStops.lastOrNull()?.name?.trim()
            if (lastStopName == bus.directionName.trim()) {
                directions.add(direction)
            }
        }
        if (directions.size == 1) {
            indices = indices.filter { stops[it].direction in directions }
        }
        if (indices.size == 1) return indices.first()
        // 방향을 확정할 수 없으면 임의의 다음 정류장을 안내하지 않는다.
        if (previousOrder > 0) {
            return indices.filter { stops[it].order >= previousOrder }.minByOrNull { stops[it].order } ?: -1
        }
        return -1
    }

    // 같은 운행 방향에 있는 다음 정류장을 찾는다.
    fun nextStop(stops: List<BusAPI.RouteStop>, index: Int): BusAPI.RouteStop? {
        val current = stops.getOrNull(index) ?: return null
        val next = stops.getOrNull(index + 1) ?: return null
        if (next.direction != current.direction) {
            return null
        }
        return next
    }

    // 차량 위치의 갱신 시간이 허용 범위 안인지 확인한다.
    fun isFresh(updatedAt: String, now: Long = System.currentTimeMillis()): Boolean {
        val time = parseBusTime(updatedAt) ?: return false
        // 서버 시각은 최대 1분 앞서거나 2분 지난 경우까지 허용한다.
        val elapsed = now - time
        return elapsed in -60_000L..120_000L
    }

    // 버스 갱신 시각을 한국 시간으로 읽는다. 잘못된 값은 사용하지 않는다.
    fun parseBusTime(updatedAt: String): Long? {
        if (updatedAt.length != 14 || !updatedAt.all { it in '0'..'9' }) return null
        return try {
            SimpleDateFormat("yyyyMMddHHmmss", Locale.KOREA).apply {
                timeZone = TimeZone.getTimeZone("Asia/Seoul")
                isLenient = false
            }.parse(updatedAt)?.time
        } catch (_: java.text.ParseException) {
            null
        }
    }

}
