package com.example.bususer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import com.tosspayments.paymentsdk.PaymentWidget
import com.tosspayments.paymentsdk.model.PaymentCallback
import com.tosspayments.paymentsdk.model.PaymentWidgetStatusListener
import com.tosspayments.paymentsdk.model.TossPaymentResult
import com.tosspayments.paymentsdk.view.Agreement
import com.tosspayments.paymentsdk.view.PaymentMethod
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

// 기존 결제 XML에 토스 테스트 위젯을 표시하고 서버 승인 결과까지 확인한다.
class PaymentActivity : AppCompatActivity() {
    companion object {
        private val executor = Executors.newSingleThreadExecutor()

        // 하차 기록을 동기화하고 서버 주문을 만든 뒤 결제 화면을 연다.
        fun open(activity: Activity, ride: ReservationStore.Reservation, button: View) {
            if (ride.pendingPaymentLeg <= 0) return
            val owner = AuthAPI.reservationOwner(activity)
            button.isEnabled = false
            activity.showMessage(R.string.payment_loading)
            ReservationSync.sync(activity) { error ->
                executor.execute {
                    val result = runCatching {
                        check(error == null) { "하차 기록을 서버에 저장하지 못했습니다. 다시 시도해 주세요." }
                        check(owner != null && AuthAPI.reservationOwner(activity) == owner) { "다시 로그인해 주세요." }
                        request(activity, "order", JSONObject().put("reservationId", ride.id)
                            .put("leg", ride.pendingPaymentLeg))
                    }
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        button.isEnabled = true
                        result.fold({ order ->
                            if (AuthAPI.reservationOwner(activity) != owner) return@fold
                            activity.startActivity(Intent(activity, PaymentActivity::class.java)
                                .putExtra("reservationId", ride.id).putExtra("leg", ride.pendingPaymentLeg)
                                .putExtra("owner", owner).putExtra("order", order.toString()))
                        }, { activity.showMessage(it.message ?: activity.getString(R.string.connection_failed)) })
                    }
                }
            }
        }

