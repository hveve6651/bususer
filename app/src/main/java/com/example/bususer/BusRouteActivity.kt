package com.example.bususer

import android.app.Activity
import android.app.AlertDialog
import android.widget.Button
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.example.bususer.BusAPI.RouteBusLocation
import com.example.bususer.BusAPI.RouteStop
import java.util.concurrent.Executors

class BusRouteActivity : Activity() {

    companion object {
        private const val EXTRA_ROUTE_ID = "routeId"
        private const val EXTRA_ROUTE_NUMBER = "routeNumber"
        private const val EXTRA_STOP_ID = "stopId"
        private const val EXTRA_RESERVATION_ID = "boardingReservationId"

        // 예약한 버스를 선택할 화면으로 이동할 정보를 만든다.
        fun createBoardingIntent(context: Context, reservationId: String): Intent =
            Intent(context, BusRouteActivity::class.java).putExtra(EXTRA_RESERVATION_ID, reservationId)
        private const val LOCATION_REFRESH_MS = 60_000L

        // 이 화면으로 이동할 때 전달할 정보를 만든다.
        fun createIntent(
            context: Context,
            routeId: String,
            routeNumber: String,
            selectedStopId: String? = null
        ): Intent = Intent(context, BusRouteActivity::class.java).apply {
            putExtra(EXTRA_ROUTE_ID, routeId)
            putExtra(EXTRA_ROUTE_NUMBER, routeNumber)
            selectedStopId?.let { putExtra(EXTRA_STOP_ID, it) }
        }
    }

    private lateinit var tvRouteNumber: TextView
    private lateinit var tvRouteInfo: TextView
    private lateinit var tvRouteEndpoints: TextView
    private lateinit var tvRouteStatus: TextView
    private lateinit var routeStopContainer: LinearLayout

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var routeId = ""
    private var routeNumber = ""
    private var selectedStopId = ""
    private var boardingReservationId: String? = null
    private var boardingLegIndex = 0

    private var routeStops: List<RouteStop> = emptyList()
    private var busLocations: List<RouteBusLocation> = emptyList()

    private var isLoadingLocations = false

    private val blue = "#2678DB".toColorInt()
    private val dark = "#202936".toColorInt()
    private val secondary = "#697586".toColorInt()

    private val refreshRunnable = object : Runnable {
        // 예약된 주기에 맞춰 실시간 정보를 갱신한다.
        override fun run() {
            if (routeStops.isNotEmpty()) {
                loadBusLocations()
            }
            handler.postDelayed(this, if (boardingReservationId != null) 15_000L else LOCATION_REFRESH_MS)
        }
    }

    // 화면을 생성하고 데이터와 버튼 동작을 준비한다.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_busroute)

        tvRouteNumber = findViewById(R.id.tvRouteNumber)
        tvRouteInfo = findViewById(R.id.tvRouteInfo)
        tvRouteEndpoints = findViewById(R.id.tvRouteEndpoints)
        tvRouteStatus = findViewById(R.id.tvRouteStatus)
        routeStopContainer = findViewById(R.id.routeStopContainer)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        boardingReservationId = intent.getStringExtra(EXTRA_RESERVATION_ID)
        if (boardingReservationId != null) {
            loadBoardingRoute()
            return
        }

        routeId = intent.getStringExtra(EXTRA_ROUTE_ID).orEmpty()
        routeNumber = intent.getStringExtra(EXTRA_ROUTE_NUMBER).orEmpty()
        selectedStopId = intent.getStringExtra(EXTRA_STOP_ID).orEmpty()

        tvRouteNumber.text =
            if (routeNumber.endsWith("번")) {
                routeNumber
            } else {
                getString(R.string.bus_number_format, routeNumber)
            }

        tvRouteInfo.setText(R.string.jinju_city_bus)

        if (routeId.isBlank()) {
            tvRouteStatus.setText(R.string.route_id_missing)
            return
        }

