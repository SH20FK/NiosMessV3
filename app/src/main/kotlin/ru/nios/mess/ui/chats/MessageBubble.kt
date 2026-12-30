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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.data.MessageEntity
import ru.nios.mess.core.data.fileInfo
import ru.nios.mess.core.designsystem.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun ReplyStrip(
    source: MessageEntity?,
    ownId: Long?,
    excerpt: String?,
    onJump: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
    foreground: Color = MaterialTheme.colorScheme.onSurface,
) {
    val title = source?.author(ownId) ?: "Исходное сообщение"
    val snippet = excerpt ?: source?.snippet() ?: "Нажмите, чтобы найти в истории"
    Row(modifier.clip(MaterialTheme.shapes.small)
        .background(accent.copy(alpha = .11f))
        .clickable(onClickLabel = "Перейти к сообщению", onClick = onJump)
        .height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(3.dp).fillMaxHeight().background(accent))
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (excerpt != null) {
                    Icon(Icons.Rounded.FormatQuote, "Цитата", Modifier.size(16.dp), tint = accent)
                    Spacer(Modifier.width(4.dp))
                }
                Text(title, style = MaterialTheme.typography.labelMediumEmphasized, color = accent,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(snippet, style = MaterialTheme.typography.bodySmall, color = foreground,
                maxLines = if (excerpt != null) 3 else 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun MessageBubbleItem(
    message: MessageEntity,
    quoted: MessageEntity?,
    ownId: Long?,
    isGroup: Boolean,
    sameAsOlder: Boolean,
    sameAsNewer: Boolean,
    time: String,
    showTime: Boolean,
    highlighted: Boolean,
    reactions: Map<String, Int>,
    onActions: () -> Unit,
    onQuote: () -> Unit,
    onReply: () -> Unit,
    onReact: (String) -> Unit,
    onDownload: suspend (MessageEntity, (Float) -> Unit) -> ByteArray,
    modifier: Modifier = Modifier,
) {
    val own = ownId == message.senderId
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < .4f
    val start = if (sameAsOlder) 7.dp else 21.dp
    val end = if (sameAsNewer) 7.dp else 16.dp
    val shape = if (own) RoundedCornerShape(21.dp, start, end, 21.dp)
        else RoundedCornerShape(start, 21.dp, 21.dp, end)
    val color = when {
        own && dark -> lerp(scheme.surfaceContainer, scheme.primaryContainer, .62f)
        own -> scheme.primaryContainer
        dark -> scheme.surfaceContainerHigh
        else -> scheme.surfaceContainerLowest
    }
    val textColor = if (own) scheme.onPrimaryContainer else scheme.onSurface
    val accent = if (own && dark) scheme.onPrimaryContainer else scheme.primary
    val quoteColor = if (own && !dark) lerp(scheme.primary, scheme.onPrimaryContainer, .4f) else accent
    val motion = MaterialTheme.motionScheme
    val reveal = animateColorAsState(if (highlighted) lerp(color, scheme.primary, .29f) else color,
        motion.defaultEffectsSpec(), label = "messageFocus")
    val reduced = rememberReducedMotion()
    val scale = animateFloatAsState(if (highlighted && !reduced) 1.025f else 1f,
        motion.fastSpatialSpec(), label = "messageEmphasis")
    val hasMedia = message.hasMediaAttachment()
    val file = remember(hasMedia, message.attachment, message.mediaUrl, message.msgType, message.isE2ee) {
        if (hasMedia) message.fileInfo() else null
    }
    val sticker = remember(message.msgType, message.attachment) {
        if (message.msgType == "sticker") message.attachment?.let { ru.nios.mess.core.data.ChatSticker.decode(it) } else null
    }
    val body = if (hasMedia || sticker != null) message.text else message.snippet()
    val content = remember(body, quoted) { splitReply(body, quoted) }
    val fontLarge = LocalDensity.current.fontScale > 1.35f
    val strong = rememberNiosHaptics()
    val scope = rememberCoroutineScope()
    val burst = remember { Animatable(0f) }
    fun heart() {
        strong(NiosHaptic.Tap)
        onReact("❤️")
        if (!reduced) scope.launch {
            burst.snapTo(.12f)
            burst.animateTo(1f, motion.fastSpatialSpec())
            burst.animateTo(0f, motion.defaultEffectsSpec())
        }
    }
    SwipeReply(own, onReply, modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom,
            horizontalArrangement = if (own) Arrangement.End else Arrangement.Start) {
            if (isGroup && !own) {
                if (sameAsNewer) Spacer(Modifier.width(36.dp)) else {
                    ShapeMorphAvatar(message.author(ownId), null, NiosEntityKind.DIRECT, size = 30.dp)
                    Spacer(Modifier.width(6.dp))
                }
            }
            val gap = if (fontLarge) 12.dp else 46.dp
            val side = if (own) Modifier.padding(start = gap) else Modifier.padding(end = gap)
            Box(side.widthIn(max = 468.dp).graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }) {
                Column(Modifier.width(IntrinsicSize.Max).clip(shape).drawBehind { drawRect(reveal.value) }
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction("Ответить") { onReply(); true },
                            CustomAccessibilityAction("Сердце") { heart(); true },
                        )
                    }
                    .combinedClickable(onClickLabel = "Действия с сообщением",
                        onClick = onActions, onDoubleClick = ::heart, onLongClick = onActions)
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isGroup && !own && !sameAsOlder) Text(message.author(ownId),
                        color = scheme.secondary, style = MaterialTheme.typography.labelLargeEmphasized,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (message.replyToId != null) {
                        ReplyStrip(quoted, ownId, content.excerpt, onQuote,
                            Modifier.widthIn(min = 142.dp).fillMaxWidth(),
                            quoteColor, textColor)
                    }
                    if (sticker != null) StickerImage(sticker, Modifier.size(144.dp))
                    if (hasMedia) key(ownId, message.chatId, message.id, message.mediaUrl, message.e2eeDecrypted, file) {
                        AttachmentBubble(message, file, ownId != null, textColor, quoteColor, onActions, onDownload)
                    }
                    val timeLabel = if (showTime || message.editedAt != null) {
                        if (message.editedAt == null) time else "изм. $time"
                    } else ""
                    if (content.body.isNotBlank()) Text(buildAnnotatedString {
                        append(content.body)
                        if (timeLabel.isNotEmpty() && !fontLarge) {
                            append("  ")
                            withStyle(SpanStyle(fontSize = 11.sp, color = textColor.copy(alpha = .74f),
                                fontFeatureSettings = "tnum")) { append(timeLabel) }
                        }
                    }, style = MaterialTheme.typography.bodyLarge, color = textColor)
                    if ((fontLarge || content.body.isBlank()) && timeLabel.isNotEmpty()) {
                        Text(timeLabel, Modifier.align(Alignment.End), style = MaterialTheme.typography.labelSmall,
                            color = textColor.copy(alpha = .75f))
                    }
                    if (reactions.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            reactions.forEach { (emoji, count) ->
                                key(emoji) {
                                    Row(Modifier.statePulse(count).clip(CircleShape)
                                        .background(textColor.copy(alpha = .095f))
                                        .clickable(onClickLabel = "Реакция $emoji") { onReact(emoji) }
                                        .padding(9.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(emoji, color = textColor, style = MaterialTheme.typography.bodyMedium)
                                        if (count > 1) DigitRoll(" $count", MaterialTheme.typography.labelMedium,
                                            color = textColor)
                                    }
                                }
                            }
                        }
                    }
                }
                if (!reduced && burst.isRunning) Icon(Icons.Rounded.Favorite, null,
                    Modifier.align(Alignment.Center).size(42.dp).graphicsLayer {
                        alpha = (burst.value * 2f).coerceIn(0f, 1f)
                        scaleX = burst.value
                        scaleY = scaleX
                        rotationZ = -12f * burst.value
                    }, tint = Color(0xFFFF4466))
            }
        }
    }
}

