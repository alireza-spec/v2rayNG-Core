package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.handler.ConfigHealthManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.RealSpeedTestManager
import com.v2ray.ang.ui.mobile.compose.FlagImage
import com.v2ray.ang.ui.mobile.compose.flagSpriteIndex
import com.v2ray.ang.ui.mobile.compose.colorFabActive
import com.v2ray.ang.ui.mobile.compose.colorPing
import com.v2ray.ang.ui.mobile.compose.colorFabInactiveDark
import com.v2ray.ang.ui.mobile.compose.colorFabInactiveLight
import com.v2ray.ang.ui.mobile.main.MainAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

private val KNOB_SIZE = 56.dp
private val BAR_MAX_WIDTH = 480.dp
private const val TEXT_MAX_SP = 14f
private const val TEXT_MIN_SP = 10f
private const val TEXT_LINE_HEIGHT_FACTOR = 1.3f

/**
 * Connection status bar: a rounded track with the status message and the round connect button.
 *
 * The button always sits on the physical right edge, in left-to-right and right-to-left languages
 * alike, and never moves, so the bar can be used with one hand. The message is start-aligned (left
 * in LTR, right in RTL, next to the button). Tapping the track tests the current server. On wide
 * screens the bar is capped at [BAR_MAX_WIDTH] and centered.
 */
