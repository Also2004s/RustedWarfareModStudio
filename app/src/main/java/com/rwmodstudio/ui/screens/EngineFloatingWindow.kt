package com.rwmodstudio.ui.screens

import android.content.Context
import android.content.ContextWrapper
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.Toast
import com.rwmodstudio.feature.engine.RwxSingleModValidator
import io.github.rwx.RwxSessionController
import io.github.rwx.host.RwxEngineHost
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * 应用内游戏画面小窗：只把原版游戏画面悬浮在其他页面之上，
 * 复用内置引擎当前会话；可拖动位置，「－ / ＋」直接缩到最小/放到最大，
 * 顶部支持快速重载与暂停/继续，点「放大」回到内置游戏引擎。
 */
@Composable
internal fun EngineFloatingWindow(
    modifier: Modifier = Modifier,
    onEnlarge: () -> Unit,
) {
    val context = LocalContext.current
    val controller = BuiltInEngineSessionKeeper.controller ?: return
    if (!BuiltInEngineSessionKeeper.demoStarted) return
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val screenWidthDp = maxWidth.value
        val screenHeightDp = maxHeight.value
        val barHeightDp = 30f
        val minWidthDp = 224f
        val maxWidthDp = (screenWidthDp - 8f).coerceAtLeast(minWidthDp)
        val defaultWidthDp = (screenWidthDp * 0.64f).coerceIn(minWidthDp, minOf(320f, maxWidthDp))
        val savedWidth = BuiltInEngineSessionKeeper.floatingWidthDp.takeIf { it > 0f } ?: defaultWidthDp
        SyncEngineReloadCounts()
        var widthDp by remember { mutableFloatStateOf(savedWidth.coerceIn(minWidthDp, maxWidthDp)) }
        val effectiveWidthDp = widthDp.coerceIn(minWidthDp, maxWidthDp)
        val effectiveHeightDp = (effectiveWidthDp * 9f / 16f + barHeightDp)
            .coerceAtMost((screenHeightDp - 8f).coerceAtLeast(100f))
        val maxXDp = (screenWidthDp - effectiveWidthDp).coerceAtLeast(0f)
        val maxYDp = (screenHeightDp - effectiveHeightDp).coerceAtLeast(0f)
        val savedX = BuiltInEngineSessionKeeper.floatingXDp.takeIf { !it.isNaN() } ?: maxXDp
        val savedY = BuiltInEngineSessionKeeper.floatingYDp.takeIf { !it.isNaN() } ?: 8f
        var xDp by remember { mutableFloatStateOf(savedX.coerceIn(0f, maxXDp)) }
        var yDp by remember { mutableFloatStateOf(savedY.coerceIn(0f, maxYDp)) }

        LaunchedEffect(maxXDp, maxYDp) {
            if (xDp > maxXDp) xDp = maxXDp
            if (yDp > maxYDp) yDp = maxYDp
        }
        LaunchedEffect(widthDp, xDp, yDp) {
            BuiltInEngineSessionKeeper.floatingWidthDp = widthDp
            BuiltInEngineSessionKeeper.floatingXDp = xDp
            BuiltInEngineSessionKeeper.floatingYDp = yDp
        }

        val resizeTo: (Float) -> Unit = { targetWidthDp ->
            val newWidth = targetWidthDp.coerceIn(minWidthDp, maxWidthDp)
            widthDp = newWidth
            val newHeight = (newWidth * 9f / 16f + barHeightDp)
                .coerceAtMost((screenHeightDp - 8f).coerceAtLeast(100f))
            xDp = xDp.coerceIn(0f, (screenWidthDp - newWidth).coerceAtLeast(0f))
            yDp = yDp.coerceIn(0f, (screenHeightDp - newHeight).coerceAtLeast(0f))
        }
        val windowModifier = Modifier
            .offset {
                IntOffset(
                    with(density) { xDp.dp.roundToPx() },
                    with(density) { yDp.dp.roundToPx() },
                )
            }
            .width(effectiveWidthDp.dp)
            .height(effectiveHeightDp.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black)
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(10.dp))

        Column(windowModifier) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(barHeightDp.dp)
                    .background(Color.Black.copy(alpha = 0.86f)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 左侧：状态胶囊固定贴左，整块区域按住可拖动小窗。
                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pointerInput(screenWidthDp, screenHeightDp, minWidthDp, maxWidthDp, barHeightDp) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val curWidth = widthDp.coerceIn(minWidthDp, maxWidthDp)
                                val curHeight = (curWidth * 9f / 16f + barHeightDp)
                                    .coerceAtMost((screenHeightDp - 8f).coerceAtLeast(100f))
                                xDp = (xDp + dragAmount.x / density.density)
                                    .coerceIn(0f, (screenWidthDp - curWidth).coerceAtLeast(0f))
                                yDp = (yDp + dragAmount.y / density.density)
                                    .coerceIn(0f, (screenHeightDp - curHeight).coerceAtLeast(0f))
                            }
                        }
                ) {
                    EngineStatusPill(
                        availableWidthDp = (maxWidth.value - 6f).coerceAtLeast(0f),
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 6.dp)
                    )
                }
                FloatingWindowTextButton("－") { resizeTo(minWidthDp) }
                FloatingWindowTextButton("＋") { resizeTo(maxWidthDp) }
                FloatingWindowIconButton(
                    icon = Icons.Default.Refresh,
                    contentDescription = "快速重载",
                    onClick = { quickReloadEngine(context, controller) },
                )
                FloatingWindowIconButton(
                    icon = if (BuiltInEngineSessionKeeper.demoPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                    contentDescription = if (BuiltInEngineSessionKeeper.demoPaused) "继续" else "暂停",
                    onClick = { toggleEnginePause(controller) },
                )
                FloatingWindowTextButton("分屏") {
                    BuiltInEngineSessionKeeper.floatingDocked = true
                }
                FloatingWindowTextButton("最大化", onClick = onEnlarge)
            }
            AndroidView(
                factory = { ctx -> FrameLayout(ctx) },
                update = { container ->
                    val activity = context.findWindowActivity()
                    if (activity != null && controller.isAttached && controller.rebindHostIfNeeded(activity, container)) {
                        controller.setDemoSpeed(BuiltInEngineSessionKeeper.demoSpeed)
                        controller.setDemoPaused(BuiltInEngineSessionKeeper.demoPaused)
                        controller.showGame(true)
                    }
                },
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
        }
    }
}

