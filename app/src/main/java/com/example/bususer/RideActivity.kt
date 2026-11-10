package com.example.bususer

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.createBitmap
import com.example.bususer.BottomNavigation.dp
import com.example.bususer.BottomNavigation.showMessage
import com.example.bususer.ReservationStore.BoardingStatus
import com.skt.Tmap.TMapMarkerItem
import com.skt.Tmap.TMapPoint
import com.skt.Tmap.TMapPolyLine
import com.skt.Tmap.TMapView
import java.util.concurrent.Executors

// 승차 중에는 화면 이동 메뉴 없이 선택한 차량의 위치와 하차 동작만 보여준다.
class RideActivity : AppCompatActivity() {
    companion object {
        private const val EXTRA_RESERVATION = "reservationId"
        private const val REFRESH_MS = 5_000L
        fun createIntent(context: Context, id: String) =
            Intent(context, RideActivity::class.java).putExtra(EXTRA_RESERVATION, id)
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var reservation: ReservationStore.Reservation
    private lateinit var status: TextView
    private lateinit var nextText: TextView
    private lateinit var alightButton: Button
    private lateinit var plannedButton: Button
    private var plannedStopName = ""
    private var map: TMapView? = null
    private var mapCentered = false
    private val busIcon by lazy { markerIcon(Color.rgb(33, 99, 197), getString(R.string.ride_bus_marker)) }
    private val stopIcon by lazy { markerIcon(Color.rgb(174, 73, 45), getString(R.string.ride_stop_marker)) }
    private var stops: List<BusAPI.RouteStop> = emptyList()
    private var nextStop: BusAPI.RouteStop? = null
    private var previousOrder = -1
    private var loading = false
    private var active = false
    private var generation = 0
    private var totalLegs = 1
    private var loadedRoute = false
    private val refresh = object : Runnable {
        override fun run() {
            if (!active) return
            loadVehicle()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ride)
        status = findViewById(R.id.rideStatus)
        nextText = findViewById(R.id.rideNextStop)
        alightButton = findViewById(R.id.rideAlight)
        plannedButton = findViewById(R.id.rideConfirmPlanned)
        try {
            val id = intent.getStringExtra(EXTRA_RESERVATION)
            reservation = ReservationStore.getAll(this).firstOrNull { it.id == id }
                ?: error(getString(R.string.local_reservation_detail_missing))
            check(reservation.boardingStatus == BoardingStatus.BOARDED && reservation.rideVehicleId.isNotBlank())
            val legs = ReservationStore.rideLegs(reservation)
            totalLegs = legs.size
            val leg = legs.getOrNull(reservation.completedRideLegs) ?: error(getString(R.string.ride_leg_missing))
            findViewById<TextView>(R.id.rideTitle).text = getString(R.string.ride_title, leg.routeNumber)
            findViewById<TextView>(R.id.rideVehicle).text = getString(R.string.ride_vehicle, reservation.rideVehicleNumber)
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
        plannedButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage(getString(R.string.ride_confirm_planned_message, plannedStopName))
                .setPositiveButton(R.string.ride_confirm_alighting) { _, _ -> completeAlighting(early = false) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        updateAlighting()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { showMessage(R.string.ride_finish_first) }
        })
    }

    override fun onStart() {
        super.onStart()
        if (!::reservation.isInitialized || isFinishing) return
        active = true
        handler.post(refresh)
    }

    override fun onStop() {
        active = false
        generation++
        loading = false
        handler.removeCallbacks(refresh)
        super.onStop()
    }

    private fun loadVehicle() {
        if (loading) return
        loading = true
        val requestGeneration = generation
        findViewById<View>(R.id.rideProgress).visibility = View.VISIBLE
        executor.execute {
            val result = runCatching {
                val currentStops = if (loadedRoute) stops else BusAPI.getRouteStops(reservation.rideRouteId)
                val paths = if (loadedRoute) emptyList() else runCatching {
                    BusAPI.getRoutePath(reservation.rideRouteId)
                }.getOrDefault(emptyList())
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
                    if (!loadedRoute) {
                        drawPath(paths)
                        loadedRoute = true
                    }
                    showVehicle(bus)
                }, { error ->
                    clearLiveLocation()
                    status.text = getString(R.string.ride_location_error, error.message.orEmpty())
                    updateAlighting()
                })
            }
        }
    }

    private fun drawPath(paths: List<List<BusRouteAPI.Point>>) {
        val view = map ?: return
        try {
            paths.forEachIndexed { index, points ->
                view.addTMapPolyLine("ride_route_$index", TMapPolyLine().apply {
                    lineColor = Color.rgb(33, 99, 197)
                    lineWidth = 6f
                    points.forEach { addLinePoint(TMapPoint(it.latitude, it.longitude)) }
                })
            }
            findViewById<TextView>(R.id.rideMapNotice).setText(
                if (paths.isEmpty()) R.string.ride_map_points_only else R.string.ride_map_legend)
        } catch (_: Exception) {
            findViewById<TextView>(R.id.rideMapNotice).setText(R.string.destination_map_error)
        }
    }

    private fun showVehicle(bus: BusAPI.RouteBusLocation?) {
        if (bus == null || !RideTracking.isFresh(bus.updatedAt) || bus.latitude == null || bus.longitude == null) {
            clearLiveLocation()
            status.setText(R.string.ride_location_unavailable)
            updateAlighting()
            return
        }
        val index = RideTracking.currentStopIndex(stops, bus, previousOrder)
        nextStop = RideTracking.nextStop(stops, index)
        if (index >= 0) previousOrder = stops[index].order
        status.text = getString(R.string.ride_live_status, bus.directionName, bus.updatedAt,
            stops.getOrNull(index)?.name ?: getString(R.string.ride_stop_unknown))
        try {
            map?.let { view ->
                view.removeAllMarkerItem()
                addMarker("ride_bus", bus.latitude, bus.longitude,
                    getString(R.string.ride_vehicle, bus.vehicleNumber))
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
    }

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

    private fun markerIcon(background: Int, label: String) = createBitmap(dp(48), dp(30)).also {
        val canvas = Canvas(it)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
        val radius = dp(8).toFloat()
        canvas.drawRoundRect(0f, 0f, it.width.toFloat(), it.height.toFloat(), radius, radius, paint)
        paint.color = Color.WHITE
        paint.textSize = dp(12).toFloat()
        paint.textAlign = Paint.Align.CENTER
        val baseline = it.height / 2f - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(label, it.width / 2f, baseline, paint)
    }

    private fun clearLiveLocation() {
        nextStop = null
        runCatching { map?.removeAllMarkerItem() }
    }

    private fun updateAlighting() {
        val reserved = reservation.rideAlightingStopId.isNotBlank()
        nextText.text = if (reserved) getString(R.string.ride_reserved_stop, reservation.rideAlightingStopName)
            else nextStop?.let { getString(R.string.ride_next_stop, it.name) } ?: getString(R.string.ride_next_unknown)
        alightButton.setText(if (reserved) R.string.ride_confirm_alighting else R.string.ride_reserve_alighting)
        // 하차 예약 후에는 GPS가 끊겨도 사용자가 하차 완료를 확인할 수 있다.
        plannedButton.visibility = if (reserved) View.GONE else View.VISIBLE
        alightButton.isEnabled = reserved || nextStop?.let { stop ->
            if (reservation.routeSnapshot.isBlank() && reservation.alightingStopId.isNotBlank()) {
                stop.id != reservation.alightingStopId
            } else {
                stop.name.trim() != plannedStopName.trim()
            }
        } == true
    }

    private fun handleAlighting() {
        alightButton.isEnabled = false
        try {
            if (reservation.rideAlightingStopId.isBlank()) {
                val stop = nextStop ?: return
                check(ReservationStore.reserveAlighting(this, reservation.id, reservation.rideVehicleId, stop))
                reservation = ReservationStore.getAll(this).first { it.id == reservation.id }
                updateAlighting()
                showMessage(R.string.ride_alighting_reserved)
            } else {
                completeAlighting(early = true)
            }
        } catch (_: Exception) {
            showMessage(R.string.local_reservation_state_failed)
            updateAlighting()
        }
    }

    private fun completeAlighting(early: Boolean) {
        try {
            check(ReservationStore.alightVehicle(this, reservation.id, reservation.rideVehicleId, totalLegs, early))
            // 중도 하차하면 이후 환승을 시작하지 않는다.
            val hasTransfer = !early && reservation.completedRideLegs + 1 < totalLegs
            showMessage(when {
                early -> R.string.ride_early_completed
                hasTransfer -> R.string.ride_transfer_ready
                else -> R.string.local_reservation_alighting_confirmed
            })
            if (hasTransfer) startActivity(BusRouteActivity.createBoardingIntent(this, reservation.id))
            finish()
        } catch (_: Exception) {
            showMessage(R.string.local_reservation_state_failed)
            updateAlighting()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        super.onDestroy()
    }
}
