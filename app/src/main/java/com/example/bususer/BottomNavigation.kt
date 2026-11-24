package com.example.bususer

import android.app.Activity
import android.content.Intent
import android.view.View
import android.graphics.Color
import android.graphics.Typeface
import android.widget.TextView

object BottomNavigation {

    // 각 화면의 하단 메뉴에 홈, 경로, 예약, 내 정보 동작을 연결한다.
    fun setup(activity: Activity, selectedMenuId: Int) = with(activity) {
        val menuIds = listOf(R.id.navHome, R.id.navRoute, R.id.navReservation, R.id.navProfile)
        // 현재 화면에 해당하는 메뉴를 파란색과 굵은 글씨로 표시한다.
        for (menuId in menuIds) {
            val menu = findViewById<TextView>(menuId)
            val selected = menuId == selectedMenuId
            menu.isSelected = selected
            menu.setTextColor(if (selected) Color.rgb(21, 101, 192) else Color.rgb(71, 84, 103))
            menu.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
        findViewById<View>(R.id.navHome).setOnClickListener {
            navigateTo(MainActivity::class.java)
        }
        findViewById<View>(R.id.navRoute).setOnClickListener {
            navigateTo(RouteActivity::class.java)
        }
        findViewById<View>(R.id.navReservation).setOnClickListener {
            navigateTo(ReservationActivity::class.java)
        }
        findViewById<View>(R.id.navProfile).setOnClickListener {
            navigateTo(ProfileActivity::class.java)
        }
    }

    // 홈 화면으로 이동한다.
    fun navigateHome(activity: Activity) = with(activity) {
        navigateTo(MainActivity::class.java)
    }

    // 대상 화면으로 이동하고 이미 열린 화면은 재사용한다.
    private fun Activity.navigateTo(destination: Class<out Activity>) {
        if (destination.isInstance(this)) return

        startActivity(
            Intent(this, destination).apply {
                // 이미 열려 있는 화면이 있으면 재사용해 화면이 계속 쌓이는 것을 막는다.
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        )
    }
}
