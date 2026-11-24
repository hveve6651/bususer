package com.example.bususer

import android.content.Intent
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
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.example.bususer.RouteAPI.Place
import java.util.concurrent.Executors

class RouteSearchActivity : Activity() {
    private var checkingLogin = false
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

    // 화면을 생성하고 데이터와 버튼 동작을 준비한다.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_route_search)
        startInput = findViewById(R.id.destinationStartInput)
        endInput = findViewById(R.id.destinationEndInput)
        status = findViewById(R.id.destinationStatus)
        findViewById<View>(R.id.developerSettings).isVisible = BuildConfig.DEBUG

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
        if (savedInstanceState == null && !AuthAPI.hasSession(this)) {
            ProfileActivity.openForLogin(this, ProfileActivity.REQUEST_ENTRY_LOGIN, R.string.auth_search_required)
        }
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

    // 해당 입력칸을 찾아 반환한다.
    private fun input(isStart: Boolean) = if (isStart) startInput else endInput

    // 선택한 위치의 좌표 안내 영역을 찾는다.
    private fun pointView(isStart: Boolean): TextView =
        findViewById(if (isStart) R.id.destinationStartPoint else R.id.destinationEndPoint)

    // 출발지 또는 도착지의 검색 결과 영역을 찾는다.
    private fun resultContainer(isStart: Boolean): LinearLayout =
        findViewById(if (isStart) R.id.destinationStartResults else R.id.destinationEndResults)

    // 출발지와 도착지 선택 상태에 맞게 검색 버튼을 설정한다.
    private fun updateSearchButton() {
        findViewById<Button>(R.id.destinationSearch).isEnabled = start != null && end != null
    }

    // 해당 입력칸에서 진행 중인 장소 검색을 취소한다.
    private fun cancelSearch(isStart: Boolean) {
        val index = if (isStart) 0 else 1
        pendingSearches[index]?.let { searchHandler.removeCallbacks(it) }
        pendingSearches[index] = null
        searchVersions[index]++
        searching[index] = false
        findViewById<View>(R.id.destinationProgress).isVisible = searching.any { it }
    }

    // 경로 서버 주소 설정 창을 연다.
    private fun showServerSettings() {
        if (!BuildConfig.DEBUG) return
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.destination_server_hint)
            setText(preferences.getString("server", RouteAPI.DEFAULT_SERVER))
            setSingleLine()
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.destination_server)
            .setView(input).setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val server = RouteAPI.serverAddress(input.text.toString())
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

    // 입력한 검색어로 장소 후보를 조회한다.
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
                    // 입력 좌표 오류는 설명하고, 통신 오류는 다시 시도할 수 있게 한다.
                    val message = if (error is IllegalArgumentException) {
                        error.message.orEmpty()
                    } else getString(R.string.connection_failed)
                    pointView(isStart).text = message
                    val container = resultContainer(isStart)
                    container.removeAllViews()
                    val retry = Button(this)
                    retry.setText(R.string.connection_retry)
                    retry.setOnClickListener { choosePlace(isStart) }
                    container.addView(retry)
                    container.isVisible = true
                })
            }
        }
    }

    // 검색된 장소 후보를 선택 목록으로 표시한다.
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

    // 좌표 입력을 확인하거나 장소 검색 API를 호출한다.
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

    // 위도와 경도가 유효한 범위인지 확인한다.
    private fun validPoint(lat: Double, lng: Double) =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0

    // 홈 화면에서 현재 좌표가 전달되었는지 확인한다.
    private fun hasHomePosition() = intent.hasExtra(SearchActivity.EXTRA_CURRENT_LATITUDE) &&
            intent.hasExtra(SearchActivity.EXTRA_CURRENT_LONGITUDE)

    // 선택한 장소를 출발지 또는 도착지로 설정한다.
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

    // 장소 좌표를 화면에 표시할 문자열로 바꾼다.
    private fun coordinates(place: Place) = getString(
        R.string.destination_coordinates, place.latitude, place.longitude
    )

    // 선택한 출발지와 도착지로 추천 경로 화면을 연다.
    private fun openRecommendedRoutes(loginChecked: Boolean = false) {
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
        if (!loginChecked) {
            if (checkingLogin) return
            checkingLogin = true
            findViewById<Button>(R.id.destinationSearch).isEnabled = false
            ProfileActivity.checkLogin(this, executor) { loggedIn ->
                checkingLogin = false
                findViewById<Button>(R.id.destinationSearch).isEnabled = true
                when (loggedIn) {
                    true -> openRecommendedRoutes(true)
                    false -> {
                        ProfileActivity.openForLogin(this, ProfileActivity.REQUEST_SEARCH_LOGIN, R.string.auth_search_required)
                    }
                    null -> Unit
                }
            }
            return
        }
        val server = preferences.getString("server", RouteAPI.DEFAULT_SERVER) ?: RouteAPI.DEFAULT_SERVER
        // 검색 조건만 전달하고, 결과 조회는 추천 경로 화면에서 진행한다.
        startActivity(RecommendedRouteActivity.createIntent(this, origin, destination, server))
    }

    // 검색 상태 안내를 초기화한다.
    private fun resetStatus() {
        status.setText(R.string.destination_ready)
    }

    // 화면을 다시 만들 때 필요한 현재 상태를 저장한다.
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

    // 저장된 상태를 읽어 화면을 복원한다.
    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        // EditText 자동 복원이 끝난 다음 선택 좌표를 복원한다.
        listOf("start", "end").forEach { key ->
            savedInstanceState.getString("${key}_name")?.let { name ->
                selectPlace(key == "start", Place(name, savedInstanceState.getDouble("${key}_lat"), savedInstanceState.getDouble("${key}_lng")))
            }
        }
    }

    // 로그인 결과를 받아 입력했던 장소로 경로 검색을 이어간다.
    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ProfileActivity.REQUEST_SEARCH_LOGIN) {
            if (resultCode == RESULT_OK) openRecommendedRoutes(true)
            else status.setText(R.string.auth_search_cancelled)
        } else if (requestCode == ProfileActivity.REQUEST_ENTRY_LOGIN) {
            if (resultCode == RESULT_OK) resetStatus()
            else status.setText(R.string.auth_search_cancelled)
        }
    }

    // 화면 종료 시 작업과 콜백을 정리한다.
    override fun onDestroy() {
        searchHandler.removeCallbacksAndMessages(null)
        searchVersions[0]++
        searchVersions[1]++
        executor.shutdownNow()
        super.onDestroy()
    }

}
