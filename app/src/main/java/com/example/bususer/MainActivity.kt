package com.example.bususer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.bususer.BusAPI.NearbyBusStop
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        private const val LOCATION_REQUEST = 100
    }

    private lateinit var locationManager: LocationManager
    private lateinit var nearbyStopContainer: LinearLayout
    private lateinit var tvStopStatus: TextView
    private lateinit var tvLocation: TextView
    private lateinit var etSearch: EditText

    private var allStops: List<NearbyBusStop> = emptyList()

    // GPS를 얻기 전에는 테스트 좌표를 사용하고, 위치가 확인되면 실제 좌표로 바꾼다.
    private var currentLat = TmapAPI.TEST_LATITUDE
    private var currentLon = TmapAPI.TEST_LONGITUDE

    // 화면이 멈추지 않도록 API를 백그라운드에서 실행하되, 동시 요청은 최대 3개로 제한한다.
    private val apiExecutor = Executors.newFixedThreadPool(3)

    // 같은 정류장의 방면을 중복 조회하지 않도록 완료 결과와 조회 중인 ID를 각각 기억한다.
    private val directionCache = mutableMapOf<String, String>()
    private val directionLoading = mutableSetOf<String>()

    private val locationHandler = Handler(Looper.getMainLooper())
    private var waitingForLocation = false
    private var locationVersion = 0
    private val locationTimeout = Runnable {
        if (waitingForLocation) showLocationFailure(R.string.home_location_timeout)
    }

    private val locationListener = object : LocationListener {
        // 새로 받은 위치를 현재 작업에 반영한다.
        override fun onLocationChanged(location: Location) {
            if (!waitingForLocation || !isValidCoordinate(location.latitude, location.longitude)) return
            stopLocationRequest()
            loadNearbyStops(location.latitude, location.longitude)
        }
    }

    // 화면을 생성하고 데이터와 버튼 동작을 준비한다.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        nearbyStopContainer = findViewById(R.id.nearbyStopContainer)
        tvStopStatus = findViewById(R.id.tvStopStatus)
        tvLocation = findViewById(R.id.tvLocation)
        etSearch = findViewById(R.id.etSearch)

        val btnNearbyMap = findViewById<LinearLayout>(R.id.btnNearbyMap)
        val btnRouteSearch = findViewById<LinearLayout>(R.id.btnRouteSearch)
        val btnRefreshLocation = findViewById<TextView>(R.id.btnRefreshLocation)
        val navHome = findViewById<TextView>(R.id.navHome)

        btnNearbyMap.setOnClickListener { openMap() }
        btnRefreshLocation.setOnClickListener { requestLocation(forceRefresh = true) }

        etSearch.apply {
            isFocusable = false
            isClickable = true

            setOnClickListener {
                val intent = Intent(
                    this@MainActivity,
                    SearchActivity::class.java
                ).apply {
                    putExtra(SearchActivity.EXTRA_CURRENT_LATITUDE, currentLat)
                    putExtra(SearchActivity.EXTRA_CURRENT_LONGITUDE, currentLon)
                }

                startActivity(intent)
            }
        }

        btnRouteSearch.setOnClickListener {
            startActivity(Intent(this, RouteSearchActivity::class.java).apply {
                putExtra(SearchActivity.EXTRA_CURRENT_LATITUDE, currentLat)
                putExtra(SearchActivity.EXTRA_CURRENT_LONGITUDE, currentLon)
            })
        }
        BottomNavigation.setup(this, R.id.navHome)
        navHome.setOnClickListener {
            etSearch.setText("")
            renderStops()
        }
        if (TmapAPI.USE_TEST_LOCATION) {
            loadNearbyStops(TmapAPI.TEST_LATITUDE, TmapAPI.TEST_LONGITUDE, testLocation = true)
        } else {
            requestLocation()
        }
    }

    // 위치 권한을 확인하고 현재 위치 조회를 시작한다.
    private fun requestLocation(forceRefresh: Boolean = false) {
        if (!ensureLocationPermission(LOCATION_REQUEST)) return
        startLocation(forceRefresh)
    }

    // 저장된 위치를 확인하거나 새 위치 수신을 시작한다.
    private fun startLocation(forceRefresh: Boolean = false) {
        stopLocationRequest()
        locationVersion++
        try {
            if (!forceRefresh) {
                val lastLocation = locationManager.latestKnownLocation()
                if (lastLocation != null && isValidCoordinate(lastLocation.latitude, lastLocation.longitude)) {
                    loadNearbyStops(lastLocation.latitude, lastLocation.longitude)
                    return
                }
            }

            // GPS와 네트워크 위치를 같이 요청하고 먼저 받은 유효한 위치를 사용한다.
            val precise = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val providers = locationManager.getProviders(true).filter {
                it == LocationManager.NETWORK_PROVIDER || (precise && it == LocationManager.GPS_PROVIDER)
            }
            if (providers.isEmpty()) {
                showLocationFailure(R.string.location_service_required)
                return
            }

            tvLocation.setText(R.string.checking_location)
            tvStopStatus.setText(R.string.refreshing_current_location)
            waitingForLocation = true
            for (provider in providers) {
                locationManager.requestLocationUpdates(provider, 1000L, 0f, locationListener)
            }
            locationHandler.postDelayed(locationTimeout, 12_000L)
        } catch (_: SecurityException) {
            showLocationFailure(R.string.location_permission_required)
        } catch (_: IllegalArgumentException) {
            showLocationFailure(R.string.home_location_timeout)
        }
    }

    private fun stopLocationRequest() {
        waitingForLocation = false
        locationHandler.removeCallbacks(locationTimeout)
        runCatching { locationManager.removeUpdates(locationListener) }
    }

    private fun showLocationFailure(message: Int) {
        stopLocationRequest()
        tvLocation.setText(R.string.home_location_unavailable)
        tvStopStatus.setText(message)
    }

    // 현재 좌표 주변의 정류장을 조회한다.
    private fun loadNearbyStops(latitude: Double, longitude: Double, testLocation: Boolean = false) {
        val version = ++locationVersion

        // 주소와 정류장 조회가 끝나기 전까지 사용자에게 로딩 상태를 보여준다.
        tvLocation.setText(R.string.checking_location)
        tvStopStatus.setText(R.string.nearby_stops_loading)

        // 첫 번째 작업: Tmap API로 위·경도를 동 단위 주소로 변환한다.
        apiExecutor.execute {
            try {
                val address = TmapAPI.getDongAddress(
                    latitude,
                    longitude
                )

                runOnUiThread {
                    if (isScreenClosed || version != locationVersion) return@runOnUiThread

                    tvLocation.text = if (testLocation) {
                        getString(R.string.test_location_format, address)
                    } else {
                        address
                    }
                }

            } catch (e: Exception) {
                Log.e(
                    "TMAP_ADDRESS",
                    "주소 조회 실패",
                    e
                )

                runOnUiThread {
                    if (isScreenClosed || version != locationVersion) return@runOnUiThread

                    tvLocation.text = if (testLocation) {
                        getString(R.string.test_location_address_failed)
                    } else {
                        getString(R.string.address_lookup_failed)
                    }
                }
            }
        }

        // 두 번째 작업: 진주시 버스 API에서 현재 좌표 기준 300m 이내 정류장을 가져온다.
        apiExecutor.execute {
            try {
                val stops = BusAPI.getNearbyStops(latitude, longitude)

                runOnUiThread {
                    if (isScreenClosed || version != locationVersion) return@runOnUiThread

                    allStops = stops
                    currentLat = latitude
                    currentLon = longitude

                    renderStops()
                }

            } catch (e: Exception) {
                runOnUiThread {
                    if (!isScreenClosed && version == locationVersion) {
                        tvStopStatus.text = getString(
                            R.string.stop_query_failed_format,
                            e.message.orEmpty()
                        )
                    }
                }
            }
        }
    }

    // 정류장 목록을 카드로 표시한다.
    private fun renderStops() {
        nearbyStopContainer.removeAllViews()

        val stops = allStops

        if (stops.isEmpty()) {
            tvStopStatus.setText(R.string.no_nearby_stops)
            return
        }
        tvStopStatus.text = getString(
            R.string.nearby_stop_count_format,
            stops.size
        )

        for (stop in stops) {
            val distance = BusAPI.distanceMeters(
                currentLat, currentLon, stop.latitude, stop.longitude
            )

            val card = createStopCard(
                nearbyStopContainer, stop, distance,
                directionCache[stop.id] ?: getString(R.string.direction_loading)
            )
            card.setOnClickListener { openBusStopActivity(stop, distance) }
            nearbyStopContainer.addView(card)

            loadStopDirection(stop.id)
        }
    }

    // 정류장의 운행 방면을 조회한다.
    private fun loadStopDirection(nodeId: String) {
        if (directionCache.containsKey(nodeId) || !directionLoading.add(nodeId)) {
            return
        }

        apiExecutor.execute {
            try {
                // 여러 노선의 다음 정류장을 비교해 이 정류장의 대표 방면을 구한다.
                val direction = BusAPI.getStopDirection(nodeId)
                runOnUiThread {
                    directionLoading.remove(nodeId)
                    if (isScreenClosed) return@runOnUiThread
                    directionCache[nodeId] = direction
                    updateDirectionViews(nodeId, direction)
                }
            } catch (e: Exception) {
                Log.e("BUSUSER_DIRECTION", "방면 조회 실패: $nodeId", e)
                runOnUiThread {
                    directionLoading.remove(nodeId)
                    if (!isScreenClosed) {
                        updateDirectionViews(
                            nodeId,
                            getString(R.string.direction_lookup_failed)
                        )
                    }
                }
            }
        }
    }

    // 목록을 다시 그린 경우에도 정류장 ID가 같은 카드에 방면 조회 결과를 적용한다.
    private fun updateDirectionViews(nodeId: String, direction: String) {
        for (i in 0 until nearbyStopContainer.childCount) {
            val card = nearbyStopContainer.getChildAt(i) as? LinearLayout ?: continue
            if (card.tag != nodeId) continue
            val directionView = card.findViewById<TextView>(R.id.stopCardDirection) ?: continue
            directionView.text = direction
        }
    }

    // 선택한 정류장의 상세 화면을 연다.
    private fun openBusStopActivity(
        stop: NearbyBusStop,
        distance: Float
    ) {
        startActivity(BusStopActivity.createIntent(this, stop, distance))
    }

    // 주변 정류장 지도 화면을 연다.
    private fun openMap() {
        startActivity(Intent(this, NearbyMapActivity::class.java))
    }

    // 사용자가 선택한 권한 허용 결과를 처리한다.
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_REQUEST) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                startLocation(forceRefresh = true)
            } else {
                locationVersion++
                showLocationFailure(R.string.location_permission_denied)
            }
        }
    }

    // 화면 종료 시 작업과 콜백을 정리한다.
    override fun onDestroy() {
        stopLocationRequest()
        apiExecutor.shutdownNow()
        super.onDestroy()
    }
}
