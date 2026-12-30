@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.ui.auth

import android.app.Activity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nios.mess.core.designsystem.ConnectedFilterGroup
import ru.nios.mess.core.designsystem.ExpressivePrimaryButton
import ru.nios.mess.core.designsystem.NiosLogoMark
import ru.nios.mess.core.designsystem.rememberBreathing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthScreen(
    viewModel: AuthViewModel,
    onAuthenticated: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? Activity
    val breathing = rememberBreathing()
    val spatialSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    var passwordVisible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (activity != null && state.email.isEmpty()) {
            viewModel.loadSavedCredentials(activity)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .safeDrawingPadding()
            .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Expressive hero logo seat
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .graphicsLayer {
                        val s = 1f + breathing * 0.04f
                        scaleX = s
                        scaleY = s
                    }
                    .clip(MaterialShapes.Puffy.toShape())
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                NiosLogoMark(
                    modifier = Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }

            Spacer(Modifier.height(24.dp))

            Text(
                text = when (state.step) {
                    AuthStep.CREDENTIALS -> if (state.mode == AuthMode.LOGIN) "Вход в NiosMess" else "Создать Nios ID"
                    AuthStep.VERIFY_EMAIL -> "Подтвердите почту"
                    AuthStep.MFA_TOTP -> "Двухфакторный код"
                },
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(8.dp))

            Text(
                text = when (state.step) {
                    AuthStep.CREDENTIALS -> "Зашифрованные чаты и единый аккаунт без браузера"
                    AuthStep.VERIFY_EMAIL -> "Введите 6 цифр из письма на ${state.email}"
                    AuthStep.MFA_TOTP -> "Введите код из NiosMess Authenticator"
                },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(28.dp))

            AnimatedContent(
                targetState = state.step,
                transitionSpec = {
                    (slideInHorizontally(spatialSpec) { it / 4 } +
                        fadeIn(effectsSpec)) togetherWith
                        (slideOutHorizontally(spatialSpec) { -it / 4 } +
                            fadeOut(effectsSpec))
                },
                label = "authStep",
            ) { step ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (step) {
                        AuthStep.CREDENTIALS -> {
                            ConnectedFilterGroup(
                                items = AuthMode.entries,
                                selectedItem = state.mode,
                                labelProvider = { if (it == AuthMode.LOGIN) "Вход" else "Регистрация" },
                                onSelect = viewModel::setMode,
                            )

                            Spacer(Modifier.height(2.dp))

                            if (state.mode == AuthMode.REGISTER) {
                                OutlinedTextField(
                                    value = state.name,
                                    onValueChange = viewModel::onNameChange,
                                    label = { Text("Имя профиля") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            OutlinedTextField(
                                value = state.email,
                                onValueChange = viewModel::onEmailChange,
                                label = { Text("Почта") },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Email,
                                    imeAction = ImeAction.Next,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            OutlinedTextField(
                                value = state.password,
                                onValueChange = viewModel::onPasswordChange,
                                label = { Text("Пароль") },
                                supportingText = if (state.mode == AuthMode.REGISTER) {
                                    { Text("Минимум 10 символов") }
                                } else {
                                    null
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                        Icon(
                                            imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = if (passwordVisible) "Скрыть пароль" else "Показать пароль",
                                        )
                                    }
                                },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(
                                    onDone = { if (activity != null) viewModel.submit(activity, onAuthenticated) },
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            if (state.mode == AuthMode.LOGIN) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = { if (activity != null) viewModel.loadSavedCredentials(activity) },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Key,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.size(6.dp))
                                        Text("Сохранённый вход")
                                    }
                                    TextButton(onClick = { viewModel.setResetSheetVisible(true) }) {
                                        Text("Забыли пароль?")
                                    }
                                }
                            }
                        }

                        AuthStep.VERIFY_EMAIL, AuthStep.MFA_TOTP -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                IconButton(onClick = viewModel::backToCredentials) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Назад",
                                    )
                                }
                                Text(
                                    text = "Изменить данные",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            OutlinedTextField(
                                value = state.code,
                                onValueChange = viewModel::onCodeChange,
                                label = { Text("Код из 6 цифр") },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.NumberPassword,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(
                                    onDone = { if (activity != null) viewModel.submit(activity, onAuthenticated) },
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            if (step == AuthStep.VERIFY_EMAIL) {
                                TextButton(onClick = viewModel::resendCode) {
                                    Text("Отправить код ещё раз")
                                }
                            }
                        }
                    }

                    if (!state.error.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    text = state.error.orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }

                    if (!state.info.isNullOrBlank() && state.error.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        ) {
                            Text(
                                text = state.info.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    if (state.isLoading) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            LoadingIndicator()
                        }
                    } else {
                        ExpressivePrimaryButton(
                            text = when (step) {
                                AuthStep.CREDENTIALS -> if (state.mode == AuthMode.LOGIN) "Войти" else "Продолжить"
                                AuthStep.VERIFY_EMAIL -> "Подтвердить почту"
                                AuthStep.MFA_TOTP -> "Подтвердить вход"
                            },
                            onClick = { if (activity != null) viewModel.submit(activity, onAuthenticated) },
                        )
                    }
                }
            }
        }
    }

    if (state.showResetSheet) {
        ModalBottomSheet(
            onDismissRequest = { viewModel.setResetSheetVisible(false) },
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Восстановление пароля",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedTextField(
                    value = state.email,
                    onValueChange = viewModel::onEmailChange,
                    label = { Text("Почта аккаунта") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.resetCodeSent) {
                    OutlinedTextField(
                        value = state.resetCode,
                        onValueChange = viewModel::onResetCodeChange,
                        label = { Text("Код из письма") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = state.resetNewPassword,
                        onValueChange = viewModel::onResetNewPasswordChange,
                        label = { Text("Новый пароль (от 10 символов)") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!state.error.isNullOrBlank()) {
                        Text(
                            text = state.error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    ExpressivePrimaryButton(
                        text = "Сохранить новый пароль",
                        onClick = viewModel::confirmPasswordReset,
                        enabled = !state.isLoading,
                    )
                } else {
                    if (!state.error.isNullOrBlank()) {
                        Text(
                            text = state.error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    ExpressivePrimaryButton(
                        text = "Отправить код",
                        onClick = viewModel::requestPasswordReset,
                        enabled = !state.isLoading,
                    )
                }
            }
        }
    }
}
