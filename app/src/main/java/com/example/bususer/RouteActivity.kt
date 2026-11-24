package com.example.bususer

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import com.example.bususer.BusAPI.RouteStop
import com.skt.Tmap.TMapMarkerItem
import com.skt.Tmap.TMapPoint
import com.skt.Tmap.TMapView
import java.util.concurrent.Executors
import java.util.UUID

class RouteActivity : Activity() {

    private var checkingLogin = false
    private val executor = Executors.newSingleThreadExecutor()
    private val boardingGeofence by lazy { Geofence(this) }

    private lateinit var tMapView: TMapView

    private lateinit var mapContainer: FrameLayout
    private lateinit var txtStart: TextView
    private lateinit var txtEnd: TextView
    private lateinit var btnSelectStop: Button
    private lateinit var btnReserveRoute: Button

    private lateinit var txtRouteSummary: TextView
    private lateinit var txtRouteMapStatus: TextView

    private val boardingMarkerIcon by lazy {
        createStopMarkerIcon(StopMarkerType.BOARDING)
    }
    private val intermediateMarkerIcon by lazy {
        createStopMarkerIcon(StopMarkerType.INTERMEDIATE)
    }
    private val alightingMarkerIcon by lazy {
        createStopMarkerIcon(StopMarkerType.ALIGHTING)
    }

    // 홈 화면의 정류장 상세에서 전달받는 승차 정류장 정보이다.
    private var boardingStopId: String? = null
    private var boardingStopName: String? = null

    private var routeId: String? = null
    private var routeNumber: String? = null

    // 하차 정류장 선택 화면에서 돌려받는 선택 결과이다.
    private var selectedStopId: String? = null
    private var selectedStopName: String? = null

    // 지도에 선택 구간을 그릴 때 사용하는 노선의 전체 정류장 목록이다.
    private var busStops: List<RouteStop> = emptyList()

    @Volatile
    private var roadRequestVersion = 0
    private val roadPathCache = mutableMapOf<String, List<List<RouteAPI.Point>>>()

    private enum class StopMarkerType {
        BOARDING,
        INTERMEDIATE,
        ALIGHTING
    }

    companion object {

        const val EXTRA_ROUTE_ID = "routeId"
        const val EXTRA_ROUTE_NUMBER = "routeNumber"
        const val EXTRA_BOARDING_STOP_ID = "boardingStopId"
        const val EXTRA_BOARDING_STOP_NAME = "boardingStopName"
        const val EXTRA_SELECTED_STOP_ID = "stopId"
        const val EXTRA_SELECTED_STOP_NAME = "stopName"

        private const val MAP_LONGITUDE = 128.0845
        private const val MAP_LATITUDE = 35.1800

        private const val REQUEST_SELECT_STOP = 1001

        private const val ROUTE_LINE_ID = "selected_bus_route"

        internal const val ROUTE_PREFS = "route_selection"
        private const val STATE_SESSION = "route_selection_session"
        // 같은 앱 실행 중의 화면 회전과 종료 후 복원을 구분한다.
        private val sessionId = UUID.randomUUID().toString()
        private const val PREF_ROUTE_ID = "route_id"
        private const val PREF_ROUTE_NUMBER = "route_number"
        private const val PREF_BOARDING_STOP_ID = "boarding_stop_id"
        private const val PREF_BOARDING_STOP_NAME = "boarding_stop_name"
        private const val PREF_ALIGHTING_STOP_ID = "alighting_stop_id"
        private const val PREF_ALIGHTING_STOP_NAME = "alighting_stop_name"

    }

