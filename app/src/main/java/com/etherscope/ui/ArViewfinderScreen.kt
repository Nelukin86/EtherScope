package com.etherscope.ui

import android.Manifest
import android.graphics.Paint
import android.graphics.Typeface
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.etherscope.R
import com.etherscope.core.EcosystemType
import com.etherscope.core.ElevationTier
import com.etherscope.core.ObserverPose
import com.etherscope.core.TargetUiItem
import com.etherscope.sensors.PermissionHelper
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private data class ArProjectedHit(
    val targetId: String,
    val center: Offset,
    val hitRadiusPx: Float
)

@Composable
fun ArViewfinderSection(
    targets: List<TargetUiItem>,
    poseProvider: () -> ObserverPose,
    simulationMode: Boolean,
    selectedTargetId: String?,
    geigerTargetId: String?,
    onStartArTracking: () -> Unit,
    onStopArTracking: () -> Unit,
    onSelectTarget: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var hasCameraPerm by remember {
        mutableStateOf(PermissionHelper.hasCameraPermission(context))
    }
    val cameraPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
    }

    DisposableEffect(Unit) {
        onStartArTracking()
        onDispose {
            onStopArTracking()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF060B10))
    ) {
        if (!hasCameraPerm && !simulationMode) {
            // Non-blocking runtime CAMERA permission card scoped exclusively to AR mode
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    modifier = Modifier.size(64.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ViewInAr,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.ar_perm_title),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.ar_perm_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = { cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CameraAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.ar_perm_btn))
                }
            }
        } else {
            if (hasCameraPerm) {
                CameraXPreviewBackdrop(modifier = Modifier.fillMaxSize())
            }

            ArHudProjectionOverlay(
                targets = targets,
                poseProvider = poseProvider,
                hasLiveCamera = hasCameraPerm,
                selectedTargetId = selectedTargetId,
                geigerTargetId = geigerTargetId,
                onSelectTarget = onSelectTarget,
                modifier = Modifier.fillMaxSize()
            )

            // Top HUD status pill
            val topZ = poseProvider().z
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
                color = Color(0xAA050A0F),
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ViewInAr,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = stringResource(R.string.ar_sim_hud_badge, topZ),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = Color.White
                    )
                }
            }

            if (!hasCameraPerm && simulationMode) {
                Button(
                    onClick = { cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp),
                    shape = RoundedCornerShape(50)
                ) {
                    Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.ar_perm_btn), style = MaterialTheme.typography.labelSmall)
                }
            }

            // Bottom figure-8 3D aperture triangulation hint
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                color = Color(0xBD060D14),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
            ) {
                Text(
                    text = stringResource(R.string.ar_figure8_hint),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFE2E8F0),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun CameraXPreviewBackdrop(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val previewView = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val executor = ContextCompat.getMainExecutor(context)
        var boundProvider: ProcessCameraProvider? = null

        providerFuture.addListener({
            try {
                val cameraProvider = providerFuture.get()
                boundProvider = cameraProvider
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview
                )
            } catch (_: Throwable) {
                // Emulator or camera hardware unavailable — HUD still renders cleanly
            }
        }, executor)

        onDispose {
            try {
                boundProvider?.unbindAll()
            } catch (_: Throwable) {
            }
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}

@Composable
private fun ArHudProjectionOverlay(
    targets: List<TargetUiItem>,
    poseProvider: () -> ObserverPose,
    hasLiveCamera: Boolean,
    selectedTargetId: String?,
    geigerTargetId: String?,
    onSelectTarget: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val unitM = stringResource(R.string.unit_meters_short)
    val pilotTag = stringResource(R.string.pilot_label_tag)
    val primaryColor = MaterialTheme.colorScheme.primary

    var frameNanos by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { frameNanos = it }
        }
    }

    val projectedHits = remember { ArrayList<ArProjectedHit>() }
    val tetherDash = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) }

    val titlePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 25f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            color = android.graphics.Color.WHITE
        }
    }
    val subPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 21f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            color = android.graphics.Color.argb(220, 200, 230, 255)
        }
    }

    Canvas(
        modifier = modifier.pointerInput(Unit) {
            detectTapGestures { tap ->
                val hit = projectedHits
                    .minByOrNull { hypot(it.center.x - tap.x, it.center.y - tap.y) }
                    ?.takeIf { hypot(it.center.x - tap.x, it.center.y - tap.y) <= it.hitRadiusPx }
                onSelectTarget(hit?.targetId)
            }
        }
    ) {
        @Suppress("UNUSED_VARIABLE")
        val tick = frameNanos
        val observerPose = poseProvider()
        val w = size.width
        val h = size.height
        if (w <= 20f || h <= 20f) return@Canvas

        // Synthetic 3D perspective horizon grid if live camera is absent (e.g. Simulation Mode without camera)
        if (!hasLiveCamera) {
            val horizonY = (h * 0.5f + tan(observerPose.pitchRad) * h * 0.45f).coerceIn(h * 0.1f, h * 0.9f)
            drawLine(
                color = primaryColor.copy(alpha = 0.35f),
                start = Offset(0f, horizonY),
                end = Offset(w, horizonY),
                strokeWidth = 1.5f
            )
            for (i in -4..4) {
                val xTop = w * 0.5f + i * (w * 0.06f)
                val xBot = w * 0.5f + i * (w * 0.28f)
                drawLine(
                    color = primaryColor.copy(alpha = 0.14f),
                    start = Offset(xTop, horizonY),
                    end = Offset(xBot, h),
                    strokeWidth = 1f
                )
            }
        }

        // Center optical boresight crosshair
        val cx = w * 0.5f
        val cy = h * 0.5f
        drawLine(Color.White.copy(alpha = 0.38f), Offset(cx - 16f, cy), Offset(cx - 5f, cy), strokeWidth = 1.6f)
        drawLine(Color.White.copy(alpha = 0.38f), Offset(cx + 5f, cy), Offset(cx + 16f, cy), strokeWidth = 1.6f)
        drawLine(Color.White.copy(alpha = 0.38f), Offset(cx, cy - 16f), Offset(cx, cy - 5f), strokeWidth = 1.6f)
        drawLine(Color.White.copy(alpha = 0.38f), Offset(cx, cy + 5f), Offset(cx, cy + 16f), strokeWidth = 1.6f)

        val tanHalfFovH = tan(Math.toRadians(27.0)).toFloat() // 54 deg horizontal FOV
        val tanHalfFovV = tan(Math.toRadians(34.0)).toFloat() // 68 deg vertical FOV

        fun projectWorld3D(wx: Float, wy: Float, wz: Float): Triple<Float, Float, Float> {
            val dx = wx - observerPose.x
            val dy = wy - observerPose.y
            val dz = wz - observerPose.z

            val cosYaw = cos(observerPose.yawRad)
            val sinYaw = sin(observerPose.yawRad)
            val fwdH = dx * cosYaw + dy * sinYaw
            val rightH = dx * sinYaw - dy * cosYaw

            val cosPitch = cos(observerPose.pitchRad)
            val sinPitch = sin(observerPose.pitchRad)
            val depthZ = fwdH * cosPitch + dz * sinPitch
            val camUp = -fwdH * sinPitch + dz * cosPitch

            val cosRoll = cos(observerPose.rollRad)
            val sinRoll = sin(observerPose.rollRad)
            val rx = rightH * cosRoll - camUp * sinRoll
            val ry = rightH * sinRoll + camUp * cosRoll

            if (depthZ <= 0.12f) {
                return Triple(rx, ry, depthZ)
            }
            val u = cx + (rx / (depthZ * tanHalfFovH)) * (w * 0.5f)
            val v = cy - (ry / (depthZ * tanHalfFovV)) * (h * 0.5f)
            return Triple(u, v, depthZ)
        }

        val hits = ArrayList<ArProjectedHit>()
        val sortedFarToNear = targets.sortedByDescending { it.distanceM }
        val focusId = geigerTargetId ?: selectedTargetId ?: targets.firstOrNull()?.id
        var focusWasInFrame = false

        for (target in sortedFarToNear) {
            val (u, v, depthZ) = projectWorld3D(target.estX, target.estY, target.estZ)
            val inFrame = depthZ > 0.12f && u in -30f..(w + 30f) && v in -30f..(h + 30f)

            if (target.id == focusId && inFrame) {
                focusWasInFrame = true
            }

            if (!inFrame) continue

            val isLocked = target.id == geigerTargetId
            val isSelected = target.id == selectedTargetId
            val color = if (target.ecosystem == EcosystemType.OPEN_DRONE_ID) {
                Color(0xFF38BDF8)
            } else {
                RadarBandColors.colorForBand(target.band, isLocked)
            }

            // If target is an Open Drone ID UAV with known Pilot coordinates, project Pilot & draw tether
            val pX = target.pilotLocalX
            val pY = target.pilotLocalY
            if (pX != null && pY != null) {
                val (pu, pv, pDepth) = projectWorld3D(pX, pY, 0f)
                if (pDepth > 0.12f) {
                    drawLine(
                        color = Color(0xFFFFB74D).copy(alpha = 0.78f),
                        start = Offset(u, v),
                        end = Offset(pu, pv),
                        strokeWidth = 2.2f,
                        pathEffect = tetherDash
                    )
                    if (pu in 0f..w && pv in 0f..h) {
                        drawCircle(Color(0xFFFFB74D), radius = 8f, center = Offset(pu, pv))
                        drawContext.canvas.nativeCanvas.drawText(pilotTag, pu + 12f, pv + 6f, subPaint)
                    }
                }
            }

            val boxHalf = (42f / sqrt(depthZ.coerceIn(0.6f, 25f))).coerceIn(16f, 44f)
            val corner = boxHalf * 0.45f
            val strokeW = if (isLocked || isSelected) 3.2f else 2.2f

            // Tactical 4-corner AR reticle brackets
            val corners = listOf(
                Offset(u - boxHalf, v - boxHalf) to Offset(1f, 1f),
                Offset(u + boxHalf, v - boxHalf) to Offset(-1f, 1f),
                Offset(u - boxHalf, v + boxHalf) to Offset(1f, -1f),
                Offset(u + boxHalf, v + boxHalf) to Offset(-1f, -1f)
            )
            for ((pt, dir) in corners) {
                drawLine(
                    color = color,
                    start = pt,
                    end = Offset(pt.x + dir.x * corner, pt.y),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = color,
                    start = pt,
                    end = Offset(pt.x, pt.y + dir.y * corner),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
            }
            drawCircle(color = color, radius = 4.5f, center = Offset(u, v))

            val tierGlyph = when (target.elevationTier) {
                ElevationTier.CEILING_HIGH -> "▲"
                ElevationTier.FLOOR_LOW -> "▼"
                ElevationTier.DESK_MID -> "◆"
            }
            val titleText = "$tierGlyph ${target.displayName.take(15)}"
            val subText = "${String.format(Locale.US, "%.1f", target.distanceM)} ± ${String.format(Locale.US, "%.1f", target.confidenceRadiusM)}$unitM"

            val textW = maxOf(titlePaint.measureText(titleText), subPaint.measureText(subText)) + 20f
            val cardLeft = (u - textW * 0.5f).coerceIn(8f, (w - textW - 8f).coerceAtLeast(8f))
            val cardTop = (v + boxHalf + 8f).coerceAtMost(h - 76f)

            drawRoundRect(
                color = Color(0xBD050B12),
                topLeft = Offset(cardLeft, cardTop),
                size = Size(textW, 56f),
                cornerRadius = CornerRadius(12f, 12f)
            )
            drawRoundRect(
                color = color.copy(alpha = 0.65f),
                topLeft = Offset(cardLeft, cardTop),
                size = Size(textW, 56f),
                cornerRadius = CornerRadius(12f, 12f),
                style = Stroke(width = 1.4f)
            )

            titlePaint.color = color.toArgb()
            drawContext.canvas.nativeCanvas.drawText(titleText, cardLeft + 10f, cardTop + 24f, titlePaint)
            drawContext.canvas.nativeCanvas.drawText(subText, cardLeft + 10f, cardTop + 47f, subPaint)

            hits.add(
                ArProjectedHit(
                    targetId = target.id,
                    center = Offset(u, v),
                    hitRadiusPx = boxHalf + 34f
                )
            )
        }

        // Off-screen guidance chevron for locked/selected/nearest target
        if (!focusWasInFrame && focusId != null) {
            val focusTarget = targets.firstOrNull { it.id == focusId }
            if (focusTarget != null) {
                val dx = focusTarget.estX - observerPose.x
                val dy = focusTarget.estY - observerPose.y
                val dz = focusTarget.estZ - observerPose.z
                val fwd = dx * cos(observerPose.yawRad) + dy * sin(observerPose.yawRad)
                val right = dx * sin(observerPose.yawRad) - dy * cos(observerPose.yawRad)
                val up = dz - fwd * tan(observerPose.pitchRad)

                val screenDirRad = atan2(right, up)
                val screenDirDeg = Math.toDegrees(screenDirRad.toDouble()).toFloat()
                val edgeR = minOf(w, h) * 0.38f
                val px = cx + edgeR * sin(screenDirRad)
                val py = cy - edgeR * cos(screenDirRad)
                val guideColor = RadarBandColors.colorForBand(focusTarget.band, focusTarget.id == geigerTargetId)

                rotate(degrees = screenDirDeg, pivot = Offset(px, py)) {
                    val chev = Path().apply {
                        moveTo(px - 12f, py + 8f)
                        lineTo(px, py - 8f)
                        lineTo(px + 12f, py + 8f)
                    }
                    drawPath(
                        path = chev,
                        color = guideColor,
                        style = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
        }

        projectedHits.clear()
        projectedHits.addAll(hits)
    }
}