@Composable
private fun SwipeReply(own: Boolean, reply: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    val threshold = with(LocalDensity.current) { 56.dp.toPx() }
    val motion = MaterialTheme.motionScheme
    val reduced = rememberReducedMotion()
    val haptic = rememberNiosHaptics()
    val direction = if (own) -1f else 1f
    var distance by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    var settling by remember { mutableStateOf<Job?>(null) }
    val drag = rememberDraggableState { delta ->
        val old = distance
        distance = (distance + delta * direction).coerceIn(0f, threshold * 1.38f)
        if (old < threshold && distance >= threshold) haptic(NiosHaptic.Tick)
    }
    Box(modifier.fillMaxWidth().draggable(drag, Orientation.Horizontal,
        onDragStarted = { settling?.cancel() },
        onDragStopped = { velocity ->
            if (distance >= threshold) reply()
            if (reduced) distance = 0f else settling = scope.launch {
                animate(distance, 0f, velocity * direction, motion.fastSpatialSpec()) { value, _ ->
                    distance = value.coerceIn(0f, threshold * 1.5f)
                }
                distance = 0f
            }
        })) {
        Icon(Icons.AutoMirrored.Rounded.Reply, null,
            Modifier.align(if (own) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 8.dp).size(34.dp).graphicsLayer {
                    val progress = (distance / threshold).coerceIn(0f, 1f)
                    alpha = progress
                    scaleX = if (reduced) 1f else .65f + .35f * progress
                    scaleY = scaleX
                }.background(MaterialTheme.colorScheme.primary, CircleShape).padding(7.dp),
            tint = MaterialTheme.colorScheme.onPrimary)
        Box(Modifier.graphicsLayer { translationX = if (reduced) 0f else distance * direction }) { content() }
    }
}