        // 인증 쿠키와 함께 결제 서버에 요청하며 시크릿 키는 앱에서 사용하지 않는다.
        private fun request(context: Context, path: String, body: JSONObject): JSONObject {
            val server = RouteAPI.serverAddress(context)
            val connection = URL("$server/api/payments/$path").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 10_000
                connection.readTimeout = 40_000
                connection.instanceFollowRedirects = false
                connection.doOutput = true
                connection.setRequestProperty("Cookie", AuthAPI.sessionCookie(context, server))
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val json = runCatching { JSONObject(response) }.getOrDefault(JSONObject())
                check(code in 200..299) {
                    json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                        ?: "결제 서버 연결에 실패했습니다. 다시 시도해 주세요."
                }
                return json
            } finally { connection.disconnect() }
        }
    }

    private lateinit var widget: PaymentWidget
    private lateinit var order: JSONObject
    private lateinit var status: TextView
    private lateinit var payButton: Button
    private var reservationId = ""
    private var owner = ""
    private var leg = 0
    private var busy = false
    private var methodReady = false
    private var agreementReady = false
    private var confirmed = false

    // SDK는 화면 시작 전에 생성하고 결제수단과 약관 영역을 준비한다.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_payment)
        status = findViewById(R.id.paymentStatus)
        payButton = findViewById(R.id.paymentSubmit)
        findViewById<Button>(R.id.paymentClose).setOnClickListener { finish() }
        try {
            reservationId = intent.getStringExtra("reservationId").orEmpty()
            owner = intent.getStringExtra("owner").orEmpty()
            leg = intent.getIntExtra("leg", 0)
            check(owner.isNotBlank() && AuthAPI.reservationOwner(this) == owner) { "다시 로그인해 주세요." }
            order = JSONObject(intent.getStringExtra("order").orEmpty())
            check(order.getString("clientKey").startsWith("test_")) { "테스트 결제 키만 사용할 수 있습니다." }
            findViewById<TextView>(R.id.paymentAmount).text = getString(R.string.payment_test_amount, order.getInt("amount"))
            val prefs = ReservationStore.preferences(this)
            val customer = prefs.getString("payment_customer_key", null) ?: UUID.randomUUID().toString().also {
                prefs.edit { putString("payment_customer_key", it) }
            }
            widget = PaymentWidget(this, order.getString("clientKey"), customer)
            payButton.setOnClickListener {
                if (confirmed) finish()
                else if (pendingResult() != null) confirmPayment(pendingResult()!!)
                else requestPayment()
            }
            val savedRide = ReservationStore.getAll(this).firstOrNull { it.id == reservationId }
            if (order.optBoolean("paid") ||
                (savedRide?.pendingPaymentLeg == 0 && savedRide.completedRideLegs == leg)) {
                paymentComplete()
                return
            }
            widget.renderPaymentMethods(findViewById<PaymentMethod>(R.id.payment_widget),
                PaymentMethod.Rendering.Amount(order.getInt("amount")),
                paymentWidgetStatusListener = readinessListener(true))
            widget.renderAgreement(findViewById<Agreement>(R.id.agreement_widget),
                paymentWidgetStatusListener = readinessListener(false))
            updateButton()
        } catch (error: Exception) {
            status.text = error.message ?: getString(R.string.payment_failed)
            payButton.isEnabled = false
        }
    }

    // 위젯 둘 다 준비된 후에 결제를 요청할 수 있도록 한다.
    private fun readinessListener(method: Boolean) = object : PaymentWidgetStatusListener {
        override fun onLoad() {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (method) methodReady = true else agreementReady = true
                updateButton()
            }
        }
        override fun onFail(fail: TossPaymentResult.Fail) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) status.text = fail.errorMessage
            }
        }
    }

    // 결제창에서 인증을 마치면 결과를 보관하고 서버 승인으로 이어간다.
    private fun requestPayment() {
        if (busy || !methodReady || !agreementReady) return
        busy = true
        updateButton()
        try {
            widget.requestPayment(PaymentMethod.PaymentInfo(order.getString("orderId"), order.getString("orderName")),
                object : PaymentCallback {
                    override fun onPaymentSuccess(success: TossPaymentResult.Success) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (AuthAPI.reservationOwner(this@PaymentActivity) != owner ||
                                success.orderId != order.getString("orderId") ||
                                success.amount.toDouble() != order.getInt("amount").toDouble()) {
                                busy = false
                                status.setText(R.string.payment_failed)
                                updateButton()
                                return@runOnUiThread
                            }
                            val result = JSONObject().put("orderId", success.orderId)
                                .put("paymentKey", success.paymentKey).put("amount", order.getInt("amount"))
                            ReservationStore.preferences(this@PaymentActivity).edit {
                                putString(resultKey(), result.toString())
                            }
                            confirmPayment(result)
                        }
                    }
                    override fun onPaymentFailed(fail: TossPaymentResult.Fail) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            busy = false
                            status.text = getString(R.string.payment_not_completed, fail.errorMessage)
                            updateButton()
                        }
                    }
                })
        } catch (error: Exception) {
            busy = false
            status.text = error.message ?: getString(R.string.payment_failed)
            updateButton()
        }
    }

    // 인증 결과를 서버에서 승인하고, 승인 실패 시 같은 주문으로 재시도한다.
    private fun confirmPayment(result: JSONObject) {
        busy = true
        status.setText(R.string.payment_confirming)
        updateButton()
        executor.execute {
            val response = runCatching {
                check(AuthAPI.reservationOwner(this) == owner) { "다시 로그인해 주세요." }
                check(request(this, "confirm", result).optBoolean("paid")) { getString(R.string.payment_failed) }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                response.fold({ paymentComplete() }, {
                    status.text = it.message ?: getString(R.string.connection_failed)
                    updateButton()
                })
            }
        }
    }

    // 승인된 하차 구간만 결제 완료로 바꾸고 재시도 정보를 제거한다.
    private fun paymentComplete() {
        if (AuthAPI.reservationOwner(this) != owner) {
            status.setText(R.string.payment_failed)
            return
        }
        if (!ReservationStore.markPaymentComplete(this, reservationId, leg)) {
            status.setText(R.string.payment_failed)
            return
        }
        ReservationStore.preferences(this).edit { remove(resultKey()) }
        confirmed = true
        busy = false
        status.setText(R.string.payment_complete)
        findViewById<View>(R.id.payment_widget).visibility = View.GONE
        findViewById<View>(R.id.agreement_widget).visibility = View.GONE
        updateButton()
    }

    // 계정별 저장소에서 주문에 해당하는 미완료 승인 결과를 읽는다.
    private fun pendingResult(): JSONObject? = ReservationStore.preferences(this)
        .getString(resultKey(), null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    // 주문별로 승인 재시도 정보를 구분한다.
    private fun resultKey() = "payment_result_" + order.getString("orderId")

    // 처리 중 중복 클릭을 막고 실패 후 승인 재시도를 제공한다.
    private fun updateButton() {
        val hasPendingResult = pendingResult() != null
        payButton.isEnabled = !busy && (confirmed || hasPendingResult || (methodReady && agreementReady))
        payButton.setText(when {
            confirmed -> R.string.payment_finish
            hasPendingResult -> R.string.payment_retry_confirm
            else -> R.string.payment_test_submit
        })
    }
}