/**
 * 顶部停靠（分屏）形态：全宽贴在状态栏下方，下方程序界面占用剩余高度，
 * 两者同屏存在且互不遮挡；顶部黑条左侧显示错误/警告胶囊并支持向下拖动放大，
 * 高度最低为当前默认高度、最高为半屏，游戏画面填满整个区域。
 */
@Composable
internal fun EngineDockedWindow(
    onEnlarge: () -> Unit,
) {
    val context = LocalContext.current
    val controller = BuiltInEngineSessionKeeper.controller ?: return
    if (!BuiltInEngineSessionKeeper.demoStarted) return
    val density = LocalDensity.current
    val barHeightDp = 30f
    SyncEngineReloadCounts()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val naturalHeight = (maxWidth.value * 9f / 16f + barHeightDp)
            .coerceAtMost(maxHeight.value)
        val halfHeight = (maxHeight.value * 0.5f)
            .coerceAtLeast(barHeightDp + 72f)
            .coerceAtMost(maxHeight.value)
        // 最低高度沿用旧版分屏高度（全宽 16:9 + 黑条，最高 40% 可用高度），且不超过半屏上限。
        val legacyCurrentHeight = naturalHeight.coerceAtMost(
            (maxHeight.value * 0.40f)
                .coerceAtLeast(barHeightDp + 72f)
                .coerceAtMost(maxHeight.value)
        )
        val minDockHeightDp = legacyCurrentHeight.coerceAtMost(halfHeight)
        val maxDockHeightDp = halfHeight
        val savedHeight = BuiltInEngineSessionKeeper.floatingDockedHeightDp
            .takeIf { it > 0f } ?: minDockHeightDp
        val dockHeightDp = savedHeight.coerceIn(minDockHeightDp, maxDockHeightDp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(dockHeightDp.dp)
                .background(Color.Black)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeightDp.dp)
                    .background(Color.Black.copy(alpha = 0.86f)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pointerInput(minDockHeightDp, maxDockHeightDp) {
                            detectVerticalDragGestures { change, dragAmount ->
                                change.consume()
                                val current = BuiltInEngineSessionKeeper.floatingDockedHeightDp
                                    .takeIf { it > 0f }
                                    ?.coerceIn(minDockHeightDp, maxDockHeightDp)
                                    ?: minDockHeightDp
                                BuiltInEngineSessionKeeper.floatingDockedHeightDp =
                                    (current + dragAmount / density.density)
                                        .coerceIn(minDockHeightDp, maxDockHeightDp)
                            }
                        }
                ) {
                    EngineStatusPill(
                        availableWidthDp = (maxWidth.value - 8f).coerceAtLeast(0f),
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 8.dp)
                    )
                }
                FloatingWindowIconButton(
                    icon = Icons.Default.Refresh,
                    contentDescription = "快速重载",
                    onClick = { quickReloadEngine(context, controller) },
                )
                FloatingWindowIconButton(
                    icon = if (BuiltInEngineSessionKeeper.demoPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                    contentDescription = if (BuiltInEngineSessionKeeper.demoPaused) "继续" else "暂停",
                    onClick = { toggleEnginePause(controller) },
                )
                FloatingWindowTextButton("最大化", onClick = onEnlarge)
            }
            AndroidView(
                factory = { ctx -> FrameLayout(ctx) },
                update = { container ->
                    val activity = context.findWindowActivity()
                    if (activity != null && controller.isAttached && controller.rebindHostIfNeeded(activity, container)) {
                        controller.setDemoSpeed(BuiltInEngineSessionKeeper.demoSpeed)
                        controller.setDemoPaused(BuiltInEngineSessionKeeper.demoPaused)
                        controller.showGame(true)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}

@Composable
private fun EngineStatusPill(
    availableWidthDp: Float,
    modifier: Modifier = Modifier,
) {
    val result = BuiltInEngineSessionKeeper.result
    val errors = result?.errors?.size ?: 0
    val warnings = result?.warnings?.size ?: 0
    // 按实际字号估算“错误 N　警告 M”的宽度；放不下时只保留错误数，不挤压右侧按钮。
    val glyphDp = with(LocalDensity.current) { 10.sp.toDp().value }
    val fullEstimatedDp = 20f + (4.5f + 0.55f * (errors.toString().length + warnings.toString().length)) * glyphDp
    val showWarnings = availableWidthDp >= fullEstimatedDp
    Row(
        modifier = modifier
            .height(20.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0xFF1C2026))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(50))
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "错误 ",
            fontSize = 10.sp,
            lineHeight = 10.sp,
            color = Color.White.copy(alpha = 0.72f),
            maxLines = 1,
        )
        Text(
            "$errors",
            fontSize = 10.sp,
            lineHeight = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (errors > 0) Color(0xFFFF6B6B) else Color.White.copy(alpha = 0.82f),
            maxLines = 1,
        )
        if (showWarnings) {
            Spacer(Modifier.width(6.dp))
            Text(
                "警告 ",
                fontSize = 10.sp,
                lineHeight = 10.sp,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
            )
            Text(
                "$warnings",
                fontSize = 10.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (warnings > 0) Color(0xFFFFB74D) else Color.White.copy(alpha = 0.82f),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SyncEngineReloadCounts() {
    LaunchedEffect(Unit) {
        val currentRevision = RwxEngineHost.getReloadRevision()
        if (BuiltInEngineSessionKeeper.lastReloadRevisionSynced < 0L) {
            BuiltInEngineSessionKeeper.lastReloadRevisionSynced = currentRevision
        }
        var lastRevision = BuiltInEngineSessionKeeper.lastReloadRevisionSynced
        while (true) {
            delay(300)
            val revision = RwxEngineHost.getReloadRevision()
            if (revision != lastRevision) {
                lastRevision = revision
                BuiltInEngineSessionKeeper.lastReloadRevisionSynced = revision
                refreshSessionCounts()
            }
        }
    }
}

private fun refreshSessionCounts() {
    val current = BuiltInEngineSessionKeeper.result ?: return
    runCatching {
        BuiltInEngineSessionKeeper.result = RwxSingleModValidator.refreshCurrentResult(current)
    }
}

private fun toggleEnginePause(controller: RwxSessionController) {
    val paused = !BuiltInEngineSessionKeeper.demoPaused
    BuiltInEngineSessionKeeper.demoPaused = paused
    controller.setDemoPaused(paused)
}

private fun quickReloadEngine(context: Context, controller: RwxSessionController) {
    val report = controller.reloadModsInPlace(quick = true)
    BuiltInEngineSessionKeeper.lastReloadRevisionSynced = RwxEngineHost.getReloadRevision()
    refreshSessionCounts()
    if (report.isNotBlank()) {
        Toast.makeText(context, report, Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun FloatingWindowTextButton(text: String, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 11.sp,
        color = Color.White,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp)
    )
}

@Composable
private fun FloatingWindowIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(5.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(15.dp),
        )
    }
}

private fun Context.findWindowActivity(): ComponentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        current = current.baseContext
    }
    return current as? ComponentActivity
}
