package ru.nios.mess.ui.auth

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.nios.mess.core.crypto.StoredSession
import ru.nios.mess.core.data.CredentialHelper
import ru.nios.mess.core.network.LoginOutcome
import ru.nios.mess.core.network.NiosIdAuthClient
import ru.nios.mess.core.network.NiosWsClient
import javax.inject.Inject

enum class AuthMode { LOGIN, REGISTER }

enum class AuthStep { CREDENTIALS, VERIFY_EMAIL, MFA_TOTP }

data class AuthUiState(
    val mode: AuthMode = AuthMode.LOGIN,
    val step: AuthStep = AuthStep.CREDENTIALS,
    val name: String = "",
    val email: String = "",
    val password: String = "",
    val code: String = "",
    val mfaChallengeId: String = "",
    val isLoading: Boolean = false,
    val error: String? = null,
    val info: String? = null,
    val showResetSheet: Boolean = false,
    val resetCodeSent: Boolean = false,
    val resetCode: String = "",
    val resetNewPassword: String = "",
)

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authClient: NiosIdAuthClient,
    private val wsClient: NiosWsClient,
    private val credentialHelper: CredentialHelper,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    fun setMode(mode: AuthMode) {
        _uiState.update { it.copy(mode = mode, step = AuthStep.CREDENTIALS, error = null, info = null) }
    }

    fun onNameChange(value: String) = _uiState.update { it.copy(name = value, error = null) }
    fun onEmailChange(value: String) = _uiState.update { it.copy(email = value, error = null) }
    fun onPasswordChange(value: String) = _uiState.update { it.copy(password = value, error = null) }
    fun onCodeChange(value: String) = _uiState.update { it.copy(code = value.filter(Char::isDigit).take(6), error = null) }

    fun setResetSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showResetSheet = visible, error = null, info = null) }
    }

    fun onResetCodeChange(value: String) = _uiState.update { it.copy(resetCode = value.filter(Char::isDigit).take(6)) }
    fun onResetNewPasswordChange(value: String) = _uiState.update { it.copy(resetNewPassword = value) }

    fun loadSavedCredentials(activity: Activity) {
        viewModelScope.launch {
            val saved = credentialHelper.getSavedPassword(activity) ?: return@launch
            _uiState.update {
                it.copy(email = saved.email, password = saved.password, error = null)
            }
        }
    }

    fun submit(activity: Activity, onAuthenticated: () -> Unit) {
        val state = _uiState.value
        if (state.isLoading) return

        when (state.step) {
            AuthStep.CREDENTIALS -> {
                if (state.email.isBlank() || !state.email.contains("@")) {
                    _uiState.update { it.copy(error = "Введите корректный адрес почты") }
                    return
                }
                if (state.mode == AuthMode.REGISTER) {
                    if (state.name.isBlank()) {
                        _uiState.update { it.copy(error = "Укажите имя профиля") }
                        return
                    }
                    if (state.password.length < 10) {
                        _uiState.update { it.copy(error = "Пароль Nios ID должен быть не короче 10 символов") }
                        return
                    }
                    performRegister()
                } else {
                    if (state.password.isBlank()) {
                        _uiState.update { it.copy(error = "Введите пароль") }
                        return
                    }
                    performLogin(activity, totp = "", challengeId = "", onAuthenticated = onAuthenticated)
                }
            }
            AuthStep.VERIFY_EMAIL -> performVerifyEmail(activity, onAuthenticated)
            AuthStep.MFA_TOTP -> {
                if (state.code.length != 6) {
                    _uiState.update { it.copy(error = "Введите 6-значный код") }
                    return
                }
                performLogin(activity, totp = state.code, challengeId = state.mfaChallengeId, onAuthenticated = onAuthenticated)
            }
        }
    }

    private fun performLogin(
        activity: Activity,
        totp: String,
        challengeId: String,
        onAuthenticated: () -> Unit,
    ) {
        val state = _uiState.value
        _uiState.update { it.copy(isLoading = true, error = null, info = null) }
        viewModelScope.launch {
            when (
                val outcome = authClient.login(
                    email = state.email,
                    password = state.password,
                    totpCode = totp,
                    challengeId = challengeId,
                )
            ) {
                is LoginOutcome.Success -> {
                    val stored = StoredSession(
                        centralSessionToken = outcome.session.accessToken,
                        centralSessionExpiresAt = outcome.session.expiresAt,
                        email = state.email.trim(),
                    )
                    credentialHelper.savePassword(activity, state.email.trim(), state.password)
                    wsClient.startSession(stored)
                    _uiState.update { it.copy(isLoading = false) }
                    onAuthenticated()
                }
                is LoginOutcome.MfaRequired -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            step = AuthStep.MFA_TOTP,
                            mfaChallengeId = outcome.challengeId,
                            code = "",
                            info = outcome.detail,
                        )
                    }
                }
                is LoginOutcome.Error -> {
                    _uiState.update { it.copy(isLoading = false, error = outcome.message) }
                }
            }
        }
    }

    private fun performRegister() {
        val state = _uiState.value
        _uiState.update { it.copy(isLoading = true, error = null, info = null) }
        viewModelScope.launch {
            authClient.register(state.name, state.email, state.password)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            step = AuthStep.VERIFY_EMAIL,
                            code = "",
                            info = "Отправили 6-значный код на ${state.email.trim()}",
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, error = err.message ?: "Ошибка регистрации") }
                }
        }
    }

    private fun performVerifyEmail(activity: Activity, onAuthenticated: () -> Unit) {
        val state = _uiState.value
        if (state.code.length != 6) {
            _uiState.update { it.copy(error = "Введите 6-значный код из письма") }
            return
        }
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            authClient.verifyEmail(state.email, state.code)
                .onSuccess {
                    performLogin(activity, totp = "", challengeId = "", onAuthenticated = onAuthenticated)
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, error = err.message ?: "Неверный код") }
                }
        }
    }

    fun resendCode() {
        val email = _uiState.value.email
        viewModelScope.launch {
            authClient.resendVerification(email)
                .onSuccess { _uiState.update { it.copy(info = "Код отправлен повторно", error = null) } }
                .onFailure { err -> _uiState.update { it.copy(error = err.message) } }
        }
    }

    fun requestPasswordReset() {
        val email = _uiState.value.email
        if (!email.contains("@")) {
            _uiState.update { it.copy(error = "Введите адрес почты") }
            return
        }
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            authClient.requestPasswordReset(email)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            resetCodeSent = true,
                            info = "Код для сброса отправлен на $email",
                        )
                    }
                }
                .onFailure { err -> _uiState.update { it.copy(isLoading = false, error = err.message) } }
        }
    }

    fun confirmPasswordReset() {
        val state = _uiState.value
        if (state.resetCode.length != 6 || state.resetNewPassword.length < 10) {
            _uiState.update { it.copy(error = "Укажите 6-значный код и пароль от 10 символов") }
            return
        }
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            authClient.confirmPasswordReset(state.email, state.resetCode, state.resetNewPassword)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            showResetSheet = false,
                            resetCodeSent = false,
                            resetCode = "",
                            resetNewPassword = "",
                            info = "Пароль обновлён. Войдите с новым паролем.",
                        )
                    }
                }
                .onFailure { err -> _uiState.update { it.copy(isLoading = false, error = err.message) } }
        }
    }

    fun backToCredentials() {
        _uiState.update { it.copy(step = AuthStep.CREDENTIALS, code = "", error = null, info = null) }
    }
}
