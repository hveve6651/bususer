package com.example.bususer

import android.Manifest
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
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class ProfileActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private var registering = false
    private var busy = false
    private var user: AuthAPI.User? = null
    private var pendingRequest: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profile)
        status = findViewById(R.id.authStatus)
        registering = savedInstanceState?.getBoolean("registering") ?: false
        BottomNavigation.setup(this, R.id.navHome, R.id.navRoute, R.id.navReservation, R.id.navProfile)
        findViewById<Button>(R.id.authToggle).setOnClickListener {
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
        render()
        runRequest { AuthAPI.request(this, "me") }
    }

    private fun input(id: Int): EditText = findViewById(id)
    private fun value(id: Int) = input(id).text.toString().trim()

    private fun selectBirthday() {
        val date = Calendar.getInstance()
        DatePickerDialog(this, { _, year, month, day ->
            input(R.id.authBirth).setText(String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day))
        }, 2000, 0, 1).apply {
            datePicker.maxDate = date.timeInMillis
        }.show()
    }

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
    }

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
                }, { error ->
                    status.text = when (error) {
                        is java.net.ConnectException, is java.net.UnknownHostException ->
                            "서버에 연결할 수 없습니다. 서버 실행 상태와 경로 검색의 서버 주소 설정을 확인해 주세요."
                        is java.net.SocketTimeoutException -> "서버 응답이 늦습니다. 잠시 후 다시 시도해 주세요."
                        else -> error.message.orEmpty()
                    }
                })
            }
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        listOf(R.id.authName, R.id.authLoginId, R.id.authPassword, R.id.authPasswordConfirm,
            R.id.authBirth, R.id.authEmail, R.id.authPhone, R.id.authSubmit, R.id.authToggle,
            R.id.authLogout).forEach { findViewById<View>(it).isEnabled = !value }
        findViewById<View>(R.id.authProgress).isVisible = value
        if (value) status.setText(R.string.auth_loading)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 4001) {
            val retry = pendingRequest
            pendingRequest = null
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) retry?.invoke()
            else status.setText(R.string.destination_local_permission_denied)
        }
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putBoolean("registering", registering)
        super.onSaveInstanceState(state)
    }

    override fun onDestroy() {
        pendingRequest = null
        executor.shutdownNow()
        super.onDestroy()
    }
}
