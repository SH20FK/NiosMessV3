@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package ru.nios.mess.ui.chats

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.designsystem.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.flow.drop

@Composable
internal fun ChatComposer(
    draft: TextFieldState,
    ownId: Long?,
    source: MessageEntity?,
    excerpt: String?,
    onCancel: () -> Unit,
    onJump: () -> Unit,
    onTyping: () -> Unit,
    loadStickers: (suspend () -> Result<List<ru.nios.mess.core.data.StickerPack>>)?,
    onSticker: suspend (ru.nios.mess.core.data.ChatSticker) -> Boolean,
    onSchedule: () -> Unit,
    onUpload: ChatUpload,
    onSend: (String, (Boolean) -> Unit) -> Unit,
) {
    val color = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val reduced = rememberReducedMotion()
    val haptics = rememberNiosHaptics()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var emoji by remember { mutableStateOf(false) }
    val typingCallback by rememberUpdatedState(onTyping)
    LaunchedEffect(draft) {
        var lastSent = -2500L
        snapshotFlow { draft.text.toString() }.drop(1).collect { text ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (text.isNotBlank() && now - lastSent >= 2500L) {
                lastSent = now
                typingCallback()
            }
        }
    }
    LaunchedEffect(source?.id, excerpt) {
        if (source != null) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    BackHandler(emoji || source != null) { if (emoji) emoji = false else onCancel() }
    val ready by remember(draft) { derivedStateOf { draft.text.isNotBlank() } }
    var saving by remember(draft) { mutableStateOf(false) }
    val canSend = ready && ownId != null && !saving
    val corner by animateDpAsState(if (source != null || ready) 20.dp else 30.dp, motion.fastSpatialSpec(), label = "composer")
    Surface(Modifier.fillMaxWidth().navigationBarsPadding().padding(10.dp, 8.dp),
        shape = RoundedCornerShape(corner), color = color.surfaceContainerLowest, shadowElevation = 2.dp) {
        Column(Modifier.padding(5.dp)) {
            AnimatedContent(source, contentKey = { it?.id }, transitionSpec = {
                val enter = fadeIn(motion.defaultEffectsSpec())
                val exit = fadeOut(motion.fastEffectsSpec())
                if (reduced) (enter togetherWith exit).using(null)
                else (enter togetherWith exit).using(SizeTransform { _, _ -> motion.defaultSpatialSpec() })
            }, label = "reply") { target ->
                if (target != null) Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ReplyStrip(target, ownId, excerpt, onJump, Modifier.weight(1f))
                    IconButton(onCancel) { Icon(Icons.Rounded.Close, "Отменить ответ", tint = color.onSurfaceVariant) }
                }
            }
            AnimatedVisibility(emoji, enter = if (reduced) fadeIn() else expandVertically(motion.defaultSpatialSpec()),
                exit = if (reduced) fadeOut() else shrinkVertically(motion.defaultSpatialSpec())) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    if (loadStickers != null && ownId != null) StickerPicker(loadStickers, onSticker) {
                        emoji = false
                        haptics(NiosHaptic.Confirm)
                    }
                    listOf("🙂","❤️","😂","👍","🔥","🥹","✨","🤝","💙","👀","🙌","😅","😮","😢","👏","💯").forEach { symbol ->
                        IconButton({
                            draft.edit {
                                val start = selection.min
                                replace(start, selection.max, symbol)
                                selection = TextRange(start + symbol.length)
                            }
                            focus.requestFocus()
                        }) { Text(symbol, style = MaterialTheme.typography.titleLarge) }
                    }
                }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                IconButton({ emoji = !emoji }) {
                    Icon(if (emoji) Icons.Rounded.Close else Icons.Rounded.SentimentSatisfiedAlt,
                        if (emoji) "Скрыть эмодзи" else "Эмодзи", tint = color.onSurfaceVariant)
                }
                BasicTextField(state = draft, modifier = Modifier.weight(1f).focusRequester(focus)
                    .semantics { contentDescription = "Сообщение" },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = color.onSurface),
                    cursorBrush = SolidColor(color.primary),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = if (LocalDensity.current.fontScale > 1.4f) 2 else 5),
                    decorator = { input ->
                        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart) {
                            if (draft.text.isEmpty()) Text("Сообщение", style = MaterialTheme.typography.bodyLarge,
                                color = color.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            input()
                        }
                    })
                key(ownId, draft) {
                    ChatAttachmentActions(
                        enabled = ownId != null && !saving,
                        showMic = !ready,
                        draft = draft,
                        excerpt = excerpt,
                        replying = source != null,
                        onOpen = { emoji = false; keyboard?.hide() },
                        onUpload = onUpload,
                        onSchedule = onSchedule,
                        onQueued = { onCancel(); haptics(NiosHaptic.Confirm) },
                    )
                }
                if (ready) {
                    val bg by animateColorAsState(if (canSend) color.primary else color.surfaceContainerHigh,
                        motion.fastEffectsSpec(), label = "send")
                    val r by animateDpAsState(if (canSend) 16.dp else 24.dp, motion.fastSpatialSpec(), label = "sendRadius")
                    Surface(enabled = canSend, color = bg, shape = RoundedCornerShape(r),
                        modifier = Modifier.size(48.dp).statePulse(canSend),
                        onClick = {
                            if (draft.text.isNotBlank() && canSend) {
                                val original = draft.text.toString()
                                saving = true
                                onSend(withExcerpt(original.trim(), excerpt)) { stored ->
                                    saving = false
                                    if (stored && draft.text.toString() == original) {
                                        draft.clearText()
                                        emoji = false
                                        haptics(NiosHaptic.Confirm)
                                    }
                                }
                            }
                        }) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.ArrowUpward, "Отправить", tint = if (canSend) color.onPrimary else color.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
