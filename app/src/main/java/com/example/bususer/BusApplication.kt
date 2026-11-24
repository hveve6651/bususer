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
            activity.startActivity(
                RideActivity.createIntent(activity, reservation.id).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        } catch (error: Exception) {
            Log.w("BUSUSER_RIDE", "탑승 상태를 복원하지 못했습니다.", error)
        }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
