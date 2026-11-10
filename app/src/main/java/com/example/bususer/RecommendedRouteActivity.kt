package com.example.bususer

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.doOnLayout
import androidx.core.graphics.createBitmap
import com.example.bususer.BottomNavigation.dp
import com.example.bususer.BottomNavigation.showMessage
import com.example.bususer.BusRouteAPI.Place
import com.example.bususer.BusRouteAPI.Point
import com.example.bususer.BusRouteAPI.Route
import com.skt.Tmap.TMapMarkerItem
import com.skt.Tmap.TMapPoint
import com.skt.Tmap.TMapPolyLine
import com.skt.Tmap.TMapView
import org.json.JSONArray
import java.util.concurrent.Executors
import kotlin.math.ceil

class RecommendedRouteActivity : Activity() {
    companion object {
        private const val REQUEST_LOCAL_NETWORK = 2001
        private const val EXTRA_SERVER = "server"
        private const val EXTRA_RESERVATION_ID = "reservation_id"

        // 큰 지도 데이터는 Intent에 넣지 않고 저장된 예약 ID로 읽는다.
        fun createReservationIntent(context: Context, id: String) =
            Intent(context, RecommendedRouteActivity::class.java).putExtra(EXTRA_RESERVATION_ID, id)

        // 큰 검색 결과 대신 위치 이름과 좌표만 다음 화면에 전달한다.
        fun createIntent(context: Context, start: Place, end: Place, server: String) =
            Intent(context, RecommendedRouteActivity::class.java).apply {
                putExtra(EXTRA_SERVER, server)
                putExtra("start_name", start.name)
                putExtra("start_lat", start.latitude)
                putExtra("start_lng", start.longitude)
                putExtra("end_name", end.name)
                putExtra("end_lat", end.latitude)
                putExtra("end_lng", end.longitude)
            }
    }

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private lateinit var retry: Button
    private lateinit var reserveButton: Button
    private var start: Place? = null
    private var end: Place? = null
    private var server = BusRouteAPI.DEFAULT_SERVER
    private var routes: List<Route> = emptyList()
    private var selectedIndex = 0
    private var reservationId: String? = null
    private var busy = false
    private var map: TMapView? = null
    private val markerIcons = mutableMapOf<String, Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_recommended_route)
        status = findViewById(R.id.destinationStatus)
        results = findViewById(R.id.destinationResults)
        retry = findViewById(R.id.recommendedRetry)
        reserveButton = findViewById(R.id.btnReserveRecommendedRoute)
        reserveButton.setOnClickListener { reserveSelectedRoute() }
        findViewById<Button>(R.id.recommendedBack).setOnClickListener { finish() }
        retry.setOnClickListener { loadRoutes() }
        selectedIndex = savedInstanceState?.getInt("selected_index") ?: 0
        reservationId = intent.getStringExtra(EXTRA_RESERVATION_ID)
        if (reservationId != null) {
            findViewById<TextView>(R.id.recommendedScreenTitle).setText(R.string.local_reservation_detail_title)
            findViewById<TextView>(R.id.recommendedListTitle).setText(R.string.local_reservation_detail_heading)
            findViewById<View>(R.id.recommendedRankHelp).isVisible = false
            results.isVisible = false
            reserveButton.isVisible = false
            retry.setText(R.string.local_reservation_detail_retry)
            loadRoutes()
            return
        }
        start = readPlace("start")
        end = readPlace("end")
        server = intent.getStringExtra(EXTRA_SERVER) ?: BusRouteAPI.DEFAULT_SERVER
        val origin = start
        val destination = end
        if (origin == null || destination == null) {
            status.setText(R.string.recommended_invalid_input)
            retry.isVisible = false
            return
        }
        findViewById<TextView>(R.id.recommendedStart).text = origin.name
        findViewById<TextView>(R.id.recommendedEnd).text = destination.name
        loadRoutes()
    }

    private fun readPlace(key: String): Place? {
        val name = intent.getStringExtra("${key}_name")?.takeIf { it.isNotBlank() } ?: return null
        val lat = intent.getDoubleExtra("${key}_lat", Double.NaN)
        val lng = intent.getDoubleExtra("${key}_lng", Double.NaN)
        if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return Place(name, lat, lng)
    }

    private fun loadRoutes() {
        if (busy) return
        if (reservationId != null) {
            loadSavedReservation()
            return
        }
        val origin = start ?: return
        val destination = end ?: return
        // 로컬 개발 서버를 사용하는 API 37 이상 기기에서는 먼저 권한을 확인한다.
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            status.setText(R.string.destination_local_permission_request)
            requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), REQUEST_LOCAL_NETWORK)
            return
        }
        busy = true
        reserveButton.isEnabled = false
        retry.isVisible = false
        results.removeAllViews()
        findViewById<View>(R.id.destinationDetailPanel).isVisible = false
        findViewById<View>(R.id.recommendedProgress).isVisible = true
        status.setText(R.string.destination_loading)
        executor.execute {
            val result = runCatching { BusRouteAPI.search(this, server, origin, destination) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                findViewById<View>(R.id.recommendedProgress).isVisible = false
                retry.isVisible = true
                result.fold({ found ->
                    routes = found
                    renderRoutes()
                }, { error ->
                    val message = when (error) {
                        is java.net.ConnectException, is java.net.UnknownHostException ->
                            getString(R.string.recommended_connection_error)
                        else -> error.message.orEmpty()
                    }
                    status.text = getString(R.string.destination_error, message)
                })
            }
        }
    }

    private fun loadSavedReservation() {
        val reservation = try {
            ReservationStore.getAll(this).firstOrNull { it.id == reservationId }
        } catch (_: Exception) { null }
        if (reservation == null) {
            status.setText(R.string.local_reservation_detail_missing)
            retry.isVisible = false
            return
        }
        // 새 예약은 저장된 좌표를 사용한다. 이전 예약만 동일 경로를 다시 조회한다.
        if (reservation.routeSnapshot.isBlank() && Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            status.setText(R.string.destination_local_permission_request)
            requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), REQUEST_LOCAL_NETWORK)
            return
        }
        busy = true
        retry.isVisible = false
        findViewById<View>(R.id.recommendedProgress).isVisible = true
        status.setText(R.string.local_reservation_detail_loading)
        executor.execute {
            val result = runCatching {
                if (reservation.routeSnapshot.isNotBlank()) {
                    ReservationStore.readRouteSnapshot(reservation.routeSnapshot)
                } else {
                    restoreLegacyReservation(reservation)
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                findViewById<View>(R.id.recommendedProgress).isVisible = false
                result.fold({ saved ->
                    start = saved.start
                    end = saved.end
                    routes = listOf(saved.route)
                    selectedIndex = 0
                    findViewById<TextView>(R.id.recommendedStart).text = saved.start.name
                    findViewById<TextView>(R.id.recommendedEnd).text = saved.end.name
                    status.setText(R.string.local_reservation_detail_ready)
                    showRoute(saved.route)
                }, { error ->
                    status.text = getString(R.string.destination_error, error.message.orEmpty())
                    retry.isVisible = true
                })
            }
        }
    }

    private fun restoreLegacyReservation(reservation: ReservationStore.Reservation): ReservationStore.SavedRoute {
        val key = JSONArray(reservation.routeKey)
        val lines = reservation.routeDetails.lines()
        val startName = lines.getOrNull(0)?.removePrefix(getString(R.string.recommended_origin, ""))
            ?.takeIf { it.isNotBlank() } ?: reservation.boardingStopName
        val endName = lines.getOrNull(1)?.removePrefix(getString(R.string.recommended_destination, ""))
            ?.takeIf { it.isNotBlank() } ?: reservation.alightingStopName
        val origin = Place(startName, key.getDouble(0), key.getDouble(1))
        val destination = Place(endName, key.getDouble(2), key.getDouble(3))
        val address = getSharedPreferences("destination_route", MODE_PRIVATE)
            .getString("server", BusRouteAPI.DEFAULT_SERVER) ?: BusRouteAPI.DEFAULT_SERVER
        val route = BusRouteAPI.search(this, address, origin, destination).firstOrNull {
            ReservationStore.routeKey(origin, destination, it) == reservation.routeKey
        } ?: throw Exception(getString(R.string.local_reservation_detail_not_found))
        val snapshot = ReservationStore.createRouteSnapshot(origin, destination, route)
        ReservationStore.updateRouteSnapshot(this, reservation.id, snapshot)
        return ReservationStore.SavedRoute(origin, destination, route)
    }

    private fun renderRoutes() {
        status.text = if (routes.isEmpty()) getString(R.string.destination_empty)
            else getString(R.string.destination_result_count, routes.size)
        routes.forEachIndexed { index, route ->
            val card = layoutInflater.inflate(R.layout.item_recommended_route, results, false)
            val title = if (route.recommended) getString(R.string.destination_recommended)
                else getString(R.string.destination_alternative, index + 1)
            card.findViewById<TextView>(R.id.recommendedCardTitle).text = title
            card.findViewById<TextView>(R.id.recommendedCardSummary).text = summary(route)
            card.findViewById<TextView>(R.id.recommendedCardBuses).text =
                route.segments.filter { it.type == "BUS" }.joinToString(" → ") { it.busNumber }
            card.setOnClickListener { selectRoute(index) }
            results.addView(card)
        }
        if (routes.isNotEmpty()) selectRoute(selectedIndex.coerceIn(routes.indices), scrollToDetails = false)
    }

    private fun selectRoute(index: Int, scrollToDetails: Boolean = true) {
        selectedIndex = index
        for (i in 0 until results.childCount) {
            val card = results.getChildAt(i)
            card.isSelected = i == index
            card.findViewById<TextView>(R.id.recommendedCardAction).setText(
                if (i == index) R.string.recommended_card_selected else R.string.recommended_card_details
            )
        }
        showRoute(routes[index])
        if (scrollToDetails) {
            val panel = findViewById<View>(R.id.destinationDetailPanel)
            // 상세 영역의 높이와 위치가 결정된 뒤 화면을 이동한다.
            panel.doOnLayout {
                if (!isFinishing && !isDestroyed) {
                    findViewById<ScrollView>(R.id.recommendedScroll)
                        .smoothScrollTo(0, panel.top)
                }
            }
        }
    }
    private fun minutes(seconds: Int) = ceil(seconds / 60.0).toInt()

    private fun summary(route: Route) = getString(
        R.string.destination_summary, minutes(route.seconds), route.fare, route.transfers, route.walkDistance
    )

    private fun showRoute(route: Route) {
        reserveButton.isEnabled = route.segments.any { it.type == "BUS" }
        findViewById<View>(R.id.destinationDetailPanel).isVisible = true
        findViewById<TextView>(R.id.destinationSelectedSummary).text =
            getString(R.string.destination_selected, summary(route))
        val container = findViewById<LinearLayout>(R.id.destinationSegments)
        container.removeAllViews()
        addEndpoint(container, getString(R.string.recommended_origin, start?.name.orEmpty()))
        route.segments.forEach { segment ->
            val row = layoutInflater.inflate(R.layout.item_route_segment, container, false)
            val isBus = segment.type == "BUS"
            val mode = when (segment.type) {
                "BUS" -> getString(R.string.recommended_bus_mode, segment.busNumber)
                "WALK" -> getString(R.string.recommended_walk_mode)
                else -> segment.type
            }
            row.findViewById<TextView>(R.id.segmentMode).apply {
                text = mode
                setTextColor(if (isBus) Color.rgb(33, 99, 197) else Color.DKGRAY)
            }
            row.findViewById<TextView>(R.id.segmentInstructions).text =
                getString(if (isBus) R.string.recommended_bus_instruction else R.string.recommended_walk_instruction,
                    segment.from, segment.to)
            row.findViewById<TextView>(R.id.segmentMetrics).text = if (isBus) {
                getString(R.string.recommended_bus_metrics, minutes(segment.seconds), segment.stopCount)
            } else {
                getString(R.string.recommended_walk_metrics, minutes(segment.seconds), segment.distance)
            }
            row.findViewById<TextView>(R.id.segmentAlternatives).apply {
                isVisible = isBus && segment.alternatives.size > 1
                text = getString(R.string.recommended_alternatives, segment.alternatives.joinToString(", "))
            }
            row.findViewById<TextView>(R.id.segmentSteps).apply {
                isVisible = segment.steps.isNotEmpty()
                text = segment.steps.joinToString("\n")
            }
            val stops = row.findViewById<TextView>(R.id.segmentStops)
            stops.text = segment.stops.mapIndexed { i, name -> "${i + 1}. $name" }.joinToString("\n")
            row.findViewById<Button>(R.id.segmentStopsToggle).apply {
                isVisible = isBus && segment.stops.isNotEmpty()
                text = getString(R.string.recommended_stops_show, segment.stops.size)
                setOnClickListener {
                    stops.isVisible = !stops.isVisible
                    text = if (stops.isVisible) getString(R.string.recommended_stops_hide)
                        else getString(R.string.recommended_stops_show, segment.stops.size)
                }
            }
            container.addView(row)
        }
        addEndpoint(container, getString(R.string.recommended_destination, end?.name.orEmpty()))
        drawRoute(route)
    }

    private fun reserveSelectedRoute() {
        if (busy) return
        val route = routes.getOrNull(selectedIndex)
        val origin = start
        val destination = end
        val buses = route?.segments?.filter { it.type == "BUS" }.orEmpty()
        if (route == null || origin == null || destination == null || buses.isEmpty() ||
            buses.first().from.isBlank() || buses.last().to.isBlank()
        ) {
            showMessage(R.string.local_reservation_route_required)
            return
        }
        val key = ReservationStore.routeKey(origin, destination, route)
        val title = buses.joinToString(" → ") { getString(R.string.recommended_bus_mode, it.busNumber) }
        val details = mutableListOf(
            getString(R.string.recommended_origin, origin.name),
            getString(R.string.recommended_destination, destination.name), summary(route)
        )
        route.segments.forEach { segment ->
            details.add(when (segment.type) {
                "BUS" -> getString(R.string.destination_bus, segment.busNumber,
                    segment.from, segment.to, minutes(segment.seconds))
                "WALK" -> getString(R.string.destination_walk, segment.from, segment.to,
                    minutes(segment.seconds), segment.distance)
                else -> getString(R.string.destination_other, segment.type,
                    segment.from, segment.to, minutes(segment.seconds))
            })
        }
        // 추천 경로에는 진주시 정류장 ID가 없으므로 해당 ID를 임의로 만들지 않는다.
        val reservation = ReservationStore.Reservation(
            routeId = "", routeNumber = buses.joinToString(" → ") { it.busNumber },
            boardingStopId = "", boardingStopName = buses.first().from,
            alightingStopId = "", alightingStopName = buses.last().to,
            routeKey = key, routeTitle = title, routeDetails = details.joinToString("\n"),
            routeSnapshot = ReservationStore.createRouteSnapshot(origin, destination, route),
            boardingLatitude = buses.first().start?.latitude,
            boardingLongitude = buses.first().start?.longitude
        )
        ReservationActivity.saveAndOpen(this, reservation)
    }

    private fun addEndpoint(container: LinearLayout, label: String) {
        container.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.rgb(33, 99, 197))
            setPadding(dp(12), dp(16), dp(12), dp(16))
        })
    }

    private fun drawRoute(route: Route) {
        val mapStatus = findViewById<TextView>(R.id.destinationMapStatus)
        val mapContainer = findViewById<FrameLayout>(R.id.destinationMap)
        try {
            val mapView = map ?: TMapView(this).also {
                it.setSKTMapApiKey(TmapAPI.TMAP_API_KEY)
                mapContainer.addView(it)
                map = it
            }
            // 이전 경로의 선과 마커가 새 경로에 섞이지 않도록 모두 지운다.
            mapView.removeAllTMapPolyLine()
            mapView.removeAllMarkerItem()
            val points = mutableListOf<Point>()
            var approximate = false
            var lineCount = 0
            route.segments.forEachIndexed { segmentIndex, segment ->
                points.addAll(listOfNotNull(segment.start, segment.end))
                val paths = segment.paths.filter { it.size >= 2 }.ifEmpty {
                    if (segment.start != null && segment.end != null) {
                        approximate = true
                        listOf(listOf(segment.start, segment.end))
                    } else emptyList()
                }
                paths.forEachIndexed { pathIndex, path ->
                    points.addAll(path)
                    val line = TMapPolyLine().apply {
                        lineColor = if (segment.type == "WALK") Color.GRAY else Color.rgb(33, 99, 197)
                        lineWidth = if (segment.type == "WALK") 4f else 6f
                        path.forEach { addLinePoint(TMapPoint(it.latitude, it.longitude)) }
                    }
                    mapView.addTMapPolyLine("destination_${segmentIndex}_$pathIndex", line)
                    lineCount++
                }
                if (segment.type == "BUS") {
                    addMapMarker(mapView, "board_$segmentIndex", segment.start,
                        getString(R.string.recommended_marker_board), segment.from, Color.rgb(33, 99, 197))
                    addMapMarker(mapView, "alight_$segmentIndex", segment.end,
                        getString(R.string.recommended_marker_alight), segment.to, Color.rgb(33, 99, 197))
                }
            }
            start?.let {
                val point = Point(it.latitude, it.longitude)
                points.add(point)
                addMapMarker(mapView, "origin", point, getString(R.string.recommended_marker_start), it.name, Color.rgb(24, 125, 92))
            }
            end?.let {
                val point = Point(it.latitude, it.longitude)
                points.add(point)
                addMapMarker(mapView, "destination", point, getString(R.string.recommended_marker_end), it.name, Color.rgb(220, 128, 54))
            }
            mapContainer.isVisible = points.isNotEmpty()
            if (points.isEmpty()) {
                mapStatus.setText(R.string.destination_no_map)
                return
            }
            val minLat = points.minOf { it.latitude }
            val maxLat = points.maxOf { it.latitude }
            val minLng = points.minOf { it.longitude }
            val maxLng = points.maxOf { it.longitude }
            mapView.setCenterPoint((minLng + maxLng) / 2, (minLat + maxLat) / 2)
            val span = maxOf(maxLat - minLat, maxLng - minLng)
            mapView.setZoomLevel(when {
                span > 5 -> 6
                span > 2 -> 7
                span > 1 -> 8
                span > 0.5 -> 9
                span > 0.2 -> 10
                span > 0.08 -> 11
                span > 0.03 -> 12
                else -> 14
            })
            mapStatus.setText(when {
                lineCount == 0 -> R.string.recommended_map_points_only
                approximate -> R.string.recommended_map_approximate
                else -> R.string.destination_map_legend
            })
        } catch (_: Exception) {
            mapContainer.isVisible = false
            mapStatus.setText(R.string.destination_map_error)
        }
    }

    private fun addMapMarker(
        mapView: TMapView, id: String, point: Point?, label: String, name: String, color: Int
    ) {
        if (point == null) return
        val icon = markerIcons.getOrPut(label) { createMarkerIcon(label, color) }
        val marker = TMapMarkerItem().apply {
            setTMapPoint(TMapPoint(point.latitude, point.longitude))
            setName(name)
            setPosition(0.5f, 1f)
            setIcon(icon)
            setVisible(TMapMarkerItem.VISIBLE)
            setCanShowCallout(true)
            setCalloutTitle(name)
        }
        mapView.addMarkerItem(id, marker)
    }

    private fun createMarkerIcon(label: String, color: Int): Bitmap {
        val bitmap = createBitmap(dp(48), dp(30))
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawRoundRect(RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()), dp(8).toFloat(), dp(8).toFloat(), paint)
        paint.color = Color.WHITE
        paint.textSize = dp(12).toFloat()
        paint.textAlign = Paint.Align.CENTER
        val baseline = bitmap.height / 2f - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(label, bitmap.width / 2f, baseline, paint)
        return bitmap
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCAL_NETWORK) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                loadRoutes()
            } else {
                status.setText(R.string.destination_local_permission_denied)
                retry.isVisible = true
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("selected_index", selectedIndex)
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
