package com.v2ray.ang.receiver

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
        running -> SilcoWidgetState.ON
        connecting -> SilcoWidgetState.CONNECTING
        else -> SilcoWidgetState.OFF
    }
}

class WidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        val state = SilcoWidgetLogic.state(CoreServiceManager.isRunning(), connecting || com.v2ray.ang.core.SilcoConnect.status.value.connecting)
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
        val toggle = Intent(context, WidgetProvider::class.java).apply {
            action = AppConfig.BROADCAST_ACTION_WIDGET_CLICK
        }
        rv.setOnClickPendingIntent(
            R.id.widget_button,
            PendingIntent.getBroadcast(context, 2, toggle, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        )
        val guid = MmkvManager.getSelectServer()
        val profile = guid?.let { MmkvManager.decodeServerConfig(it) }
        val (profileCode, profileLocation) = SilcoWidgetLogic.location(profile?.remarks)
        // Live only: real exit country + real measured delay of the
        // running tunnel. No stored/default values on the widget.
        val live = state == SilcoWidgetState.ON
        val lane = com.v2ray.ang.core.SilcoConnect.status.value
        val laneLive = live && lane.connected &&
            lane.lane != com.v2ray.ang.core.SilcoConnect.Lane.NONE
        // Persisted live values survive process splits (widget in
        // :daemon, lanes in UI): the live monitor writes them to
        // MMKV every probe; cleared on disconnect.
        val storedPing = if (live) {
            runCatching { MmkvManager.decodeSettingsLong("silco_widget_ping", 0L) }
                .getOrDefault(0L)
        } else 0L
        val storedCountry = if (live) {
            runCatching { MmkvManager.decodeSettingsString("silco_widget_country") }
                .getOrNull()
        } else null
        val code = when {
            laneLive && lane.countryCode.isNotEmpty() -> lane.countryCode.lowercase()
            live -> (liveCountryCode ?: storedCountry?.let { countryCode(it) }
                ?: profileCode)
            else -> null
        }
        val location = when {
            laneLive && lane.countryName.isNotEmpty() -> lane.countryName
            live -> (liveCountryName ?: storedCountry ?: profileLocation)
            else -> ""
        }
        val ping = when {
            laneLive && lane.pingMs > 0 -> lane.pingMs
            live && liveDelayMs > 0 -> liveDelayMs
            live -> storedPing
            else -> 0L
        }
        when (state) {
            SilcoWidgetState.ON -> {
                rv.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_on)
                rv.setInt(R.id.widget_dot, "setBackgroundResource", R.drawable.widget_dot_on)
                rv.setTextViewText(R.id.widget_status, context.getString(R.string.connection_connected_tv))
                rv.setTextViewText(R.id.widget_button, context.getString(R.string.silco_disconnect))
                rv.setInt(R.id.widget_button, "setBackgroundResource", R.drawable.widget_btn_on)
                rv.setTextColor(R.id.widget_button, 0xFFFFFFFF.toInt())
            }
            SilcoWidgetState.CONNECTING -> {
                rv.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_connecting)
                rv.setInt(R.id.widget_dot, "setBackgroundResource", R.drawable.widget_dot_off)
                rv.setTextViewText(R.id.widget_status, context.getString(R.string.silco_connecting))
                rv.setTextViewText(R.id.widget_button, context.getString(R.string.silco_connecting))
                rv.setTextColor(R.id.widget_button, 0xFFFFFFFF.toInt())
                rv.setInt(R.id.widget_button, "setBackgroundResource", R.drawable.widget_btn_on)
            }
            SilcoWidgetState.OFF -> {
                rv.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_off)
                rv.setInt(R.id.widget_dot, "setBackgroundResource", R.drawable.widget_dot_off)
                rv.setTextViewText(R.id.widget_status, context.getString(R.string.connection_not_connected))
                rv.setTextViewText(R.id.widget_button, context.getString(R.string.silco_auto_connect))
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
                if (ping > 0) context.getString(R.string.silco_tool_ms, ping.toInt()) else ""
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

    private fun flagBitmap(context: Context, code: String): Bitmap? = runCatching {
        val entry = flagSpriteIndex[code.lowercase()] ?: return null
        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
        val sprite = context.assets.open("flags_sprite.png").use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        val cell = sprite.width / 16
        val fh = (cell / entry.second).toInt().coerceIn(1, cell)
        Bitmap.createBitmap(
            sprite, (entry.first % 16) * cell,
            (entry.first / 16) * cell + (cell - fh) / 2, cell, fh
        )
    }.getOrNull()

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
        val state = SilcoWidgetLogic.state(CoreServiceManager.isRunning(), connecting || com.v2ray.ang.core.SilcoConnect.status.value.connecting)
        update(context, appWidgetManager, appWidgetId, state)
    }

    private fun refresh(context: Context, state: SilcoWidgetState) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        manager.getAppWidgetIds(ComponentName(context, WidgetProvider::class.java))
            .forEach { update(context, manager, it, state) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            AppConfig.BROADCAST_ACTION_WIDGET_CLICK -> {
                if (CoreServiceManager.isRunning()) {
                    connecting = false
                    LauncherManager.stopService(context, manual = true)
                    refresh(context, SilcoWidgetState.OFF)
                } else {
                    connecting = true
                    refresh(context, SilcoWidgetState.CONNECTING)
                    LauncherManager.startServiceFromToggle(context)
                }
            }
            AppConfig.BROADCAST_ACTION_ACTIVITY -> {
                when (intent.getIntExtra("key", 0)) {
                    AppConfig.MSG_STATE_START -> {
                        connecting = true
                        refresh(context, SilcoWidgetState.CONNECTING)
                    }
                    AppConfig.MSG_STATE_RUNNING, AppConfig.MSG_STATE_START_SUCCESS -> {
                        connecting = false
                        refresh(context, SilcoWidgetState.ON)
                    }
                    AppConfig.MSG_STATE_NOT_RUNNING, AppConfig.MSG_STATE_START_FAILURE,
                    AppConfig.MSG_STATE_STOP_SUCCESS -> {
                        connecting = false
                        clearLive()
                        refresh(context, SilcoWidgetState.OFF)
                    }
                }
            }
        }
    }

    companion object {
        @Volatile
        private var connecting = false
        @Volatile
        var liveDelayMs: Long = 0L
        @Volatile
        var liveCountryCode: String? = null
        @Volatile
        var liveCountryName: String? = null

        fun publishLive(context: Context, delayMs: Long, country: String?) {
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
            liveDelayMs = 0L
            liveCountryCode = null
            liveCountryName = null
            runCatching {
                MmkvManager.encodeSettings("silco_widget_ping", 0L)
                MmkvManager.removeSettings("silco_widget_country")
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