@Composable
fun MainBottomBar(
    displayText: String,
    isRunning: Boolean,
    isDarkTheme: Boolean,
    onAction: (MainAction) -> Unit,
    modifier: Modifier = Modifier,
    isConnecting: Boolean = false,
    connectMode: SilcoConnect.Mode = SilcoConnect.Mode.DEFAULT,
    /** Real exit country code; its FlagImage sits before the
     *  connected text (Iran = Lion and Sun, never an emoji). */
    flagCountryCode: String = "",
    /** Incremented by the parent on a touch outside the bar: the
     *  persistent speed result reverts to the default view. */
    speedDismissSignal: Int = 0,
    /** Bar bounds in the window, so the parent can tell an outside
     *  touch from a touch on the bar itself. */
    onBoundsChanged: (Offset, IntSize) -> Unit = { _, _ -> }
) {
    val scope = rememberCoroutineScope()
    val rotationAnim = remember { Animatable(0f) }
    val textLayoutDirection = LocalLayoutDirection.current
    // Connected means traffic is up; while connecting the button keeps its letter, turning.
    val isConnected = isRunning && !isConnecting
    val context = LocalContext.current
    // Speed test (hold the bar 1.5s): the live result replaces the text
    // and STAYS (Alireza 2026-12-29) until a touch outside the bar,
    // disconnect, or the app leaving the foreground. The default
    // ping/country/IP view is otherwise untouched.
    var speedOverride by remember { mutableStateOf<String?>(null) }
    var speedJob by remember { mutableStateOf<Job?>(null) }
    // Brief notices get their OWN job: sharing speedJob meant a
    // hold during the 2.5s notice was dropped as "test running".
    var noticeJob by remember { mutableStateOf<Job?>(null) }
    val shownText = speedOverride ?: displayText

    fun fmtMbps(v: Double): String =
        if (v < 0) "\u2026" else String.format(Locale.US, "%.1f", v)

    fun speedLines(down: Double, up: Double): String =
        "\u2193 " + context.getString(R.string.silco_speed_download, fmtMbps(down)) +
            "\n\u2191 " + context.getString(R.string.silco_speed_upload, fmtMbps(up))

    fun briefNotice(text: String) {
        noticeJob?.cancel()
        noticeJob = scope.launch {
            speedOverride = text
            delay(2_500)
            speedOverride = null
        }
    }

    fun startSpeedTest() {
        if (speedJob?.isActive == true) return
        noticeJob?.cancel()
        noticeJob = null
        speedOverride = null
        if (!isConnected) {
            if (!isRunning) briefNotice(context.getString(R.string.connection_not_connected))
            return
        }
        if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_REAL_SPEED_TEST_ENABLED, true)) {
            briefNotice(context.getString(R.string.silco_speed_disabled))
            return
        }
        // Capture the measured config now: reading the selection
        // after the test recorded the result on whatever config
        // happened to be selected by then.
        val measuredProfile = MmkvManager.getSelectServer()
            ?.let { MmkvManager.decodeServerConfig(it) }
        speedJob = scope.launch {
            speedOverride = speedLines(-1.0, -1.0)
            try {
                val r = RealSpeedTestManager.run(
                    onProgress = { down, up -> speedOverride = speedLines(down, up) }
                )
                speedOverride = speedLines(r.downloadMbps, r.uploadMbps)
                runCatching {
                    measuredProfile?.let {
                        ConfigHealthManager.recordSpeed(
                            it, r.downloadMbps, r.uploadMbps, r.loadedPingMs
                        )
                    }
                }
                // No auto-revert: the result stays until dismissed.
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                speedOverride = if (e.message ==
                    RealSpeedTestManager.ALREADY_RUNNING
                ) {
                    context.getString(R.string.silco_speed_already_running)
                } else {
                    context.getString(
                        R.string.silco_speed_failed,
                        e.message ?: e.javaClass.simpleName
                    )
                }
            }
        }
    }

    // Disconnect cancels a running test and restores the default view,
    // including a finished result still on screen.
    LaunchedEffect(isConnected) {
        if (!isConnected) {
            speedJob?.cancel()
            noticeJob?.cancel()
            speedOverride = null
        }
    }

    // Touch outside the bar dismisses the persistent result.
    LaunchedEffect(speedDismissSignal) {
        if (speedDismissSignal > 0) {
            speedJob?.cancel()
            noticeJob?.cancel()
            speedOverride = null
        }
    }

    // Leaving the app (background/exit) dismisses it too.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                speedJob?.cancel()
                noticeJob?.cancel()
                speedOverride = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isRunning, isConnecting) {
        when {
            isConnecting -> {
                while (true) {
                    rotationAnim.animateTo(
                        targetValue = rotationAnim.value + 360f,
                        animationSpec = tween(durationMillis = 1200, easing = LinearEasing)
                    )
                }
            }
            !isRunning -> rotationAnim.snapTo(0f)
        }
    }

    // The track is tall enough for two lines of text at the largest size (at the current font scale), so
    // its height is the same whether the message takes one line or two, in every language.
    val twoLinesHeight = with(LocalDensity.current) {
        (TEXT_MAX_SP * TEXT_LINE_HEIGHT_FACTOR * 2).sp.toDp()
    }
    val trackHeight = maxOf(KNOB_SIZE + 4.dp, twoLinesHeight + 20.dp)
    val knobInset = (trackHeight - KNOB_SIZE) / 2

    Box(
        modifier = modifier
            // On wide screens (tablets, landscape) the bar keeps a phone-like width and stays centered
            // instead of stretching across the whole screen.
            .widthIn(max = BAR_MAX_WIDTH)
            .fillMaxWidth()
            // Bounds BEFORE padding/insets: taps in the bar's own
            // padding are taps ON the bar, not outside dismissals.
            .onGloballyPositioned { onBoundsChanged(it.positionInWindow(), it.size) }
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp)
    ) {
        // Forced left-to-right so that the button stays on the physical right edge in every language;
        // the message below gets the real layout direction back.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
            ) {
                // The clipped layer is separate from the button so its shadow is never cut off.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .shadow(elevation = 3.dp, shape = CircleShape)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .semantics {
                            onClick(label = null) {
                                noticeJob?.cancel()
                                speedOverride = null
                                onAction(MainAction.TestCurrentServer)
                                true
                            }
                            customActions = listOf(
                                CustomAccessibilityAction(
                                    context.getString(
                                        R.string.title_pref_real_speed_test_enabled
                                    )
                                ) {
                                    startSpeedTest()
                                    true
                                }
                            )
                        }
                        .pointerInput(isConnected, isRunning) {
                            detectTapGestures(
                                onPress = {
                                    val released = withTimeoutOrNull(1_500) {
                                        tryAwaitRelease()
                                    }
                                    when (released) {
                                        true -> {
                                            noticeJob?.cancel()
                                            speedOverride = null
                                            onAction(MainAction.TestCurrentServer)
                                        }
                                        null -> {
                                            startSpeedTest()
                                            tryAwaitRelease()
                                        }
                                        else -> Unit
                                    }
                                }
                            )
                        }
                )
                CompositionLocalProvider(LocalLayoutDirection provides textLayoutDirection) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .fillMaxWidth()
                            // Room for the button on the right; absolute so it does not flip with the language.
                            .absolutePadding(left = 20.dp, right = KNOB_SIZE + knobInset + 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        // At most two lines of a fixed line height, shrinking the font if needed, so a longer
                        // message (for example a ping result in Persian) never makes the bar taller.
                        var fontSizeSp by remember(shownText) { mutableFloatStateOf(TEXT_MAX_SP) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                        // Flag only beside the classic connected
                        // text: never beside speed results, notices,
                        // connecting or disconnected text, and never
                        // a grey box for an unknown country code.
                        if (isConnected && speedOverride == null &&
                            (flagCountryCode.lowercase() in flagSpriteIndex ||
                                flagCountryCode.equals("ir", ignoreCase = true))
                        ) {
                            FlagImage(code = flagCountryCode, height = 18.dp)
                            Spacer(Modifier.size(8.dp))
                        }
                        Text(
                            text = shownText,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = fontSizeSp.sp,
                                lineHeight = (fontSizeSp * TEXT_LINE_HEIGHT_FACTOR).sp,
                                lineHeightStyle = LineHeightStyle(
                                    alignment = LineHeightStyle.Alignment.Center,
                                    trim = LineHeightStyle.Trim.None
                                )
                            ),
                            textAlign = TextAlign.Start,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { layout ->
                                if (layout.hasVisualOverflow && fontSizeSp > TEXT_MIN_SP) {
                                    fontSizeSp = (fontSizeSp - 1f).coerceAtLeast(TEXT_MIN_SP)
                                }
                            },
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .semantics { contentDescription = shownText }
                        )
                        }
                    }
                }
                FloatingActionButton(
                    onClick = {
                        if (!isRunning) {
                            scope.launch {
                                rotationAnim.animateTo(
                                    targetValue = 720f,
                                    animationSpec = tween(durationMillis = 3000)
                                )
                            }
                        }
                        onAction(MainAction.ToggleService)
                    },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = knobInset)
                        .size(KNOB_SIZE),
                    shape = CircleShape,
                    containerColor = when {
                        isConnected -> colorPing
                        isRunning -> colorFabActive
                        isDarkTheme -> colorFabInactiveDark
                        else -> colorFabInactiveLight
                    }
                ) {
                    if (isConnected) {
                        Icon(
                            painter = painterResource(R.drawable.ic_stop_24dp),
                            contentDescription = stringResource(R.string.acc_stop),
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    } else {
                        // Logo on the connect button shows what will connect:
                        // the exact logo S for SilcoNG default, the official
                        // Psiphon P mark, and the WARP cloud mark, redrawn as
                        // clean monochrome vectors at a medium size.
                        Icon(
                            painter = painterResource(
                                when (connectMode) {
                                    SilcoConnect.Mode.PSIPHON -> R.drawable.ic_psiphon_logo
                                    SilcoConnect.Mode.WARP -> R.drawable.ic_warp_logo
                                    SilcoConnect.Mode.SMART -> R.drawable.ic_smart_bolt
                                    SilcoConnect.Mode.DEFAULT -> R.drawable.ic_silco_s
                                }
                            ),
                            contentDescription = stringResource(R.string.acc_start),
                            tint = Color.White,
                            modifier = Modifier
                                .size(
                                    when (connectMode) {
                                        // Medium, not oversized: Psiphon P and
                                        // WARP cloud sit inside the round button.
                                        SilcoConnect.Mode.PSIPHON -> DpSize(27.dp, 27.dp)
                                        SilcoConnect.Mode.WARP -> DpSize(30.dp, 30.dp)
                                        SilcoConnect.Mode.SMART -> DpSize(28.dp, 28.dp)
                                        // Logo bounding-box aspect (203x191).
                                        SilcoConnect.Mode.DEFAULT -> DpSize(31.dp, 29.2.dp)
                                    }
                                )
                                .graphicsLayer { rotationZ = rotationAnim.value }
                        )
                    }
                }
            }
        }
    }
}
