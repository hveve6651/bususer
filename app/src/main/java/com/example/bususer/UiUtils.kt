package com.example.bususer

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes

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
