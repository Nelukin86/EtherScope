package com.etherscope.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Text
import kotlinx.coroutines.launch

/**
 * Round Material 3 Startup Permissions Onboarding Screen (zero 3D emojis, `WatchVectorGlyph.GLOBE`).
 */
@Composable
fun WearPermissionOnboardingScreen(
    languageMode: WatchLanguageMode,
    onRequestPermissions: () -> Unit,
    onEnterSimulationMode: () -> Unit,
    onCycleLanguage: () -> Unit
) {
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Throwable) {}
    }

    val clockStr = rememberWatchClockString()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WatchBg)
    ) {
        ScalingLazyColumn(
            state = listState,
            autoCentering = AutoCenteringParams(itemIndex = 0),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 28.dp, bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxSize()
                .onRotaryScrollEvent {
                    scope.launch { listState.scrollBy(it.verticalScrollPixels) }
                    true
                }
                .focusRequester(focusRequester)
                .focusable()
        ) {
            item(key = "desc") {
                Text(
                    text = stringResource(R.string.wear_perm_desc),
                    color = M3OnSurfaceVariant,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            }
            item(key = "grant") {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(M3TertiaryContainer)
                        .border(1.dp, M3MintAccent, RoundedCornerShape(18.dp))
                        .clickable(onClick = onRequestPermissions)
                        .padding(vertical = 8.dp, horizontal = 10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.wear_perm_grant_btn),
                        color = M3MintAccent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            item(key = "sim") {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(M3SecondaryContainer)
                        .border(1.dp, M3SecondaryBorder, RoundedCornerShape(18.dp))
                        .clickable(onClick = onEnterSimulationMode)
                        .padding(vertical = 7.dp, horizontal = 10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.wear_perm_sim_btn),
                        color = M3OnSecondaryContainer,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            item(key = "lang") {
                val langLabel = when (languageMode) {
                    WatchLanguageMode.SYSTEM -> stringResource(R.string.wear_lang_sys)
                    WatchLanguageMode.RU -> stringResource(R.string.wear_lang_ru)
                    WatchLanguageMode.EN -> stringResource(R.string.wear_lang_en)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(M3SurfaceContainerHigh)
                        .border(1.dp, M3OutlineVariant, CircleShape)
                        .clickable(onClick = onCycleLanguage)
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    WatchVectorIcon(
                        glyph = WatchVectorGlyph.GLOBE,
                        tint = M3OnSurfaceVariant,
                        size = 11.dp
                    )
                    Text(
                        text = langLabel,
                        color = M3OnSurfaceVariant,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }

        PositionIndicator(scalingLazyListState = listState)

        WatchCurvedTopTelemetry(
            text = "$clockStr • ${stringResource(R.string.wear_perm_title)}",
            color = M3OnSurface
        )
    }
}

/**
 * Screen 4 — Material 3 Watch Settings & Optional 2-RX Bridge (`RoundedCornerShape(18.dp)`,
 * `secondaryContainer = #124B68` / `surfaceContainerHigh = #1E242B`).
 */
@Composable
fun WearSettingsScreen(
    uiState: StandaloneWatchUiState,
    anchorStats: AnchorRuntimeStats,
    onToggleForceWifi: (Boolean) -> Unit,
    onCycleLanguage: () -> Unit,
    onToggleSimulation: (Boolean) -> Unit,
    onSimStep: () -> Unit,
    onSimTurn15: () -> Unit,
    onToggleSonarAudio: (Boolean) -> Unit,
    onToggleAnchor2Rx: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onClearRadarMemory: () -> Unit,
    onReturnToRadar: () -> Unit
) {
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Throwable) {}
    }

    val clockStr = rememberWatchClockString()
    val curvedHeader = stringResource(R.string.wear_settings_curved, clockStr)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WatchBg)
    ) {
        ScalingLazyColumn(
            state = listState,
            autoCentering = AutoCenteringParams(itemIndex = 0),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 28.dp, bottom = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.5.dp),
            modifier = Modifier
                .fillMaxSize()
                .onRotaryScrollEvent {
                    scope.launch { listState.scrollBy(it.verticalScrollPixels) }
                    true
                }
                .focusRequester(focusRequester)
                .focusable()
        ) {
            // 1. Force Wi-Fi Awake + System Throttling Status Indicator
            item(key = "force_wifi") {
                val throttleSub = if (!uiState.isWifiScanThrottled) {
                    stringResource(R.string.wear_set_wifi_turbo)
                } else {
                    stringResource(R.string.wear_set_wifi_throttled)
                }
                M3RoundToggleCard(
                    title = stringResource(R.string.wear_set_force_wifi),
                    subtitle = throttleSub,
                    subtitleColor = if (!uiState.isWifiScanThrottled) M3MintAccent else BandWifi24Amber,
                    checked = uiState.forceWifiAwake,
                    onClick = { onToggleForceWifi(!uiState.forceWifiAwake) }
                )
            }

            // 2. Watch Language Selector
            item(key = "lang") {
                val langValue = when (uiState.languageMode) {
                    WatchLanguageMode.SYSTEM -> stringResource(R.string.wear_lang_sys)
                    WatchLanguageMode.RU -> stringResource(R.string.wear_lang_ru)
                    WatchLanguageMode.EN -> stringResource(R.string.wear_lang_en)
                }
                M3RoundActionCard(
                    title = stringResource(R.string.wear_set_lang_title),
                    valueBadge = langValue,
                    onClick = onCycleLanguage
                )
            }

            // 3. Standalone Demo Stand (Simulation Mode)
            item(key = "sim") {
                M3RoundToggleCard(
                    title = stringResource(R.string.wear_set_sim_title),
                    subtitle = stringResource(R.string.wear_set_sim_sub),
                    subtitleColor = M3Muted,
                    checked = uiState.isSimulationMode,
                    onClick = { onToggleSimulation(!uiState.isSimulationMode) }
                )
            }

            if (uiState.isSimulationMode) {
                item(key = "sim_bench") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(M3TertiaryContainer)
                                .border(1.dp, M3MintAccent, CircleShape)
                                .clickable(onClick = onSimStep)
                                .padding(vertical = 5.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.wear_sim_step_btn),
                                color = M3MintAccent,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(M3SecondaryContainer)
                                .border(1.dp, M3SecondaryBorder, CircleShape)
                                .clickable(onClick = onSimTurn15)
                                .padding(vertical = 5.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.wear_sim_turn_btn),
                                color = M3OnSecondaryContainer,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // 4. MW2 Sonar Watch Speaker
            item(key = "sonar_audio") {
                M3RoundToggleCard(
                    title = stringResource(R.string.wear_set_audio_title),
                    subtitle = if (uiState.isSonarSpeakerEnabled) "44.1 kHz WAV" else "OFF",
                    subtitleColor = M3Muted,
                    checked = uiState.isSonarSpeakerEnabled,
                    onClick = { onToggleSonarAudio(!uiState.isSonarSpeakerEnabled) }
                )
            }

            // 5. Optional 2-RX Stationary Anchor (OFF by default!)
            item(key = "anchor_2rx") {
                val anchorActive = uiState.isAnchor2RxEnabled || anchorStats.isRunning
                val sub = if (anchorActive) {
                    stringResource(R.string.wear_set_anchor_on, anchorStats.batchesSent)
                } else {
                    stringResource(R.string.wear_set_anchor_off)
                }
                M3RoundToggleCard(
                    title = stringResource(R.string.wear_set_anchor_title),
                    subtitle = sub,
                    subtitleColor = if (anchorActive) M3MintAccent else M3Muted,
                    checked = anchorActive,
                    onClick = { onToggleAnchor2Rx(!anchorActive) }
                )
            }

            if (!uiState.hasRfPermissions) {
                item(key = "grant_perms") {
                    M3RoundActionCard(
                        title = stringResource(R.string.wear_set_grant_perms),
                        valueBadge = "→",
                        onClick = onRequestPermissions
                    )
                }
            }

            item(key = "clear_mem") {
                M3RoundActionCard(
                    title = stringResource(R.string.wear_set_clear_air),
                    valueBadge = "↺",
                    onClick = onClearRadarMemory
                )
            }
        }

        PositionIndicator(scalingLazyListState = listState)

        WatchCurvedTopTelemetry(
            text = curvedHeader,
            color = M3OnSurface
        )

        WatchBottomReturnRadarOrb(
            onClick = onReturnToRadar,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun M3RoundToggleCard(
    title: String,
    subtitle: String,
    subtitleColor: Color,
    checked: Boolean,
    onClick: () -> Unit
) {
    val cardShape = RoundedCornerShape(18.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(if (checked) M3SecondaryContainer else M3CardBg)
            .border(
                width = 1.dp,
                color = if (checked) M3SecondaryBorder else M3OutlineVariant,
                shape = cardShape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.5.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (checked) M3OnSecondaryContainer else M3OnSurface,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = if (checked && subtitleColor == M3Muted) M3OnSecondaryContainer.copy(alpha = 0.78f) else subtitleColor,
                fontSize = 8.6.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(5.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 27.dp, height = 15.dp)
                .clip(CircleShape)
                .background(if (checked) M3SecondaryBorder else M3SurfaceContainerHigh)
                .border(0.8.dp, if (checked) M3SecondaryBorder else M3OutlineVariant, CircleShape)
        ) {
            Text(
                text = if (checked) "ON" else "OFF",
                color = if (checked) Color(0xFF062536) else M3OnSurfaceVariant,
                fontSize = 7.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
    }
}

@Composable
private fun M3RoundActionCard(
    title: String,
    valueBadge: String,
    onClick: () -> Unit
) {
    val cardShape = RoundedCornerShape(18.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(M3CardBg)
            .border(1.dp, M3OutlineVariant, cardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.5.dp)
    ) {
        Text(
            text = title,
            color = M3OnSurface,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(M3SecondaryContainer)
                .padding(horizontal = 7.dp, vertical = 1.5.dp)
        ) {
            Text(
                text = valueBadge,
                color = M3OnSecondaryContainer,
                fontSize = 8.8.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}
