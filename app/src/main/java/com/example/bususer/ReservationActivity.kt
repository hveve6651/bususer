package com.example.bususer

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.bususer.ReservationStore.BoardingStatus
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class ReservationActivity : Activity() {
    companion object {
        // 기존 예약 탭이 열려 있으면 다시 사용한다.
        fun open(activity: Activity) {
            activity.startActivity(Intent(activity, ReservationActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
        }

        // 두 경로 화면에서 예약 저장 결과 안내와 목록 이동을 동일하게 처리한다.
        fun saveAndOpen(activity: Activity, reservation: ReservationStore.Reservation) {
            try {
                val added = ReservationStore.add(activity, reservation)
                activity.showMessage(if (added) R.string.local_reservation_added
                    else R.string.local_reservation_duplicate)
                open(activity)
            } catch (_: Exception) {
                activity.showMessage(R.string.local_reservation_save_failed)
            }
        }
    }

    private val boardingGeofence by lazy { Geofence(this) }

    // 화면을 생성하고 데이터와 버튼 동작을 준비한다.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reservation)

        BottomNavigation.setup(this, R.id.navReservation)

        findViewById<View>(R.id.btnHome).setOnClickListener {
            BottomNavigation.navigateHome(this)
        }
    }

    // 화면으로 돌아오면 최신 내용을 표시한다.
    override fun onResume() {
        super.onResume()
        // 이미 열려 있던 예약 탭으로 돌아온 경우에도 새 내역을 다시 읽는다.
        showReservations()
        syncReservations()
    }

    // 서버와 예약 정보를 맞추고 목록을 갱신한다.
    private fun syncReservations() {
        val owner = runCatching { AuthAPI.reservationOwner(this) }.getOrNull()
        ReservationSync.sync(this) { error ->
            runOnUiThread {
                if (isScreenClosed || runCatching { AuthAPI.reservationOwner(this) }.getOrNull() != owner)
                    return@runOnUiThread
                showReservations()
                findViewById<TextView>(R.id.reservationSyncStatus).text = error ?: "서버 예약과 동기화했습니다."
            }
        }
    }

    // 저장된 예약 목록과 상태를 표시한다.
    private fun showReservations() {
        val container = findViewById<LinearLayout>(R.id.reservationList)
        val count = findViewById<TextView>(R.id.reservationCount)
        val empty = findViewById<View>(R.id.reservationEmpty)
        val scroll = findViewById<View>(R.id.reservationScroll)
        container.removeAllViews()
        try {
            val reservations = ReservationStore.getAll(this)
            count.text = getString(R.string.local_reservation_count, reservations.size)
            empty.isVisible = reservations.isEmpty()
            scroll.isVisible = reservations.isNotEmpty()
            val dateFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.KOREA)
            for (reservation in reservations) {
                val card = layoutInflater.inflate(R.layout.item_reservation, container, false)
                card.findViewById<TextView>(R.id.reservationRouteNumber).text =
                    reservation.routeTitle.ifBlank {
                        getString(R.string.route_title_format, reservation.routeNumber)
                    }
                val state = reservation.boardingStatus
                val completed = state == BoardingStatus.COMPLETED
                val recommended = reservation.routeKey.isNotBlank() || reservation.routeSnapshot.isNotBlank()
                card.findViewById<Button>(R.id.btnReservationDetails).apply {
                    isVisible = recommended
                    setOnClickListener {
                        startActivity(RecommendedRouteActivity.createReservationIntent(this@ReservationActivity, reservation.id))
                    }
                }
                // 완료 내역에 삭제 버튼을 표시하되 결제가 남아 있으면 숨긴다.
                card.findViewById<Button>(R.id.btnDeleteReservation).apply {
                    isVisible = (completed || recommended) && reservation.pendingPaymentLeg == 0
                    setOnClickListener { button -> cancelReservation(reservation, button, deleting = true) }
                }
                card.findViewById<TextView>(R.id.reservationBoardingStop).text =
                    getString(R.string.boarding_value_format, reservation.boardingStopName)
                card.findViewById<TextView>(R.id.reservationAlightingStop).text =
                    getString(R.string.alighting_value_format, reservation.alightingStopName)
                card.findViewById<TextView>(R.id.reservationRouteDetails).apply {
                    isVisible = reservation.routeDetails.isNotBlank()
                    text = reservation.routeDetails
                }
                card.findViewById<TextView>(R.id.reservationSavedAt).text =
                    getString(R.string.local_reservation_saved_time, dateFormat.format(Date(reservation.createdAt)))
                card.findViewById<Button>(R.id.btnConfirmBoarding).apply {
                    isVisible = state != BoardingStatus.PENDING
                    isEnabled = reservation.pendingPaymentLeg > 0 || state != BoardingStatus.COMPLETED
                    setText(if (reservation.pendingPaymentLeg > 0) R.string.payment_open else when (state) {
                        BoardingStatus.BOARDED -> R.string.ride_resume
                        BoardingStatus.COMPLETED -> R.string.local_reservation_alighting_done
                        else -> R.string.local_reservation_confirm_boarding
                    })
                    setOnClickListener {
                        if (reservation.pendingPaymentLeg > 0) {
                            PaymentActivity.open(this@ReservationActivity, reservation, this)
                        } else if (state == BoardingStatus.BOARDED && reservation.rideVehicleId.isNotBlank()) {
                            startActivity(RideActivity.createIntent(this@ReservationActivity, reservation.id))
                        } else {
                            startActivity(BusRouteActivity.createBoardingIntent(this@ReservationActivity, reservation.id))
                        }
                    }
                }
                card.findViewById<Button>(R.id.btnCancelReservation).apply {
                    isVisible = !completed && reservation.pendingPaymentLeg == 0
                    val pending = state == BoardingStatus.PENDING
                    setText(if (pending) R.string.local_reservation_reserve_boarding
                        else R.string.local_reservation_cancel)
                    if (pending) {
                        setBackgroundResource(R.drawable.bg_route_primary_button)
                        setTextColor(Color.WHITE)
                    }
                    setOnClickListener { button ->
                        if (pending) requestBoardingReservation(reservation, button)
                        else cancelReservation(reservation, button)
                    }
                }
                container.addView(card)
            }
        } catch (_: Exception) {
            empty.isVisible = false
            scroll.isVisible = false
            count.setText(R.string.local_reservation_load_failed)
        }
    }

    // 위치 조건을 확인하고 승차 예약을 진행한다.
    private fun requestBoardingReservation(reservation: ReservationStore.Reservation, button: View) {
        boardingGeofence.cancel()
        val point = ReservationStore.boardingPoint(reservation)
        button.isEnabled = false
        boardingGeofence.check(point?.latitude, point?.longitude) { allowed ->
            button.isEnabled = true
            if (allowed) advanceBoarding(reservation, button)
        }
    }

    // 현재 상태를 확인하고 예약을 다음 승차 단계로 변경한다.
    private fun advanceBoarding(reservation: ReservationStore.Reservation, button: View) {
        button.isEnabled = false
        try {
            val updated = ReservationStore.advanceBoarding(this, reservation.id, reservation.boardingStatus)
            val message = if (!updated) R.string.local_reservation_state_changed else when (reservation.boardingStatus) {
                BoardingStatus.PENDING -> R.string.local_reservation_boarding_reserved
                BoardingStatus.RESERVED -> R.string.local_reservation_boarding_confirmed
                BoardingStatus.BOARDED -> R.string.local_reservation_alighting_confirmed
                BoardingStatus.COMPLETED -> R.string.local_reservation_state_changed
            }
            showMessage(message)
            showReservations()
            syncReservations()
        } catch (_: Exception) {
            button.isEnabled = true
            showMessage(R.string.local_reservation_state_failed)
        }
    }

    // 취소 확인 후 선택한 예약을 삭제한다.
    private fun cancelReservation(
        reservation: ReservationStore.Reservation, button: View, deleting: Boolean = false
    ) {
        // 위치 확인 중인 예약을 삭제하면 뒤늦은 탑승 처리도 중단한다.
        boardingGeofence.cancel()
        button.isEnabled = false
        try {
            val cancelled = ReservationStore.cancel(this, reservation.id)
            showMessage(when {
                !cancelled -> R.string.local_reservation_cancel_missing
                deleting -> R.string.local_reservation_deleted
                else -> R.string.local_reservation_cancelled
            })
            showReservations()
            syncReservations()
        } catch (_: Exception) {
            button.isEnabled = true
            showMessage(if (deleting) R.string.local_reservation_delete_failed
                else R.string.local_reservation_cancel_failed)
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
        super.onDestroy()
    }

}
