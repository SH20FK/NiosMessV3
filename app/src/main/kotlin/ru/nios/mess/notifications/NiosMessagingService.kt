package ru.nios.mess.notifications

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@AndroidEntryPoint
class NiosMessagingService : FirebaseMessagingService() {
    @Inject lateinit var push: PushController

    override fun onNewToken(token: String) = push.tokenChanged(token)

    override fun onMessageReceived(message: RemoteMessage) {
        val event = parsePush(message.data, System.currentTimeMillis()) ?: return
        // FCM releases the process as soon as its worker callback returns.
        runCatching {
            runBlocking(Dispatchers.IO) { withTimeoutOrNull(6_000L) { push.receive(event) } }
        }
    }
}
