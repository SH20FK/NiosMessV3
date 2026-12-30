@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ru.nios.mess.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material3.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

private val SavedBubble = androidx.compose.foundation.shape.GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    moveTo(.45f * w, .03f * h)
    cubicTo(.07f * w, .03f * h, 0f, .22f * h, 0f, .46f * h)
    cubicTo(0f, .64f * h, .04f * w, .72f * h, .19f * w, .8f * h)
    lineTo(.19f * w, .96f * h)
    quadraticTo(.2f * w, 1.02f * h, .43f * w, .88f * h)
    cubicTo(.88f * w, .92f * h, w, .74f * h, w, .46f * h)
    cubicTo(w, .14f * h, .82f * w, .03f * h, .45f * w, .03f * h)
    close()
}

enum class NiosEntityKind {
    DIRECT,
    GROUP,
    CHANNEL,
    SAVED,
}

@Composable
fun ShapeMorphAvatar(
    displayName: String,
    avatarUrl: String?,
    entityKind: NiosEntityKind,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    isSelected: Boolean = false,
    isOnline: Boolean = false,
) {
    val shape: Shape = if (isSelected) {
        CircleShape
    } else {
        when (entityKind) {
            NiosEntityKind.DIRECT -> CircleShape
            NiosEntityKind.GROUP -> MaterialShapes.Cookie9Sided.toShape()
            NiosEntityKind.CHANNEL -> MaterialShapes.Clover4Leaf.toShape()
            NiosEntityKind.SAVED -> SavedBubble
        }
    }

    val palette = MaterialTheme.colorScheme
    val swatch = Math.floorMod(displayName.hashCode(), 3)
    val containerColor by animateColorAsState(
        targetValue = when (entityKind) {
            NiosEntityKind.SAVED -> MaterialTheme.colorScheme.primary
            NiosEntityKind.GROUP -> MaterialTheme.colorScheme.secondaryContainer
            NiosEntityKind.CHANNEL -> MaterialTheme.colorScheme.tertiaryContainer
            NiosEntityKind.DIRECT -> when (swatch) {
                0 -> palette.primaryContainer
                1 -> palette.secondaryContainer
                else -> palette.tertiaryContainer
            }
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "avatarBg",
    )

    val contentColor = when (entityKind) {
        NiosEntityKind.SAVED -> MaterialTheme.colorScheme.onPrimary
        NiosEntityKind.GROUP -> MaterialTheme.colorScheme.onSecondaryContainer
        NiosEntityKind.CHANNEL -> MaterialTheme.colorScheme.onTertiaryContainer
        NiosEntityKind.DIRECT -> when (swatch) {
            0 -> palette.onPrimaryContainer
            1 -> palette.onSecondaryContainer
            else -> palette.onTertiaryContainer
        }
    }

    val initials = remember(displayName) {
        buildString {
            var count = 0
            var start = true
            for (i in displayName.indices) {
                val space = displayName[i].isWhitespace()
                if (start && !space) {
                    appendCodePoint(Character.toUpperCase(displayName.codePointAt(i)))
                    if (++count == 2) break
                }
                start = space
            }
            if (isEmpty()) append('N')
        }
    }

    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .drawBehind { drawRect(containerColor) },
            contentAlignment = Alignment.Center,
        ) {
            if (entityKind == NiosEntityKind.SAVED) {
                Icon(Icons.Rounded.Bookmark, null, Modifier.padding(bottom = 4.dp), tint = contentColor)
            } else {
                Text(initials, style = if (size >= 96.dp) MaterialTheme.typography.displaySmallEmphasized else MaterialTheme.typography.titleMediumEmphasized,
                    color = contentColor, maxLines = 1)
                if (!avatarUrl.isNullOrBlank() && !avatarUrl.endsWith("/avatars/default.jpg")) {
                    AsyncImage(
                        model = if (avatarUrl.startsWith("/")) "https://ni-os.ru$avatarUrl" else avatarUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        if (isOnline && entityKind == NiosEntityKind.DIRECT) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(2.5.dp)
                    .clip(CircleShape)
                    .background(NiosThemeDefaults.extendedColors.online),
            )
        }
    }
}

/**
 * Connected button group implementing Material 3 Expressive grouped shapes:
 * 2.dp inner gaps, large outer corners, small inner corners, and pill morph on selection.
 */
@Composable
fun <T> ConnectedFilterGroup(
    items: List<T>,
    selectedItem: T,
    labelProvider: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberNiosHaptics()
    val scroll = LocalDensity.current.fontScale > 1.1f ||
        androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 380
    Row(
        modifier = modifier.fillMaxWidth().then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items.forEachIndexed { index, item ->
            val selected = item == selectedItem
            val interactionSource = remember { MutableInteractionSource() }
            val pressed by interactionSource.collectIsPressedAsState()

            val outerStart = if (index == 0 || selected) 24.dp else 8.dp
            val outerEnd = if (index == items.lastIndex || selected) 24.dp else 8.dp
            val cornerStart by animateDpAsState(
                targetValue = if (pressed) 12.dp else outerStart,
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                label = "filterStart",
            )
            val cornerEnd by animateDpAsState(
                targetValue = if (pressed) 12.dp else outerEnd,
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                label = "filterEnd",
            )
            val bgColor by animateColorAsState(
                targetValue = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "filterBg",
            )
            val textColor by animateColorAsState(
                targetValue = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "filterText",
            )

            Surface(
                modifier = Modifier
                    .then(if (scroll) Modifier.widthIn(min = 80.dp) else Modifier.weight(1f))
                    .heightIn(min = 48.dp)
                    .semantics { this.selected = selected }
                    .clip(RoundedCornerShape(topStart = cornerStart, bottomStart = cornerStart, topEnd = cornerEnd, bottomEnd = cornerEnd))
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Tab,
                    ) {
                        if (!selected) {
                            haptics(NiosHaptic.Tap)
                            onSelect(item)
                        }
                    },
                color = bgColor,
                shape = RoundedCornerShape(
                    topStart = cornerStart,
                    bottomStart = cornerStart,
                    topEnd = cornerEnd,
                    bottomEnd = cornerEnd,
                ),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = labelProvider(item),
                        style = if (selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Computes M3E grouped-list item shape: large 28.dp outer corners, 6.dp inner corners.
 */
fun groupedItemShape(index: Int, count: Int): RoundedCornerShape {
    val big = 28.dp
    val small = 4.dp
    val top = if (index == 0) big else small
    val bottom = if (index == count - 1) big else small
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
fun GroupedSettingsCard(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = groupedItemShape(index, count)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
        color = color,
        shape = shape,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

@Composable
fun ExpressivePrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val corner by animateDpAsState(
        targetValue = if (pressed && enabled) 16.dp else 28.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "btnCorner",
    )
    val bg by animateColorAsState(
        targetValue = if (enabled) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "btnBg",
    )
    val fg by animateColorAsState(
        targetValue = if (enabled) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "btnFg",
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(corner))
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        color = bg,
        shape = RoundedCornerShape(corner),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                color = fg,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
fun NiosSectionContainer(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            content()
        }
    }
}
