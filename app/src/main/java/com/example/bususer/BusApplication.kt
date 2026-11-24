package com.example.bususer

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.core.content.edit

// 앱이 다시 열리거나 다른 화면이 복원되면 진행 중인 탑승 화면으로 돌아간다.
class BusApplication : Application(), Application.ActivityLifecycleCallbacks {
    // 앱이 새로 시작되면 경로 선택을 초기화하고 화면 전환 감시를 등록한다.
    override fun onCreate() {
        super.onCreate()
        // 예약·로그인은 유지하고 경로 탭의 임시 선택만 초기화한다.
        getSharedPreferences(RouteActivity.ROUTE_PREFS, MODE_PRIVATE).edit { clear() }
        registerActivityLifecycleCallbacks(this)
    }

    // 화면이 사용자에게 보일 때 저장된 탑승 상태를 확인한다.
    override fun onActivityResumed(activity: Activity) {
        if (activity is RideActivity || activity.isFinishing) return
        try {
            val reservation = ReservationStore.activeRide(activity) ?: return
            val intent = RideActivity.createIntent(activity, reservation.id)
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            activity.startActivity(intent)
        } catch (error: Exception) {
            Log.w("BUSUSER_RIDE", "탑승 상태를 복원하지 못했습니다.", error)
        }
    }

    // 화면 생성 시 추가 작업은 없다.
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    // 화면 시작 시 추가 작업은 없다.
    override fun onActivityStarted(activity: Activity) = Unit
    // 화면 일시 정지 시 탑승 기록은 저장소에 유지된다.
    override fun onActivityPaused(activity: Activity) = Unit
    // 화면이 가려져도 탑승 기록을 삭제하지 않는다.
    override fun onActivityStopped(activity: Activity) = Unit
    // 탑승 기록은 예약 저장소를 사용하므로 여기서 따로 저장하지 않는다.
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    // 화면 종료 시 추가 작업은 없다.
    override fun onActivityDestroyed(activity: Activity) = Unit
}
