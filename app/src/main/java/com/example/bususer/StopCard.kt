package com.example.bususer

import android.content.Context
import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.example.bususer.BottomNavigation.dp
import com.example.bususer.BusAPI.NearbyBusStop

// 홈과 검색 화면에서 같은 모양의 정류장 카드를 사용한다.
object StopCard {
    fun createContainer(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(16), context.dp(16), context.dp(16), context.dp(16))
        setBackgroundResource(R.drawable.bg_card)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(12) }
        isClickable = true
        isFocusable = true
    }

    fun create(
        context: Context,
        stop: NearbyBusStop,
        distance: Float,
        direction: String? = null
    ): LinearLayout = with(context) {
        createContainer(this).apply {
            tag = stop.id
            addView(TextView(context).apply {
                text = stop.name
                textSize = 18f
                setTextColor("#202936".toColorInt())
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = if (stop.number.isNotBlank()) {
                    getString(R.string.stop_number_format, stop.number)
                } else {
                    getString(R.string.stop_id_format, stop.id)
                }
                textSize = 13f
                setTextColor("#667085".toColorInt())
                setPadding(0, dp(6), 0, 0)
            })
            // 홈 화면에만 방면을 표시하고, 검색 화면에서는 생략한다.
            if (direction != null) {
                addView(TextView(context).apply {
                    text = direction
                    textSize = 14f
                    setTextColor("#1565C0".toColorInt())
                    setPadding(0, dp(10), 0, dp(6))
                })
            }
            addView(TextView(context).apply {
                text = getString(R.string.distance_meters_format, distance.toInt())
                textSize = 14f
                setTextColor("#667085".toColorInt())
                setPadding(0, dp(8), 0, 0)
            })
        }
    }
}
