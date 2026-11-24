package com.example.bususer

import android.Manifest
import android.content.Intent
import android.app.Activity
import android.app.DatePickerDialog
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class ProfileActivity : Activity() {
    companion object {
        const val REQUEST_SEARCH_LOGIN = 4101
        const val REQUEST_RESERVATION_LOGIN = 4102
        const val REQUEST_ENTRY_LOGIN = 4103
        private const val EXTRA_LOGIN_REASON = "login_reason"

        // 현재 화면에서 세션을 확인하고 만료된 경우에만 로그인 화면을 연다.
        fun checkLogin(activity: Activity, executor: java.util.concurrent.Executor,
                       onResult: (Boolean?) -> Unit) {
            if (!AuthAPI.hasSession(activity)) {
                onResult(false)
                return
            }
            executor.execute {
                val result = runCatching { AuthAPI.request(activity, "me") != null }
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        if (result.isFailure) activity.showMessage(R.string.connection_failed)
                        onResult(result.getOrNull())
                    }
                }
            }
        }

        // 로그인 후 호출한 화면으로 돌아올 수 있도록 결과를 요청한다.
        @Suppress("DEPRECATION")
        fun openForLogin(activity: Activity, requestCode: Int, reason: Int) {
            val intent = Intent(activity, ProfileActivity::class.java)
            intent.putExtra(EXTRA_LOGIN_REASON, reason)
            activity.startActivityForResult(intent, requestCode)
        }
    }

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private var registering = false
    private var busy = false
    private var user: AuthAPI.User? = null
    private var retryRequest: (() -> AuthAPI.User?)? = null
    private var pendingRequest: (() -> Unit)? = null

    // 화면을 생성하고 데이터와 버튼 동작을 준비한다.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profile)
        status = findViewById(R.id.authStatus)
        findViewById<Button>(R.id.authRetry).setOnClickListener {
            val request = retryRequest
            if (request != null) runRequest(request)
        }
        registering = savedInstanceState?.getBoolean("registering") ?: false
        BottomNavigation.setup(this, R.id.navProfile)
        if (intent.hasExtra(EXTRA_LOGIN_REASON)) {
            findViewById<View>(R.id.bottomMenu).isVisible = false
        }
        findViewById<Button>(R.id.authToggle).setOnClickListener {
            retryRequest = null
            findViewById<View>(R.id.authRetry).isVisible = false
            registering = !registering
            input(R.id.authPassword).text.clear()
            input(R.id.authPasswordConfirm).text.clear()
            render()
        }
        findViewById<Button>(R.id.authSubmit).setOnClickListener { submit() }
        findViewById<Button>(R.id.authLogout).setOnClickListener {
            runRequest { AuthAPI.request(this, "logout") }
        }
        input(R.id.authBirth).apply {
            isFocusable = false
            setOnClickListener { selectBirthday() }
        }
        // 입력을 수정하면 이전 입력으로 재전송하지 않도록 재시도 버튼을 숨긴다.
        listOf(R.id.authName, R.id.authLoginId, R.id.authPassword, R.id.authPasswordConfirm,
            R.id.authBirth, R.id.authEmail, R.id.authPhone).forEach { id ->
            input(id).doAfterTextChanged {
                retryRequest = null
                findViewById<View>(R.id.authRetry).isVisible = false
            }
        }
        render()
        runRequest { AuthAPI.request(this, "me") }
    }

    // 해당 입력칸을 찾아 반환한다.
    private fun input(id: Int): EditText = findViewById(id)
    // 입력칸의 문자열을 읽고 앞뒤 공백을 제거한다.
    private fun value(id: Int) = input(id).text.toString().trim()

    // 달력에서 생년월일을 선택한다.
    private fun selectBirthday() {
        val date = Calendar.getInstance()
        DatePickerDialog(this, { _, year, month, day ->
            input(R.id.authBirth).setText(String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day))
        }, 2000, 0, 1).apply {
            datePicker.maxDate = date.timeInMillis
        }.show()
    }

    // 로그인 상태에 맞게 회원 정보와 입력 폼을 표시한다.
    private fun render() {
        val loggedIn = user != null
        findViewById<View>(R.id.authForm).isVisible = !loggedIn
        findViewById<View>(R.id.authLogout).isVisible = loggedIn
        findViewById<TextView>(R.id.authUser).apply {
            isVisible = loggedIn
            user?.let {
                text = getString(R.string.auth_user_format, it.name, it.loginId,
                    if (it.role == "DRIVER") "기사" else "승객")
            }
        }
        listOf(R.id.authName, R.id.authPasswordConfirm, R.id.authBirth, R.id.authEmail, R.id.authPhone).forEach {
            findViewById<View>(it).isVisible = registering
        }
        findViewById<Button>(R.id.authSubmit).setText(if (registering) R.string.auth_register else R.string.auth_login)
        findViewById<Button>(R.id.authToggle).setText(if (registering) R.string.auth_to_login else R.string.auth_to_register)
        status.text = if (loggedIn) "" else getString(if (registering) R.string.auth_register_help else R.string.auth_ready)
        if (!loggedIn && intent.hasExtra(EXTRA_LOGIN_REASON)) {
            val reason = intent.getIntExtra(EXTRA_LOGIN_REASON, R.string.auth_search_required)
            status.text = getString(reason) + "\n" + status.text
        }
    }

    // 입력 내용을 검사하고 로그인 또는 회원가입을 요청한다.
    private fun submit() {
        val loginId = value(R.id.authLoginId)
        val password = input(R.id.authPassword).text.toString()
        if (loginId.isBlank() || password.isBlank()) {
            status.setText(R.string.auth_ready)
            return
        }
        val body = JSONObject().put("loginId", loginId).put("password", password)
        if (registering) {
            if (!Regex("[a-zA-Z0-9_]{4,50}").matches(loginId) || password.length !in 8..128 ||
                value(R.id.authName).length !in 1..50 || value(R.id.authBirth).isBlank()) {
                status.text = "이름, 아이디, 비밀번호와 생년월일을 확인해 주세요."
                return
            }
            if (password != input(R.id.authPasswordConfirm).text.toString()) {
                status.setText(R.string.auth_password_mismatch)
                return
            }
            body.put("name", value(R.id.authName)).put("birthDate", value(R.id.authBirth))
                .put("email", value(R.id.authEmail)).put("phone", value(R.id.authPhone))
                .put("role", "PASSENGER")
        }
        val action = if (registering) "register" else "login"
        runRequest { AuthAPI.request(this, action, body) }
    }

    // 로컬 개발 서버에 연결하는 Android 37 이상에서는 네트워크 권한을 먼저 요청한다.
    private fun runRequest(work: () -> AuthAPI.User?) {
        if (busy) return
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            pendingRequest = { runRequest(work) }
            requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), 4001)
            return
        }
        retryRequest = null
        findViewById<View>(R.id.authRetry).isVisible = false
        setBusy(true)
        executor.execute {
            val result = runCatching(work)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setBusy(false)
                result.fold({ found ->
                    user = found
                    input(R.id.authPassword).text.clear()
                    input(R.id.authPasswordConfirm).text.clear()
                    render()
                    // 로그인 상태 확인 또는 로그인이 성공하면 원래 작업으로 돌아간다.
                    if (found != null && intent.hasExtra(EXTRA_LOGIN_REASON)) {
                        setResult(RESULT_OK)
                        finish()
                    }
                }, { error ->
                    if (error is java.io.IOException) {
                        status.setText(R.string.connection_failed)
                        retryRequest = work
                        findViewById<View>(R.id.authRetry).isVisible = true
                    } else {
                        status.text = error.message.orEmpty()
                    }
                })
            }
        }
    }

    // 요청 처리 중에는 입력과 버튼 사용을 제한한다.
    private fun setBusy(value: Boolean) {
        busy = value
        listOf(R.id.authName, R.id.authLoginId, R.id.authPassword, R.id.authPasswordConfirm,
            R.id.authBirth, R.id.authEmail, R.id.authPhone, R.id.authSubmit, R.id.authToggle,
            R.id.authLogout).forEach { findViewById<View>(it).isEnabled = !value }
        findViewById<View>(R.id.authProgress).isVisible = value
        if (value) status.setText(R.string.auth_loading)
    }

    // 사용자가 선택한 권한 허용 결과를 처리한다.
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 4001) {
            val retry = pendingRequest
            pendingRequest = null
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) retry?.invoke()
            else status.setText(R.string.destination_local_permission_denied)
        }
    }

    // 화면을 다시 만들 때 필요한 현재 상태를 저장한다.
    override fun onSaveInstanceState(state: Bundle) {
        state.putBoolean("registering", registering)
        super.onSaveInstanceState(state)
    }

    // 화면 종료 시 작업과 콜백을 정리한다.
    override fun onDestroy() {
        pendingRequest = null
        retryRequest = null
        executor.shutdownNow()
        super.onDestroy()
    }
}
