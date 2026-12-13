package com.etherscope.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.LocationSearching
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.etherscope.core.EcosystemType
import com.etherscope.core.RadioBand

object RadarBandColors {
    val BleSky = Color(0xFF4FC3F7)
    val Wifi24Amber = Color(0xFFFFB74D)
    val Wifi56Violet = Color(0xFFC084FC)
    val LockedWhite = Color(0xFFFFFFFF)
    val SignalGood = Color(0xFF4ADE80)

    fun colorForBand(band: RadioBand, isLocked: Boolean = false): Color {
        if (isLocked) return LockedWhite
        return when (band) {
            RadioBand.BLE -> BleSky
            RadioBand.WIFI_24 -> Wifi24Amber
            RadioBand.WIFI_5, RadioBand.WIFI_6 -> Wifi56Violet
        }
    }

    fun iconForDevice(ecosystem: EcosystemType, band: RadioBand): ImageVector {
        if (ecosystem == EcosystemType.OPEN_DRONE_ID) {
            return Icons.Rounded.Flight
        }
        if (ecosystem == EcosystemType.WIFI_AWARE_PEER) {
            return Icons.Rounded.WifiTethering
        }
        if (band != RadioBand.BLE) {
            return when (ecosystem) {
                EcosystemType.SMART_TV_MEDIA -> Icons.Rounded.Tv
                EcosystemType.IP_CAMERA_IOT -> Icons.Rounded.Videocam
                else -> Icons.Rounded.Router
            }
        }
        return when (ecosystem) {
            EcosystemType.OPEN_DRONE_ID -> Icons.Rounded.Flight
            EcosystemType.WIFI_AWARE_PEER -> Icons.Rounded.WifiTethering
            EcosystemType.APPLE_AIRPODS,
            EcosystemType.GOOGLE_FAST_PAIR,
            EcosystemType.AUDIO_DEVICE -> Icons.Rounded.Headphones

            EcosystemType.APPLE_NEARBY_DEVICE,
            EcosystemType.APPLE_HANDOFF,
            EcosystemType.APPLE_AIRDROP -> Icons.Rounded.Smartphone

            EcosystemType.MICROSOFT_SWIFT_PAIR -> Icons.Rounded.Laptop

            EcosystemType.APPLE_AIRTAG_FINDMY,
            EcosystemType.SMART_TAG_TRACKER,
            EcosystemType.APPLE_OTHER -> Icons.Rounded.LocationSearching

            EcosystemType.SMART_WATCH -> Icons.Rounded.Watch
            EcosystemType.SMART_TV_MEDIA -> Icons.Rounded.Tv
            EcosystemType.IP_CAMERA_IOT -> Icons.Rounded.Videocam
            EcosystemType.WIFI_RTT_AP,
            EcosystemType.WIFI_AP -> Icons.Rounded.Router
            EcosystemType.GENERIC_BLE -> Icons.Rounded.Bluetooth
        }
    }
}

/**
 * Enables OpenType tabular numerals ("tnum") so rapidly updating distances, RSSI values,
 * packet rates, and counters never cause horizontal layout jitter.
 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

private val OledTacticalM3DarkScheme = darkColorScheme(
    primary = Color(0xFF5CE1CA),
    onPrimary = Color(0xFF003730),
    primaryContainer = Color(0xFF005046),
    onPrimaryContainer = Color(0xFF7CF8E2),
    secondary = Color(0xFF8CCEFF),
    onSecondary = Color(0xFF00344E),
    secondaryContainer = Color(0xFF084B6E),
    onSecondaryContainer = Color(0xFFCBE6FF),
    tertiary = Color(0xFFFFB95C),
    onTertiary = Color(0xFF462A00),
    tertiaryContainer = Color(0xFF643F00),
    onTertiaryContainer = Color(0xFFFFDDB5),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF090D11),
    onBackground = Color(0xFFE1E6EB),
    surface = Color(0xFF090D11),
    onSurface = Color(0xFFE1E6EB),
    surfaceVariant = Color(0xFF3F484F),
    onSurfaceVariant = Color(0xFFBFC8D0),
    outline = Color(0xFF89929A),
    outlineVariant = Color(0xFF3F484F),
    surfaceContainerLowest = Color(0xFF05080B),
    surfaceContainerLow = Color(0xFF11161C),
    surfaceContainer = Color(0xFF161C23),
    surfaceContainerHigh = Color(0xFF1F2730),
    surfaceContainerHighest = Color(0xFF2A333E)
)

private val EtherScopeShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val EtherScopeTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun EtherScopeTheme(
    useDynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = if (useDynamicColor) {
        dynamicDarkColorScheme(context)
    } else {
        OledTacticalM3DarkScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = EtherScopeShapes,
        typography = EtherScopeTypography,
        content = content
    )
}
