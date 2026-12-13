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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Text
import com.etherscope.core.EcosystemType
import com.etherscope.core.ElevationTier
import com.etherscope.core.RadioBand
import com.etherscope.core.TargetStatus
import com.etherscope.core.TargetUiItem
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Screen 2 — Material 3 Target List (`RoundedCornerShape(18.dp)`, `#161B21` cards):
 * - Left: tonal `24.dp` circle (`#1E242B`) with vector band icon + colored band indicator dot;
 * - Center: bold display name + secondary band/wall subtitle + compact amber `RPA` badge when MAC rotated;
 * - Right: tonal sky-blue distance pill (`#124B68` / `#B8E8FF`) + `-56 dBm` level.
 */
@Composable
fun WearListScreen(
    targets: List<TargetUiItem>,
    lockedTargetId: String?,
    onSelectTarget: (String) -> Unit,
    onReturnToRadar: () -> Unit
) {
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Throwable) {}
    }

    val clockStr = rememberWatchClockString()
    val curvedHeader = stringResource(R.string.wear_targets_curved, clockStr, targets.size)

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
            if (targets.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.wear_targets_empty),
                        color = M3OnSurfaceVariant,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)
                    )
                }
            } else {
                items(items = targets, key = { it.id }) { item ->
                    val isLocked = (item.id == lockedTargetId)
                    val bandColor = targetBandColor(item)
                    val wallText = wallShortBadge(item.wallObstacle)
                    val alpha = if (item.status == TargetStatus.ACTIVE) 1f else 0.58f
                    val cardShape = RoundedCornerShape(18.dp)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(M3CardBg)
                            .border(
                                width = 1.dp,
                                color = if (isLocked) M3SecondaryBorder else Color(0xFF262F38),
                                shape = cardShape
                            )
                            .clickable { onSelectTarget(item.id) }
                            .padding(horizontal = 8.dp, vertical = 6.5.dp)
                    ) {
                        // Left: Tonal M3 circle + colored band indicator dot
                        Box(modifier = Modifier.size(24.dp)) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(M3SurfaceContainerHigh)
                            ) {
                                val vec = when {
                                    item.ecosystem == EcosystemType.OPEN_DRONE_ID -> WatchVectorGlyph.DEVICE_DRONE
                                    item.band == RadioBand.BLE -> WatchVectorGlyph.DEVICE_BLE
                                    else -> WatchVectorGlyph.DEVICE_WIFI
                                }
                                WatchVectorIcon(
                                    glyph = vec,
                                    tint = M3OnSurfaceVariant.copy(alpha = alpha),
                                    size = 12.dp
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(7.5.dp)
                                    .clip(CircleShape)
                                    .background(M3CardBg)
                                    .padding(1.dp)
                                    .clip(CircleShape)
                                    .background(bandColor)
                            )
                        }

                        Spacer(modifier = Modifier.width(7.dp))

                        // Center: Bold name + secondary subtitle + optional amber RPA badge
                        Column(
                            verticalArrangement = Arrangement.spacedBy(1.5.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            val tierPrefix = when (item.elevationTier) {
                                ElevationTier.CEILING_HIGH -> "▲ "
                                ElevationTier.FLOOR_LOW -> "▼ "
                                ElevationTier.DESK_MID -> ""
                            }
                            Text(
                                text = "$tierPrefix${item.displayName.ifBlank { item.vendorName }}",
                                color = M3OnSurface.copy(alpha = alpha),
                                fontSize = 10.2.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (item.macRotated) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0xFF473008))
                                            .padding(horizontal = 3.5.dp, vertical = 0.5.dp)
                                    ) {
                                        Text(
                                            text = "RPA",
                                            color = BandWifi24Amber,
                                            fontSize = 7.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                    }
                                }
                                val sub = buildString {
                                    append(
                                        when (item.band) {
                                            RadioBand.BLE -> "BLE"
                                            RadioBand.WIFI_24 -> "2.4G"
                                            RadioBand.WIFI_5 -> "5G"
                                            RadioBand.WIFI_6 -> "6G"
                                        }
                                    )
                                    if (wallText != null) {
                                        append(" · ")
                                        append(wallText)
                                    } else {
                                        append(" · ")
                                        append(item.vendorName)
                                    }
                                }
                                Text(
                                    text = sub,
                                    color = M3Muted,
                                    fontSize = 8.4.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(5.dp))

                        // Right: Tonal sky-blue distance pill (`#124B68` / `#B8E8FF`) + `-56 dBm`
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(1.5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(M3SecondaryContainer)
                                    .padding(horizontal = 6.dp, vertical = 1.5.dp)
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%.1fm", item.distanceM),
                                    color = M3OnSecondaryContainer,
                                    style = TextStyle(
                                        fontSize = 8.8.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum"
                                    ),
                                    maxLines = 1
                                )
                            }
                            Text(
                                text = "${item.filteredRssiDbm.roundToInt()} dBm",
                                color = M3OnSurfaceVariant,
                                style = TextStyle(
                                    fontSize = 7.8.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum"
                                ),
                                maxLines = 1
                            )
                        }
                    }
                }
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
