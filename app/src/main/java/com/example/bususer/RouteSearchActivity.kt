package com.example.bususer

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Typeface
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.graphics.toColorInt
import com.example.bususer.BottomNavigation.dp
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.example.bususer.BusRouteAPI.Place
import java.util.concurrent.Executors

class RouteSearchActivity : Activity() {
    private val executor = Executors.newFixedThreadPool(2)
    private val preferences by lazy { getSharedPreferences("destination_route", MODE_PRIVATE) }
    private lateinit var startInput: EditText
    private lateinit var endInput: EditText
    private lateinit var status: TextView
    private var start: Place? = null
    private var end: Place? = null
    private val searchHandler = Handler(Looper.getMainLooper())
    private val pendingSearches = arrayOfNulls<Runnable>(2)
    private val searchVersions = IntArray(2)
    private val searching = BooleanArray(2)
    private var selectingPlace = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_route_search)
        startInput = findViewById(R.id.destinationStartInput)
        endInput = findViewById(R.id.destinationEndInput)
        status = findViewById(R.id.destinationStatus)

        findViewById<Button>(R.id.destinationBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.destinationServerSettings).setOnClickListener { showServerSettings() }
        findViewById<Button>(R.id.destinationSearch).setOnClickListener { openRecommendedRoutes() }
        findViewById<Button>(R.id.destinationUseHome).apply {
            isEnabled = hasHomePosition()
            setOnClickListener {
                val lat = intent.getDoubleExtra(SearchActivity.EXTRA_CURRENT_LATITUDE, Double.NaN)
                val lng = intent.getDoubleExtra(SearchActivity.EXTRA_CURRENT_LONGITUDE, Double.NaN)
                if (validPoint(lat, lng)) selectPlace(true, Place(getString(R.string.destination_home_position), lat, lng))
            }
        }
        // 입력 내용을 바꾸면 기존 좌표를 무효화해 엉뚱한 위치로 검색하지 않도록 한다.
        startInput.doAfterTextChanged { if (!selectingPlace) inputChanged(true) }
        endInput.doAfterTextChanged { if (!selectingPlace) inputChanged(false) }
        updateSearchButton()
    }

    // 입력이 멈춘 뒤 500ms 후 검색한다. 두 입력창의 요청은 각각 관리한다.
    private fun inputChanged(isStart: Boolean) {
        if (isStart) start = null else end = null
        cancelSearch(isStart)
        resultContainer(isStart).removeAllViews()
        resultContainer(isStart).isVisible = false
        pointView(isStart).setText(R.string.destination_search_needed)
        updateSearchButton()
        val query = input(isStart).text.toString().trim()
        if (query.length < 2) {
            if (query.isNotEmpty()) pointView(isStart).setText(R.string.destination_query_too_short)
            return
        }
        val index = if (isStart) 0 else 1
        val task = Runnable { choosePlace(isStart) }
        pendingSearches[index] = task
        searchHandler.postDelayed(task, 500L)
    }

    private fun input(isStart: Boolean) = if (isStart) startInput else endInput

    private fun pointView(isStart: Boolean): TextView =
        findViewById(if (isStart) R.id.destinationStartPoint else R.id.destinationEndPoint)

    private fun resultContainer(isStart: Boolean): LinearLayout =
        findViewById(if (isStart) R.id.destinationStartResults else R.id.destinationEndResults)

    private fun updateSearchButton() {
        findViewById<Button>(R.id.destinationSearch).isEnabled = start != null && end != null
    }

    private fun cancelSearch(isStart: Boolean) {
        val index = if (isStart) 0 else 1
        pendingSearches[index]?.let { searchHandler.removeCallbacks(it) }
        pendingSearches[index] = null
        searchVersions[index]++
        searching[index] = false
        findViewById<View>(R.id.destinationProgress).isVisible = searching.any { it }
    }

    private fun showServerSettings() {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.destination_server_hint)
            setText(preferences.getString("server", BusRouteAPI.DEFAULT_SERVER))
            setSingleLine()
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.destination_server)
            .setView(input).setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val server = BusRouteAPI.serverAddress(input.text.toString())
                    val isDebug = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
                    require(isDebug || server.startsWith("https://")) { "배포 앱에서는 HTTPS 서버 주소를 입력해 주세요." }
                    preferences.edit { putString("server", server) }
                    resetStatus()
                    dialog.dismiss()
                } catch (e: IllegalArgumentException) {
                    input.error = e.message
                }
            }
        }
        dialog.show()
    }

    private fun choosePlace(isStart: Boolean) {
        cancelSearch(isStart)
        val query = input(isStart).text.toString().trim()
        val container = resultContainer(isStart)
        container.removeAllViews()
        container.isVisible = false
        if (query.length < 2) {
            pointView(isStart).setText(R.string.destination_query_too_short)
            return
        }
        val index = if (isStart) 0 else 1
        val version = searchVersions[index]
        searching[index] = true
        findViewById<View>(R.id.destinationProgress).isVisible = true
        pointView(isStart).setText(R.string.destination_place_searching)
        executor.execute {
            val result = runCatching { findPlaces(query) }
            runOnUiThread {
                // 이전 요청이 늦게 끝나도 새 입력이나 선택한 위치를 덮어쓰지 않는다.
                if (isFinishing || isDestroyed || version != searchVersions[index]) return@runOnUiThread
                searching[index] = false
                findViewById<View>(R.id.destinationProgress).isVisible = searching.any { it }
                result.fold({ places ->
                    showPlaces(isStart, places)
                }, { error ->
                    val message = when (error) {
                        is java.net.SocketTimeoutException -> "응답 시간이 초과되었습니다. 다시 검색해 주세요."
                        is java.net.ConnectException, is java.net.UnknownHostException -> "카카오 검색에 연결할 수 없습니다. 인터넷 연결을 확인해 주세요."
                        else -> error.message.orEmpty()
                    }
                    pointView(isStart).text = getString(R.string.destination_error, message)
                })
            }
        }
    }

    private fun showPlaces(isStart: Boolean, places: List<KakaoAPI.SearchResult>) {
        val container = resultContainer(isStart)
        if (places.isEmpty()) {
            pointView(isStart).setText(R.string.destination_no_places)
            return
        }
        pointView(isStart).text = getString(R.string.destination_place_count, places.size)
        places.forEach { result ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                minimumHeight = dp(48)
                isFocusable = true
                isClickable = true
                setBackgroundResource(R.drawable.bg_route_input)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }
            row.addView(TextView(this).apply {
                text = result.place.name
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor("#202936".toColorInt())
            })
            row.addView(TextView(this).apply {
                text = result.address.ifBlank { coordinates(result.place) }
                textSize = 12f
                setTextColor("#667085".toColorInt())
                setPadding(0, dp(4), 0, 0)
            })
            row.setOnClickListener { selectPlace(isStart, result.place) }
            container.addView(row)
        }
        container.isVisible = true
    }

    private fun findPlaces(query: String): List<KakaoAPI.SearchResult> {
        val values = query.split(',')
        if (values.size == 2) {
            val lat = values[0].trim().toDoubleOrNull()
            val lng = values[1].trim().toDoubleOrNull()
            if (lat != null && lng != null) {
                require(validPoint(lat, lng)) { getString(R.string.destination_coordinate_error) }
                return listOf(KakaoAPI.SearchResult(Place(query, lat, lng), ""))
            }
        }
        return KakaoAPI.search(query)
    }

    private fun validPoint(lat: Double, lng: Double) =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0

    private fun hasHomePosition() = intent.hasExtra(SearchActivity.EXTRA_CURRENT_LATITUDE) &&
            intent.hasExtra(SearchActivity.EXTRA_CURRENT_LONGITUDE)

    private fun selectPlace(isStart: Boolean, place: Place) {
        cancelSearch(isStart)
        // 결과 선택으로 글자를 바꿀 때는 다시 자동 검색하지 않는다.
        selectingPlace = true
        input(isStart).setText(place.name)
        input(isStart).setSelection(place.name.length)
        selectingPlace = false
        if (isStart) start = place else end = place
        resultContainer(isStart).removeAllViews()
        resultContainer(isStart).isVisible = false
        updateSearchButton()
        findViewById<TextView>(if (isStart) R.id.destinationStartPoint else R.id.destinationEndPoint).text = coordinates(place)
        status.text = getString(R.string.destination_place_selected, place.name)
    }

    private fun coordinates(place: Place) = getString(
        R.string.destination_coordinates, place.latitude, place.longitude
    )

    private fun openRecommendedRoutes() {
        val origin = start
        val destination = end
        if (origin == null || destination == null) {
            status.setText(R.string.destination_select_both)
            return
        }
        if (origin.latitude == destination.latitude && origin.longitude == destination.longitude) {
            status.setText(R.string.destination_same_place)
            return
        }
        val server = preferences.getString("server", BusRouteAPI.DEFAULT_SERVER) ?: BusRouteAPI.DEFAULT_SERVER
        // 검색 조건만 전달하고, 결과 조회는 추천 경로 화면에서 진행한다.
        startActivity(RecommendedRouteActivity.createIntent(this, origin, destination, server))
    }

    private fun resetStatus() {
        status.setText(R.string.destination_ready)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        listOf("start" to start, "end" to end).forEach { (key, place) ->
            place?.let {
                outState.putString("${key}_name", it.name)
                outState.putDouble("${key}_lat", it.latitude)
                outState.putDouble("${key}_lng", it.longitude)
            }
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        // EditText 자동 복원이 끝난 다음 선택 좌표를 복원한다.
        listOf("start", "end").forEach { key ->
            savedInstanceState.getString("${key}_name")?.let { name ->
                selectPlace(key == "start", Place(name, savedInstanceState.getDouble("${key}_lat"), savedInstanceState.getDouble("${key}_lng")))
            }
        }
    }

    override fun onDestroy() {
        searchHandler.removeCallbacksAndMessages(null)
        searchVersions[0]++
        searchVersions[1]++
        executor.shutdownNow()
        super.onDestroy()
    }

}
