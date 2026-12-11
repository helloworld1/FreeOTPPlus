package org.fedorahosted.freeotp.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

private val DefaultTypography = Typography()

val FreeOtpTypography = Typography(
    headlineMedium = DefaultTypography.headlineMedium.copy(hyphens = Hyphens.Auto),
    headlineSmall = DefaultTypography.headlineSmall.copy(hyphens = Hyphens.Auto),
    titleLarge = DefaultTypography.titleLarge.copy(hyphens = Hyphens.Auto),
    titleMedium = DefaultTypography.titleMedium.copy(hyphens = Hyphens.Auto),
)

val OtpCodeTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 30.sp,
    lineHeight = 36.sp,
    fontFeatureSettings = "tnum",
    letterSpacing = 0.04.em,
    textDirection = TextDirection.Ltr,
)

val OtpCodeCompactTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 25.sp,
    lineHeight = 32.sp,
    fontFeatureSettings = "tnum",
    letterSpacing = 0.03.em,
    textDirection = TextDirection.Ltr,
)

val OtpCodeCompactRowTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 20.sp,
    lineHeight = 24.sp,
    fontFeatureSettings = "tnum",
    letterSpacing = 0.03.em,
    textDirection = TextDirection.Ltr,
)

val OtpCodeCompactRowDenseTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 18.sp,
    lineHeight = 22.sp,
    fontFeatureSettings = "tnum",
    letterSpacing = 0.02.em,
    textDirection = TextDirection.Ltr,
)

val OtpCodeCompactHotpTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 19.sp,
    lineHeight = 22.sp,
    fontFeatureSettings = "tnum",
    letterSpacing = 0.03.em,
    textDirection = TextDirection.Ltr,
)

val OtpCodeCompactHotpDenseTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 17.sp,
    lineHeight = 20.sp,
    fontFeatureSettings = "tnum",
    letterSpacing = 0.02.em,
    textDirection = TextDirection.Ltr,
)
