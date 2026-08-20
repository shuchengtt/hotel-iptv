package com.example.iptv.ui

import androidx.compose.foundation.border
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

val TvFocusColor = Color(0xFFFFB000)

fun Modifier.tvFocusBorder(focusedColor: Color = TvFocusColor): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.isFocused }
        .border(
            width = if (focused) 3.dp else 1.dp,
            color = if (focused) focusedColor else Color.Transparent,
            shape = RoundedCornerShape(4.dp),
        )
}

