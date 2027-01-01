package com.v2ray.ang.receiver

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.ui.mobile.compose.extractFlag
import com.v2ray.ang.ui.mobile.compose.flagSpriteIndex

enum class SilcoWidgetState { OFF, CONNECTING, ON }

/** Pure widget logic, unit-tested. */
object SilcoWidgetLogic {
    private val noise = setOf(
        "tls", "reality", "ws", "grpc", "xhttp", "tcp", "udp", "vless", "vmess",
        "trojan", "shadowsocks", "ss", "wireguard", "hysteria2", "hy2", "⚡"
    )

    /** Location only: flag removed, protocol words (TLS…) stripped. */
    fun location(remarks: String?): Pair<String?, String> {
        if (remarks.isNullOrBlank()) return null to ""
        val (code, cleaned) = extractFlag(remarks)
        val words = cleaned.split(Regex("\\s+")).filter {
            it.isNotBlank() && it.lowercase().trim('·', '-', '|', '(', ')') !in noise
        }
        return code to words.joinToString(" ").trim('·', '-', '|', ' ')
    }

    fun state(running: Boolean, connecting: Boolean): SilcoWidgetState = when {
        // Connecting wins over running: during a lane switch the
        // old core may still be up while the new attempt runs,
        // and the widget must not claim ON for the old tunnel.
        connecting -> SilcoWidgetState.CONNECTING
        running -> SilcoWidgetState.ON
        else -> SilcoWidgetState.OFF
    }
}

class WidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        val state = currentState()
        appWidgetIds.forEach { update(context, appWidgetManager, it, state) }
    }

    private fun views(context: Context, layout: Int, state: SilcoWidgetState): RemoteViews {
        val rv = RemoteViews(context.packageName, layout)
        // Card click opens the app; button toggles connect/disconnect.
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (open != null) {
            rv.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(context, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        }
        // Explicit non-exported click receiver: the exported
        // AppWidgetProvider must not be spoofable by other apps
        // sending the click action.
        val toggle = Intent(context, WidgetClickReceiver::class.java).apply {
            action = AppConfig.BROADCAST_ACTION_WIDGET_CLICK
            putExtra(WidgetClickReceiver.EXTRA_ACTION, WidgetClickReceiver.ACTION_TOGGLE)
        }
        rv.setOnClickPendingIntent(
            R.id.widget_button,
            PendingIntent.getBroadcast(context, 2, toggle, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        )
        // Live only: real exit country + real measured delay of the
        // running tunnel. No profile-remarks fallback: a stale
        // flag/location from the selected profile's name must
        // never resurrect after disconnect or a lane switch.
        val live = state == SilcoWidgetState.ON
        val lane = com.v2ray.ang.core.SilcoConnect.status.value
        val laneLive = live && lane.connected &&
            lane.lane != com.v2ray.ang.core.SilcoConnect.Lane.NONE
        // Persisted live values survive process splits (widget in
        // :daemon, lanes in UI): the live monitor writes them to
        // MMKV every probe; cleared on disconnect.
        // Stored live values belong to one connect session only.
        val sessionOk = runCatching {
            MmkvManager.decodeSettingsLong("silco_widget_live_session", 0L)
        }.getOrDefault(0L) == com.v2ray.ang.core.SilcoConnect.widgetSession() &&
            com.v2ray.ang.core.SilcoConnect.widgetSession() != 0L
        val storedPing = if (live && sessionOk) {
            runCatching { MmkvManager.decodeSettingsLong("silco_widget_ping", 0L) }
                .getOrDefault(0L)
        } else 0L
        val storedCountry = if (live && sessionOk) {
            runCatching { MmkvManager.decodeSettingsString("silco_widget_country") }
                .getOrNull()
        } else null
        // In-memory live values are session-bound exactly like the
        // stored ones: after a lane switch (new session) the old
        // tunnel's flag/ping must not show for the new one.
        val memLive = live && liveSession != 0L &&
            liveSession == com.v2ray.ang.core.SilcoConnect.widgetSession()
        val code = when {
            laneLive && lane.countryCode.isNotEmpty() -> lane.countryCode.lowercase()
            memLive -> (liveCountryCode ?: storedCountry?.let { countryCode(it) })
            live -> storedCountry?.let { countryCode(it) }
            else -> null
        }
        val location = when {
            laneLive && lane.countryName.isNotEmpty() -> lane.countryName
            memLive -> (liveCountryName ?: storedCountry ?: "")
            live -> (storedCountry ?: "")
            else -> ""
        }
        val ping = when {
            laneLive && lane.pingMs > 0 -> lane.pingMs
            memLive && liveDelayMs > 0 -> liveDelayMs
            live -> storedPing
            else -> 0L
        }
        when (state) {
            SilcoWidgetState.ON -> {
                rv.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_on)
                rv.setInt(R.id.widget_dot, "setBackgroundResource", R.drawable.widget_dot_on)
                rv.setTextViewText(R.id.widget_status, com.v2ray.ang.handler.AppLocaleManager.localizedContext(context).getString(R.string.connection_connected_tv))
                rv.setTextViewText(R.id.widget_button, com.v2ray.ang.handler.AppLocaleManager.localizedContext(context).getString(R.string.silco_disconnect))
                rv.setInt(R.id.widget_button, "setBackgroundResource", R.drawable.widget_btn_on)
                rv.setTextColor(R.id.widget_button, 0xFFFFFFFF.toInt())
            }
            SilcoWidgetState.CONNECTING -> {
                rv.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_connecting)
                rv.setInt(R.id.widget_dot, "setBackgroundResource", R.drawable.widget_dot_off)
                rv.setTextViewText(R.id.widget_status, com.v2ray.ang.handler.AppLocaleManager.localizedContext(context).getString(R.string.silco_connecting))
                // Button during Connecting cancels the attempt.
                rv.setTextViewText(R.id.widget_button, com.v2ray.ang.handler.AppLocaleManager.localizedContext(context).getString(R.string.silco_disconnect))
                rv.setTextColor(R.id.widget_button, 0xFFFFFFFF.toInt())
                rv.setInt(R.id.widget_button, "setBackgroundResource", R.drawable.widget_btn_on)
            }
            SilcoWidgetState.OFF -> {
                rv.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_off)
                rv.setInt(R.id.widget_dot, "setBackgroundResource", R.drawable.widget_dot_off)
                rv.setTextViewText(R.id.widget_status, com.v2ray.ang.handler.AppLocaleManager.localizedContext(context).getString(R.string.connection_not_connected))
                rv.setTextViewText(R.id.widget_button, com.v2ray.ang.handler.AppLocaleManager.localizedContext(context).getString(R.string.silco_auto_connect))
                rv.setInt(R.id.widget_button, "setBackgroundResource", R.drawable.widget_btn_off)
                rv.setTextColor(R.id.widget_button, 0xFF111111.toInt())
            }
        }
        // Spinner only exists on large/medium layouts; RemoteViews ignores unknown ids safely via reflection no-op? Guard by layout.
        if (true) {
            rv.setViewVisibility(R.id.widget_spinner, if (state == SilcoWidgetState.CONNECTING) View.VISIBLE else View.GONE)
            rv.setTextViewText(R.id.widget_location, location)
            rv.setTextViewText(
                R.id.widget_ping,
                if (ping > 0) com.v2ray.ang.handler.AppLocaleManager.localizedContext(context).getString(R.string.silco_tool_ms, ping.toInt()) else ""
            )
            val flag = code?.let { flagBitmap(context, it) }
            if (flag != null) {
                rv.setImageViewBitmap(R.id.widget_flag, flag)
                rv.setViewVisibility(R.id.widget_flag, View.VISIBLE)
            } else {
                rv.setViewVisibility(R.id.widget_flag, View.GONE)
            }
        }
        return rv
    }

    // Last flag only: widget updates fire on every ping tick, and
    // re-decoding the sprite each time was both blurry (inSampleSize
    // 4 shrank the 160px cell to 40px, then the launcher upscaled it
    // to 30dp) and heavy (full 2560x2560 decode). Region-decode just
    // the one cell at full resolution and cache it by code (the
    // cache lives in the companion: Android creates a fresh
    // provider instance per broadcast, so instance fields would
    // never survive to the next update).
    private fun flagBitmap(context: Context, code: String): Bitmap? {
        val cc = code.lowercase()
        if (cc == cachedFlagCode) return cachedFlag
        val flag = runCatching {
            val entry = flagSpriteIndex[cc] ?: return@runCatching null
            val spriteBytes = android.util.Base64.decode(context.assets.open("flags_sprite.png.b64").bufferedReader().readText(), android.util.Base64.DEFAULT)
            java.io.ByteArrayInputStream(spriteBytes).use { input ->
                val decoder = BitmapRegionDecoder.newInstance(input, false)
                    ?: return@use null
                try {
                    val cell = decoder.width / 16
                    val fh = (cell / entry.second).toInt().coerceIn(1, cell)
                    val left = (entry.first % 16) * cell
                    val top = (entry.first / 16) * cell + (cell - fh) / 2
                    val raw = decoder.decodeRegion(
                        Rect(left, top, left + cell, top + fh),
                        BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                    ) ?: return@use null
                    // 30x20dp at xxxhdpi is 120x80px; hand the
                    // launcher 180px wide so it only ever downscales.
                    if (raw.width > 180) {
                        val scaled = Bitmap.createScaledBitmap(
                            raw, 180, (180f * raw.height / raw.width).toInt()
                                .coerceAtLeast(1), true
                        )
                        if (scaled !== raw) raw.recycle()
                        scaled
                    } else raw
                } finally {
                    decoder.recycle()
                }
            }
        }.getOrNull()
        // Never cache a failure: a transient decode error used
        // to blank that country's flag until the code changed.
        if (flag != null) {
            cachedFlagCode = cc
            cachedFlag = flag
        }
        return flag
    }

    private fun update(context: Context, manager: AppWidgetManager, id: Int, state: SilcoWidgetState) {
        // One fluid layout for every size: it stretches with the
        // widget frame, so resizing always works and no size can
        // fail to load. (The three-layout responsive map pinned
        // the frame on some launchers.)
        manager.updateAppWidget(id, views(context, R.layout.widget_silco_large, state))
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        update(context, appWidgetManager, appWidgetId, currentState())
    }

    internal fun currentState(): SilcoWidgetState {
        // Psiphon proxy mode has no core: the persisted
        // proof-gated claim is the only ON signal cross-process.
        val lane = com.v2ray.ang.core.SilcoConnect.persistedLane()
        val proxyLaneOn = com.v2ray.ang.core.SilcoConnect.isPersistedConnected() &&
            (lane == com.v2ray.ang.core.SilcoConnect.Lane.PSIPHON ||
                lane == com.v2ray.ang.core.SilcoConnect.Lane.SMART) &&
            com.v2ray.ang.core.SilcoLaneSettings.psiMode() ==
                com.v2ray.ang.core.SilcoLaneSettings.PsiMode.PROXY
        return SilcoWidgetLogic.state(
            CoreServiceManager.isRunning() || proxyLaneOn,
            connecting || com.v2ray.ang.core.SilcoConnect.isPersistedConnecting() ||
                com.v2ray.ang.core.SilcoConnect.status.value.connecting
        )
    }

    private fun refresh(context: Context, state: SilcoWidgetState) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        manager.getAppWidgetIds(ComponentName(context, WidgetProvider::class.java))
            .forEach { update(context, manager, it, state) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        // Clicks arrive only via the non-exported
        // WidgetClickReceiver; this exported provider handles
        // system widget updates and daemon state broadcasts.
        if (intent.action == AppConfig.BROADCAST_ACTION_ACTIVITY) {
            when (intent.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_START -> {
                    connecting = true
                    com.v2ray.ang.core.SilcoConnect.persistConnecting(
                        com.v2ray.ang.core.SilcoConnect.persistedLane()
                    )
                    refresh(context, SilcoWidgetState.CONNECTING)
                }
                AppConfig.MSG_STATE_RUNNING, AppConfig.MSG_STATE_START_SUCCESS -> {
                    connecting = false
                    if (!com.v2ray.ang.core.SilcoConnect.isPersistedConnecting()) {
                        com.v2ray.ang.core.SilcoConnect.persistConnected(
                            com.v2ray.ang.core.SilcoConnect.persistedLane()
                        )
                    }
                    refresh(context, currentState())
                }
                AppConfig.MSG_STATE_NOT_RUNNING, AppConfig.MSG_STATE_START_FAILURE,
                AppConfig.MSG_STATE_STOP_SUCCESS -> {
                    connecting = false
                    if (com.v2ray.ang.core.SilcoConnect.isPersistedConnecting()) {
                        // Lane switch / candidate proof: the old
                        // core stopping is not a disconnect. The
                        // old code cleared the persisted Connecting
                        // claim here, so a widget tap mid-attempt
                        // started a second connect instead of
                        // cancelling, and the widget flashed OFF.
                        refresh(context, SilcoWidgetState.CONNECTING)
                    } else {
                        clearLive()
                        com.v2ray.ang.core.SilcoConnect.persistDisconnected()
                        refresh(context, SilcoWidgetState.OFF)
                    }
                }
            }
        }
    }

    companion object {
        // Last decoded flag, shared across provider instances.
        @Volatile
        private var cachedFlagCode: String? = null
        @Volatile
        private var cachedFlag: Bitmap? = null
        @Volatile
        private var connecting = false
        @Volatile
        var liveDelayMs: Long = 0L
        @Volatile
        var liveCountryCode: String? = null
        @Volatile
        var liveCountryName: String? = null
        @Volatile
        private var liveSession: Long = 0L

        fun publishLive(
            context: Context, delayMs: Long, country: String?,
            session: Long = com.v2ray.ang.core.SilcoConnect.widgetSession()
        ) {
            // Guard: a stale probe landing after disconnect (or
            // from a previous connect session) must not resurrect
            // flag/ping on an OFF widget.
            val stillConnected = CoreServiceManager.isRunning() ||
                com.v2ray.ang.core.SilcoConnect.status.value.connected
            if (!stillConnected) return
            if (session != 0L &&
                session != com.v2ray.ang.core.SilcoConnect.widgetSession()
            ) return
            // Proven live traffic ends any Connecting claim.
            com.v2ray.ang.core.SilcoConnect.persistConnected(
                com.v2ray.ang.core.SilcoConnect.persistedLane()
            )
            liveSession = session
            runCatching {
                MmkvManager.encodeSettings("silco_widget_live_session", session)
            }
            if (delayMs > 0) {
                liveDelayMs = delayMs
                runCatching { MmkvManager.encodeSettings("silco_widget_ping", delayMs) }
            }
            if (!country.isNullOrBlank()) {
                runCatching {
                    MmkvManager.encodeSettings("silco_widget_country", country)
                }
            }
            if (!country.isNullOrBlank()) {
                liveCountryName = country
                liveCountryCode = countryCode(country)
            }
            val manager = AppWidgetManager.getInstance(context) ?: return
            val provider = WidgetProvider()
            manager.getAppWidgetIds(ComponentName(context, WidgetProvider::class.java))
                .forEach { provider.update(context, manager, it, SilcoWidgetState.ON) }
        }

        fun clearLive() {
            connecting = false
            liveSession = 0L
            liveDelayMs = 0L
            liveCountryCode = null
            liveCountryName = null
            runCatching {
                MmkvManager.encodeSettings("silco_widget_ping", 0L)
                MmkvManager.removeSettings("silco_widget_country")
                MmkvManager.removeSettings("silco_widget_live_session")
            }
        }

        /** Re-render every widget from persisted/current state. */
        fun refreshAll(
            context: Context, state: SilcoWidgetState? = null
        ) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val provider = WidgetProvider()
            manager.getAppWidgetIds(
                ComponentName(context, WidgetProvider::class.java)
            ).forEach {
                provider.update(
                    context, manager, it, state ?: provider.currentState()
                )
            }
        }

        private fun countryCode(name: String): String? =
            name.trim().takeIf { it.length == 2 }?.lowercase() ?:
            java.util.Locale.getISOCountries().firstOrNull {
                java.util.Locale("", it).getDisplayCountry(java.util.Locale.ENGLISH)
                    .equals(name, ignoreCase = true)
            }?.lowercase()
    }
}

