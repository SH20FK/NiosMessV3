package ru.nios.mess.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import ru.nios.mess.core.data.MessengerRepository
import ru.nios.mess.core.network.NiosIdAuthClient
import ru.nios.mess.core.network.SignInFailure
import java.io.IOException
import javax.inject.Inject

sealed interface AuthState {
    data object Welcome : AuthState
    data object Requesting : AuthState
    data class Confirm(val code: String, val url: String, val deadline: Long) : AuthState
    data object Connecting : AuthState
    data class Failure(val message: String) : AuthState
}

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val client: NiosIdAuthClient,
    private val repository: MessengerRepository,
) : ViewModel() {
    private val state = MutableStateFlow<AuthState>(AuthState.Welcome)
    val uiState = state.asStateFlow()
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            state.value = AuthState.Requesting
            state.value = try {
                val grant = client.requestCode()
                state.value = AuthState.Confirm(grant.userCode, grant.verificationUrl,
                    android.os.SystemClock.elapsedRealtime() + grant.expiresIn * 1000)
                val token = client.awaitToken(grant)
                state.value = AuthState.Connecting
                repository.signIn(token)
                AuthState.Welcome
            } catch (e: TimeoutCancellationException) {
                AuthState.Failure(if (state.value is AuthState.Confirm) "Код истёк. Запросите новый."
                    else "Сервер не ответил. Попробуйте ещё раз.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInFailure) {
                AuthState.Failure(e.message.orEmpty())
            } catch (_: IOException) {
                AuthState.Failure("Нет связи с Nios ID. Проверьте подключение к интернету.")
            } catch (_: Exception) {
                AuthState.Failure("Не удалось войти в NiosMess. Повторите вход через Nios ID.")
            }
        }
    }

    fun cancel() {
        job?.cancel()
        state.value = AuthState.Welcome
    }
}
