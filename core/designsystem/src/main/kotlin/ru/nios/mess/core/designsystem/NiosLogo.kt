package ru.nios.mess.core.designsystem

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
fun NiosLogoMark(
    modifier: Modifier = Modifier.size(40.dp),
    tint: Color = LocalContentColor.current,
) {
    Icon(
        painter = painterResource(R.drawable.nios_logo),
        contentDescription = null,
        modifier = modifier,
        tint = tint,
    )
}