        loadRouteStops()
    }

    // 추천 경로는 각 환승 구간에 맞는 노선과 지원 번호를 사용자가 확인한다.
    private fun loadBoardingRoute() {
        tvRouteStatus.setText(R.string.ride_loading)
        executor.execute {
            val result = runCatching {
                val reservation = ReservationStore.getAll(this).firstOrNull { it.id == boardingReservationId }
                    ?: error(getString(R.string.local_reservation_cancel_missing))
                val leg = ReservationStore.rideLegs(reservation).getOrNull(reservation.completedRideLegs)
                    ?: error(getString(R.string.ride_leg_missing))
                val routes = if (reservation.routeId.startsWith("jinju:") && reservation.routeSnapshot.isBlank()) {
                    listOf(BusAPI.BusRouteSearchResult(reservation.routeId, leg.routeNumber, "", leg.from, leg.to))
                } else BusAPI.searchRoutes(leg.routeNumber).filter { it.number == leg.routeNumber }
                Triple(reservation, leg, routes)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.fold({ (reservation, leg, routes) ->
                    boardingLegIndex = reservation.completedRideLegs
                    tvRouteNumber.text = getString(R.string.bus_number_format, leg.routeNumber)
                    tvRouteInfo.text = getString(R.string.ride_select_instruction, leg.from, leg.to)
                    // 탑승할 노선을 설정하고 정류장과 차량 위치를 조회한다.
                    fun selectRoute(route: BusAPI.BusRouteSearchResult) {
                        routeId = route.id
                        routeNumber = route.number
                        loadRouteStops()
                    }
                    when (routes.size) {
                        0 -> tvRouteStatus.setText(R.string.ride_no_matching_route)
                        1 -> selectRoute(routes.first())
                        else -> AlertDialog.Builder(this).setTitle(R.string.ride_choose_variant)
                            .setItems(routes.map { "${it.number} · ${it.type} · ${it.startStop} → ${it.endStop}" }.toTypedArray()) { _, index ->
                                selectRoute(routes[index])
                            }.setNegativeButton(android.R.string.cancel) { _, _ -> finish() }.show()
                    }
                }, { error -> tvRouteStatus.text = error.message })
            }
        }
    }

    // 탑승할 차량을 선택하고 예약에 기록한다.
    private fun selectBoardingBus(bus: RouteBusLocation) {
        val id = boardingReservationId ?: return
        AlertDialog.Builder(this).setTitle(R.string.ride_confirm_vehicle)
            .setMessage(getString(R.string.ride_vehicle_confirmation, routeNumber, bus.vehicleNumber, bus.directionName))
            .setPositiveButton(R.string.local_reservation_confirm_boarding) { _, _ ->
                try {
                    val saved = ReservationStore.boardVehicle(this, id, routeId, bus.vehicleId,
                        bus.vehicleNumber, boardingLegIndex)
                    if (saved) {
                        startActivity(RideActivity.createIntent(this, id))
                        finish()
                    } else showMessage(R.string.local_reservation_state_changed)
                } catch (_: Exception) {
                    showMessage(R.string.local_reservation_state_failed)
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    // 화면이 보일 때 실시간 정보 갱신을 시작한다.
    override fun onStart() {
        super.onStart()
        // 화면이 다시 보이면 60초 간격의 실시간 버스 위치 갱신을 시작한다.
        handler.removeCallbacks(refreshRunnable)
        handler.postDelayed(refreshRunnable, LOCATION_REFRESH_MS)
    }

    // 화면이 보이지 않을 때 진행 중인 갱신이나 위치 확인을 정리한다.
    override fun onStop() {
        // 화면이 보이지 않을 때는 예약된 갱신을 취소해 API 호출을 낭비하지 않는다.
        handler.removeCallbacks(refreshRunnable)
        super.onStop()
    }

    // 노선의 정류장 목록을 조회한다.
    private fun loadRouteStops() {
        tvRouteStatus.visibility = View.VISIBLE
        tvRouteStatus.setText(R.string.route_stops_loading)

        // 먼저 고정된 노선 순서를 불러온 뒤, 그 위에 실시간 버스 위치를 표시한다.
        executor.execute {
            try {
                val stops = BusAPI.getRouteStops(routeId)

                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        return@runOnUiThread
                    }

                    routeStops = stops

                    if (stops.isEmpty()) {
                        tvRouteStatus.setText(R.string.route_stops_empty)
                        return@runOnUiThread
                    }

                    tvRouteEndpoints.text = getString(
                        R.string.route_endpoints_format,
                        stops.first().name,
                        stops.last().name
                    )

                    tvRouteInfo.text = getString(
                        R.string.jinju_bus_stop_count_format,
                        stops.size
                    )

                    tvRouteStatus.setText(R.string.bus_locations_loading)

                    showRouteStops()
                    loadBusLocations()
                }

            } catch (e: Exception) {
                Log.e("BUS_ROUTE", "전체 노선 조회 실패", e)

                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        tvRouteStatus.text = getString(
                            R.string.route_load_failed_format,
                            e.message.orEmpty()
                        )
                    }
                }
            }
        }
    }

    // 노선에서 운행 중인 버스 위치를 조회한다.
    private fun loadBusLocations() {
        // 이전 실시간 위치 요청이 진행 중이면 다음 요청을 건너뛴다.
        if (isLoadingLocations || routeStops.isEmpty()) return

        isLoadingLocations = true

        executor.execute {
            try {
                val locations =
                    BusAPI.getRouteBusLocations(routeId, forceRefresh = boardingReservationId != null)

                runOnUiThread {
                    isLoadingLocations = false

                    if (isFinishing || isDestroyed) {
                        return@runOnUiThread
                    }

                    busLocations = locations

                    tvRouteStatus.visibility = View.VISIBLE
                    tvRouteStatus.text = getString(
                        R.string.operating_buses_refresh_format,
                        locations.size
                    )

                    showRouteStops()
                }

            } catch (e: Exception) {
                Log.e("BUS_ROUTE", "버스 위치 조회 실패", e)

                runOnUiThread {
                    isLoadingLocations = false

                    if (!isFinishing && !isDestroyed) {
                        tvRouteStatus.visibility = View.VISIBLE
                        tvRouteStatus.text = getString(
                            R.string.bus_location_failed_format,
                            e.message.orEmpty()
                        )
                    }
                }
            }
        }
    }

    // 정류장 순서와 버스 위치를 화면에 표시한다.
    private fun showRouteStops() {
        routeStopContainer.removeAllViews()

        routeStops.forEachIndexed { index, stop ->

            val isFirst = index == 0
            val isLast = index == routeStops.lastIndex
            val isSelected = stop.id == selectedStopId &&
                    selectedStopId.isNotBlank()

            val busesHere = busLocations.filter { bus ->
                if (bus.nodeId.isNotBlank()) {
                    bus.nodeId == stop.id
                } else {
                    bus.nodeOrder == stop.order
                }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(76)
                isClickable = true
            }

            val markerColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }

            markerColumn.addView(
                lineView(!isFirst),
                LinearLayout.LayoutParams(dp(3), dp(28))
            )

            val marker = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isSelected) blue else Color.WHITE)
                    setStroke(dp(3), blue)
                }
            }

            markerColumn.addView(
                marker,
                LinearLayout.LayoutParams(
                    if (isSelected) dp(20) else dp(14),
                    dp(20)
                )
            )

            markerColumn.addView(
                lineView(!isLast),
                LinearLayout.LayoutParams(dp(3), dp(28))
            )

            row.addView(
                markerColumn,
                LinearLayout.LayoutParams(dp(44), dp(76))
            )

            val infoColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }

            val nameText = TextView(this).apply {
                text = stop.name
                textSize = 16f
                setTextColor(if (isSelected) blue else dark)

                if (isSelected) {
                    setTypeface(null, Typeface.BOLD)
                }
            }

            val description = TextView(this).apply {
                text = when {
                    isFirst -> getString(R.string.route_origin)
                    isLast -> getString(R.string.route_destination)
                    isSelected -> getString(R.string.currently_selected_stop)
                    else -> getString(R.string.stop_order_format, stop.order)
                }
                textSize = 12f
                setTextColor(secondary)
            }

            infoColumn.addView(nameText)
            infoColumn.addView(description)

            if (busesHere.isNotEmpty()) {
                val busText = TextView(this).apply {
                    text = getString(
                        R.string.operating_buses_count_format,
                        busesHere.size
                    )
                    textSize = 13f
                    setTextColor(blue)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(5), 0, 0)
                }

                infoColumn.addView(busText)
            }

            row.addView(
                infoColumn,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )

            if (boardingReservationId == null) {
                row.setOnClickListener {
                    startActivity(BusStopActivity.createIntent(this, stop.id, stop.name))
                }
            } else {
                row.isClickable = false
                busesHere.forEach { bus ->
                    infoColumn.addView(Button(this).apply {
                        text = getString(R.string.ride_select_vehicle, bus.vehicleNumber, bus.directionName)
                        isEnabled = RideTracking.isFresh(bus.updatedAt) && bus.latitude != null && bus.longitude != null
                        setOnClickListener { selectBoardingBus(bus) }
                    })
                }
            }

            routeStopContainer.addView(row)
        }
    }

    // 정류장 사이를 연결하는 선을 만든다.
    private fun lineView(visible: Boolean): View {
        return View(this).apply {
            setBackgroundColor(
                if (visible) blue else Color.TRANSPARENT
            )
        }
    }

    // 화면 종료 시 작업과 콜백을 정리한다.
    override fun onDestroy() {
        handler.removeCallbacks(refreshRunnable)
        executor.shutdownNow()
        super.onDestroy()
    }
}