    // 화면을 생성하고 데이터와 버튼 동작을 준비한다.
    override fun onCreate(savedInstanceState: Bundle?) {
        val sameSession = savedInstanceState?.getString(STATE_SESSION) == sessionId
        super.onCreate(if (sameSession) savedInstanceState else null)
        if (savedInstanceState != null && !sameSession) {
            // 운영체제가 이전 화면을 복원해도 예전 전달값으로 경로를 다시 선택하지 않는다.
            listOf(EXTRA_ROUTE_ID, EXTRA_ROUTE_NUMBER, EXTRA_BOARDING_STOP_ID,
                EXTRA_BOARDING_STOP_NAME, EXTRA_SELECTED_STOP_ID, EXTRA_SELECTED_STOP_NAME)
                .forEach { intent.removeExtra(it) }
        }

        loadIntentData()
        setContentView(R.layout.activity_route)

        initViews()
        updateStopInfo()
        setupListeners()

        if (hasRouteSelection()) {
            initTMap()
        } else {
            btnSelectStop.isEnabled = false
            showMessage(getString(R.string.select_route_from_home))
        }
    }

    // 같은 앱 실행 중에는 화면을 다시 만들어도 선택을 유지한다.
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SESSION, sessionId)
    }

    // 앱 종료 전의 화면 내용은 복원하지 않는다.
    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        if (savedInstanceState.getString(STATE_SESSION) == sessionId) {
            super.onRestoreInstanceState(savedInstanceState)
        }
    }

    // 이전 화면에서 전달한 경로와 정류장 정보를 읽는다.
    private fun loadIntentData() {
        // 새 Intent 값이 있으면 사용하고, 없으면 이전에 저장한 선택값을 복원한다.
        val preferences = getSharedPreferences(ROUTE_PREFS, MODE_PRIVATE)

        val savedRouteId = preferences.getString(PREF_ROUTE_ID, null)
        val savedRouteNumber = preferences.getString(PREF_ROUTE_NUMBER, null)
        val savedBoardingStopId =
            preferences.getString(PREF_BOARDING_STOP_ID, null)
        val savedBoardingStopName =
            preferences.getString(PREF_BOARDING_STOP_NAME, null)

        val incomingRouteId = normalizedExtra(EXTRA_ROUTE_ID)
        val incomingRouteNumber = normalizedExtra(EXTRA_ROUTE_NUMBER)
            ?.removeSuffix("번")
        val incomingBoardingStopId = normalizedExtra(EXTRA_BOARDING_STOP_ID)
        val incomingBoardingStopName = normalizedExtra(EXTRA_BOARDING_STOP_NAME)
        val hasIncomingRoute = incomingRouteNumber != null ||
                incomingBoardingStopId != null ||
                incomingBoardingStopName != null

        if (hasIncomingRoute) {
            routeNumber = incomingRouteNumber
            boardingStopId = incomingBoardingStopId
            boardingStopName = incomingBoardingStopName

            val isSameSavedRoute =
                routeNumber == savedRouteNumber &&
                        boardingStopId == savedBoardingStopId &&
                        boardingStopName == savedBoardingStopName &&
                        (incomingRouteId == null || savedRouteId == null ||
                                incomingRouteId == savedRouteId)

            routeId = incomingRouteId ?: savedRouteId.takeIf {
                isSameSavedRoute
            }

            if (isSameSavedRoute) {
                selectedStopId =
                    preferences.getString(PREF_ALIGHTING_STOP_ID, null)
                selectedStopName =
                    preferences.getString(PREF_ALIGHTING_STOP_NAME, null)
            }
        } else {
            routeId = savedRouteId
            routeNumber = savedRouteNumber
            boardingStopId = savedBoardingStopId
            boardingStopName = savedBoardingStopName
            selectedStopId = preferences.getString(PREF_ALIGHTING_STOP_ID, null)
            selectedStopName =
                preferences.getString(PREF_ALIGHTING_STOP_NAME, null)
        }

        saveRouteSelection()
    }

    // 전달받은 문자열에서 빈 값과 불필요한 공백을 정리한다.
    private fun normalizedExtra(key: String): String? =
        intent.getStringExtra(key)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    // 현재 선택한 노선과 정류장 정보를 저장한다.
    private fun saveRouteSelection() {
        if (!hasRouteSelection()) return

        // 실행 중 탭을 이동할 때 유지하며, 앱이 새로 시작되면 Application에서 지운다.
        getSharedPreferences(ROUTE_PREFS, MODE_PRIVATE).edit {
            putString(PREF_ROUTE_ID, routeId)
            putString(PREF_ROUTE_NUMBER, routeNumber)
            putString(PREF_BOARDING_STOP_ID, boardingStopId)
            putString(PREF_BOARDING_STOP_NAME, boardingStopName)
            putString(PREF_ALIGHTING_STOP_ID, selectedStopId)
            putString(PREF_ALIGHTING_STOP_NAME, selectedStopName)
        }
    }

    // 화면에 표시할 노선이 선택되어 있는지 확인한다.
    private fun hasRouteSelection(): Boolean =
        !routeNumber.isNullOrBlank() &&
                (!boardingStopId.isNullOrBlank() ||
                        !boardingStopName.isNullOrBlank())

    // XML의 화면 요소를 Kotlin 변수에 연결한다.
    private fun initViews() {
        mapContainer = findViewById(R.id.mapContainer)
        txtStart = findViewById(R.id.txtStart)
        txtEnd = findViewById(R.id.txtEnd)
        btnSelectStop = findViewById(R.id.btnSelectStop)
        btnReserveRoute = findViewById(R.id.btnReserveRoute)
        txtRouteSummary = findViewById(R.id.txtRouteSummary)
        txtRouteMapStatus = findViewById(R.id.txtRouteMapStatus)
        findViewById<TextView>(R.id.txtRouteTitle).text =
            routeNumber?.let {
                getString(R.string.route_title_format, it)
            } ?: getString(R.string.bus_not_selected)
    }

    // 지도 객체를 만들고 초기 설정을 적용한다.
    private fun initTMap() {

        try {
            tMapView = TMapView(this)

            tMapView.setSKTMapApiKey(TmapAPI.TMAP_API_KEY)

            tMapView.setCenterPoint(
                MAP_LONGITUDE,
                MAP_LATITUDE
            )

            tMapView.setZoomLevel(14)

            mapContainer.removeAllViews()

            mapContainer.addView(
                tMapView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            // 지도가 준비된 뒤에만 노선 정류장을 조회하고 표시한다.
            txtRouteMapStatus.setText(R.string.stops_loading)
            loadBusStops()

        } catch (e: Exception) {
            txtRouteMapStatus.text = getString(R.string.tmap_init_failed_format, e.message.orEmpty())
            showLongMessage(
                getString(
                    R.string.tmap_init_failed_format,
                    e.message.orEmpty()
                )
            )
        }
    }

    // 노선 ID를 확인한 후 해당 버스가 지나가는 모든 정류장을 가져온다.
    private fun loadBusStops() {

        executor.execute {

            try {
                val selectedRouteNumber = routeNumber
                    ?: throw Exception(
                        getString(R.string.select_route_from_home)
                    )
                val resolvedRouteId = routeId.orEmpty().ifBlank {
                    BusAPI.getRouteId(selectedRouteNumber)
                }
                val stops = BusAPI.getRouteStops(resolvedRouteId)

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread

                    routeId = resolvedRouteId
                    busStops = stops

                    if (selectedStopId.isNullOrBlank() &&
                        selectedStopName.isNullOrBlank()
                    ) {
                        val startIndex = findBoardingStopIndex(stops)
                        stops.lastOrNull()
                            ?.takeIf { startIndex >= 0 && it.order > stops[startIndex].order }
                            ?.let {
                                selectedStopId = it.id
                                selectedStopName = it.name
                            }
                    }

                    updateStopInfo()
                    saveRouteSelection()

                    // 하차 정류장까지 선택된 경우 승차~하차 구간만 지도에 표시한다.
                    showSelectedRoute()
                }

            } catch (e: Exception) {

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    txtRouteMapStatus.text = getString(R.string.stop_query_failed_format, e.message.orEmpty())
                    showLongMessage(
                        getString(
                            R.string.stop_query_failed_format,
                            e.message.orEmpty()
                        )
                    )
                }
            }
        }
    }

    // 정류장에 사용할 수 있는 좌표가 있는지 확인한다.
    private fun hasValidCoordinates(
        stop: RouteStop
    ): Boolean {

        val lat = stop.latitude
        val lon = stop.longitude

        return lat != null &&
                lon != null &&
                lat.isFinite() &&
                lon.isFinite() &&
                lat in -90.0..90.0 &&
                lon in -180.0..180.0
    }

    // 노선 목록에서 승차 정류장의 위치를 찾는다.
    private fun findBoardingStopIndex(
        stops: List<RouteStop>
    ): Int {
        if (!boardingStopId.isNullOrBlank()) {
            val indexById = stops.indexOfFirst { it.id == boardingStopId }
            if (indexById >= 0) return indexById
        }

        val selectedBoardingStopName = boardingStopName ?: return -1
        return stops.indexOfFirst {
            it.name.trim() == selectedBoardingStopName.trim()
        }
    }

    // 전체 노선에서 승차 정류장부터 선택한 하차 정류장까지의 구간을 찾아 그린다.
    private fun showSelectedRoute() {
        if (!::tMapView.isInitialized) return

        roadRequestVersion++
        // 이전 선택 결과가 남지 않도록 기존 경로선과 정류장 마커를 먼저 삭제한다.
        tMapView.removeAllTMapPolyLine()
        tMapView.removeAllMarkerItem()

        if (busStops.isEmpty()) {
            txtRouteMapStatus.setText(R.string.route_coordinates_insufficient)
            return
        }

        // ID를 우선 사용하고, ID가 없으면 정류장 이름으로 승차 위치를 찾는다.
        val startIndex = findBoardingStopIndex(busStops)

        // 사용자가 선택한 하차 정류장이 전체 노선의 몇 번째인지 찾는다.
        val endIndex = if (!selectedStopId.isNullOrBlank()) {
            busStops.indexOfFirst {
                it.id == selectedStopId
            }
        } else {
            val selectedDestinationName = selectedStopName
                ?: return showMapMessage(
                    getString(R.string.select_alighting_guide)
                )
            busStops.indexOfFirst {
                it.name.trim() == selectedDestinationName.trim()
            }
        }

        if (startIndex == -1) {
            showMapMessage(getString(R.string.boarding_stop_not_found))
            return
        }

        if (endIndex == -1) {
            showMapMessage(getString(R.string.alighting_stop_not_found))
            return
        }

        if (endIndex <= startIndex) {
            showMapMessage(
                getString(R.string.select_alighting_after_boarding)
            )
            return
        }

        // 전체 목록에서 실제 탑승 구간에 포함되는 정류장만 잘라낸다.
        val selectedStops = busStops.subList(
            startIndex,
            endIndex + 1
        )

        val validStops = selectedStops.filter {
            hasValidCoordinates(it)
        }

        if (validStops.size < 2) {
            showMapMessage(
                getString(R.string.route_coordinates_insufficient)
            )
            return
        }

        // 좌표가 없는 끝 정류장을 다른 정류장으로 잘못 표시하지 않도록 전체 구간을 전달한다.
        showSelectedMarkers(selectedStops)

        // 선택 구간 전체가 보이도록 지도의 중심과 확대 수준을 조정한다.
        moveCameraToRoute(validStops)
        if (!hasValidCoordinates(selectedStops.first()) || !hasValidCoordinates(selectedStops.last())) {
            txtRouteMapStatus.setText(R.string.route_road_missing_coordinates)
            return
        }
        loadRoadPath(selectedStops)
    }

    // 선택한 구간의 도로 경로를 조회하거나 저장된 결과를 사용한다.
    private fun loadRoadPath(stops: List<RouteStop>) {
        if (!hasValidCoordinates(stops.first()) || !hasValidCoordinates(stops.last())) return
        val coordinates = stops.filter { hasValidCoordinates(it) }.map {
            RouteAPI.Point(it.latitude!!, it.longitude!!)
        }
        val points = coordinates.filterIndexed { index, point ->
            index == 0 || point != coordinates[index - 1]
        }
        if (points.size < 2) {
            txtRouteMapStatus.setText(R.string.route_road_missing_coordinates)
            return
        }
        val cacheKey = points.joinToString(";") { "${it.latitude},${it.longitude}" }
        roadPathCache[cacheKey]?.let {
            drawRoadPath(it, stops.size - 1)
            return
        }
        val version = roadRequestVersion
        txtRouteMapStatus.setText(R.string.route_road_loading)
        executor.execute {
            val result = runCatching {
                val paths = mutableListOf<List<RouteAPI.Point>>()
                // 출발 + 경유 5개 + 도착을 묶고, 마지막 지점부터 다음 구간을 이어 조회한다.
                val sections = points.windowed(size = 7, step = 6, partialWindows = true)
                    .filter { it.size >= 2 }
                for (section in sections) {
                    if (version != roadRequestVersion) return@execute
                    paths.addAll(TmapAPI.getRoadPath(section))
                }
                paths.toList()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || version != roadRequestVersion) return@runOnUiThread
                result.fold({ paths ->
                    roadPathCache[cacheKey] = paths
                    drawRoadPath(paths, stops.size - 1)
                }, { error ->
                    txtRouteMapStatus.text = getString(R.string.route_road_failed, error.message.orEmpty())
                })
            }
        }
    }

    // 조회한 도로 경로를 지도에 선으로 표시한다.
    private fun drawRoadPath(paths: List<List<RouteAPI.Point>>, stopCount: Int) {
        tMapView.removeAllTMapPolyLine()
        paths.forEachIndexed { index, points ->
            tMapView.addRouteLine("${ROUTE_LINE_ID}_$index", points, Color.rgb(33, 99, 197), 6f)
        }
        tMapView.showRoutePoints(paths.flatten().map { TMapPoint(it.latitude, it.longitude) })
        txtRouteMapStatus.text = getString(R.string.route_road_legend, stopCount)
    }

    // 지도 상태 안내를 표시한다.
    private fun showMapMessage(message: String) {
        txtRouteMapStatus.text = message
        showMessage(message)
    }

    // 첫 정류장은 승차, 마지막은 하차, 나머지는 중간 정류장 마커를 사용한다.
    private fun showSelectedMarkers(
        stops: List<RouteStop>
    ) {

        stops.forEachIndexed { index, stop ->
            if (!hasValidCoordinates(stop)) return@forEachIndexed

            val latitude = stop.latitude ?: return@forEachIndexed
            val longitude = stop.longitude ?: return@forEachIndexed

            val marker = TMapMarkerItem().apply {

                setTMapPoint(
                    TMapPoint(latitude, longitude)
                )

                setName(stop.name)
                setPosition(0.5f, if (index == 0 || index == stops.lastIndex) 1f else 0.5f)
                setIcon(
                    when (index) {
                        0 -> boardingMarkerIcon
                        stops.lastIndex -> alightingMarkerIcon
                        else -> intermediateMarkerIcon
                    }
                )

                setVisible(TMapMarkerItem.VISIBLE)

                setCanShowCallout(true)
                setCalloutTitle(when (index) {
                    0 -> getString(R.string.route_map_boarding_callout, stop.name)
                    stops.lastIndex -> getString(R.string.route_map_alighting_callout, stop.name)
                    else -> stop.name
                })
            }

            tMapView.addMarkerItem(
                "selected_stop_${index}_${stop.id}",
                marker
            )
        }
    }

    // 정류장 종류에 맞는 지도 마커 그림을 만든다.
    private fun createStopMarkerIcon(type: StopMarkerType): Bitmap {
        val density = resources.displayMetrics.density
        if (type == StopMarkerType.INTERMEDIATE) {
            val size = (18 * density).toInt().coerceAtLeast(18)
            val bitmap = createBitmap(size, size)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawCircle(size / 2f, size / 2f, size * 0.27f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * density
            paint.color = Color.rgb(33, 99, 197)
            canvas.drawCircle(size / 2f, size / 2f, size * 0.27f, paint)
            return bitmap
        }

        // 승하차 지점은 추천 지도와 같은 글자 마커로 강조한다.
        val bitmap = createBitmap((48 * density).toInt(), (30 * density).toInt())
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (type == StopMarkerType.BOARDING) Color.rgb(33, 99, 197)
                else Color.rgb(220, 128, 54)
        }
        canvas.drawRoundRect(RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()),
            8 * density, 8 * density, paint)
        paint.color = Color.WHITE
        paint.textSize = 12 * density
        paint.textAlign = Paint.Align.CENTER
        val label = getString(if (type == StopMarkerType.BOARDING)
            R.string.route_map_boarding_marker else R.string.route_map_alighting_marker)
        val baseline = bitmap.height / 2f - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(label, bitmap.width / 2f, baseline, paint)
        return bitmap
    }

    // 모든 정류장 좌표의 범위를 계산해 선택 구간이 한 화면에 들어오게 한다.
    private fun moveCameraToRoute(
        stops: List<RouteStop>
    ) {

        tMapView.showRoutePoints(stops.filter { hasValidCoordinates(it) }.map {
            TMapPoint(it.latitude!!, it.longitude!!)
        })
    }

    // 선택한 승하차 정류장과 예약 버튼 상태를 갱신한다.
    private fun updateStopInfo() {
        btnReserveRoute.isEnabled = !routeId.isNullOrBlank() && !routeNumber.isNullOrBlank() &&
            selectedReservationStops() != null

        val startName = boardingStopName
        val endName = selectedStopName

        if (routeNumber == null || startName == null) {
            txtStart.text = getString(
                R.string.boarding_value_format,
                getString(R.string.not_selected)
            )
            txtEnd.text = getString(
                R.string.alighting_value_format,
                getString(R.string.not_selected)
            )
            txtRouteSummary.setText(R.string.select_route_from_home)
            return
        }

        txtStart.text = getString(
            R.string.boarding_value_format,
            startName
        )

        txtEnd.text = getString(
            R.string.alighting_value_format,
            endName ?: getString(R.string.not_selected)
        )

        txtRouteSummary.text = if (endName == null) {
            getString(R.string.route_summary_prompt_format, startName)
        } else {
            getString(R.string.route_summary_format, startName, endName)
        }
    }

    // 화면의 버튼과 메뉴에 클릭 동작을 연결한다.
    private fun setupListeners() {

        findViewById<TextView>(R.id.btnHome)
            .setOnClickListener { BottomNavigation.navigateHome(this) }

        btnSelectStop.setOnClickListener {
            boardingGeofence.cancel()
            openSelectStopScreen()
        }
        btnReserveRoute.setOnClickListener { reserveSelectedRoute() }

        BottomNavigation.setup(this, R.id.navRoute)
    }

    // 예약할 수 있는 승차 정류장과 하차 정류장을 찾는다.
    private fun selectedReservationStops(): Pair<RouteStop, RouteStop>? {
        val boardingIndex = findBoardingStopIndex(busStops)
        val alightingIndex = if (!selectedStopId.isNullOrBlank()) {
            busStops.indexOfFirst { it.id == selectedStopId }
        } else {
            val name = selectedStopName?.trim()?.takeIf { it.isNotBlank() } ?: return null
            busStops.indexOfFirst { it.name.trim() == name }
        }
        if (boardingIndex < 0 || alightingIndex <= boardingIndex) return null
        val boarding = busStops[boardingIndex]
        val alighting = busStops[alightingIndex]
        if (boarding.id.isBlank() || alighting.id.isBlank()) return null
        return boarding to alighting
    }

    // 선택한 경로 정보로 예약을 만든다.
    private fun reserveSelectedRoute(loginChecked: Boolean = false) {
        val stops = selectedReservationStops()
        val currentRouteId = routeId
        val currentRouteNumber = routeNumber
        if (stops == null || currentRouteId.isNullOrBlank() || currentRouteNumber.isNullOrBlank()) {
            showMessage(R.string.local_reservation_select_stops)
            return
        }
        if (!loginChecked) {
            if (checkingLogin) return
            checkingLogin = true
            btnReserveRoute.isEnabled = false
            ProfileActivity.checkLogin(this, executor) { loggedIn ->
                checkingLogin = false
                btnReserveRoute.isEnabled = true
                when (loggedIn) {
                    true -> reserveSelectedRoute(true)
                    false -> {
                        ProfileActivity.openForLogin(this, ProfileActivity.REQUEST_RESERVATION_LOGIN, R.string.auth_reservation_required)
                    }
                    null -> Unit
                }
            }
            return
        }
        val reservation = ReservationStore.Reservation(
            routeId = currentRouteId,
            routeNumber = currentRouteNumber,
            boardingStopId = stops.first.id,
            boardingStopName = stops.first.name,
            alightingStopId = stops.second.id,
            alightingStopName = stops.second.name,
            boardingLatitude = stops.first.latitude,
            boardingLongitude = stops.first.longitude
        )
        boardingGeofence.cancel()
        btnReserveRoute.isEnabled = false
        boardingGeofence.check(reservation.boardingLatitude, reservation.boardingLongitude) { allowed ->
            if (allowed) {
                ReservationActivity.saveAndOpen(this, reservation)
            }
            updateStopInfo()
        }
    }

    // 하차 정류장 선택 화면을 연다.
    private fun openSelectStopScreen() {

        if (!hasRouteSelection()) {
            showMessage(getString(R.string.select_route_from_home))
            return
        }

        val intent = Intent(
            this,
            SelectStopActivity::class.java
        ).apply {
            putExtra(EXTRA_ROUTE_ID, routeId)
            putExtra(EXTRA_ROUTE_NUMBER, routeNumber)
            putExtra(EXTRA_BOARDING_STOP_ID, boardingStopId)
            putExtra(EXTRA_BOARDING_STOP_NAME, boardingStopName)
        }

        @Suppress("DEPRECATION")
        startActivityForResult(
            intent,
            REQUEST_SELECT_STOP
        )
    }

    // 이전 화면에서 선택한 결과를 받아 반영한다.
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {

        super.onActivityResult(
            requestCode,
            resultCode,
            data
        )
        if (requestCode == ProfileActivity.REQUEST_RESERVATION_LOGIN) {
            if (resultCode == RESULT_OK) reserveSelectedRoute(true)
            else showMessage(R.string.auth_reservation_cancelled)
            return
        }


        if (
            requestCode == REQUEST_SELECT_STOP &&
            resultCode == RESULT_OK
        ) {

            selectedStopId =
                data?.getStringExtra(EXTRA_SELECTED_STOP_ID)

            selectedStopName =
                data?.getStringExtra(EXTRA_SELECTED_STOP_NAME)

            updateStopInfo()
            saveRouteSelection()

            // 새 하차 정류장을 저장한 뒤 변경된 구간으로 지도와 안내 문구를 갱신한다.
            showSelectedRoute()

            showMessage(
                getString(
                    R.string.selected_alighting_stop_format,
                    selectedStopName.orEmpty()
                )
            )
        }
    }

    // 사용자가 선택한 권한 허용 결과를 처리한다.
    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        boardingGeofence.onRequestPermissionsResult(requestCode)
    }

    // 화면이 보이지 않을 때 진행 중인 갱신이나 위치 확인을 정리한다.
    override fun onStop() {
        boardingGeofence.cancel()
        super.onStop()
    }

    // 화면 종료 시 작업과 콜백을 정리한다.
    override fun onDestroy() {
        boardingGeofence.cancel()
        roadRequestVersion++
        executor.shutdownNow()
        super.onDestroy()
    }

}
