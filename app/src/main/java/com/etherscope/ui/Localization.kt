package com.etherscope.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.etherscope.R
import com.etherscope.core.EcosystemType
import com.etherscope.core.ElevationTier
import com.etherscope.core.VendorLookup
import com.etherscope.core.WallObstacleType
import java.util.Locale

enum class AppLanguage(val code: String) {
    SYSTEM("system"),
    RU("ru"),
    EN("en");

    companion object {
        fun fromCode(code: String?): AppLanguage =
            entries.firstOrNull { it.code == code } ?: SYSTEM
    }
}

val LocalAppLanguage = compositionLocalOf { AppLanguage.SYSTEM }

/**
 * Wraps the Activity [Context] so `ModalBottomSheet` and `AlertDialog` retain the full
 * `ComponentActivity` window chain while `getResources()` serves the overridden [Locale]
 * instantaneously without recreating the Activity or resetting [SpatialEngine].
 */
private class LocalizedActivityContextWrapper(
    activityBase: Context,
    private val localizedDelegate: Context
) : ContextWrapper(activityBase) {
    override fun getResources(): Resources = localizedDelegate.resources
    override fun getAssets(): AssetManager = localizedDelegate.assets
    override fun createConfigurationContext(overrideConfiguration: Configuration): Context =
        localizedDelegate.createConfigurationContext(overrideConfiguration)
}

@Composable
fun ProvideAppLocale(
    language: AppLanguage,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val baseConfig = LocalConfiguration.current

    val targetLocale = remember(language, baseConfig) {
        when (language) {
            AppLanguage.SYSTEM -> {
                val sysLocales = Resources.getSystem().configuration.locales
                if (!sysLocales.isEmpty) sysLocales[0] else Locale.getDefault()
            }
            AppLanguage.RU -> Locale("ru")
            AppLanguage.EN -> Locale.ENGLISH
        }
    }

    val (wrappedContext, localizedConfig) = remember(baseContext, baseConfig, targetLocale) {
        val cfg = Configuration(baseConfig).apply {
            setLocale(targetLocale)
            setLayoutDirection(targetLocale)
        }
        val delegate = baseContext.createConfigurationContext(cfg)
        LocalizedActivityContextWrapper(baseContext, delegate) to delegate.resources.configuration
    }

    CompositionLocalProvider(
        LocalAppLanguage provides language,
        LocalConfiguration provides localizedConfig,
        LocalContext provides wrappedContext
    ) {
        content()
    }
}

@Composable
fun BandFilter.localizedTitle(): String = when (this) {
    BandFilter.ALL -> stringResource(R.string.filter_all)
    BandFilter.BLE -> stringResource(R.string.filter_ble)
    BandFilter.WIFI_24 -> stringResource(R.string.filter_wifi_24)
    BandFilter.WIFI_5_6 -> stringResource(R.string.filter_wifi_5_6)
}

@Composable
fun EcosystemType.localizedBadge(): String = when (this) {
    EcosystemType.OPEN_DRONE_ID -> stringResource(R.string.eco_open_drone)
    EcosystemType.APPLE_AIRPODS -> stringResource(R.string.eco_airpods)
    EcosystemType.APPLE_AIRTAG_FINDMY -> stringResource(R.string.eco_airtag)
    EcosystemType.SMART_TAG_TRACKER -> stringResource(R.string.eco_smarttag)
    EcosystemType.APPLE_NEARBY_DEVICE -> stringResource(R.string.eco_apple_nearby)
    EcosystemType.APPLE_HANDOFF -> stringResource(R.string.eco_apple_handoff)
    EcosystemType.APPLE_AIRDROP -> stringResource(R.string.eco_apple_airdrop)
    EcosystemType.APPLE_OTHER -> stringResource(R.string.eco_apple_other)
    EcosystemType.MICROSOFT_SWIFT_PAIR -> stringResource(R.string.eco_swift_pair)
    EcosystemType.GOOGLE_FAST_PAIR -> stringResource(R.string.eco_fast_pair)
    EcosystemType.WIFI_AWARE_PEER -> stringResource(R.string.eco_wifi_aware)
    EcosystemType.WIFI_RTT_AP -> stringResource(R.string.eco_wifi_rtt)
    EcosystemType.WIFI_AP -> stringResource(R.string.eco_wifi_ap)
    EcosystemType.SMART_WATCH -> stringResource(R.string.eco_smart_watch)
    EcosystemType.AUDIO_DEVICE -> stringResource(R.string.eco_audio)
    EcosystemType.SMART_TV_MEDIA -> stringResource(R.string.eco_smart_tv)
    EcosystemType.IP_CAMERA_IOT -> stringResource(R.string.eco_ip_camera)
    EcosystemType.GENERIC_BLE -> stringResource(R.string.eco_generic_ble)
}

@Composable
fun ElevationTier.localizedLabel(): String = when (this) {
    ElevationTier.FLOOR_LOW -> stringResource(R.string.tier_floor)
    ElevationTier.DESK_MID -> stringResource(R.string.tier_desk)
    ElevationTier.CEILING_HIGH -> stringResource(R.string.tier_ceiling)
}

@Composable
fun WallObstacleType.localizedLabel(): String = when (this) {
    WallObstacleType.LOS -> stringResource(R.string.wall_los)
    WallObstacleType.PARTITION_DOOR -> stringResource(R.string.wall_partition)
    WallObstacleType.ONE_SOLID_WALL -> stringResource(R.string.wall_one_solid)
    WallObstacleType.MULTI_CONCRETE_WALLS -> stringResource(R.string.wall_multi_concrete)
}

@Composable
fun localizeVendorName(vendorName: String): String = when (vendorName) {
    VendorLookup.VENDOR_BLE_RPA -> stringResource(R.string.vendor_ble_rpa)
    VendorLookup.VENDOR_BLE_STATIC -> stringResource(R.string.vendor_ble_static)
    VendorLookup.VENDOR_BLE_NRPA -> stringResource(R.string.vendor_ble_nrpa)
    VendorLookup.VENDOR_WIFI_PRIVATE -> stringResource(R.string.vendor_wifi_private)
    VendorLookup.VENDOR_WIFI_GENERIC -> stringResource(R.string.vendor_wifi_generic)
    VendorLookup.VENDOR_UNKNOWN -> stringResource(R.string.vendor_unknown)
    else -> vendorName
}

@Composable
fun localizeDisplayName(displayName: String): String =
    if (displayName == "<Hidden SSID>") stringResource(R.string.hidden_ssid) else displayName
