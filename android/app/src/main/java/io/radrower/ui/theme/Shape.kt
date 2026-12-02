package io.radrower.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

// medium is used by Card and RadRowerCard; large is reused by buttons.
val Shapes =
    Shapes(
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(16.dp),
    )
