package com.example.bususer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes

// 닫히는 화면에는 비동기 결과를 표시하지 않는다.
internal val Activity.isScreenClosed: Boolean
    get() = isFinishing || isDestroyed

// 코드에서 만든 View의 크기를 기기 화면 밀도에 맞는 픽셀 값으로 변환한다.
internal fun Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()

// 짧은 안내 메시지를 표시한다.
internal fun Context.showMessage(message: String) =
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

// 짧은 안내 메시지를 표시한다.
internal fun Context.showMessage(@StringRes messageRes: Int) =
    Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()

// 긴 안내 메시지를 표시한다.
internal fun Context.showLongMessage(message: String) =
    Toast.makeText(this, message, Toast.LENGTH_LONG).show()


// 부모 목록을 전달해 XML에 지정한 카드 너비와 아래 여백을 적용한다.
internal fun Context.createStopCard(
    parent: ViewGroup,
    stop: BusAPI.NearbyBusStop,
    distance: Float,
    direction: String? = null
): LinearLayout {
    val card = LayoutInflater.from(this).inflate(R.layout.stop_card, parent, false) as LinearLayout
    card.tag = stop.id
    card.findViewById<TextView>(R.id.stopCardName).text = stop.name
    card.findViewById<TextView>(R.id.stopCardNumber).text = if (stop.number.isNotBlank()) {
        getString(R.string.stop_number_format, stop.number)
    } else {
        getString(R.string.stop_id_format, stop.id)
    }

    // 홈 화면은 방면을 표시하고, 검색 화면은 방면 영역을 숨긴다.
    val directionView = card.findViewById<TextView>(R.id.stopCardDirection)
    if (direction != null) {
        directionView.text = direction
        directionView.visibility = View.VISIBLE
    }
    card.findViewById<TextView>(R.id.stopCardDistance).text =
        getString(R.string.distance_meters_format, distance.toInt())
    return card
}

// 노선 검색 카드에 사용할 빈 카드 컨테이너를 만든다.
internal fun Context.createCardContainer(): LinearLayout {
    val card = LinearLayout(this)
    card.orientation = LinearLayout.VERTICAL
    card.setPadding(dp(16), dp(16), dp(16), dp(16))
    card.setBackgroundResource(R.drawable.bg_card)
    val params = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )
    params.bottomMargin = dp(12)
    card.layoutParams = params
    card.isClickable = true
    card.isFocusable = true
    return card
}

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
