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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.nios.mess.core.designsystem.*
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import ru.nios.mess.core.data.MessageEntity
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageBubbleItem(
    quoted: MessageEntity?,
    onQuote: () -> Unit,
    highlighted: Boolean,
    showTime: Boolean,
    showSender: Boolean,
    message: MessageEntity,
    isOwn: Boolean,
    sameAsOlder: Boolean,
    sameAsNewer: Boolean,
    reactions: Map<String, Int>,
    onReply: () -> Unit,
    onReact: (String) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }

    val drag = remember { Animatable(0f) }
    val threshold = with(LocalDensity.current) { 54.dp.toPx() }
    val spring = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val scope = rememberCoroutineScope()
    val haptic = rememberNiosHaptics()
    val reduced = rememberReducedMotion()
    val reply by rememberUpdatedState(onReply)
    val big = 20.dp
    val small = 4.dp
    val shape = if (isOwn) {
        RoundedCornerShape(
            topStart = big,
            bottomStart = big,
            topEnd = if (sameAsOlder) small else big,
            bottomEnd = if (sameAsNewer) small else big,
        )
    } else {
        RoundedCornerShape(
            topStart = if (sameAsOlder) small else big,
            bottomStart = if (sameAsNewer) small else big,
            topEnd = big,
            bottomEnd = big,
        )
    }

    val bubbleColor = if (isOwn) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
    val textColor = if (isOwn) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    val reveal by animateColorAsState(if (highlighted) MaterialTheme.colorScheme.primary.copy(alpha = .17f)
        else androidx.compose.ui.graphics.Color.Transparent, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "quote")
    Box(
        modifier = modifier.fillMaxWidth().background(reveal, MaterialTheme.shapes.medium),
        contentAlignment = if (isOwn) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.graphicsLayer { translationX = drag.value }
            .pointerInput(message.id, threshold, reduced) {
                var distance = 0f
                fun reset() {
                    scope.launch { if (reduced) drag.snapTo(0f) else drag.animateTo(0f, spring) }
                }
                detectHorizontalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragCancel = ::reset,
                    onDragEnd = {
                        if (distance <= -threshold) { haptic(NiosHaptic.Tick); reply() }
                        reset()
                    },
                ) { change, delta ->
                    change.consume()
                    distance = (distance + delta).coerceIn(-threshold * 1.4f, 0f)
                    if (!reduced) scope.launch { drag.snapTo(distance) }
                }
            }) {
            Surface(
                color = bubbleColor,
                shape = shape,
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(shape)
                    .combinedClickable(
                        onClick = { menuOpen = true },
                        onLongClick = { menuOpen = true },
                    ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showSender && message.senderDisplayName.isNotBlank()) {
                        Text(message.senderDisplayName, style = MaterialTheme.typography.labelLargeEmphasized,
                            color = MaterialTheme.colorScheme.secondary)
                    }
                    if (message.replyToId != null) {
                        Surface(onClick = onQuote, color = textColor.copy(alpha = 0.12f), shape = MaterialTheme.shapes.medium) {
                            Text(quoted?.text ?: "Ответ на сообщение", Modifier.padding(8.dp),
                                style = MaterialTheme.typography.bodySmall, color = textColor,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.35f) 1 else 2) {
                        Text(message.text, style = MaterialTheme.typography.bodyLarge, color = textColor)
                        if (showTime || message.editedAt != null) Row(
                            Modifier.align(Alignment.Bottom), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (message.isE2ee) Icon(Icons.Rounded.Lock, "Зашифровано",
                                Modifier.size(12.dp), tint = textColor.copy(alpha = .75f))
                            val time = remember(message.sentAt) { formatShortTime(message.sentAt) }
                            Text(if (message.editedAt == null) time else "изм. $time",
                                style = MaterialTheme.typography.labelSmall, color = textColor.copy(alpha = .75f))
                        }
                    }

                    if (reactions.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            reactions.entries.take(4).forEach { (emoji, count) ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = CircleShape,
                                    onClick = { onReact(emoji) },
                                ) {
                                    Text(
                                        text = "$emoji $count",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("👍", "❤️", "🔥", "😂").forEach { emoji ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = CircleShape,
                            onClick = {
                                menuOpen = false
                                onReact(emoji)
                            },
                        ) {
                            Text(
                                text = emoji,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
                DropdownMenuItem(
                    text = { Text("Ответить") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onReply()
                    },
                )
                if (isOwn) {
                    DropdownMenuItem(
                        text = { Text("Удалить") },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}