/**
 * Non-exported receiver for widget button and notification
 * stop/restart actions. Explicit-component PendingIntents only;
 * other apps cannot spoof a toggle/stop by broadcasting the
 * widget click action at the exported AppWidgetProvider.
 */
class WidgetClickReceiver : android.content.BroadcastReceiver() {
    companion object {
        const val EXTRA_ACTION = "silco_widget_action"
        const val ACTION_TOGGLE = "toggle"
        const val ACTION_STOP = "stop"
        const val ACTION_RESTART = "restart"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getStringExtra(EXTRA_ACTION)) {
            ACTION_STOP -> {
                com.v2ray.ang.core.SilcoConnect.disconnectCurrent(context)
                WidgetProvider.refreshAll(context, SilcoWidgetState.OFF)
            }
            ACTION_RESTART ->
                LauncherManager.restartServiceOrStartFromToggle(context)
            else -> {
                // Toggle: Connecting cancels instead of double-start;
                // running disconnects through the one manual path;
                // off dispatches by the selected mode.
                val stopping =
                    com.v2ray.ang.core.SilcoConnect.isPersistedConnecting() ||
                        com.v2ray.ang.core.SilcoConnect.status.value.connecting ||
                        com.v2ray.ang.core.SilcoConnect.isPersistedConnected() ||
                        CoreServiceManager.isRunning()
                if (stopping) {
                    com.v2ray.ang.core.SilcoConnect.disconnectCurrent(context)
                    WidgetProvider.refreshAll(context, SilcoWidgetState.OFF)
                } else {
                    LauncherManager.startServiceFromToggle(context)
                    WidgetProvider.refreshAll(
                        context, SilcoWidgetState.CONNECTING
                    )
                }
            }
        }
    }
}
