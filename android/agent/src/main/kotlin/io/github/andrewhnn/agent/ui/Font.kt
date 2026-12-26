package io.github.andrewhnn.agent.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import io.github.andrewhnn.agent.R

/** Drawn for Vietnamese, so stacked accents stay clear in small text. SIL Open Font License 1.1. */
val BeVietnam = FontFamily(
    Font(R.font.be_vietnam_regular, FontWeight.Normal),
    Font(R.font.be_vietnam_medium, FontWeight.Medium),
    Font(R.font.be_vietnam_semibold, FontWeight.SemiBold),
    Font(R.font.be_vietnam_bold, FontWeight.Bold),
)
