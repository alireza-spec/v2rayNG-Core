package com.v2ray.ang.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Base64
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.DataChangeBus
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.ConfigHealthManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.handler.VeloceLogic
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.net.Proxy
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SilcoNG connection lanes that live beside the normal v2rayNG flow:
 * Psiphon, WARP (real registration, ported from V2rayAG) and the
 * Silco Emergency subscription. State is shown on the main bottom bar.
 */
object SilcoConnect {

    enum class Lane { NONE, PSIPHON, WARP, SMART }

    data class Status(
        val lane: Lane = Lane.NONE,
        val connecting: Boolean = false,
        val connected: Boolean = false,
        val message: String = "",
        /** Real exit country code from the traffic proof, for the
         *  FlagImage beside the connected message. Empty = unknown,
         *  never guessed. */
        val countryCode: String = "",
        /** Real measured delay of the live tunnel; 0 = unknown. */
        val pingMs: Long = 0L,
        /** Real exit country name from the traffic proof. */
        val countryName: String = ""
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    /** Default connection model chosen in the modes dialog; exactly one. */
    enum class Mode { DEFAULT, PSIPHON, WARP, SMART }

    private const val KEY_MODE = "silco_connect_mode"
    private val _mode = MutableStateFlow(
        runCatching { Mode.valueOf(MmkvManager.decodeSettingsString(KEY_MODE, Mode.DEFAULT.name) ?: Mode.DEFAULT.name) }
            .getOrDefault(Mode.DEFAULT)
    )
    val mode: StateFlow<Mode> = _mode

    /** Mode as persisted: the in-memory flow is stale in other
     *  processes (:daemon widget/QS) after a UI mode change. */
    fun currentMode(): Mode = runCatching {
        Mode.valueOf(
            MmkvManager.decodeSettingsString(KEY_MODE, Mode.DEFAULT.name)
                ?: Mode.DEFAULT.name
        )
    }.getOrDefault(_mode.value)

    fun setMode(mode: Mode) {
        // A mode change is a manual exit from the selected-config
        // cycle; the newly chosen mode itself is kept (resetting
        // it to Default here would undo the user's pick).
        exitSelectedCycle(resetMode = false)
        _mode.value = mode
        MmkvManager.encodeSettings(KEY_MODE, mode.name)
        LogUtil.i(AppConfig.TAG, "SilcoConnect: connection mode set to $mode")
    }

    /** Back to Default; the stored choice is cleared. */
    fun resetMode() {
        exitSelectedCycle(resetMode = false)
        applyModeDefault()
    }

    private fun applyModeDefault() {
        _mode.value = Mode.DEFAULT
        MmkvManager.removeSettings(KEY_MODE)
    }

    // ── Selected-config cycle ────────────────────────────────────
    // User-selected configs only, tried in selection order, each
    // gated by the same real-traffic proof as auto-switch. A
    // failed attempt or a proven config that later drops waits
    // 10s, then the next selected config is tried, looping among
    // the selection forever until a manual exit (disconnect, mode
    // change, normal/lane connect). Internal cycle switching uses
    // only non-manual stops/starts, so it never triggers that
    // exit. Engine: [connectSelectedCycle] / [runSelectedCycle].
    private val _selectedCycleGuids =
        MutableStateFlow<Set<String>>(emptySet())

    /** GUIDs in the active cycle, for the UI cycle icon.
     *  Empty when no cycle is running. */
    val selectedCycleGuids: StateFlow<Set<String>> = _selectedCycleGuids

    @Volatile private var cycleJob: Job? = null
    @Volatile private var cycleGeneration = 0
    private val cycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun cycleActive(): Boolean =
        _selectedCycleGuids.value.isNotEmpty() || cycleJob?.isActive == true

    /**
     * Manual exit from the cycle: cancels the loop and clears the
     * icon state. Status/core teardown stays with the caller
     * (disconnect/mode change/new connect each own theirs), so
     * this never stops a core the next owner is about to use.
     * [resetMode] returns the mode to Default, except when a
     * newer mode was just chosen (mode change keeps its pick).
     * No-op when no cycle is running, so internal lane/Smart
     * calls through the same hooks are unaffected.
     */
    private fun exitSelectedCycle(resetMode: Boolean) {
        if (!cycleActive()) return
        cycleGeneration++
        cycleJob?.cancel()
        cycleJob = null
        _selectedCycleGuids.value = emptySet()
        if (resetMode) applyModeDefault()
        LogUtil.i(AppConfig.TAG, "SilcoConnect: selected cycle exited")
    }

    /** Status text follows the app language (Auto = system), never hardcoded. */
    private fun str(context: Context, resId: Int, vararg args: Any): String =
        AppLocaleManager.localizedContext(context).getString(resId, *args)

    fun setStatus(status: Status) {
        _status.value = status
        persistWidgetState(status)
    }

    /** What a lane's settings top card shows. Only the proof-gated
     *  claim counts as CONNECTED; another lane's state never leaks
     *  into this lane's card. */
    enum class LaneUiState { DISCONNECTED, CONNECTING, CONNECTED }

    fun laneUiState(status: Status, lane: Lane): LaneUiState = when {
        status.lane == lane && status.connected -> LaneUiState.CONNECTED
        status.lane == lane && status.connecting -> LaneUiState.CONNECTING
        else -> LaneUiState.DISCONNECTED
    }

    // The single connection job MainActivity launched for the active
    // lane/tool. Settings Disconnect during Connecting must cancel
    // the attempt itself, not just its claim, or the job would later
    // re-claim connected. Registered by each connect entry point.
    @Volatile private var connectJob: Job? = null

    fun registerConnectJob(job: Job?) {
        if (job != null) connectJob = job
    }

    /** Cancels the running connect attempt, if any. True when one was active. */
    fun cancelConnectJob(): Boolean {
        val job = connectJob?.takeIf { it.isActive } ?: run {
            connectJob = null
            return false
        }
        connectJob = null
        job.cancel()
        return true
    }
    fun clear() {
        stopAutoSwitchMonitor(); stopLiveMonitor(); cancelWarpReconnect()
        _status.value = Status()
        persistDisconnected()
        runCatching { com.v2ray.ang.receiver.WidgetProvider.clearLive() }
    }

    // ── Cross-process state (widget/QS/shortcut/notification live
    // in :daemon, lanes/monitors in the UI process) ──────────────
    // Connecting + lane + session are persisted in MMKV so every
    // process renders the same state; a manual stop anywhere
    // broadcasts back so the UI process cancels its job/monitors
    // instead of reviving the connection.
    const val KEY_WIDGET_CONNECTING = "silco_widget_connecting"
    const val KEY_WIDGET_CONNECTED = "silco_widget_connected"
    const val KEY_WIDGET_LANE = "silco_widget_lane"
    const val KEY_WIDGET_SESSION = "silco_widget_session"
    private const val KEY_WIDGET_CONNECTING_AT = "silco_widget_connecting_at"
    private const val KEY_MANUAL_STOP_AT = "silco_manual_stop_at"
    private const val CONNECTING_STALE_MS = 30 * 60_000L

    fun widgetSession(): Long =
        runCatching { MmkvManager.decodeSettingsLong(KEY_WIDGET_SESSION, 0L) }
            .getOrDefault(0L)

    private fun newWidgetSession(): Long {
        val session = System.currentTimeMillis()
        runCatching { MmkvManager.encodeSettings(KEY_WIDGET_SESSION, session) }
        return session
    }

    fun persistConnecting(lane: Lane) {
        // Inner Psiphon/WARP stages of Smart must not overwrite
        // the owning SMART lane in persisted state.
        val effective = if (persistedLane() == Lane.SMART &&
            lane != Lane.SMART
        ) Lane.SMART else lane
        runCatching {
            MmkvManager.encodeSettings(KEY_WIDGET_CONNECTING, true)
            MmkvManager.encodeSettings(KEY_WIDGET_CONNECTED, false)
            MmkvManager.encodeSettings(KEY_WIDGET_LANE, effective.name)
            MmkvManager.encodeSettings(
                KEY_WIDGET_CONNECTING_AT, System.currentTimeMillis()
            )
        }
    }

    fun persistConnected(lane: Lane) {
        val effective = if (persistedLane() == Lane.SMART &&
            lane != Lane.SMART
        ) Lane.SMART else lane
        runCatching {
            MmkvManager.encodeSettings(KEY_WIDGET_CONNECTING, false)
            MmkvManager.encodeSettings(KEY_WIDGET_CONNECTED, true)
            MmkvManager.encodeSettings(KEY_WIDGET_LANE, effective.name)
        }
    }

    fun persistDisconnected() {
        runCatching {
            MmkvManager.encodeSettings(KEY_WIDGET_CONNECTING, false)
            MmkvManager.encodeSettings(KEY_WIDGET_CONNECTED, false)
            MmkvManager.removeSettings(KEY_WIDGET_LANE)
        }
    }

    /** Persisted proof-gated connected claim. Cross-process
     *  surfaces (widget/QS in :daemon) cannot see the UI status;
     *  without this, Psiphon proxy mode (no core running) read
     *  as OFF and a widget tap started a second connect instead
     *  of disconnecting. Core-backed lanes still require the
     *  core itself running before showing ON. */
    fun isPersistedConnected(): Boolean = runCatching {
        MmkvManager.decodeSettingsBool(KEY_WIDGET_CONNECTED, false)
    }.getOrDefault(false)

    /** Terminal lane failure: clear the persisted Connecting
     *  claim (widget/QS stuck on Connecting for 30 min), unless
     *  Smart owns the run and moves to its next stage. */
    private fun persistTerminalFailure() {
        if (smartActive) persistConnecting(Lane.SMART)
        else persistDisconnected()
    }

    private fun persistWidgetState(status: Status) {
        when {
            status.connecting -> persistConnecting(status.lane)
            status.connected -> persistConnected(status.lane)
            else -> persistDisconnected()
        }
    }

    /** Persisted Connecting, with a stale guard: a flag left by a
     *  killed process/reboot must not pin the widget forever. */
    fun isPersistedConnecting(): Boolean {
        val on = runCatching {
            MmkvManager.decodeSettingsBool(KEY_WIDGET_CONNECTING, false)
        }.getOrDefault(false)
        if (!on) return false
        val at = runCatching {
            MmkvManager.decodeSettingsLong(KEY_WIDGET_CONNECTING_AT, 0L)
        }.getOrDefault(0L)
        if (at > 0 && System.currentTimeMillis() - at > CONNECTING_STALE_MS) {
            persistDisconnected()
            return false
        }
        return true
    }

    fun persistedLane(): Lane = runCatching {
        Lane.valueOf(
            MmkvManager.decodeSettingsString(KEY_WIDGET_LANE) ?: Lane.NONE.name
        )
    }.getOrDefault(Lane.NONE)

    /**
     * The one manual disconnect every surface routes through
     * (FAB, notification, QS tile, widget, shortcut, Tasker):
     * cancels the connect job, tears the lane down, clears
     * monitors/status/widget live values, and stops the core as
     * manual (kill switch releases). Safe from any process: the
     * manual stop broadcast makes the UI process cancel its own
     * job/monitors via [ensureStateWatcher].
     */
    fun disconnectCurrent(context: Context) =
        disconnectCurrent(context, sendStop = true)

    internal fun disconnectCurrent(context: Context, sendStop: Boolean) {
        // Manual disconnect (every surface routes here, incl. the
        // cross-process manual-stop broadcast) exits the cycle.
        // Mode returns to Default only while Default is still the
        // mode: a mode change already exited the cycle in setMode
        // and its new pick must survive this teardown.
        exitSelectedCycle(resetMode = _mode.value == Mode.DEFAULT)
        runCatching {
            MmkvManager.encodeSettings(
                KEY_MANUAL_STOP_AT, System.currentTimeMillis()
            )
        }
        cancelConnectJob()
        when (_status.value.lane) {
            Lane.PSIPHON -> disconnectPsiphon(context, sendStop = false)
            Lane.WARP -> disconnectWarp(context, sendStop = false)
            Lane.SMART -> disconnectSmart(context, sendStop = false)
            Lane.NONE -> {
                // Lane claim may live only in persisted state
                // (this process never saw the connect): stop the
                // engines anyway so nothing is left running.
                when (persistedLane()) {
                    Lane.PSIPHON, Lane.SMART -> {
                        psiGeneration++
                        runCatching { PsiphonManager.stop() }
                    }
                    else -> Unit
                }
                if (persistedLane() == Lane.WARP ||
                    persistedLane() == Lane.SMART
                ) {
                    warpGeneration++
                    AetherCore.onTunnelDied = null
                    runCatching { AetherCore.cancel() }
                    runCatching { AetherCore.stop() }
                }
                clear()
            }
        }
        persistDisconnected()
        runCatching { com.v2ray.ang.receiver.WidgetProvider.clearLive() }
        if (sendStop) {
            com.v2ray.ang.helper.MessageHelper.sendMsg2Service(
                context, AppConfig.MSG_STATE_STOP, "manual"
            )
        }
    }

    @Volatile private var stateWatcherRegistered = false
    private val restoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var restoreJob: Job? = null

    /**
     * UI-process watcher for daemon state broadcasts. Manual stop
     * from any surface cancels the local job/monitors/status;
     * StateRunning with no lane claim (UI process was killed
     * while the tunnel stayed up) re-proves traffic and restores
     * the claim + monitors instead of showing disconnected.
     */
    fun ensureStateWatcher(context: Context) {
        if (stateWatcherRegistered) return
        stateWatcherRegistered = true
        val appContext = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.getIntExtra("key", 0)) {
                    AppConfig.MSG_STATE_STOP_SUCCESS -> {
                        if (intent.getStringExtra("content") == "manual") {
                            disconnectCurrent(appContext, sendStop = false)
                        } else if (connectJob?.isActive != true &&
                            warpReconnectJob?.isActive != true &&
                            !psiReconnecting && !smartActive &&
                            !_status.value.connecting
                        ) {
                            // Core stopped under a claim with no
                            // attempt owning it: monitors/status
                            // must not keep claiming connected.
                            clear()
                        }
                    }
                    AppConfig.MSG_STATE_RUNNING,
                    AppConfig.MSG_STATE_START_SUCCESS ->
                        restoreClaimIfNeeded(appContext)
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext, receiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                Utils.receiverFlags()
            )
        }.onFailure { stateWatcherRegistered = false }
    }

    /** Re-prove + restore after UI-process death (see watcher). */
    fun restoreClaimIfNeeded(context: Context) {
        val st = _status.value
        if (st.connected || st.connecting || connectJob?.isActive == true) return
        if (restoreJob?.isActive == true) return
        val appContext = context.applicationContext
        restoreJob = restoreScope.launch {
            val ping = probeThroughCoreSocks() ?: return@launch
            val cur = _status.value
            if (cur.connected || cur.connecting ||
                connectJob?.isActive == true
            ) return@launch
            val selected = MmkvManager.getSelectServer()
                ?.let { MmkvManager.decodeServerConfig(it) }
            val lane = persistedLane().takeIf { it != Lane.NONE }
                ?: laneForRemarks(selected?.remarks)
            if (lane == Lane.NONE) {
                markNormalConnected(appContext, ping)
                return@launch
            }
            val probe = probeExitThroughCore(appContext)
            val message = when (lane) {
                Lane.PSIPHON -> probe?.let {
                    psiphonConnectedMessage(appContext, ping, it)
                } ?: str(appContext, R.string.silco_psiphon_title)
                Lane.WARP -> if (probe != null && probe.countryCode.isNotEmpty()) {
                    str(
                        appContext, R.string.silco_warp_connected_msg,
                        ping, probe.country, probe.countryCode
                    )
                } else {
                    str(appContext, R.string.silco_warp_connected_msg_nocode, ping)
                }
                Lane.SMART -> str(
                    appContext, R.string.silco_smart_connected,
                    when (laneForRemarks(selected?.remarks)) {
                        Lane.PSIPHON -> "Psiphon"
                        Lane.WARP -> "WARP"
                        else -> "Emergency"
                    },
                    "${selected?.remarks.orEmpty()} - ${ping}ms"
                )
                Lane.NONE -> ""
            }
            if (lane == Lane.SMART) {
                smartStage = when (laneForRemarks(selected?.remarks)) {
                    Lane.PSIPHON -> SmartScoring.Stage.PSIPHON
                    Lane.WARP -> SmartScoring.Stage.WARP
                    else -> SmartScoring.Stage.EMERGENCY
                }
            }
            _status.value = Status(
                lane, connected = true, message = message,
                countryCode = probe?.countryCode.orEmpty(),
                pingMs = ping, countryName = probe?.country.orEmpty()
            )
            persistConnected(lane)
            LogUtil.i(
                AppConfig.TAG,
                "SilcoConnect: restored $lane claim after process death, ping ${ping}ms"
            )
            startLiveMonitor(appContext)
            startAutoSwitchMonitor(appContext)
        }
    }

    /**
     * Synchronously claim [lane] as the selected mode and as connecting,
     * before any IO work starts. Called on the Connect tap itself (in
     * settings, before returning to main, and again in MainActivity before
     * launching the attempt) so the main screen's first frame already
     * shows Connecting with the right mode instead of a disconnected flash.
     * Idempotent: re-claiming the same lane just rewrites the same state.
     */
    fun beginConnecting(context: Context, lane: Lane) {
        val (mode, message) = when (lane) {
            Lane.PSIPHON -> Mode.PSIPHON to psiConnectingMessage(context)
            Lane.WARP -> Mode.WARP to str(context, R.string.silco_warp_connecting)
            Lane.SMART -> Mode.SMART to str(context, R.string.silco_smart_connecting)
            Lane.NONE -> return
        }
        setMode(mode)
        ensureStateWatcher(context)
        newWidgetSession()
        persistConnecting(lane)
        runCatching { com.v2ray.ang.receiver.WidgetProvider.clearLive() }
        _status.value = Status(lane, connecting = true, message = message)
        startLiveMonitor(context)
        // Widget must show Connecting the moment a connect starts,
        // whichever lane/screen started it.
        runCatching {
            val mgr = android.appwidget.AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(
                android.content.ComponentName(context, com.v2ray.ang.receiver.WidgetProvider::class.java)
            )
            if (ids.isNotEmpty()) {
                context.sendBroadcast(
                    Intent(context, com.v2ray.ang.receiver.WidgetProvider::class.java)
                        .setAction(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                        .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                )
            }
        }
    }

    /** Exact bottom-bar format the user ordered, live per attempt:
     *  "Psiphon Connecting - Wild Mode - attempt X/11 - <strategy> - <region>"
     *  or the non-Wild equivalent with mode/protocol/region. */
    fun psiConnectingMessage(
        context: Context,
        attemptNo: Int = 0,
        attemptTotal: Int = 0,
        strategy: SilcoLaneSettings.PsiWildStrategy? = null,
        region: String = SilcoLaneSettings.psiRegion()
    ): String {
        val regionText = region.ifEmpty {
            str(context, R.string.silco_psi_wild_all_regions)
        }
        return if (attemptTotal > 0) {
            str(
                context, R.string.silco_psi_wild_connecting,
                attemptNo, attemptTotal,
                strategy?.let { str(context, psiWildStrategyRes(it)) }
                    ?: str(context, R.string.silco_psi_wild_strategy_user),
                regionText
            )
        } else {
            str(
                context, R.string.silco_psiphon_connecting_detail,
                str(context, when (SilcoLaneSettings.psiMode()) {
                    SilcoLaneSettings.PsiMode.VPN -> R.string.silco_psi_mode_vpn
                    SilcoLaneSettings.PsiMode.PROXY -> R.string.silco_psi_mode_proxy
                    SilcoLaneSettings.PsiMode.CHAIN -> R.string.silco_psi_mode_chain
                }),
                str(context, when (SilcoLaneSettings.psiProtocolMode()) {
                    SilcoLaneSettings.PsiProtocolMode.AUTO -> R.string.silco_psi_mode_auto
                    SilcoLaneSettings.PsiProtocolMode.NORMAL -> R.string.silco_psi_mode_normal
                    SilcoLaneSettings.PsiProtocolMode.CONDUIT -> R.string.silco_psi_mode_conduit
                    SilcoLaneSettings.PsiProtocolMode.CDN_FRONTING -> R.string.silco_psi_mode_cdn_fronting
                }),
                regionText
            )
        }
    }

    // ── Psiphon ──────────────────────────────────────────────────────────

    @Volatile private var psiGeneration = 0
    @Volatile private var psiStartVpn: (() -> Unit)? = null
    @Volatile private var psiLastAttempt: SilcoLaneSettings.PsiWildAttempt? = null
    @Volatile private var psiLastRegion: String = ""
    @Volatile private var psiReconnecting = false
    @Volatile private var psiReconnectCount = 0
    // When the current tunnel last proved traffic. The reconnect
    // budget resets only after 2 min stable (like WARP): resetting
    // on any brief proof let a flapping tunnel reconnect forever.
    @Volatile private var psiStableSinceMs = 0L
    private val psiWatchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun psiWildStrategyRes(strategy: SilcoLaneSettings.PsiWildStrategy): Int =
        when (strategy) {
            SilcoLaneSettings.PsiWildStrategy.USER_SETTINGS ->
                R.string.silco_psi_wild_strategy_user
            SilcoLaneSettings.PsiWildStrategy.ALL_INPROXY_FRAGMENT ->
                R.string.silco_psi_wild_strategy_all_inproxy
            SilcoLaneSettings.PsiWildStrategy.DIRECT_FRAGMENT ->
                R.string.silco_psi_wild_strategy_direct_fragment
            SilcoLaneSettings.PsiWildStrategy.QUIC ->
                R.string.silco_psi_wild_strategy_quic
            SilcoLaneSettings.PsiWildStrategy.SHADOWSOCKS_CONJURE ->
                R.string.silco_psi_wild_strategy_ss_conjure
            SilcoLaneSettings.PsiWildStrategy.MEEK_ALL ->
                R.string.silco_psi_wild_strategy_meek_all
            SilcoLaneSettings.PsiWildStrategy.ALL_MAX ->
                R.string.silco_psi_wild_strategy_all_max
            SilcoLaneSettings.PsiWildStrategy.NORMAL_FAMILY ->
                R.string.silco_psi_wild_strategy_normal
            SilcoLaneSettings.PsiWildStrategy.CONDUIT_FAMILY ->
                R.string.silco_psi_wild_strategy_conduit
            SilcoLaneSettings.PsiWildStrategy.CDN_FRONTING_FAMILY ->
                R.string.silco_psi_wild_strategy_cdn_fronting
        }

    /**
     * Starts Psiphon, waits for the tunnel, proves real traffic through its
     * local proxy, then points the app's own VPN layer at it via a SOCKS
     * profile. [startVpn] must request VPN permission and start the service.
     *
     * Wild Mode (default on) cycles every attempt in
     * [SilcoLaneSettings.psiWildAttempts] -- user settings, then all
     * transports/tactics with inproxy and fragment variants -- and an
     * attempt only wins when BOTH proofs pass: traffic through Psiphon's
     * proxy and traffic through the VPN core. A tunnel that comes up but
     * carries nothing, or dies under the TUN (meek), moves to the next
     * attempt instead of claiming connected. Wild off = the old single
     * attempt with the user's settings and timeout.
     */
    suspend fun connectPsiphon(context: Context, startVpn: () -> Unit): String {
        registerConnectJob(currentCoroutineContext()[Job])
        // Symmetric lane hygiene: no Aether process or WARP
        // auto-reconnect left running under Psiphon.
        warpGeneration++
        cancelWarpReconnect()
        AetherCore.onTunnelDied = null
        runCatching { AetherCore.stop() }
        val generation = ++psiGeneration
        psiStartVpn = startVpn
        psiReconnecting = false
        psiReconnectCount = 0
        val wild = SilcoLaneSettings.psiWild()
        LogUtil.i(AppConfig.TAG, "SilcoConnect: Psiphon connect started (wild=$wild)")
        beginConnecting(context, Lane.PSIPHON)
        return try {
            // Phone evidence 2026-12-26: a full Wild sweep failed,
            // then a manual disconnect/reconnect connected at once
            // (datastore/replay warm, stale state cleared). So the
            // sweep runs twice automatically before giving up --
            // the user must never have to do that second round by
            // hand. Each attempt still stops and waits for Idle
            // before the next, exactly like the manual restart.
            val attempts: List<SilcoLaneSettings.PsiWildAttempt?> =
                if (wild) {
                    val sweep = SilcoLaneSettings.psiWildAttempts()
                    sweep + sweep
                } else listOf(null)
            var lastFailure: String? = null
            for ((index, attempt) in attempts.withIndex()) {
                if (generation != psiGeneration) {
                    // User disconnected mid-cycle; disconnect owns status.
                    return str(context, R.string.silco_psiphon_failed)
                }
                val attemptNo = index + 1
                if (wild && attempt != null) {
                    val msg = psiConnectingMessage(
                        context, attemptNo, attempts.size,
                        attempt.strategy, attempt.region
                    )
                    _status.value = Status(Lane.PSIPHON, connecting = true, message = msg)
                    LogUtil.i(
                        AppConfig.TAG,
                        "SilcoConnect: Psiphon wild attempt $attemptNo/${attempts.size} " +
                            "${attempt.strategy} region=${attempt.region.ifEmpty { "ALL" }} " +
                            "timeout=${attempt.timeoutSec}s"
                    )
                }
                if (!wild) {
                    _status.value = Status(
                        Lane.PSIPHON, connecting = true,
                        message = psiConnectingMessage(context)
                    )
                }
                PsiphonManager.start(
                    context,
                    region = attempt?.region ?: SilcoLaneSettings.psiRegion(),
                    attempt = attempt,
                    attemptIndex = if (wild) attemptNo else 0,
                    attemptTotal = if (wild) attempts.size else 0
                )
                val timeoutSec = attempt?.timeoutSec ?: SilcoLaneSettings.psiTimeoutSec()
                // Tunnel establish budget + slack for the two traffic proofs.
                // Hard cap: a flapping tunnel (Connected sightings
                // pushing the deadline out, drops resetting the
                // no-traffic clock) must still end this attempt.
                val hardDeadline = System.currentTimeMillis() +
                    (timeoutSec + 45 + 150) * 1000L
                var deadline = System.currentTimeMillis() + (timeoutSec + 45) * 1000L
                var sawTunnel = false
                var attemptDone = false
                var tunnelUpSince = 0L
                while (!attemptDone && System.currentTimeMillis() < deadline) {
                    if (generation != psiGeneration) {
                        return str(context, R.string.silco_psiphon_failed)
                    }
                    when (val s = PsiphonManager.state.value) {
                        is PsiphonManager.State.Connected -> {
                            sawTunnel = true
                            // Proof window runs from tunnel-up, not
                            // attempt start: a late tunnel on weak
                            // internet still gets its full chance.
                            deadline = minOf(
                                hardDeadline,
                                maxOf(deadline, System.currentTimeMillis() + 150_000)
                            )
                            // Tunnel up is NOT device-connected: first prove
                            // traffic through Psiphon's own proxy, using the
                            // ports it actually bound (they differ if
                            // 10818/10819 were busy).
                            val probe = probeThroughProxy(context, s.httpPort)
                            if (probe != null) {
                                if (SilcoLaneSettings.psiMode() ==
                                    SilcoLaneSettings.PsiMode.PROXY
                                ) {
                                    // Local proxy only: no VPN layer, the
                                    // proven Psiphon proxy is the claim.
                                    psiLastAttempt = attempt
                                    psiLastRegion =
                                        attempt?.region ?: SilcoLaneSettings.psiRegion()
                                    val msg = if (probe.countryCode.isNotEmpty()) {
                                        str(
                                            context, R.string.silco_psiphon_proxy_connected_msg,
                                            probe.pingMs, probe.country, probe.countryCode,
                                            s.socksPort, s.httpPort
                                        )
                                    } else {
                                        str(
                                            context,
                                            R.string.silco_psiphon_proxy_connected_msg_nocode,
                                            probe.pingMs, probe.country,
                                            s.socksPort, s.httpPort
                                        )
                                    }
                                    psiStableSinceMs = System.currentTimeMillis()
                                    _status.value = Status(
                                        Lane.PSIPHON, connected = true, message = msg,
                                        countryCode = probe.countryCode, pingMs = probe.pingMs, countryName = probe.country
                                    )
                                    persistConnected(Lane.PSIPHON)
                                    return msg
                                }
                                // Psiphon only, or chain [Psiphon, config]
                                // when the user chose "before config".
                                val chainChosen = SilcoLaneSettings.selectPsiphonProfile(s.socksPort)
                                // Only claim connected after the VPN core is
                                // up AND real traffic passes core -> Psiphon
                                // SOCKS -> net.
                                var corePing = startCoreAndProve(context, startVpn)
                                if (corePing != null) {
                                    // Stability proof: the VPN coming up is
                                    // a network change for Psiphon and used
                                    // to kill the first tunnel seconds after
                                    // a "connected" claim. Wait, then prove
                                    // again with the tunnel still up.
                                    delay(6_000)
                                    if (generation == psiGeneration &&
                                        PsiphonManager.state.value is
                                        PsiphonManager.State.Connected
                                    ) {
                                        corePing = awaitTrafficProof(20_000)
                                    } else if (generation == psiGeneration) {
                                        corePing = null
                                    }
                                }
                                if (corePing == null && generation == psiGeneration &&
                                    PsiphonManager.state.value is PsiphonManager.State.Connected
                                ) {
                                    // Proven tunnel, core proof failed:
                                    // retry the core on the SAME tunnel,
                                    // and if a chain target was the
                                    // problem fall back to Psiphon-only
                                    // instead of killing Psiphon.
                                    if (chainChosen) {
                                        LogUtil.w(AppConfig.TAG,
                                            "SilcoConnect: Psiphon chain target failed, Psiphon-only on same tunnel")
                                        SilcoLaneSettings.selectPsiphonProfile(s.socksPort, forceAlone = true)
                                    }
                                    corePing = startCoreAndProve(context, startVpn)
                                    if (corePing != null) {
                                        delay(6_000)
                                        if (generation == psiGeneration &&
                                            PsiphonManager.state.value is PsiphonManager.State.Connected
                                        ) corePing = awaitTrafficProof(20_000)
                                    }
                                }
                                if (generation != psiGeneration) {
                                    // Disconnect / newer lane owns
                                    // teardown now; stopping the
                                    // core or Psiphon here killed
                                    // the connection that replaced
                                    // this attempt.
                                    return str(context, R.string.silco_psiphon_failed)
                                }
                                if (corePing != null) {
                                    // Proven winner goes first next Wild run.
                                    if (wild && attempt != null) {
                                        SilcoLaneSettings.setPsiWildLastWin(
                                            attempt.strategy, attempt.region
                                        )
                                    }
                                    psiLastAttempt = attempt
                                    psiLastRegion =
                                        attempt?.region ?: SilcoLaneSettings.psiRegion()
                                    val msg = psiphonConnectedMessage(
                                        context, corePing, probe
                                    )
                                    LogUtil.i(
                                        AppConfig.TAG,
                                        "SilcoConnect: Psiphon connected, exit ${probe.country}, " +
                                            "ping ${corePing}ms" +
                                            if (wild) " (wild attempt $attemptNo/${attempts.size})" else ""
                                    )
                                    psiStableSinceMs = System.currentTimeMillis()
                                    _status.value = Status(
                                        Lane.PSIPHON, connected = true, message = msg,
                                        countryCode = probe.countryCode, pingMs = corePing ?: 0L, countryName = probe.country
                                    )
                                    persistConnected(Lane.PSIPHON)
                                    return msg
                                }
                                // Tunnel proved, device traffic did not (e.g.
                                // meek dying under the TUN): next Wild
                                // attempt, never a connected claim.
                                LogUtil.w(
                                    AppConfig.TAG,
                                    "SilcoConnect: Psiphon tunnel ok but VPN core proof failed" +
                                        if (wild) " (wild attempt $attemptNo/${attempts.size})" else ""
                                )
                                lastFailure = null
                                attemptDone = true
                            } else {
                                // Tunnel up but carrying nothing: give the
                                // proxy proof 90s (weak links prove slowly), then next Wild attempt
                                // instead of burning the whole deadline.
                                if (tunnelUpSince == 0L) {
                                    tunnelUpSince = System.currentTimeMillis()
                                } else if (System.currentTimeMillis() - tunnelUpSince > 90_000) {
                                    LogUtil.w(
                                        AppConfig.TAG,
                                        "SilcoConnect: Psiphon tunnel up, no traffic" +
                                            if (wild) " (wild $attemptNo/${attempts.size})" else ""
                                    )
                                    attemptDone = true
                                }
                                if (!attemptDone) delay(3_000)
                            }
                        }
                        is PsiphonManager.State.Failed -> {
                            if (!sawTunnel) {
                                // Stale failure from the previous attempt,
                                // not yet overwritten by this start.
                                delay(500)
                                continue
                            }
                            LogUtil.w(
                                AppConfig.TAG,
                                "SilcoConnect: Psiphon attempt failed: ${s.message}" +
                                    if (wild) " (wild $attemptNo/${attempts.size})" else ""
                            )
                            lastFailure = s.message
                            attemptDone = true
                        }
                        is PsiphonManager.State.Connecting -> {
                            sawTunnel = true
                            // tunnelUpSince is cumulative across
                            // flaps: resetting it on every drop let
                            // a tunnel that never carries traffic
                            // hold the attempt indefinitely.
                            delay(1_000)
                        }
                        is PsiphonManager.State.Idle -> {
                            if (sawTunnel) {
                                // Tunnel exited under us; retry, don't wait
                                // out the whole deadline on a dead tunnel.
                                LogUtil.w(
                                    AppConfig.TAG,
                                    "SilcoConnect: Psiphon tunnel exited during connect" +
                                        if (wild) " (wild $attemptNo/${attempts.size})" else ""
                                )
                                attemptDone = true
                            } else {
                                delay(500)
                            }
                        }
                    }
                }
                if (!attemptDone) {
                    LogUtil.w(
                        AppConfig.TAG,
                        "SilcoConnect: Psiphon attempt timed out" +
                            if (wild) " (wild $attemptNo/${attempts.size})" else ""
                    )
                }
                // Stop this attempt's tunnel before the next strategy; the
                // final stop below also covers the single-attempt path.
                // Wait for Idle so the next attempt never reads this
                // attempt's stale Connecting/Failed state as its own.
                if (attemptNo < attempts.size) {
                    PsiphonManager.stop()
                    val stopDeadline = System.currentTimeMillis() + 10_000
                    while (PsiphonManager.state.value !is PsiphonManager.State.Idle &&
                        System.currentTimeMillis() < stopDeadline &&
                        generation == psiGeneration
                    ) {
                        delay(200)
                    }
                }
            }
            if (generation != psiGeneration) {
                return str(context, R.string.silco_psiphon_failed)
            }
            PsiphonManager.stop()
            persistTerminalFailure()
            if (!smartActive) runCatching {
                com.v2ray.ang.receiver.WidgetProvider.refreshAll(
                    context, com.v2ray.ang.receiver.SilcoWidgetState.OFF
                )
            }
            val msg = if (lastFailure != null && !wild) {
                str(context, R.string.silco_psiphon_failed_detail, lastFailure)
            } else if (wild) {
                str(context, R.string.silco_psi_wild_failed, attempts.size)
            } else {
                str(context, R.string.silco_psiphon_failed)
            }
            _status.value = Status(Lane.PSIPHON, message = msg)
            msg
        } catch (e: CancellationException) {
            // Caller timed out / screen gone: leave no tunnel or TUN behind
            // still claiming Connecting. Only when nobody superseded
            // us: a disconnect already tore down, and a newer lane
            // owns the core/Psiphon now (late cancellation delivery
            // after a mode switch used to kill the new lane).
            if (generation == psiGeneration) {
                psiGeneration++
                runCatching { LauncherManager.stopService(context) }
                runCatching { PsiphonManager.stop() }
                if (_status.value.lane == Lane.PSIPHON && !_status.value.connected) clear()
            }
            throw e
        } catch (e: Throwable) {
            // Never let a lane exception crash the app (MainActivity launches
            // this in lifecycleScope with no handler).
            LogUtil.e(AppConfig.TAG, "SilcoConnect: connectPsiphon failed", e)
            val msg = str(context, R.string.silco_psiphon_failed)
            if (generation == psiGeneration) {
                runCatching { LauncherManager.stopService(context) }
                runCatching { PsiphonManager.stop() }
                persistTerminalFailure()
                _status.value = Status(Lane.PSIPHON, message = msg)
            }
            msg
        }
    }

    /** Engine is re-establishing after a drop (network change). Keep the
     *  VPN up, show reconnecting honestly, re-prove when it returns. */
    fun onPsiphonReconnecting(context: Context?) {
        if ((_status.value.lane != Lane.PSIPHON && _status.value.lane != Lane.SMART) || !_status.value.connected) return
        psiReconnecting = true
        val msg = context?.let {
            str(it, R.string.silco_psiphon_reconnecting)
        } ?: "Psiphon Connecting - reconnecting"
        persistConnecting(_status.value.lane)
        _status.value = Status(_status.value.lane, connecting = true, message = msg)
    }

    /** Tunnel back after a reconnect: only re-claim after real traffic. */
    fun onPsiphonTunnelBack(context: Context?, httpPort: Int) {
        if (!psiReconnecting) return
        psiReconnecting = false
        val ctx = context ?: return
        if (_status.value.lane != Lane.PSIPHON && _status.value.lane != Lane.SMART) return
        val generation = psiGeneration
        psiWatchdogScope.launch {
            val probe = probeThroughProxy(ctx, httpPort)
            val corePing = if (probe != null &&
                SilcoLaneSettings.psiMode() != SilcoLaneSettings.PsiMode.PROXY
            ) awaitTrafficProof(30_000) else probe?.pingMs
            if (generation != psiGeneration) return@launch
            if (probe != null && corePing != null) {
                // Budget resets only once this proof has held for
                // 2 min (checked in onPsiphonTunnelLost); a tunnel
                // that drops again seconds later keeps counting.
                psiStableSinceMs = System.currentTimeMillis()
                val msg = psiphonConnectedMessage(ctx, corePing, probe)
                LogUtil.i(AppConfig.TAG, "SilcoConnect: Psiphon reconnected, ping ${corePing}ms")
                _status.value = Status(
                    _status.value.lane, connected = true, message = msg,
                    countryCode = probe.countryCode, pingMs = corePing ?: 0L, countryName = probe.country
                )
            } else {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: Psiphon tunnel back but no traffic")
                // onPsiphonTunnelLost gates on psiReconnecting,
                // cleared at entry above: without restoring it
                // the claim froze on Connecting forever.
                psiReconnecting = true
                onPsiphonTunnelLost(ctx)
            }
        }
    }

    /** Psiphon tunnel died under a live claim. First try to bring the
     *  same tunnel back (VPN stays up, status shows reconnecting);
     *  only after repeated failure drop the claim and the TUN that
     *  points at a dead SOCKS outbound. */
    fun onPsiphonTunnelLost(context: Context?) {
        if (_status.value.lane != Lane.PSIPHON && _status.value.lane != Lane.SMART) return
        if (!_status.value.connected && !psiReconnecting) return
        val ctx = context
        if (psiStableSinceMs > 0 &&
            System.currentTimeMillis() - psiStableSinceMs >= 120_000
        ) {
            psiReconnectCount = 0
        }
        psiStableSinceMs = 0L
        if (ctx != null && psiReconnectCount < 3) {
            psiReconnectCount++
            val count = psiReconnectCount
            psiReconnecting = true
            LogUtil.w(
                AppConfig.TAG,
                "SilcoConnect: Psiphon tunnel lost, reconnect $count/3"
            )
            // Preserve the owning lane: a Smart win via Psiphon
            // must not flip to a plain Psiphon claim on reconnect.
            persistConnecting(_status.value.lane)
            _status.value = Status(
                _status.value.lane, connecting = true,
                message = str(ctx, R.string.silco_psiphon_reconnecting_attempt, count)
            )
            val generation = psiGeneration
            psiWatchdogScope.launch {
                delay(2_000L * count)
                if (generation != psiGeneration) return@launch
                PsiphonManager.start(
                    ctx, region = psiLastRegion, attempt = psiLastAttempt,
                    attemptIndex = 0, attemptTotal = 0
                )
                // onPsiphonTunnelBack re-proves; a tunnel that never
                // returns exhausts here and clears the claim.
                val deadline = System.currentTimeMillis() + 90_000
                while (System.currentTimeMillis() < deadline &&
                    generation == psiGeneration && psiReconnecting
                ) {
                    delay(2_000)
                }
                if (generation == psiGeneration && psiReconnecting) {
                    psiReconnecting = false
                    onPsiphonTunnelLost(ctx)
                }
            }
            return
        }
        LogUtil.w(AppConfig.TAG, "SilcoConnect: Psiphon tunnel lost, clearing claim")
        psiReconnecting = false
        psiReconnectCount = 0
        // Final loss: stop the engine too, never leave it
        // re-establishing tunnels under the next lane/config.
        runCatching { PsiphonManager.stop() }
        val lostLane = _status.value.lane
        // clear() stops live/auto-switch monitors and the widget
        // live values; the old path left them probing a dead
        // tunnel under a retained lane claim.
        clear()
        _status.value = Status(lostLane, message = "")
        context?.let { runCatching { LauncherManager.stopService(it) } }
    }

    fun disconnectPsiphon(context: Context, sendStop: Boolean = true) {
        exitSelectedCycle(resetMode = _mode.value == Mode.DEFAULT)
        // Bump the generation first so a running Wild cycle stops at its
        // next check instead of reconnecting after the user disconnected.
        psiGeneration++
        psiReconnecting = false
        psiReconnectCount = 0
        LogUtil.i(AppConfig.TAG, "SilcoConnect: Psiphon disconnect requested")
        if (sendStop) com.v2ray.ang.helper.MessageHelper.sendMsg2Service(
            context, AppConfig.MSG_STATE_STOP, "manual"
        )
        PsiphonManager.stop()
        clear()
    }

    data class Probe(
        val pingMs: Long,
        val country: String,
        /** ISO country code of the real exit, "" when unknown. The
         *  UI draws it with FlagImage (Iran = Lion and Sun), never
         *  an emoji flag. */
        val countryCode: String,
        val exitIp: String = ""
    )

    /** "Psiphon Connected in Xms — Country (CC)" from a real proof. */
    fun psiphonConnectedMessage(context: Context, pingMs: Long, probe: Probe): String =
        if (probe.countryCode.isNotEmpty()) {
            str(
                context, R.string.silco_psiphon_connected_msg,
                pingMs, probe.country, probe.countryCode
            )
        } else {
            str(
                context, R.string.silco_psiphon_connected_msg_nocode,
                pingMs, probe.country
            )
        }

    /** Which lane a selected system profile belongs to, so the
     *  bottom-bar test result can name it even after a process
     *  restart cleared the in-memory lane status. */
    fun laneForRemarks(remarks: String?): Lane = when (remarks) {
        PSIPHON_REMARKS, SilcoLaneSettings.CHAIN_PSI_BEFORE -> Lane.PSIPHON
        WARP_REMARKS, WARP_MASQUE_REMARKS, AETHER_REMARKS,
        SilcoLaneSettings.CHAIN_WARP_BEFORE,
        SilcoLaneSettings.CHAIN_WARP_AFTER -> Lane.WARP
        else -> Lane.NONE
    }

    /** System lane profile (never a Default-mode raw connect). */
    fun isSystemLaneRemarks(remarks: String?): Boolean =
        laneForRemarks(remarks) != Lane.NONE

    /** Real traffic through the Psiphon local HTTP proxy: ping + exit country. */
    fun probeThroughProxy(context: Context, httpPort: Int = PsiphonManager.HTTP_PORT): Probe? {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", httpPort)))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        return try {
            val t0 = System.currentTimeMillis()
            // Race destinations IN PARALLEL like the core probe:
            // sequential tries burned up to 60s per proof round on
            // a weak link (3 hosts x connect+read timeouts), so a
            // healthy tunnel looked dead and the attempt was killed.
            // First 204 wins; the rest are cancelled.
            val urls = listOf(
                "http://cp.cloudflare.com/generate_204",
                "http://connectivitycheck.gstatic.com/generate_204",
                "http://www.google.com/generate_204"
            )
            val calls = urls.map {
                client.newCall(Request.Builder().url(it).build())
            }
            val proved = java.util.concurrent.atomic.AtomicBoolean(false)
            val latch = java.util.concurrent.CountDownLatch(calls.size)
            calls.forEach { call ->
                Thread {
                    try {
                        val ok = runCatching {
                            call.execute().use { it.code == 204 }
                        }.getOrDefault(false)
                        if (ok && proved.compareAndSet(false, true)) {
                            calls.forEach { other ->
                                if (other !== call) other.cancel()
                            }
                        }
                    } finally {
                        latch.countDown()
                    }
                }.apply { isDaemon = true }.start()
            }
            // Bounded wait, exits the moment one destination
            // proves: never wait out the losers' timeouts.
            val waitDeadline = System.currentTimeMillis() + 21_000
            while (!proved.get() && latch.count > 0 &&
                System.currentTimeMillis() < waitDeadline
            ) {
                latch.await(200, TimeUnit.MILLISECONDS)
            }
            if (!proved.get()) {
                calls.forEach { it.cancel() }
                return null
            }
            val ping = System.currentTimeMillis() - t0
            var country = str(context, R.string.silco_unknown)
            var code = ""
            var exitIp = ""
            // Country lookup is decoration between proof and core
            // start: short budget, never 20s of dead waiting.
            val lookupClient = client.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .build()
            runCatching {
                lookupClient.newCall(
                    Request.Builder()
                        .url("http://ip-api.com/json/?fields=country,countryCode,query")
                        .build()
                ).execute().use { res ->
                    val json = JSONObject(res.body?.string().orEmpty())
                    country = json.optString("country", country)
                    val rawCode = json.optString("countryCode").uppercase()
                    if (rawCode.length == 2) code = rawCode
                    exitIp = json.optString("query")
                }
            }
            Probe(ping, country, code, exitIp)
        } catch (e: Exception) {
            null
        }
    }

    // ── WARP ─────────────────────────────────────────────────────────────

    @Volatile private var warpGeneration = 0
    @Volatile private var warpStartVpn: (() -> Unit)? = null
    @Volatile private var warpReconnectJob: Job? = null
    @Volatile private var warpReconnectCount = 0
    private val warpWatchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Bounded auto-reconnects per incident; reset after 2 min stable. */
    const val WARP_MAX_RECONNECTS = 5

    /** Backoff before reconnect attempt [count] (1-based): 2s..40s. */
    internal fun warpReconnectBackoffMs(count: Int): Long =
        (2_000L shl (count.coerceIn(1, WARP_MAX_RECONNECTS) - 1)).coerceAtMost(40_000L)

    /** Sustained-failure bar for tearing WARP down: at the 30s probe
     *  interval this is ~2.5 minutes of dead traffic, never a blip.
     *  A user threshold above this is respected. */
    internal fun warpProbeFailThreshold(userThreshold: Int): Int =
        maxOf(userThreshold, 5)

    private fun cancelWarpReconnect() {
        warpReconnectJob?.cancel()
        warpReconnectJob = null
        warpReconnectCount = 0
    }

    /** Stops the Psiphon engine and its watchdog. WARP/Smart-WARP
     *  never dial through Psiphon (chain targets are user configs,
     *  lane profiles are excluded), so a leftover Psiphon tunnel
     *  during WARP is pure waste: phone log 2026-12-26 showed it
     *  re-establishing tunnels under a live WARP connection. */
    private fun stopPsiphonEngine() {
        psiGeneration++
        psiReconnecting = false
        psiReconnectCount = 0
        runCatching { PsiphonManager.stop() }
    }

    /** A normal config (or any non-Psiphon lane) is connecting:
     *  the Psiphon engine and its notification must be gone first,
     *  so only the current mode's notification ever shows. */
    fun onNormalConfigConnect(context: Context) {
        // A normal config connect (FAB Default, widget/QS Default,
        // one-tap/reconnect tools, Tasker explicit profile) exits
        // the cycle. Internal cycle switching never calls this.
        // Smart's Emergency stage also lands here, but by then the
        // cycle already exited in setMode(SMART), so this is a
        // no-op and Smart's mode is untouched.
        exitSelectedCycle(resetMode = true)
        stopPsiphonEngine()
        PsiphonManager.cancelNotification(context)
    }

    /**
     * WARP died (Aether process exit) or traffic stayed dead past
     * the sustained-failure bar: reconnect without user action,
     * remembered gateway first, bounded with backoff. Manual
     * disconnect bumps [warpGeneration] and cancels the job, so a
     * zombie reconnect after the user disconnects cannot happen.
     */
    private fun scheduleWarpReconnect(
        context: Context, generation: Int, preserveSmart: Boolean, reason: String,
        fromReconnect: Boolean = false
    ) {
        if (generation != warpGeneration) return
        // The reschedule at the end of the reconnect job itself
        // must not be blocked by that same job still being
        // active (that silently capped auto-reconnect at one
        // attempt instead of WARP_MAX_RECONNECTS).
        if (!fromReconnect && warpReconnectJob?.isActive == true) return
        // A manual disconnect during the caller's probe window
        // clears the claim (lane NONE): never revive WARP after
        // it. A fresh manual connect claims Connecting, which a
        // failed reconnect never does.
        val claim = _status.value
        if (claim.lane != Lane.WARP && claim.lane != Lane.SMART) return
        if (fromReconnect && (claim.connected || claim.connecting)) return
        val lane = if (preserveSmart) Lane.SMART else Lane.WARP
        if (warpReconnectCount >= WARP_MAX_RECONNECTS) {
            LogUtil.e(AppConfig.TAG,
                "SilcoConnect: WARP reconnect exhausted ($reason), giving up")
            warpReconnectCount = 0
            AetherCore.onTunnelDied = null
            runCatching { AetherCore.stop() }
            runCatching { LauncherManager.stopService(context) }
            persistDisconnected()
            _status.value = Status(
                lane, message = str(context, R.string.silco_warp_failed_network)
            )
            return
        }
        warpReconnectCount++
        val count = warpReconnectCount
        val backoff = warpReconnectBackoffMs(count)
        LogUtil.w(AppConfig.TAG,
            "SilcoConnect: WARP lost ($reason), auto-reconnect " +
                "$count/$WARP_MAX_RECONNECTS in ${backoff}ms")
        persistConnecting(lane)
        _status.value = Status(
            lane, connecting = true,
            message = str(context, R.string.silco_warp_reconnecting_attempt, count)
        )
        val appContext = context.applicationContext
        warpReconnectJob = warpWatchdogScope.launch {
            delay(backoff)
            if (generation != warpGeneration) return@launch
            val startVpn = warpStartVpn ?: run {
                // No start callback survived (disconnect raced us):
                // never leave a frozen "reconnecting" claim.
                if (generation == warpGeneration) {
                    persistDisconnected()
                    _status.value = Status(
                        lane,
                        message = str(appContext, R.string.silco_warp_failed_network)
                    )
                }
                return@launch
            }
            stopAutoSwitchMonitor()
            runCatching { LauncherManager.stopService(appContext) }
            runCatching { AetherCore.stop() }
            try {
                connectWarp(appContext, startVpn, preserveSmart, isReconnect = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Uncaught here would crash the app from the
                // watchdog scope; the retry below bounds it instead.
                LogUtil.e(AppConfig.TAG, "SilcoConnect: WARP reconnect threw", e)
            }
            // Still dead and nobody disconnected meanwhile: next
            // bounded attempt. Success resets the count after a
            // stable period (see connectWarpAether).
            if (!_status.value.connected) {
                // connectWarp bumped warpGeneration for its own
                // attempt; pass the current one. A disconnect
                // after it failed bumps again and clears the
                // claim, and the guards in scheduleWarpReconnect
                // (generation + claim) keep it final.
                scheduleWarpReconnect(
                    appContext, warpGeneration, preserveSmart,
                    "reconnect failed", fromReconnect = true
                )
            }
        }
    }

    /** Unified attempt numbering across the whole WARP path, so the
     *  status never jumps 1/20 -> 1/17 -> 4/20 between phases. */
    class WarpAttempts(var total: Int) {
        var done: Int = 0
        fun next(): Pair<Int, Int> = ++done to maxOf(total, done)
    }

    suspend fun connectWarp(
        context: Context, startVpn: () -> Unit,
        preserveSmart: Boolean = false, isReconnect: Boolean = false
    ): String {
        registerConnectJob(currentCoroutineContext()[Job])
        if (!isReconnect) cancelWarpReconnect()
        warpStartVpn = startVpn
        // No Psiphon engine left running under WARP (see
        // stopPsiphonEngine); chain mode wraps a user config, never
        // the Psiphon lane, so nothing here needs it alive.
        stopPsiphonEngine()
        val generation = ++warpGeneration
        LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP connect started")
        if (preserveSmart && isReconnect) {
            // Auto-reconnect under a Smart win: keep the SMART claim.
            // The first Smart WARP stage keeps lane WARP so Smart's
            // framing job wraps its live attempt messages.
            _status.value = Status(
                Lane.SMART, connecting = true,
                message = str(context, R.string.silco_warp_connecting)
            )
        } else if (!preserveSmart) {
            beginConnecting(context, Lane.WARP)
        }
        // Aether is the main WARP engine (its own identity, gateway
        // scan and validated SOCKS5). The Xray WireGuard/MASQUE path
        // remains only where no Aether binary exists (32-bit x86) --
        // on the phone it never carried traffic, so it is not retried
        // for minutes behind Aether's back.
        return try {
            if (AetherCore.available(context)) {
                connectWarpAether(context, startVpn, generation, preserveSmart, isReconnect)
            } else {
                LogUtil.w(
                    AppConfig.TAG,
                    "SilcoConnect: Aether unavailable (${AetherCore.unavailableReason(context)}); " +
                        "using the Xray WARP fallback"
                )
                connectWarpXray(context, startVpn, generation, preserveSmart, isReconnect)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // The Aether path had no guard: any throw (startVpn,
            // MMKV, profile select) crashed MainActivity's launch.
            LogUtil.e(AppConfig.TAG, "SilcoConnect: connectWarp failed", e)
            if (generation == warpGeneration) {
                runCatching { LauncherManager.stopService(context) }
                persistTerminalFailure()
                val lane = if (preserveSmart && isReconnect) Lane.SMART else Lane.WARP
                val msg = str(context, R.string.silco_warp_failed)
                _status.value = Status(lane, message = msg)
                msg
            } else {
                str(context, R.string.silco_warp_failed)
            }
        }
    }

    /**
     * Aether WARP: for each planned mode, start the child process,
     * wait for its validated SOCKS5, prove real HTTP traffic through
     * that SOCKS5, then bring the VPN/TUN up with the system SOCKS
     * profile and prove traffic through the core again. Connected is
     * claimed only after both proofs. The app UID is excluded from
     * the VPN, so Aether's own gateway traffic cannot loop.
     */
    private suspend fun connectWarpAether(
        context: Context, startVpn: () -> Unit, generation: Int,
        preserveSmart: Boolean = false, isReconnect: Boolean = false
    ): String {
        val lane = if (preserveSmart && isReconnect) Lane.SMART else Lane.WARP
        val base = SilcoLaneSettings.aetherSettings()
        // Remembered winning gateways first (skip the scan); a
        // manual peer in base wins inside autoPlan.
        val remembered = if (base.peer.isBlank()) {
            SilcoLaneSettings.aetherLastGateways()
        } else emptyList()
        val plan = ArrayDeque(
            AetherCore.autoPlan(
                base,
                remembered.map {
                    AetherCore.RememberedGateway(it.protocol, it.transport, it.peer)
                }
            )
        )
        val attempts = WarpAttempts(plan.size)
        // Whole-connect cap: per-attempt budgets alone multiplied
        // into many minutes of rescans on a dead network.
        val planStartedAt = System.currentTimeMillis()
        val totalBudgetMs = AetherCore.totalBudgetMs(base)
        // Gateways a timed-out scan already selected: retried
        // pinned once, never rescanned for.
        val scanRetries = mutableSetOf<String>()
        var lastError = ""
        while (plan.isNotEmpty()) {
            val settings = plan.removeFirst()
            if (generation != warpGeneration) {
                // Newer lane/disconnect owns Aether now; an
                // unconditional cancel killed its tunnel.
                return str(context, R.string.silco_warp_failed)
            }
            val remainingMs = totalBudgetMs -
                (System.currentTimeMillis() - planStartedAt)
            if (remainingMs < 12_000) {
                LogUtil.w(
                    AppConfig.TAG,
                    "SilcoConnect: WARP budget ${totalBudgetMs}ms exhausted, " +
                        "stopping instead of rescanning"
                )
                lastError = "WARP connect budget exhausted"
                break
            }
            val (number, total) = attempts.next()
            val label = settings.label() + " · " + settings.scan
            val rememberedAttempt = settings.peer.isNotBlank() &&
                (remembered.any {
                    settings.peer == it.peer &&
                        settings.protocol == it.protocol
                } || (settings.protocol + "|" + settings.peer) in scanRetries)
            _status.value = Status(
                lane, connecting = true,
                message = str(
                    context, R.string.silco_warp_connecting_attempt,
                    number, total, label
                )
            )
            LogUtil.i(
                AppConfig.TAG,
                "SilcoConnect: WARP Connecting - attempt $number/$total - " +
                    "Aether $label ip=${settings.ip} noize=${settings.noize.ifBlank { "default" }} " +
                    "ech=${settings.ech} fragment=${settings.fragment} " +
                    "peer=" + when {
                        settings.peer.isBlank() -> "auto-scan"
                        rememberedAttempt -> "remembered"
                        else -> "manual"
                    }
            )
            val attemptTimeoutMs = minOf(
                AetherCore.attemptTimeoutMs(settings, rememberedAttempt),
                remainingMs
            )
            LogUtil.i(
                AppConfig.TAG,
                "SilcoConnect: WARP attempt budget ${attemptTimeoutMs}ms " +
                    "(plan remaining ${remainingMs}ms)"
            )
            val session = try {
                withContext(Dispatchers.IO) {
                    AetherCore.start(
                        context, settings,
                        timeoutMs = attemptTimeoutMs,
                        onLine = { line ->
                            LogUtil.i(AppConfig.TAG, "Aether: $line")
                        }
                    )
                }
            } catch (e: AetherCore.Cancelled) {
                return str(context, R.string.silco_warp_failed)
            } catch (e: CancellationException) {
                // Disconnect-cancel must stop the plan, not be
                // swallowed as a failed attempt and loop on.
                throw e
            } catch (e: Exception) {
                lastError = e.message.orEmpty()
                LogUtil.w(
                    AppConfig.TAG,
                    "SilcoConnect: WARP Aether attempt $number/$total failed ($label): $lastError"
                )
                if (rememberedAttempt) {
                    // Forget only this dead gateway; older winners
                    // in the list still get their short retry.
                    LogUtil.w(AppConfig.TAG,
                        "SilcoConnect: remembered WARP gateway dead, forgetting it")
                    SilcoLaneSettings.forgetAetherGateway(
                        settings.protocol, settings.peer
                    )
                } else if (settings.peer.isBlank()) {
                    // The scan may already have selected a gateway
                    // and only run out of time validating it:
                    // retry that exact gateway pinned (18s) next,
                    // instead of rescanning the whole pool.
                    val found = AetherCore.scannedEndpoint(
                        settings.protocol, AetherCore.lastFailedLines
                    )
                    if (found != null &&
                        scanRetries.add(settings.protocol + "|" + found)
                    ) {
                        LogUtil.i(
                            AppConfig.TAG,
                            "SilcoConnect: WARP scan selected $found but " +
                                "timed out, retrying it pinned"
                        )
                        attempts.total++
                        plan.addFirst(
                            settings.copy(peer = found, ech = false)
                        )
                    }
                }
                continue
            }
            if (generation != warpGeneration) {
                AetherCore.cancelIf(session)
                return str(context, R.string.silco_warp_failed)
            }
            // Real traffic through Aether's SOCKS5 before any VPN claim.
            val socksPing = withContext(Dispatchers.IO) {
                probeThroughSocksPort(session.port)
            }
            if (socksPing == null) {
                lastError = "SOCKS5 open but HTTP proof failed: $lastProbeError"
                LogUtil.w(
                    AppConfig.TAG,
                    "SilcoConnect: WARP Aether $label SOCKS proof failed: $lastProbeError"
                )
                // cancelIf, not stop(): a fresh session from a
                // newer connect must survive this stale failure.
                AetherCore.cancelIf(session)
                if (rememberedAttempt) SilcoLaneSettings.forgetAetherGateway(
                    settings.protocol, settings.peer
                )
                continue
            }
            SilcoLaneSettings.selectAetherProfile(session.port)
            val ping = startCoreAndProve(
                context, startVpn, timeoutMs = 20_000, probeDelayMs = 1_000
            )
            if (generation != warpGeneration) {
                AetherCore.cancelIf(session)
                return str(context, R.string.silco_warp_failed)
            }
            if (ping == null) {
                lastError = "VPN proof failed over Aether SOCKS: $lastProofDetail"
                LogUtil.w(AppConfig.TAG, "SilcoConnect: WARP Aether $label $lastError")
                AetherCore.cancelIf(session)
                if (rememberedAttempt) SilcoLaneSettings.forgetAetherGateway(
                    settings.protocol, settings.peer
                )
                continue
            }
            // Persist the gateway that just carried proven traffic:
            // next connect (and any auto-reconnect) tries it first
            // instead of rescanning for ~120s.
            val gateway = AetherCore.scannedEndpoint(settings.protocol, session.lines())
                ?: settings.peer.takeIf { it.isNotBlank() }
            if (gateway != null) {
                SilcoLaneSettings.setAetherLastGateway(
                    settings.protocol, settings.transport, gateway
                )
                LogUtil.i(AppConfig.TAG,
                    "SilcoConnect: WARP gateway remembered ${settings.protocol} $gateway")
            }
            // Process death while connected auto-reconnects (bounded,
            // backoff, remembered gateway first); it never leaves a
            // frozen "connected" card and never waits for the user.
            AetherCore.onTunnelDied = { tail ->
                if ((_status.value.lane == Lane.WARP ||
                        _status.value.lane == Lane.SMART) &&
                    _status.value.connected
                ) {
                    LogUtil.e(AppConfig.TAG, "SilcoConnect: Aether died while connected: $tail")
                    scheduleWarpReconnect(
                        context.applicationContext, generation,
                        preserveSmart, "Aether process died"
                    )
                }
            }
            // A connect that stays up 2 minutes earns a fresh
            // reconnect budget; a flapping tunnel does not.
            if (warpReconnectCount > 0) {
                warpWatchdogScope.launch {
                    delay(120_000)
                    if (generation == warpGeneration && _status.value.connected) {
                        warpReconnectCount = 0
                        LogUtil.i(AppConfig.TAG,
                            "SilcoConnect: WARP stable 2min, reconnect budget reset")
                    }
                }
            }
            val exit = withContext(Dispatchers.IO) { probeExitThroughCore(context) }
            // Disconnect (or a newer connect) during the exit probe
            // owns status/teardown now; never re-claim connected.
            if (generation != warpGeneration) {
                return str(context, R.string.silco_warp_failed)
            }
            if (!session.alive()) {
                // Aether died during the exit probe (its death
                // callback only fires on a connected claim, so
                // nothing else would catch this): claiming
                // connected here was a false positive over a
                // dead SOCKS outbound. Next planned attempt.
                LogUtil.w(AppConfig.TAG,
                    "SilcoConnect: WARP Aether died during exit probe")
                AetherCore.onTunnelDied = null
                AetherCore.cancelIf(session)
                runCatching { LauncherManager.stopService(context) }
                lastError = "Aether died after proof"
                continue
            }
            val msg = if (exit != null && exit.countryCode.isNotEmpty()) {
                str(
                    context, R.string.silco_warp_connected_msg,
                    ping, exit.country, exit.countryCode
                )
            } else {
                str(context, R.string.silco_warp_connected_msg_nocode, ping)
            }
            LogUtil.i(
                AppConfig.TAG,
                "SilcoConnect: WARP connected via Aether $label, ping ${ping}ms " +
                    "(SOCKS proof ${socksPing}ms)"
            )
            _status.value = Status(
                lane, connected = true, message = msg,
                countryCode = exit?.countryCode.orEmpty(), pingMs = ping, countryName = exit?.country.orEmpty()
            )
            persistConnected(lane)
            return msg
        }
        LogUtil.e(AppConfig.TAG, "SilcoConnect: WARP Aether all attempts failed: $lastError")
        persistTerminalFailure()
        if (!smartActive) runCatching {
            com.v2ray.ang.receiver.WidgetProvider.refreshAll(
                context, com.v2ray.ang.receiver.SilcoWidgetState.OFF
            )
        }
        val msg = str(context, R.string.silco_warp_failed_network)
        _status.value = Status(lane, message = msg)
        return msg
    }

    /** Xray WireGuard/MASQUE fallback (no Aether binary on this ABI). */
    private suspend fun connectWarpXray(
        context: Context, startVpn: () -> Unit, generation: Int,
        preserveSmart: Boolean = false, isReconnect: Boolean = false
    ): String {
        val lane = if (preserveSmart && isReconnect) Lane.SMART else Lane.WARP
        return try {
            removeKeylessWarpProfiles()
            // Reuse only a complete, sane profile. A half-written one (blank
            // peer key / address, malformed reserved) makes the core reject
            // the config in the daemon; re-register instead of crashing into it.
            val existing = MmkvManager.decodeAllServerList().firstOrNull { guid ->
                val p = MmkvManager.decodeServerConfig(guid)
                p?.remarks == WARP_REMARKS && isUsableWarpProfile(p)
            }
            val guid = if (existing != null) {
                // Normalize in place so a stale endpoint/port/reserved from an
                // older build can never reach the core.
                // Deleted between the scan and here: fail the lane,
                // never NPE (the Throwable guard would mask it as a
                // generic failure after touching the core).
                val p = MmkvManager.decodeServerConfig(existing) ?: run {
                    val msg = str(context, R.string.silco_warp_failed)
                    _status.value = Status(lane, message = msg)
                    return msg
                }
                p.serverPort = p.serverPort?.toIntOrNull()?.takeIf { it in 1..65535 }?.toString() ?: "2408"
                p.reserved = sanitizeReserved(p.reserved)
                // Keep the stored v6 identity; IPv4-only is runtime-only.
                p.localAddress = p.localAddress.orEmpty().split(",").map { it.trim() }
                    .filter { it.isNotEmpty() }.joinToString(",")
                p.mtu = (p.mtu ?: 1280).coerceIn(576,1280)
                if (p.server.orEmpty().contains(":")) p.server = "162.159.192.1"
                MmkvManager.encodeServerConfig(existing, p)
                existing
            } else {
                val account = registerWarp()
                    ?: run {
                        _status.value = Status(lane, message = str(context, R.string.silco_warp_register_failed))
                        return _status.value.message
                    }
                val profile = ProfileItem(configType = EConfigType.WIREGUARD).apply {
                    remarks = WARP_REMARKS
                    systemProfile = true
                    server = account.endpointHost
                    serverPort = "2408"
                    secretKey = account.privateKey
                    publicKey = account.peerPublicKey
                    // IPv4-only: v6 local address over v4 endpoint blackholes on no-v6 networks
                    localAddress = listOfNotNull(account.addressV4.takeIf { it.isNotBlank() }?.plus("/32"), account.addressV6.takeIf { it.isNotBlank() }?.plus("/128")).joinToString(",")
                    reserved = account.reserved.joinToString(",")
                    mtu = 1280
                }
                MmkvManager.encodeServerConfig("", profile)
            }
            // Endpoint/port/MTU/DNS/noise settings, then WARP only or
            // the chosen chain order around the selected config.
            SilcoLaneSettings.applyWarpSettings(guid)
            // The core starting is not WARP working: on the phone the
            // WireGuard core came up but no traffic ever passed (endpoint
            // UDP filtered). Retry real candidates -- endpoint, port,
            // MTU, DNS -- each gated by the same traffic proof, until one
            // carries traffic. The winner is remembered for next time.
            // Phone log 2026-12-25: every WireGuard UDP candidate dead
            // (core up, zero proof) -- UDP to Cloudflare ranges is
            // filtered on his network. So: WireGuard head first, then
            // WARP over MASQUE (HTTP/2 over TCP 443, survives UDP
            // filtering), then the rest of the WireGuard scan. Every
            // candidate still needs the same real-traffic proof.
            // Auto (Iran default): 3 WireGuard shots, then MASQUE H2/TCP
            // 443 quickly (UDP is filtered), then the rest. Pinned
            // transports stay pinned.
            val transport = SilcoLaneSettings.warpTransport()
            // One numbering for the whole path: WireGuard head, MASQUE,
            // WireGuard rest, fresh-identity retry.
            val attempts = WarpAttempts(20 + 17)
            var ping: Long? = null
            if (transport != SilcoLaneSettings.WarpTransport.MASQUE) {
                ping = tryWarpCandidates(
                    context, startVpn, guid, generation,
                    limit = if (transport == SilcoLaneSettings.WarpTransport.AUTO) 3 else Int.MAX_VALUE,
                    attempts = attempts
                )
            }
            if (ping == null && generation == warpGeneration &&
                transport != SilcoLaneSettings.WarpTransport.WIREGUARD) {
                ping = tryMasqueCandidates(context, startVpn, generation, attempts = attempts)
            }
            if (ping == null && generation == warpGeneration &&
                transport == SilcoLaneSettings.WarpTransport.AUTO) {
                ping = tryWarpCandidates(
                    context, startVpn, guid, generation, offset = 3, attempts = attempts
                )
            }
            if (ping == null && generation == warpGeneration && existing != null) {
                // Every candidate dead with a reused identity: the
                // registration itself may be stale. Register fresh once
                // and retry the strongest candidates with the new keys.
                LogUtil.w(AppConfig.TAG, "SilcoConnect: WARP all candidates failed, re-registering identity")
                val account = registerWarp()
                val freshProfile = MmkvManager.decodeServerConfig(guid)
                if (account != null && freshProfile != null &&
                    generation == warpGeneration
                ) {
                    val p = freshProfile
                    p.secretKey = account.privateKey
                    p.publicKey = account.peerPublicKey
                    p.localAddress = listOfNotNull(account.addressV4.takeIf { it.isNotBlank() }?.plus("/32"), account.addressV6.takeIf { it.isNotBlank() }?.plus("/128")).joinToString(",")
                    p.reserved = account.reserved.joinToString(",")
                    MmkvManager.encodeServerConfig(guid, p)
                    SilcoLaneSettings.applyWarpSettings(guid)
                    if (transport != SilcoLaneSettings.WarpTransport.MASQUE) {
                        attempts.total += 6
                        ping = tryWarpCandidates(
                            context, startVpn, guid, generation, limit = 6, attempts = attempts
                        )
                    }
                }
                if (ping == null && generation == warpGeneration &&
                    transport != SilcoLaneSettings.WarpTransport.WIREGUARD) {
                    // Fresh MASQUE identity too: a stale enrollment must
                    // not strand the TCP path.
                    attempts.total += 6
                    ping = tryMasqueCandidates(
                        context, startVpn, generation, fresh = true, limit = 6,
                        attempts = attempts
                    )
                }
            }
            if (generation != warpGeneration) {
                // User disconnected / newer lane owns the core;
                // stopping it here killed the replacement.
                return str(context, R.string.silco_warp_failed)
            }
            if (ping != null) {
                // Real exit country/IP through the proven core, for
                // the flag beside "WARP Connected". Unknown stays
                // unknown; nothing is invented.
                val exit = withContext(Dispatchers.IO) { probeExitThroughCore(context) }
                if (generation != warpGeneration) {
                    return str(context, R.string.silco_warp_failed)
                }
                val msg = if (exit != null && exit.countryCode.isNotEmpty()) {
                    str(
                        context, R.string.silco_warp_connected_msg,
                        ping, exit.country, exit.countryCode
                    )
                } else {
                    str(context, R.string.silco_warp_connected_msg_nocode, ping)
                }
                LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP connected, ping ${ping}ms")
                _status.value = Status(
                    lane, connected = true, message = msg,
                    countryCode = exit?.countryCode.orEmpty(), pingMs = ping, countryName = exit?.country.orEmpty()
                )
                persistConnected(lane)
                return msg
            }
            val msg = str(context, R.string.silco_warp_failed_network)
            persistTerminalFailure()
            _status.value = Status(lane, message = msg)
            msg
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // WARP used to crash the app from MainActivity's unguarded
            // lifecycleScope launch on any exception in this lane.
            LogUtil.e(AppConfig.TAG, "SilcoConnect: connectWarp failed", e)
            val msg = str(context, R.string.silco_warp_failed)
            if (generation == warpGeneration) {
                runCatching { LauncherManager.stopService(context) }
                persistTerminalFailure()
                _status.value = Status(lane, message = msg)
            }
            msg
        }
    }

    data class WarpCandidate(
        val host: String, val port: Int, val mtu: Int, val dns: String,
        val noise: Boolean = false
    ) {
        fun serialize(): String = "$host|$port|$mtu|$dns|${if (noise) 1 else 0}"
        companion object {
            fun parse(raw: String): WarpCandidate? {
                val parts = raw.split("|")
                if (parts.size !in 4..5) return null
                val port = parts[1].toIntOrNull() ?: return null
                val mtu = parts[2].toIntOrNull() ?: return null
                if (parts[0].isBlank() || port !in 1..65535 || mtu !in 576..1280) return null
                return WarpCandidate(parts[0], port, mtu, parts[3], parts.getOrNull(4) == "1")
            }
        }
    }

    /**
     * Ordered WARP retry candidates: the user's own settings first, then
     * the last proven combination, other ports on the same endpoint,
     * known Cloudflare endpoint IPs, alternate ports, then MTU and DNS
     * variants. Deduped and capped so a dead network fails in bounded
     * time instead of proving one dead endpoint for a minute.
     */
    internal fun warpCandidates(primary: WarpCandidate, lastGood: WarpCandidate?): List<WarpCandidate> {
        val endpoints = listOf(
            "162.159.192.1", "162.159.193.1", "188.114.96.1",
            "188.114.97.1", "162.159.195.1", "188.114.98.1", "188.114.99.1",
            primary.host, "engage.cloudflareclient.com"
        ).filter { !it.contains(":") }.distinct()
        val out = mutableListOf<WarpCandidate>()
        fun add(c: WarpCandidate) { if (c !in out) out.add(c) }
        add(primary)
        lastGood?.let { add(it) }
        // Noise-masked handshake early (V2rayAG default): decoy UDP
        // before the initiation survives DPI that kills plain WG.
        add(primary.copy(noise = true))
        // Diverse head like V2rayAG: distinct anycast hosts on distinct
        // survivable ports, incl. 4443/8443/8095 the old list never tried.
        listOf(
            "162.159.193.1" to 500, "162.159.195.1" to 1701,
            "188.114.96.1" to 4500, "188.114.97.1" to 4443,
            "188.114.98.1" to 8443, "188.114.99.1" to 8095,
            "162.159.192.1" to 500, "162.159.193.1" to 2408
        ).forEach { (host, port) -> add(primary.copy(host = host, port = port)) }
        add(primary.copy(host = "188.114.97.1", port = 4443, noise = true))
        // MTU/DNS variants before the endpoint sweep: with the 20 cap
        // below, the sweep used to push the Quad9 DNS variant past the
        // cap so it was never tried.
        listOf(1180, 1024).forEach { add(primary.copy(host = "162.159.192.1", port = 2408, mtu = it)) }
        // DNS variants: handshake can succeed while the chosen resolver is dead.
        listOf("8.8.8.8,8.8.4.4", "9.9.9.9,149.112.112.112").forEach {
            add(primary.copy(host = "162.159.192.1", port = 2408, dns = it))
        }
        // Endpoint IPs skip hostname resolution inside the tunnel entirely.
        endpoints.drop(1).forEach { add(primary.copy(host = it, port = 2408)) }
        endpoints.drop(1).take(3).forEach { host ->
            listOf(500, 1701).forEach { add(primary.copy(host = host, port = it)) }
        }
        return out.take(20)
    }

    /** Tries each candidate with a fresh core + real-traffic proof. */
    private suspend fun tryWarpCandidates(
        context: Context,
        startVpn: () -> Unit,
        guid: String,
        generation: Int,
        limit: Int = Int.MAX_VALUE,
        offset: Int = 0,
        attempts: WarpAttempts? = null
    ): Long? {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return null
        val primary = WarpCandidate(
            host = profile.server.orEmpty().takeIf { it.isNotBlank() && !it.contains(":") } ?: "162.159.192.1",
            port = profile.serverPort?.toIntOrNull() ?: 2408,
            mtu = (profile.mtu ?: 1280).coerceIn(576,1280),
            dns = profile.remoteDNS.orEmpty().ifBlank { "1.1.1.1,1.0.0.1" },
            noise = SilcoLaneSettings.warpNoise()
        )
        val all = warpCandidates(
            primary, WarpCandidate.parse(SilcoLaneSettings.warpLastGood())
        )
        val candidates = all.drop(offset).take(limit)
        candidates.forEachIndexed { index, candidate ->
            if (generation != warpGeneration) return null
            val p = MmkvManager.decodeServerConfig(guid) ?: return null
            p.server = candidate.host
            p.serverPort = candidate.port.toString()
            p.mtu = candidate.mtu
            p.remoteDNS = candidate.dns
            p.finalMask = if (candidate.noise) SilcoLaneSettings.warpNoiseMask() else null
            MmkvManager.encodeServerConfig(guid, p)
            SilcoLaneSettings.selectWarpProfile(guid)
            val (number, total) = attempts?.next()
                ?: (offset + index + 1 to all.size)
            _status.value = Status(
                if (_status.value.lane == Lane.SMART) Lane.SMART else Lane.WARP,
                connecting = true,
                message = str(
                    context, R.string.silco_warp_connecting_attempt,
                    number, total,
                    "${candidate.host}:${candidate.port}" + if (candidate.noise) " +noise" else ""
                )
            )
            LogUtil.i(
                AppConfig.TAG,
                "SilcoConnect: WARP Connecting - attempt $number/$total - " +
                    "WireGuard ${candidate.host}:${candidate.port} mtu=${candidate.mtu} dns=${candidate.dns} noise=${candidate.noise}"
            )
            // Same proof gate as Psiphon: fresh core (old one stopped
            // first) + START_SUCCESS + real traffic through the core.
            // First candidate gets longer (cold core + handshake).
            val ping = startCoreAndProve(
                context, startVpn,
                timeoutMs = if (index == 0 && offset == 0) 12_000 else 8_000,
                probeDelayMs = 700
            )
            if (ping != null) {
                if (generation != warpGeneration) return null
                SilcoLaneSettings.setWarpLastGood(candidate.serialize())
                LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP candidate proved ${candidate.serialize()}")
                return ping
            }
            LogUtil.w(
                AppConfig.TAG,
                "SilcoConnect: WARP candidate failed ${candidate.host}:${candidate.port} " +
                    "noise=${candidate.noise}: $lastProofDetail"
            )
        }
        return null
    }

    private fun isUsableWarpProfile(p: ProfileItem): Boolean {
        if (p.configType != EConfigType.WIREGUARD) return false
        if (p.server.isNullOrBlank()) return false
        if (!isBase64Key32(p.secretKey) || !isBase64Key32(p.publicKey)) return false
        val addr = p.localAddress.orEmpty()
        if (!addr.contains("/32") || !addr.contains(".")) return false
        val r = p.reserved.orEmpty().split(",").map { it.trim().toIntOrNull() }
        if (r.size != 3 || r.any { it == null || it !in 0..255 } || r.all { it == 0 }) return false
        return true
    }

    private fun isBase64Key32(value: String?): Boolean = try {
        !value.isNullOrBlank() && Base64.decode(value, Base64.DEFAULT).size == 32
    } catch (e: Exception) {
        false
    }

    /** Core config generation parses reserved with toInt(); never feed it junk. */
    private fun sanitizeReserved(value: String?): String {
        val parts = value.orEmpty().split(",").map { it.trim().toIntOrNull() }
        return if (parts.size == 3 && parts.all { it != null && it in 0..255 }) {
            parts.joinToString(",")
        } else {
            "0,0,0"
        }
    }

    /**
     * Starts the VPN core for the currently selected profile and proves it:
     * returns the through-core ping only when (a) any previous core was
     * stopped and its SOCKS inbound really closed, (b) the daemon reported
     * START_SUCCESS (TUN established + core loop running), and (c) a real
     * HTTP request passed through the new core's SOCKS inbound and out the
     * selected outbound. Null on any failure, with the half-started service
     * stopped so the device is never left on a dead TUN.
     *
     * Why (a): CoreVpnService re-establishes the TUN on every start intent,
     * then startCoreLoop() refuses ("already running") and stopAllService()
     * kills TUN+core. Starting over a running core therefore disconnects
     * everything while the old code still claimed "connected".
     */
    /** Why the last proof failed, for per-candidate log lines. */
    @Volatile var lastProofDetail: String = ""
        private set

    // Latest proof attempt; an older attempt's failure teardown
    // must never stop a newer connect's core.
    private val proofGeneration =
        java.util.concurrent.atomic.AtomicInteger(0)

    suspend fun startCoreAndProve(context: Context, startVpn: () -> Unit, timeoutMs: Long = 60_000, probeDelayMs: Long = 400): Long? {
        val proofId = proofGeneration.incrementAndGet()
        // These lanes are whole-device VPN lanes; proxy-only mode would start
        // a core with no TUN and carry no device traffic at all.
        if (!SettingsManager.isVpnMode() && !SettingsManager.isRootMode()) {
            LogUtil.w(AppConfig.TAG, "SilcoConnect: forcing VPN mode for lane connect")
            MmkvManager.encodeSettings(AppConfig.PREF_MODE, AppConfig.VPN)
        }
        if (!stopExistingCore(context)) {
            lastProofDetail = "old core SOCKS inbound never closed"
            LogUtil.e(AppConfig.TAG, "SilcoConnect: old core SOCKS inbound never closed; not starting over it")
            return null
        }
        val appContext = context.applicationContext
        val startResult = CompletableDeferred<String?>() // null = success, else failure text
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.getIntExtra("key", 0)) {
                    AppConfig.MSG_STATE_START_SUCCESS ->
                        if (!startResult.isCompleted) startResult.complete(null)
                    AppConfig.MSG_STATE_START_FAILURE ->
                        if (!startResult.isCompleted) {
                            startResult.complete(intent.getStringExtra("content") ?: "start failure")
                        }
                }
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(
                appContext, receiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                Utils.receiverFlags()
            )
        }.isSuccess
        var proven = false
        try {
            withContext(Dispatchers.Main) { startVpn() }
            val deadline = System.currentTimeMillis() + timeoutMs
            var coreUp = false
            var probesOk = 0
            while (System.currentTimeMillis() < deadline) {
                if (startResult.isCompleted) {
                    // Completed deferred: await returns immediately.
                    val err = startResult.await()
                    if (err != null) {
                        lastProofDetail = "core start failure: $err"
                        LogUtil.e(AppConfig.TAG, "SilcoConnect: core start failure: $err")
                        return null
                    }
                    coreUp = true
                }
                // Old core was verified down, so any SOCKS answer now is the
                // new core. Probe even before START_SUCCESS in case the
                // broadcast is lost, but then require two spaced proofs.
                // Blocking HTTP probe: always IO, whatever
                // dispatcher the caller launched on (main = ANR).
                val ping = withContext(Dispatchers.IO) { probeThroughCoreSocks() }
                if (ping != null) {
                    probesOk++
                    if (coreUp || !registered || probesOk >= 2) {
                        proven = true
                        MmkvManager.recordProvenConnection(MmkvManager.getSelectServer())
                        MmkvManager.getSelectServer()
                            ?.let { MmkvManager.decodeServerConfig(it) }
                            ?.let { ConfigHealthManager.recordProof(it, ping, true) }
                        startAutoSwitchMonitor(context)
                        return ping
                    }
                }
                delay(probeDelayMs)
            }
            lastProofDetail = "proof timeout coreUp=$coreUp probesOk=$probesOk " +
                "probe=[$lastProbeError] " +
                "(handshake/traffic never passed; filtered or identity rejected)"
            LogUtil.e(AppConfig.TAG, "SilcoConnect: core proof timed out (coreUp=$coreUp probesOk=$probesOk)")
            return null
        } finally {
            if (registered) runCatching { appContext.unregisterReceiver(receiver) }
            // On failure leave no half-dead TUN behind; on success the
            // caller owns the running service.
            if (!proven && proofId == proofGeneration.get()) {
                runCatching { LauncherManager.stopService(context) }
            }
        }
    }


    /** Stops any running core and waits until its SOCKS inbound closes, so
     *  the next start is a fresh core instead of the already-running
     *  teardown path. True when nothing is listening (or never was). */
    private suspend fun stopExistingCore(context: Context): Boolean {
        val port = SettingsManager.getSocksPort()
        // Socket connect is blocking IO; never on the caller's
        // dispatcher (a main-thread caller would jank/ANR).
        suspend fun listening() = withContext(Dispatchers.IO) { isPortListening(port) }
        if (!listening()) return true
        LauncherManager.stopService(context)
        val deadline = System.currentTimeMillis() + 12_000
        while (System.currentTimeMillis() < deadline) {
            delay(150)
            if (!listening()) return true
        }
        return !listening()
    }

    private fun isPortListening(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 400) }
        true
    } catch (e: Exception) {
        false
    }

    /**
     * Waits for real traffic through the already-started core. Used to
     * gate the green "Service started successfully" toast: core-up alone
     * (WARP/Psiphon/Emergency) is not connected until traffic passes.
     */
    suspend fun awaitTrafficProof(timeoutMs: Long = 15_000, context: Context? = null): Long? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            withContext(Dispatchers.IO) { probeThroughCoreSocks() }?.let {
                MmkvManager.recordProvenConnection(MmkvManager.getSelectServer())
                context?.let { ctx -> startAutoSwitchMonitor(ctx) }
                return it
            }
            delay(400)
        }
        return null
    }

    /** Real request through the running core (SOCKS inbound) = tunnel proof. */
    /** Why the last HTTP proof probe failed (stage diagnosis for logs). */
    @Volatile var lastProbeError: String = ""
        private set

    // Shared base client: newBuilder() shares dispatcher + pool.
    // A fresh OkHttpClient per probe (30s monitor, proof loops)
    // parked dispatcher threads/pools for a minute each time.
    private val probeClient = OkHttpClient.Builder().build()

    private fun probeThroughCoreSocks(): Long? =
        probeThroughSocksPort(SettingsManager.getSocksPort())

    /** Real HTTP traffic through a loopback SOCKS5 port; null + stage
     *  in [lastProbeError] when it does not pass. */
    fun probeThroughSocksPort(port: Int): Long? {
        // Race the endpoints in parallel, first 204 wins.
        // Sequential probing cost up to 3x4s per round and
        // manual connects sat 17-26s (phone log 2026-12-29
        // 21:02); a dead tunnel now fails a round in ~2.5s.
        // Exactly 204: any 2xx let a captive-portal/block page
        // pass as traffic proof. cp.cloudflare.com 403s some
        // WARP exits, hence several endpoints.
        val endpoints = listOf(
            "http://cp.cloudflare.com/generate_204",
            "https://www.gstatic.com/generate_204",
            "http://connectivitycheck.gstatic.com/generate_204"
        )
        val client = probeClient.newBuilder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
        val calls = endpoints.map {
            client.newCall(Request.Builder().url(it).build())
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(
            calls.size
        ) { r -> Thread(r, "silco-proof").apply { isDaemon = true } }
        try {
            val done = java.util.concurrent.ExecutorCompletionService<Long?>(
                pool
            )
            calls.forEach { call ->
                done.submit {
                    val t0 = System.currentTimeMillis()
                    try {
                        call.execute().use { res ->
                            if (res.code == 204) {
                                System.currentTimeMillis() - t0
                            } else {
                                lastProbeError = "http ${res.code}"
                                null
                            }
                        }
                    } catch (e: Exception) {
                        lastProbeError = "${e.javaClass.simpleName}: " +
                            e.message.orEmpty().take(120)
                        null
                    }
                }
            }
            repeat(calls.size) {
                val ping = runCatching {
                    done.take().get()
                }.getOrNull()
                if (ping != null) {
                    lastProbeError = ""
                    return ping
                }
            }
            return null
        } finally {
            calls.forEach { runCatching { it.cancel() } }
            pool.shutdownNow()
        }
    }

    /** Real exit country/IP through the running core (SOCKS inbound).
     *  Only called after traffic proof; null when the lookup fails. */
    fun probeExitThroughCore(context: Context): Probe? {
        val client = probeClient.newBuilder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SettingsManager.getSocksPort())))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
        return try {
            val t0 = System.currentTimeMillis()
            client.newCall(
                Request.Builder()
                    .url("http://ip-api.com/json/?fields=country,countryCode,query")
                    .build()
            ).execute().use { res ->
                if (!res.isSuccessful) return null
                val json = JSONObject(res.body?.string().orEmpty())
                val rawCode = json.optString("countryCode").uppercase()
                Probe(
                    pingMs = System.currentTimeMillis() - t0,
                    country = json.optString(
                        "country", str(context, R.string.silco_unknown)
                    ),
                    countryCode = if (rawCode.length == 2) rawCode else "",
                    exitIp = json.optString("query")
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    // ── Auto-switch on disconnect ────────────────────────────────────────
    // After real traffic proof, probe through the core on an interval.
    // Consecutive failures past the threshold switch silently to the
    // next healthy config (Smart composite score), each switch gated by
    // the same traffic proof. Manual disconnect stops the monitor via
    // clear()/disconnect*; max switches + cooldown prevent flapping.
    // The VPN service itself is restarted per candidate by the existing
    // proof path; the user never re-taps connect.

    @Volatile private var autoSwitchJob: kotlinx.coroutines.Job? = null
    @Volatile private var autoSwitchGeneration = 0
    @Volatile private var autoSwitchSwitching = false
    private val autoSwitchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ── User-selected connection helpers (2026-12-29) ─────────────
    // Every toggle below is real: it changes connect/ranking/probe
    // behavior. Defaults are Alireza's exact orders.

    fun killSwitchEnabled(): Boolean = MmkvManager.decodeSettingsBool(
        AppConfig.PREF_KILL_SWITCH_ENABLED, AppConfig.DEFAULT_KILL_SWITCH_ENABLED
    )
    fun allowPlainVless(): Boolean = MmkvManager.decodeSettingsBool(
        AppConfig.PREF_ALLOW_PLAIN_VLESS, AppConfig.DEFAULT_ALLOW_PLAIN_VLESS
    )
    fun keepAliveEnabled(): Boolean = MmkvManager.decodeSettingsBool(
        AppConfig.PREF_KEEP_ALIVE_ENABLED, AppConfig.DEFAULT_KEEP_ALIVE_ENABLED
    )
    fun autoRetryEnabled(): Boolean = MmkvManager.decodeSettingsBool(
        AppConfig.PREF_AUTO_RETRY_CONNECT, AppConfig.DEFAULT_AUTO_RETRY_CONNECT
    )
    fun preferStableEnabled(): Boolean = MmkvManager.decodeSettingsBool(
        AppConfig.PREF_PREFER_STABLE_CONFIGS, AppConfig.DEFAULT_PREFER_STABLE_CONFIGS
    )
    fun disconnectMemoryEnabled(): Boolean = MmkvManager.decodeSettingsBool(
        AppConfig.PREF_DISCONNECT_MEMORY_ENABLED,
        AppConfig.DEFAULT_DISCONNECT_MEMORY_ENABLED
    )
    fun preConnectEnabled(): Boolean = MmkvManager.decodeSettingsBool(
        AppConfig.PREF_PRE_CONNECT_ENABLED, AppConfig.DEFAULT_PRE_CONNECT_ENABLED
    )

    /**
     * wifi / cellular / ethernet / other / none, for disconnect
     * memory. Reads the underlying NON-VPN network: while the
     * tunnel is up activeNetwork IS the VPN, so the old read
     * recorded every drop against "other" and the penalty never
     * matched the real network again.
     */
    fun networkType(context: Context): String = runCatching {
        val cm = context.applicationContext.getSystemService(
            android.net.ConnectivityManager::class.java
        ) ?: return@runCatching "none"
        val caps = cm.allNetworks.asSequence()
            .mapNotNull { cm.getNetworkCapabilities(it) }
            .filter {
                it.hasCapability(
                    android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN
                ) && it.hasCapability(
                    android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
                ) && !it.hasTransport(
                    android.net.NetworkCapabilities.TRANSPORT_VPN
                )
            }
            .sortedByDescending {
                it.hasCapability(
                    android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
                )
            }
            .firstOrNull() ?: return@runCatching "none"
        when {
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }.getOrDefault("none")

    private const val KEY_DISCONNECT_MEMORY = "silco_disconnect_memory"
    private val disconnectMemoryLock = Any()

    /** Remember an unexpected drop: config + network type. Manual
     *  disconnects are never recorded. Background only. */
    fun recordDisconnectMemory(context: Context, p: ProfileItem) {
        if (!disconnectMemoryEnabled()) return
        synchronized(disconnectMemoryLock) {
            runCatching {
                val key = smartKey(p)
                val net = networkType(context)
                val now = System.currentTimeMillis()
                val rows = MmkvManager.decodeSettingsString(KEY_DISCONNECT_MEMORY)
                    .orEmpty().lines().mapNotNull { line ->
                        val parts = line.split("|")
                        if (parts.size == 4) parts else null
                    }.toMutableList()
                val idx = rows.indexOfFirst { it[0] == key && it[1] == net }
                if (idx >= 0) {
                    val count = (rows[idx][2].toIntOrNull() ?: 0) + 1
                    rows[idx] = listOf(key, net, count.toString(), now.toString())
                } else {
                    rows += listOf(key, net, "1", now.toString())
                }
                MmkvManager.encodeSettings(
                    KEY_DISCONNECT_MEMORY,
                    rows.takeLast(300).joinToString("\n") { it.joinToString("|") }
                )
            }
        }
    }

    /** Penalty for ranking: drops on THIS network count full, other
     *  networks half, older than 7 days decay. 0 when memory off. */
    fun disconnectPenalty(context: Context, p: ProfileItem): Double {
        if (!disconnectMemoryEnabled()) return 0.0
        val key = smartKey(p)
        val net = networkType(context)
        val now = System.currentTimeMillis()
        var penalty = 0.0
        MmkvManager.decodeSettingsString(KEY_DISCONNECT_MEMORY)
            .orEmpty().lines().forEach { line ->
                val parts = line.split("|")
                if (parts.size != 4 ||
                    (parts[0] != key && parts[0] != legacySmartKey(p))
                ) return@forEach
                val count = parts[2].toIntOrNull() ?: 0
                val at = parts[3].toLongOrNull() ?: 0L
                val ageFactor = if (now - at > 7L * 86_400_000L) 0.4 else 1.0
                val netFactor = if (parts[1] == net) 1.0 else 0.5
                penalty += count.coerceAtMost(10) * 160.0 * ageFactor * netFactor
            }
        return penalty
    }

    /** Full ranking score: Smart score + disconnect memory +
     *  stable-config preference (fewest past disconnects first). */
    /**
     * Sort by a score computed ONCE per item. rankingScore reads
     * live MMKV state (disconnect memory, settings); sortedBy would
     * recompute it per comparison, and a value changing mid-sort
     * throws "Comparison method violates its general contract!"
     * (pre-connect, phone log 2026-12-29 07:25).
     */
    private fun <T> List<T>.sortedByScore(score: (T) -> Double): List<T> =
        map { it to SmartScoring.finiteScore(score(it)) }
            .sortedBy { it.second }.map { it.first }

    fun rankingScore(
        context: Context, p: ProfileItem, h: SmartScoring.History
    ): Double {
        var score = SmartScoring.score(h) + disconnectPenalty(context, p)
        if (preferStableEnabled()) {
            score += h.disconnects.coerceAtMost(20) * 220.0 +
                h.failures.coerceAtMost(20) * 60.0 -
                h.successes.coerceAtMost(20) * 40.0
        }
        return score
    }

    // Live widget ping + keep-alive: one light probe loop. The
    // probe is a small generate_204 through the tunnel SOCKS; it
    // cannot disconnect anything. Keep-alive on = 15s cadence,
    // off = 30s (widget still stays live and real).
    @Volatile private var liveJob: Job? = null
    @Volatile private var liveGeneration = 0
    private val liveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun stopLiveMonitor() {
        liveGeneration++
        liveJob?.cancel()
        liveJob = null
        runCatching {
            MmkvManager.encodeSettings("silco_widget_ping", 0L)
            MmkvManager.removeSettings("silco_widget_country")
        }
    }

    fun startLiveMonitor(context: Context) {
        val appContext = context.applicationContext
        val session = widgetSession()
        val generation = ++liveGeneration
        liveJob?.cancel()
        liveJob = liveScope.launch {
            delay(3_000)
            var tick = 0
            var fails = 0
            var dropRecorded = false
            while (isActive && generation == liveGeneration) {
                val st = _status.value
                if (st.connecting) { delay(5_000); continue }
                if (!st.connected) break
                // Psiphon lane probes through its own HTTP proxy
                // (proxy mode has no core SOCKS); every other lane
                // probes through the core SOCKS inbound.
                val ping = if (st.lane == Lane.PSIPHON) {
                    // Actual bound port, not the 10819 constant:
                    // when Psiphon bound elsewhere the live ping
                    // probed a dead port forever (proxy mode).
                    val httpPort = (PsiphonManager.state.value
                        as? PsiphonManager.State.Connected)?.httpPort
                        ?: PsiphonManager.HTTP_PORT
                    probeThroughProxy(appContext, httpPort)?.pingMs
                        ?: probeThroughCoreSocks()
                } else {
                    probeThroughCoreSocks()
                }
                if (ping != null && ping > 0) {
                    fails = 0
                    dropRecorded = false
                    tick++
                    var country = st.countryName
                    var code = st.countryCode
                    if (tick % 6 == 1) {
                        probeExitThroughCore(appContext)?.let { probe ->
                            if (probe.country.isNotBlank()) country = probe.country
                            if (probe.countryCode.isNotBlank()) code = probe.countryCode
                        }
                    }
                    if (generation != liveGeneration) break
                    val cur = _status.value
                    if (cur.connected) {
                        _status.value = cur.copy(
                            pingMs = ping, countryName = country, countryCode = code
                        )
                    }
                    runCatching {
                        MmkvManager.encodeSettings("silco_widget_ping", ping)
                        if (country.isNotBlank()) {
                            MmkvManager.encodeSettings("silco_widget_country", country)
                        }
                        com.v2ray.ang.receiver.WidgetProvider.publishLive(
                            appContext, ping, country.ifBlank { null },
                            session = session
                        )
                    }
                } else {
                    fails++
                    if (fails >= 3 && !dropRecorded) {
                        // Unexpected drop episode: learn it once.
                        dropRecorded = true
                        MmkvManager.getSelectServer()
                            ?.let { MmkvManager.decodeServerConfig(it) }
                            ?.takeIf { it.systemProfile != true }
                            ?.let { recordDisconnectMemory(appContext, it) }
                    }
                }
                delay(if (keepAliveEnabled()) 15_000 else 30_000)
            }
        }
    }

    /** Normal config proved real traffic: claim it, start live
     *  ping/keep-alive and the auto-switch watchdog. */
    fun markNormalConnected(context: Context, pingMs: Long = 0L) {
        // Cycle owns its claim/monitors; a normal-connect claim
        // over it would restart live/auto-switch under the cycle.
        if (cycleActive()) return
        val st = _status.value
        if (st.lane != Lane.NONE || st.connecting) return
        // No config-name message: the bottom bar keeps its classic
        // connected view (flag + succeeded + country/IP).
        ensureStateWatcher(context)
        _status.value = Status(
            Lane.NONE, connected = true,
            message = "", pingMs = pingMs
        )
        persistConnected(Lane.NONE)
        startLiveMonitor(context)
        startAutoSwitchMonitor(context)
    }

    // Pre-connect: background, invisible, only while the app is
    // open, never connects the VPN by itself. Prepares the best
    // healthy config (fresh TCP delays + remembered winner) and
    // warms Psiphon/WARP endpoints (DNS + TCP) so their connect
    // starts instantly. Starting the Psiphon/WARP tunnels here
    // would be an auto-connect with its own notification, so the
    // warm-up deliberately stops at endpoint readiness.
    @Volatile private var preConnectJob: Job? = null
    @Volatile private var lastPreConnectAt = 0L
    private val preConnectScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Consume the pre-connect winner as the first candidate of
     * the next connect (one-tap/Smart/Default). Fresh (30 min),
     * still present, connectable and non-system only; consumed
     * exactly once so a stale winner never hijacks later taps.
     */
    fun consumePreConnectWinner(): String? {
        if (!preConnectEnabled()) {
            runCatching {
                MmkvManager.removeSettings("silco_preconnect_guid")
                MmkvManager.removeSettings("silco_preconnect_ping")
                MmkvManager.removeSettings("silco_preconnect_at")
            }
            return null
        }
        val guid = MmkvManager.decodeSettingsString("silco_preconnect_guid")
            ?.takeIf { it.isNotBlank() } ?: return null
        val at = runCatching {
            MmkvManager.decodeSettingsLong("silco_preconnect_at", 0L)
        }.getOrDefault(0L)
        runCatching {
            MmkvManager.removeSettings("silco_preconnect_guid")
            MmkvManager.removeSettings("silco_preconnect_ping")
            MmkvManager.removeSettings("silco_preconnect_at")
        }
        // Missing/zero timestamp = age unknown, never "fresh":
        // a guid left without its time must not hijack a tap
        // hours or days later.
        if (at <= 0 || System.currentTimeMillis() - at > 30 * 60_000L) {
            return null
        }
        val profile = MmkvManager.decodeServerConfig(guid) ?: return null
        if (profile.systemProfile == true ||
            isSystemLaneRemarks(profile.remarks) ||
            !isConnectableProfile(profile)
        ) return null
        LogUtil.i(AppConfig.TAG, "SilcoConnect: consuming pre-connect winner")
        return guid
    }

    private fun peekPreConnectWinner(): String? =
        MmkvManager.decodeSettingsString("silco_preconnect_guid")
            ?.takeIf { it.isNotBlank() }

    /** DNS resolve + real TLS handshake to [host]:[port] with
     *  [sni], then close. Warms resolver cache and the network
     *  path; sends no application data, connects no tunnel. */
    private fun warmEndpoint(host: String, port: Int, sni: String) {
        if (host.isBlank() || port !in 1..65535) return
        runCatching {
            val addr = java.net.InetAddress.getByName(host)
            if (port == 443 || sni.isNotBlank()) {
                val factory = javax.net.ssl.SSLSocketFactory.getDefault()
                    as javax.net.ssl.SSLSocketFactory
                (factory.createSocket() as javax.net.ssl.SSLSocket).use { socket ->
                    socket.connect(java.net.InetSocketAddress(addr, port), 2_500)
                    socket.soTimeout = 2_500
                    if (sni.isNotBlank() && !sni.all { it.isDigit() || it == '.' }) {
                        val params = socket.sslParameters
                        params.serverNames = listOf(
                            javax.net.ssl.SNIHostName(sni)
                        )
                        socket.sslParameters = params
                    }
                    socket.startHandshake()
                }
            } else {
                Socket().use {
                    it.connect(java.net.InetSocketAddress(addr, port), 2_500)
                }
            }
        }
    }

    fun maybePreConnect(context: Context) {
        // Register the state watcher even when pre-connect is
        // off: it is what restores claims/monitors after the UI
        // process dies under a live tunnel.
        ensureStateWatcher(context)
        if (!preConnectEnabled()) return
        val st = _status.value
        if (st.connected || st.connecting) return
        val now = System.currentTimeMillis()
        if (now - lastPreConnectAt < 2 * 60_000L) return
        if (preConnectJob?.isActive == true) return
        lastPreConnectAt = now
        val appContext = context.applicationContext
        preConnectJob = preConnectScope.launch {
            runCatching {
                // Psiphon/WARP warm-up runs IN PARALLEL with the
                // candidate scan below: sequential warm-up only
                // started after up to ~10s of candidate probing, so
                // a quick Psiphon/WARP tap paid the cold path anyway.
                // All modes warm: Default/Smart winner (below),
                // Psiphon fronting/DNS, WARP engage + remembered
                // winning gateways. Endpoint readiness only — no
                // tunnel is started, nothing auto-connects.
                val endpointWarm = async {
                    if (_status.value.connected ||
                        _status.value.connecting
                    ) return@async
                    val warms = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()
                    warms += async {
                        warmEndpoint("s3.amazonaws.com", 443, "s3.amazonaws.com")
                    }
                    warms += async {
                        warmEndpoint(
                            "engage.cloudflareclient.com", 443,
                            "engage.cloudflareclient.com"
                        )
                    }
                    warms += async {
                        runCatching {
                            SpeedtestManager.socketConnectTime(
                                "162.159.192.1", 2408, 2_000
                            )
                        }
                        Unit
                    }
                    // Remembered WARP gateways: TCP-warm each hop so
                    // the pinned retry dials a hot path.
                    runCatching {
                        SilcoLaneSettings.aetherLastGateways()
                    }.getOrDefault(emptyList()).take(3).forEach { gateway ->
                        gateway.peer.split(",").forEach { hop ->
                            val hostPort = hop.trim()
                            val host = hostPort.substringBeforeLast(":")
                                .trim('[', ']')
                            val port = hostPort.substringAfterLast(":")
                                .toIntOrNull() ?: 443
                            if (host.isNotBlank()) {
                                warms += async {
                                    warmEndpoint(host, port, "")
                                }
                            }
                        }
                    }
                    warms.forEach { runCatching { it.await() } }
                }
                val histories = smartHistories()
                val candidates = MmkvManager.decodeAllServerList().take(1200)
                    .mapNotNull { guid ->
                        MmkvManager.decodeServerConfig(guid)
                            ?.takeIf { isConnectableProfile(it) && it.systemProfile != true }
                            ?.let { guid to it }
                    }
                    .sortedByScore { (_, p) ->
                        rankingScore(appContext, p, smartHistoryFor(histories, p))
                    }
                    .take(32)
                var bestGuid: String? = null
                var bestMs = Long.MAX_VALUE
                val gate = Semaphore(8)
                val deferreds = candidates.map { (guid, p) ->
                    async {
                        gate.withPermit {
                            val host = p.server.orEmpty().trim()
                            val port = p.serverPort?.toIntOrNull()
                            val v = if (host.isEmpty() || port == null) -1L
                                else SpeedtestManager.socketConnectTime(host, port, 2_500)
                            // TCP pre-connect ranking only: never store
                            // as test delay (green = real traffic only).
                            guid to v
                        }
                    }
                }
                deferreds.forEach { d ->
                    val (guid, v) = runCatching { d.await() }.getOrNull()
                        ?: return@forEach
                    if (v in 1 until bestMs) { bestMs = v; bestGuid = guid }
                }
                // User connected while this ran: the winner was
                // measured on the pre-connect network and storing
                // it would hijack the NEXT tap. Drop it; the next
                // idle resume re-prepares.
                if (bestGuid != null &&
                    !_status.value.connected && !_status.value.connecting
                ) {
                    // Warm what tap-to-connected actually pays:
                    // DNS + TLS handshake to the winner endpoint
                    // (SNI = its host) and the core config build,
                    // so the tap only starts the service.
                    candidates.firstOrNull { it.first == bestGuid }
                        ?.second?.let { winner ->
                            warmEndpoint(
                                winner.server.orEmpty().trim(),
                                winner.serverPort?.toIntOrNull() ?: 443,
                                winner.sni?.takeIf { it.isNotBlank() }
                                    ?: winner.server.orEmpty().trim()
                            )
                        }
                    runCatching {
                        CoreConfigManager.getV2rayConfig(appContext, bestGuid)
                    }
                    MmkvManager.encodeSettings("silco_preconnect_guid", bestGuid)
                    MmkvManager.encodeSettings("silco_preconnect_ping", bestMs)
                    MmkvManager.encodeSettings(
                        "silco_preconnect_at", System.currentTimeMillis()
                    )
                    LogUtil.i(AppConfig.TAG,
                        "SilcoConnect: pre-connect ready best=${bestMs}ms")
                }
                runCatching { endpointWarm.await() }
            }.onFailure {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: pre-connect failed: ${it.message}")
            }
        }
    }

    fun autoSwitchEnabled(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_SWITCH_ENABLED, true)

    fun stopAutoSwitchMonitor() {
        autoSwitchGeneration++
        autoSwitchJob?.cancel()
        autoSwitchJob = null
    }

    fun startAutoSwitchMonitor(context: Context) {
        // The selected-config cycle owns switching while it runs:
        // auto-switch would leave the user's selection for a
        // ranked config. startCoreAndProve calls this on every
        // proof, cycle attempts included, so the guard lives here.
        if (cycleActive()) return
        // WARP stability watchdog runs even with auto-switch off:
        // staying connected is not the config-switching feature.
        val warpLane = _status.value.lane == Lane.WARP ||
            (_status.value.lane == Lane.SMART && smartStage == SmartScoring.Stage.WARP)
        if ((!autoSwitchEnabled() && !warpLane) || autoSwitchSwitching) return
        // Psiphon has its own tunnel watchdog; never switch away
        // from it to a random config on probe failures.
        if (_status.value.lane == Lane.PSIPHON) return
        val appContext = context.applicationContext
        val generation = ++autoSwitchGeneration
        autoSwitchJob?.cancel()
        autoSwitchJob = autoSwitchScope.launch {
            val intervalSec = MmkvManager.decodeSettingsString(
                AppConfig.PREF_AUTO_SWITCH_INTERVAL, "30"
            )?.toLongOrNull()?.coerceIn(10, 600) ?: 30L
            val failThreshold = MmkvManager.decodeSettingsString(
                AppConfig.PREF_AUTO_SWITCH_FAILURES, "3"
            )?.toIntOrNull()?.coerceIn(2, 10) ?: 3
            val maxSwitches = MmkvManager.decodeSettingsString(
                AppConfig.PREF_AUTO_SWITCH_MAX, "5"
            )?.toIntOrNull()?.coerceIn(1, 20) ?: 5
            var switches = 0
            var consecutiveFails = 0
            var cooldownUntil = 0L
            LogUtil.i(AppConfig.TAG, "SilcoConnect: auto-switch monitor on " +
                "interval=${intervalSec}s threshold=$failThreshold max=$maxSwitches")
            while (isActive && generation == autoSwitchGeneration) {
                delay(intervalSec * 1000)
                val laneNow = _status.value.lane
                val warpNow = laneNow == Lane.WARP ||
                    (laneNow == Lane.SMART && smartStage == SmartScoring.Stage.WARP)
                if (!autoSwitchEnabled() && !warpNow) break
                // A lane connect in progress owns the core; don't fight it.
                if (_status.value.connecting) { consecutiveFails = 0; continue }
                if (!_status.value.connected && laneNow != Lane.NONE) {
                    // Lane claim dropped (disconnect/failure owns it).
                    if (warpNow) break
                }
                // Aether process gone under a live WARP claim: reconnect
                // now, don't wait out probe failures. (onTunnelDied
                // normally beats this; this is the belt to its braces.)
                if (warpNow && _status.value.connected &&
                    AetherCore.available(appContext) && !AetherCore.isRunning
                ) {
                    LogUtil.w(AppConfig.TAG,
                        "SilcoConnect: WARP watchdog: Aether not running, reconnecting")
                    scheduleWarpReconnect(
                        appContext, warpGeneration,
                        preserveSmart = laneNow == Lane.SMART,
                        reason = "Aether process gone"
                    )
                    break
                }
                val ping = probeThroughCoreSocks()
                if (ping != null) { consecutiveFails = 0; continue }
                consecutiveFails++
                val threshold = if (warpNow) {
                    warpProbeFailThreshold(failThreshold)
                } else failThreshold
                LogUtil.w(AppConfig.TAG, "SilcoConnect: auto-switch probe failed " +
                    "$consecutiveFails/$threshold" + if (warpNow) " (WARP)" else "")
                if (consecutiveFails < threshold) continue
                if (warpNow) {
                    // Sustained dead traffic on WARP: reconnect WARP
                    // itself (remembered gateway first). Never switch
                    // away to a random config -- that is what tore
                    // WARP down minutes after it connected.
                    LogUtil.w(AppConfig.TAG,
                        "SilcoConnect: WARP traffic dead $consecutiveFails probes, reconnecting WARP")
                    scheduleWarpReconnect(
                        appContext, warpGeneration,
                        preserveSmart = laneNow == Lane.SMART,
                        reason = "sustained probe failure"
                    )
                    break
                }
                if (laneNow == Lane.PSIPHON ||
                    (laneNow == Lane.SMART && smartStage == SmartScoring.Stage.PSIPHON)
                ) {
                    // Psiphon watchdog owns recovery.
                    break
                }
                // System lane profiles (WARP/Psiphon/chain) are never
                // auto-switched away from, whatever the lane claim says.
                val selectedProfile = MmkvManager.getSelectServer()
                    ?.let { MmkvManager.decodeServerConfig(it) }
                if (selectedProfile?.systemProfile == true) {
                    LogUtil.w(AppConfig.TAG,
                        "SilcoConnect: auto-switch skipped for system profile")
                    break
                }
                if (System.currentTimeMillis() < cooldownUntil) continue
                if (switches >= maxSwitches) {
                    LogUtil.w(AppConfig.TAG, "SilcoConnect: auto-switch max switches reached")
                    break
                }
                val deadGuid = MmkvManager.getSelectServer().orEmpty()
                MmkvManager.decodeServerConfig(deadGuid)?.let {
                    ConfigHealthManager.recordProof(it, null, false)
                    recordSmart(it, success = false)
                    recordDisconnectMemory(appContext, it)
                }
                autoSwitchSwitching = true
                val switched = try {
                    autoSwitchToNext(appContext, deadGuid, generation)
                } finally {
                    autoSwitchSwitching = false
                }
                switches++
                consecutiveFails = 0
                cooldownUntil = System.currentTimeMillis() + 60_000
                if (!switched) {
                    LogUtil.w(AppConfig.TAG, "SilcoConnect: auto-switch found no healthy config")
                    // autoSwitchToNext left a Connecting claim
                    // over a stopped core; drop it honestly.
                    if (generation == autoSwitchGeneration) {
                        persistDisconnected()
                        runCatching {
                            com.v2ray.ang.receiver.WidgetProvider.clearLive()
                        }
                        _status.value = Status(
                            _status.value.lane,
                            message = str(
                                appContext, R.string.silco_smart_failed
                            )
                        )
                    }
                    break
                }
            }
        }
    }

    /** Ranked by Smart score + health; each candidate proof-gated. */
    private suspend fun autoSwitchToNext(
        context: Context, deadGuid: String, generation: Int
    ): Boolean {
        val histories = smartHistories()
        val candidates = MmkvManager.decodeAllServerList()
            .filter { it != deadGuid }
            .mapNotNull { guid ->
                MmkvManager.decodeServerConfig(guid)
                    ?.takeIf { isConnectableProfile(it) && it.systemProfile != true }
                    ?.let { guid to it }
            }
            .sortedByScore { (_, p) ->
                val h = smartHistoryFor(histories, p)
                val health = ConfigHealthManager.recordFor(p)
                rankingScore(context, p, h) - (health?.score ?: 50)
            }
            .take(5)
        for ((guid, profile) in candidates) {
            currentCoroutineContext().ensureActive()
            if (generation != autoSwitchGeneration) return false
            // Deleted since ranking: never select a dead GUID.
            if (MmkvManager.decodeServerConfig(guid) == null) continue
            val name = profile.remarks.ifBlank { profile.server.orEmpty() }
            _status.value = Status(
                _status.value.lane, connecting = true,
                message = str(context, R.string.silco_auto_switching, name)
            )
            LogUtil.i(AppConfig.TAG, "SilcoConnect: auto-switch trying $name")
            MmkvManager.setSelectServer(guid)
            var ping = startCoreAndProve(
                context, { LauncherManager.startService(context) }, timeoutMs = 15_000
            )
            if (ping == null && autoRetryEnabled()) {
                ping = startCoreAndProve(
                    context, { LauncherManager.startService(context) },
                    timeoutMs = 15_000
                )
            }
            if (ping != null) {
                // Disconnect during the proof: stop what we just
                // started and never re-claim connected over it.
                try {
                    currentCoroutineContext().ensureActive()
                } catch (e: CancellationException) {
                    runCatching { LauncherManager.stopService(context) }
                    throw e
                }
                if (generation != autoSwitchGeneration) return false
                recordSmart(profile, pingMs = ping, success = true)
                _status.value = Status(
                    _status.value.lane, connected = true,
                    message = str(context, R.string.silco_auto_switched, name, ping)
                )
                LogUtil.i(AppConfig.TAG, "SilcoConnect: auto-switch connected $name ${ping}ms")
                startLiveMonitor(context)
                return true
            }
            recordSmart(profile, success = false)
        }
        return false
    }

    // ── Selected-config cycle engine ─────────────────────────────
    // Only the user's selected configs, in selection order, each
    // attempt proof-gated by startCoreAndProve (real HTTP through
    // the core SOCKS, same as auto-switch). Failure or a later
    // drop waits exactly 10s, then the next selected config is
    // tried; after the last it wraps to the first, forever, until
    // a manual exit (see exitSelectedCycle hooks). Internal
    // switching stops/starts the core non-manually
    // (LauncherManager.startService / stopService internal via
    // startCoreAndProve), so the kill switch holds its block
    // between attempts exactly as in auto-switch, and no manual
    // hook fires. Auto-switch itself is suppressed while the
    // cycle runs (guard in startAutoSwitchMonitor).

    private const val CYCLE_RETRY_WAIT_MS = 10_000L
    private const val CYCLE_PROOF_TIMEOUT_MS = 15_000L
    private const val CYCLE_PROBE_INTERVAL_MS = 10_000L
    private const val CYCLE_DEAD_PROBES = 2

    /**
     * Starts cycling [guids] in the given order. Supersedes any
     * running cycle, lane attempt or tool connect. System lane
     * profiles, deleted GUIDs and configs refused by the plain
     * VLESS toggle are excluded up front; with nothing cyclable
     * left this is a no-op and the current connection is left
     * untouched. The caller must already hold VPN permission
     * (same assumption as auto-switch): attempts start the core
     * through LauncherManager, and an unpermitted start simply
     * fails its proof and rotates like any dead config.
     * [selectedCycleGuids] is set synchronously for the UI icon.
     */
    fun connectSelectedCycle(context: Context, guids: List<String>) {
        val ordered = guids.filter { it.isNotBlank() }.distinct()
            .filter { guid ->
                val profile = MmkvManager.decodeServerConfig(guid)
                profile != null && profile.systemProfile != true &&
                    !isSystemLaneRemarks(profile.remarks) &&
                    isConnectableProfile(profile)
            }
        if (ordered.isEmpty()) {
            LogUtil.w(
                AppConfig.TAG,
                "SilcoConnect: selected cycle not started, no cyclable config"
            )
            return
        }
        val appContext = context.applicationContext
        // Supersede the previous cycle/attempt first, then tear
        // lane engines down internally: none of this is a manual
        // disconnect, so no manual hook or kill-switch release.
        exitSelectedCycle(resetMode = false)
        cancelConnectJob()
        stopAutoSwitchMonitor()
        smartGeneration++
        smartActive = false
        warpGeneration++
        cancelWarpReconnect()
        AetherCore.onTunnelDied = null
        runCatching { AetherCore.cancel() }
        runCatching { AetherCore.stop() }
        stopPsiphonEngine()
        PsiphonManager.cancelNotification(appContext)
        // Cycle configs are normal configs: mode is Default for
        // the whole run, set directly so setMode's manual-exit
        // hook does not fire on our own start.
        applyModeDefault()
        ensureStateWatcher(appContext)
        // Clears the persisted lane claim too, so the connecting
        // claim below cannot stick to a previous SMART lane.
        clear()
        newWidgetSession()
        val generation = ++cycleGeneration
        _selectedCycleGuids.value = ordered.toSet()
        val firstName = cycleProfileName(ordered.first())
        setStatus(
            Status(
                Lane.NONE, connecting = true,
                message = str(
                    appContext, R.string.silco_auto_switching, firstName
                )
            )
        )
        startLiveMonitor(appContext)
        LogUtil.i(
            AppConfig.TAG,
            "SilcoConnect: selected cycle started, ${ordered.size} config(s)"
        )
        val job = cycleScope.launch {
            runSelectedCycle(appContext, ordered, generation)
        }
        cycleJob = job
        // Registered like every lane/tool attempt, so the manual
        // disconnect path cancels the loop itself, not just its
        // claim.
        registerConnectJob(job)
    }

    private fun cycleProfileName(guid: String): String {
        val profile = MmkvManager.decodeServerConfig(guid)
        return profile?.remarks?.ifBlank { profile.server.orEmpty() }
            ?: guid
    }

    private suspend fun runSelectedCycle(
        context: Context, ordered: List<String>, generation: Int
    ) {
        var index = 0
        try {
            while (currentCoroutineContext().isActive &&
                generation == cycleGeneration
            ) {
                val guid = ordered[index]
                index = (index + 1) % ordered.size
                val nextGuid = ordered[index]
                try {
                    val profile = MmkvManager.decodeServerConfig(guid)
                    if (profile == null || profile.systemProfile == true ||
                        isSystemLaneRemarks(profile.remarks) ||
                        !isConnectableProfile(profile)
                    ) {
                        // Deleted or made unconnectable mid-cycle:
                        // a failed attempt, never a busy spin.
                        LogUtil.w(
                            AppConfig.TAG,
                            "SilcoConnect: cycle config unavailable, skipping"
                        )
                        cycleWaitForNext(context, nextGuid, generation)
                        continue
                    }
                    val name = profile.remarks
                        .ifBlank { profile.server.orEmpty() }
                    setStatus(
                        Status(
                            Lane.NONE, connecting = true,
                            message = str(
                                context, R.string.silco_auto_switching, name
                            )
                        )
                    )
                    LogUtil.i(
                        AppConfig.TAG, "SilcoConnect: cycle trying $name"
                    )
                    MmkvManager.setSelectServer(guid)
                    // Real-traffic proof, auto-switch timeout. On
                    // failure startCoreAndProve already stopped
                    // the half-started core non-manually (kill
                    // switch block holds); no same-config retry,
                    // the cycle itself is the retry, in order.
                    val ping = startCoreAndProve(
                        context,
                        { LauncherManager.startService(context) },
                        timeoutMs = CYCLE_PROOF_TIMEOUT_MS
                    )
                    currentCoroutineContext().ensureActive()
                    if (generation != cycleGeneration) return
                    if (ping == null) {
                        recordSmart(profile, success = false)
                        LogUtil.w(
                            AppConfig.TAG,
                            "SilcoConnect: cycle $name failed proof " +
                                "[$lastProofDetail], next in 10s"
                        )
                        cycleWaitForNext(context, nextGuid, generation)
                        continue
                    }
                    recordSmart(profile, pingMs = ping, success = true)
                    MmkvManager.encodeSettings("silco_last_guid", guid)
                    MmkvManager.encodeSettings("silco_last_ping", ping)
                    setStatus(
                        Status(
                            Lane.NONE, connected = true,
                            message = str(
                                context, R.string.silco_auto_switched,
                                name, ping
                            ),
                            pingMs = ping
                        )
                    )
                    LogUtil.i(
                        AppConfig.TAG,
                        "SilcoConnect: cycle connected $name ${ping}ms"
                    )
                    startLiveMonitor(context)
                    if (!awaitCycleDrop(context, name, generation)) {
                        return
                    }
                    // Proven config dropped: learn it like
                    // auto-switch does, then wait and rotate. The
                    // dead core is left up during the wait (its
                    // TUN blackholes instead of leaking direct);
                    // the next attempt's proof path stops it
                    // non-manually before starting the next core.
                    ConfigHealthManager.recordProof(profile, null, false)
                    recordSmart(profile, success = false)
                    recordDisconnectMemory(context, profile)
                    LogUtil.w(
                        AppConfig.TAG,
                        "SilcoConnect: cycle $name dropped, next in 10s"
                    )
                    cycleWaitForNext(context, nextGuid, generation)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // One bad attempt must never kill the loop.
                    LogUtil.e(
                        AppConfig.TAG, "SilcoConnect: cycle attempt failed", e
                    )
                    if (generation == cycleGeneration) {
                        cycleWaitForNext(context, nextGuid, generation)
                    }
                }
            }
        } finally {
            // Only the still-current cycle cleans up here. A manual
            // exit or a superseding cycle already bumped the
            // generation and owns status/mode/core now.
            if (generation == cycleGeneration) {
                cycleJob = null
                _selectedCycleGuids.value = emptySet()
                // Cancelled without a manual exit owning teardown:
                // leave no orphan tunnel under a cleared claim.
                runCatching { LauncherManager.stopService(context) }
                stopLiveMonitor()
                stopAutoSwitchMonitor()
                if (_status.value.lane == Lane.NONE &&
                    (_status.value.connecting || _status.value.connected)
                ) {
                    _status.value = Status()
                    persistDisconnected()
                    runCatching {
                        com.v2ray.ang.receiver.WidgetProvider.clearLive()
                    }
                }
                applyModeDefault()
            }
        }
    }

    /** The ordered 10s wait between cycle attempts. The claim
     *  stays Connecting (persisted too), so a disconnect tap or
     *  widget/QS toggle during the wait is a manual exit, not a
     *  fresh connect. */
    private suspend fun cycleWaitForNext(
        context: Context, nextGuid: String, generation: Int
    ) {
        if (generation != cycleGeneration) return
        setStatus(
            Status(
                Lane.NONE, connecting = true,
                message = str(
                    context, R.string.silco_auto_switching,
                    cycleProfileName(nextGuid)
                )
            )
        )
        delay(CYCLE_RETRY_WAIT_MS)
    }

    /**
     * Drop watch for one proven cycle config: a light real-traffic
     * probe through the core SOCKS every 10s (the same
     * generate_204 proof, racing endpoints, ~2.5s cap). Two
     * consecutive dead probes declare the drop, so one transient
     * blip never rotates a working config; a stopped core/TUN
     * fails the probe the same way. True = dropped, rotate;
     * false = cycle exited/superseded while watching.
     */
    private suspend fun awaitCycleDrop(
        context: Context, name: String, generation: Int
    ): Boolean {
        var consecutiveFails = 0
        while (currentCoroutineContext().isActive &&
            generation == cycleGeneration
        ) {
            delay(CYCLE_PROBE_INTERVAL_MS)
            if (generation != cycleGeneration) return false
            val ping = probeThroughCoreSocks()
            if (ping != null) {
                consecutiveFails = 0
                // An internal clear() under a live cycle must not
                // leave a proven tunnel claiming disconnected.
                val st = _status.value
                if (st.lane == Lane.NONE && !st.connected) {
                    setStatus(
                        Status(
                            Lane.NONE, connected = true,
                            message = str(
                                context, R.string.silco_auto_switched,
                                name, ping
                            ),
                            pingMs = ping
                        )
                    )
                }
                continue
            }
            consecutiveFails++
            LogUtil.w(
                AppConfig.TAG,
                "SilcoConnect: cycle probe failed " +
                    "$consecutiveFails/$CYCLE_DEAD_PROBES ($name)"
            )
            if (consecutiveFails >= CYCLE_DEAD_PROBES) return true
        }
        return false
    }

    // ── WARP over MASQUE (TCP fallback when WireGuard UDP is filtered) ──

    data class MasqueCandidate(
        val host: String, val port: Int, val h3: Boolean,
        val sni: String = "consumer-masque.cloudflareclient.com",
        val fragment: Boolean = false,
        /** uTLS fingerprint on H2; false = native Go TLS ("unsafe"). */
        val fingerprint: Boolean = true
    ) {
        val label: String get() = "MASQUE ${if (h3) "H3" else "H2"}" +
            (if (fragment) "+fragment" else "") +
            (if (!h3 && !fingerprint) " no-fingerprint" else "") +
            (if (sni != "consumer-masque.cloudflareclient.com") " sni=$sni" else "") +
            " $host:$port"
        val precheckKey: String get() = "$host|$port|$sni"
    }

    /** Parallel TCP+TLS reachability of one MASQUE H2 endpoint/SNI,
     *  measured on the real network before any VPN cycle. Stage is
     *  "ok", "tls" (TCP open, TLS died: SNI filtering shape) or "tcp"
     *  (endpoint unreachable). No secrets are sent; the endpoint
     *  certificate is pinned by public key inside the core, so the
     *  precheck only measures reachability. */
    data class MasquePrecheck(val stage: String, val ms: Long)

    /**
     * Orders H2 candidates by precheck: reachable first (fastest
     * first), TLS-dead next (a fragment variant may still pass),
     * TCP-dead last. H3 candidates keep their relative place after
     * the H2 block they followed. Pure, for unit tests.
     */
    internal fun orderMasqueCandidates(
        candidates: List<MasqueCandidate>,
        prechecks: Map<String, MasquePrecheck>
    ): List<MasqueCandidate> {
        fun rank(c: MasqueCandidate): Pair<Int, Long> {
            if (c.h3) return 3 to 0L
            val pre = prechecks[c.precheckKey] ?: return 1 to Long.MAX_VALUE
            return when (pre.stage) {
                "ok" -> 0 to pre.ms
                "tls" -> 1 to pre.ms
                else -> 2 to pre.ms
            }
        }
        return candidates.withIndex()
            .sortedWith(compareBy({ rank(it.value).first }, { rank(it.value).second }, { it.index }))
            .map { it.value }
    }

    /** Ordered like V2rayAG: H3 on the registered endpoint, H2/TCP on
     *  162.159.198.2 (survives UDP filtering), fragment, alt ports/SNI. */
    internal fun masqueCandidates(
        registeredHost: String,
        mode: SilcoLaneSettings.WarpMasqueMode = SilcoLaneSettings.WarpMasqueMode.AUTO,
        customHost: String = "",
        customPort: Int = 443,
        sni: String = "consumer-masque.cloudflareclient.com",
        fragment: Boolean = true
    ): List<MasqueCandidate> {
        val h3Host = registeredHost.takeIf { it.isNotBlank() && !it.contains(":") }
            ?: "162.159.198.1"
        val out = mutableListOf<MasqueCandidate>()
        fun add(c: MasqueCandidate) { if (c !in out) out.add(c) }
        val userSni = sni.ifBlank { "consumer-masque.cloudflareclient.com" }
        if (customHost.isNotBlank()) {
            // User clean IP/host first, in the pinned family (Auto = H2).
            add(MasqueCandidate(customHost.trim(), customPort,
                h3 = mode == SilcoLaneSettings.WarpMasqueMode.H3, sni = userSni))
        }
        // Auto/H2: TCP 443 first -- it survives the UDP filtering that
        // killed every WireGuard candidate on the phone. H3 pinned: QUIC first.
        if (mode == SilcoLaneSettings.WarpMasqueMode.H3) {
            add(MasqueCandidate(h3Host, 443, h3 = true, sni = userSni))
        }
        if (mode != SilcoLaneSettings.WarpMasqueMode.H3) {
            // The endpoint certificate is pinned by the enrolled
            // public key, so the SNI name is free to choose: the
            // filterable consumer-masque name, zt-masque, and plain
            // Cloudflare names all reach the same endpoint. With and
            // without uTLS fingerprint, with and without fragment.
            add(MasqueCandidate("162.159.198.2", 443, h3 = false, sni = userSni))
            add(MasqueCandidate("162.159.198.2", 443, h3 = false, sni = "zt-masque.cloudflareclient.com"))
            add(MasqueCandidate("162.159.198.2", 443, h3 = false, sni = "www.cloudflare.com"))
            add(MasqueCandidate("162.159.198.2", 443, h3 = false, sni = userSni, fingerprint = false))
            if (fragment) add(MasqueCandidate("162.159.198.2", 443, h3 = false, sni = userSni, fragment = true))
            add(MasqueCandidate("162.159.198.2", 8443, h3 = false, sni = userSni))
            add(MasqueCandidate("162.159.198.2", 443, h3 = false, sni = "cloudflare.com"))
        }
        if (mode != SilcoLaneSettings.WarpMasqueMode.H2) {
            add(MasqueCandidate(h3Host, 443, h3 = true, sni = userSni))
            add(MasqueCandidate(h3Host, 8443, h3 = true, sni = userSni))
        }
        if (mode != SilcoLaneSettings.WarpMasqueMode.H3) {
            listOf(8095, 4443, 500, 1701, 4500).forEach {
                add(MasqueCandidate("162.159.198.2", it, h3 = false, sni = userSni))
            }
            listOf("162.159.198.10", "162.159.198.3", "162.159.198.4", "162.159.199.2").forEach {
                add(MasqueCandidate(it, 443, h3 = false, sni = userSni))
            }
        }
        if (mode != SilcoLaneSettings.WarpMasqueMode.H2) {
            listOf(8095, 4443).forEach { add(MasqueCandidate("162.159.198.1", it, h3 = true, sni = userSni)) }
        }
        return out
    }

    private data class MasqueAccount(
        val privateKeyPkcs8: String, val endpointPublicKey: String,
        val addressV4: String, val endpointHost: String, val addressV6: String = ""
    )

    /** Separate P-256 MASQUE enrollment, ported from V2rayAG warp.dart. */
    private fun registerMasque(): MasqueAccount? {
        val ua = "WARP for Android"; val ver = "a-6.35-4471"
        val wgPriv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        wgPriv[0] = (wgPriv[0].toInt() and 248).toByte()
        wgPriv[31] = ((wgPriv[31].toInt() and 127) or 64).toByte()
        val created = warpApi(
            "POST", "/v0a4471/reg", JSONObject()
                .put("key", Base64.encodeToString(x25519PublicKey(wgPriv), Base64.NO_WRAP))
                .put("key_type", "curve25519").put("tunnel_type", "wireguard")
                .put("fcm_token", "").put("install_id", "").put("locale", "en_US")
                .put("model", "PC").put("os_version", "")
                .put("serial_number", UUID.randomUUID().toString())
                .put("tos", Instant.now().toString()),
            userAgent = ua, clientVersion = ver
        ) ?: return null
        val id = created.optString("id"); val token = created.optString("token")
        if (id.isEmpty() || token.isEmpty()) return null
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val pair = kpg.generateKeyPair()
        val enrolled = warpApi(
            "PATCH", "/v0a4471/reg/$id", JSONObject()
                .put("key", Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP))
                .put("key_type", "secp256r1").put("tunnel_type", "masque"),
            token, ua, ver
        ) ?: return null
        val enabled = warpApi(
            "PATCH", "/v0a4471/reg/$id",
            JSONObject().put("warp_enabled", true), token, ua, ver
        ) ?: return null
        val fin = warpApi("GET", "/v0a4471/reg/$id", null, token, ua, ver) ?: enabled
        if (fin.optBoolean("warp_enabled") != true && enabled.optBoolean("warp_enabled") != true) {
            LogUtil.w(AppConfig.TAG, "SilcoConnect: MASQUE warp_enabled not confirmed")
            return null
        }
        return try {
            val cfg = fin.getJSONObject("config")
            val peer = cfg.getJSONArray("peers").getJSONObject(0)
            val endpoint = peer.getJSONObject("endpoint")
            val addrs = cfg.getJSONObject("interface").getJSONObject("addresses")
            val pub = peer.optString("public_key")
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace(Regex("\\s+"), "")
            val host = endpoint.optString("v4").substringBefore(":")
                .ifBlank { endpoint.optString("host").substringBefore(":") }
            MasqueAccount(
                privateKeyPkcs8 = Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP),
                endpointPublicKey = pub,
                addressV4 = addrs.optString("v4").substringBefore("/"),
                endpointHost = host,
                addressV6 = addrs.optString("v6").substringBefore("/")
            ).takeIf { it.endpointPublicKey.isNotBlank() && it.addressV4.isNotBlank() }
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "SilcoConnect: MASQUE registration parse failed: ${e.message}")
            null
        }
    }

    private fun isUsableMasqueProfile(p: ProfileItem): Boolean =
        p.configType == EConfigType.MASQUE &&
            !p.secretKey.isNullOrBlank() && !p.publicKey.isNullOrBlank() &&
            p.localAddress.orEmpty().contains("/32")

    /** Parallel TCP connect + TLS handshake (ALPN h2, candidate SNI)
     *  for every distinct H2 endpoint. Bounded ~3.5s total. */
    private fun precheckMasque(
        candidates: List<MasqueCandidate>
    ): Map<String, MasquePrecheck> {
        val targets = candidates.filter { !it.h3 }
            .distinctBy { it.precheckKey }
        if (targets.isEmpty()) return emptyMap()
        val results = java.util.concurrent.ConcurrentHashMap<String, MasquePrecheck>()
        val threads = targets.map { candidate ->
            Thread {
                val t0 = System.currentTimeMillis()
                var stage = "tcp"
                runCatching {
                    Socket().use { socket ->
                        socket.connect(
                            InetSocketAddress(candidate.host, candidate.port), 2500
                        )
                        stage = "tls"
                        val trustAll = arrayOf<javax.net.ssl.TrustManager>(
                            object : javax.net.ssl.X509TrustManager {
                                override fun checkClientTrusted(
                                    chain: Array<java.security.cert.X509Certificate>?,
                                    authType: String?
                                ) = Unit
                                override fun checkServerTrusted(
                                    chain: Array<java.security.cert.X509Certificate>?,
                                    authType: String?
                                ) = Unit
                                override fun getAcceptedIssuers() =
                                    emptyArray<java.security.cert.X509Certificate>()
                            }
                        )
                        val sslContext = javax.net.ssl.SSLContext.getInstance("TLS")
                        sslContext.init(null, trustAll, SecureRandom())
                        val ssl = sslContext.socketFactory.createSocket(
                            socket, candidate.host, candidate.port, true
                        ) as javax.net.ssl.SSLSocket
                        ssl.soTimeout = 2500
                        ssl.sslParameters = ssl.sslParameters.apply {
                            serverNames = listOf(
                                javax.net.ssl.SNIHostName(candidate.sni)
                            )
                            applicationProtocols = arrayOf("h2")
                        }
                        ssl.startHandshake()
                        stage = "ok"
                    }
                }
                results[candidate.precheckKey] = MasquePrecheck(
                    stage, System.currentTimeMillis() - t0
                )
            }.apply { isDaemon = true }
        }
        threads.forEach { it.start() }
        val deadline = System.currentTimeMillis() + 3500
        threads.forEach {
            val wait = deadline - System.currentTimeMillis()
            if (wait > 0) it.join(wait)
        }
        return results
    }

    /** Tries MASQUE candidates, each gated by the same traffic proof. */
    private suspend fun tryMasqueCandidates(
        context: Context, startVpn: () -> Unit, generation: Int,
        fresh: Boolean = false, limit: Int = Int.MAX_VALUE,
        attempts: WarpAttempts? = null
    ): Long? {
        var guid = MmkvManager.decodeAllServerList().firstOrNull { g ->
            val p = MmkvManager.decodeServerConfig(g)
            p?.remarks == WARP_MASQUE_REMARKS && isUsableMasqueProfile(p)
        }
        if (guid == null || fresh) {
            LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP MASQUE registering identity (fresh=$fresh)")
            val account = registerMasque() ?: run {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: WARP MASQUE registration failed")
                return null
            }
            if (generation != warpGeneration) return null
            MmkvManager.encodeSettings(KEY_WARP_MASQUE_HOST, account.endpointHost)
            val profile = ProfileItem(configType = EConfigType.MASQUE).apply {
                remarks = WARP_MASQUE_REMARKS
                systemProfile = true
                server = account.endpointHost.ifBlank { "162.159.198.1" }
                serverPort = "443"
                secretKey = account.privateKeyPkcs8
                publicKey = account.endpointPublicKey
                localAddress = listOfNotNull(account.addressV4 + "/32", account.addressV6.takeIf { it.isNotBlank() }?.plus("/128")).joinToString(",")
                remoteDNS = "1.1.1.1,2606:4700:4700::1111"
                host = "cloudflareaccess.com"
                path = "/"
            }
            guid = if (guid != null) {
                MmkvManager.encodeServerConfig(guid, profile); guid
            } else {
                MmkvManager.encodeServerConfig("", profile)
            }
        }
        val registeredHost = MmkvManager.decodeSettingsString(KEY_WARP_MASQUE_HOST).orEmpty()
        val listed = masqueCandidates(
            registeredHost, SilcoLaneSettings.warpMasqueMode(),
            SilcoLaneSettings.warpMasqueHost(), SilcoLaneSettings.warpMasquePort(),
            SilcoLaneSettings.warpMasqueSni(), SilcoLaneSettings.warpFragment()
        ).take(limit)
        // Parallel TCP+TLS precheck on the real network first: dead
        // endpoints never enter an 11-second VPN proof cycle, and the
        // order follows measured reachability, not hope.
        val prechecks = withContext(Dispatchers.IO) { precheckMasque(listed) }
        prechecks.forEach { (key, pre) ->
            LogUtil.i(
                AppConfig.TAG,
                "SilcoConnect: WARP MASQUE precheck $key stage=${pre.stage} ${pre.ms}ms"
            )
        }
        val candidates = orderMasqueCandidates(listed, prechecks)
        candidates.forEachIndexed { index, candidate ->
            if (generation != warpGeneration) return null
            val pre = prechecks[candidate.precheckKey]
            if (!candidate.h3 && pre?.stage == "tcp") {
                LogUtil.w(
                    AppConfig.TAG,
                    "SilcoConnect: WARP MASQUE candidate skipped (TCP unreachable " +
                        "${pre.ms}ms): ${candidate.label}"
                )
                return@forEachIndexed
            }
            val p = MmkvManager.decodeServerConfig(guid) ?: return null
            p.server = candidate.host
            p.serverPort = candidate.port.toString()
            p.alpn = if (candidate.h3) "h3" else "h2"
            p.sni = candidate.sni
            p.host = "cloudflareaccess.com"
            p.path = "/"
            // "unsafe" is Xray's documented native-Go-TLS switch: an
            // empty fingerprint defaults to chrome uTLS in current
            // cores, so the no-fingerprint candidate must say so.
            p.fingerPrint = when {
                candidate.h3 -> null
                !candidate.fingerprint -> "unsafe"
                else -> SilcoLaneSettings.warpTlsProfile()
                    .takeIf { it != "auto" } ?: "chrome"
            }
            // MASQUE does not support mux; never let the switch reach it.
            p.muxEnabled = false
            p.systemProfile = true
            // V2rayAG parity: v4+v6 remote DNS, v6 identity address
            // preserved in the stored profile (runtime filtering is
            // the outbound builder's job, never a destructive edit).
            p.remoteDNS = SilcoLaneSettings.warpDns().let { dns ->
                if (dns.contains(":")) dns else "$dns,2606:4700:4700::1111"
            }
            p.localAddress = p.localAddress.orEmpty().split(",")
                .map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")
            p.finalMask = if (candidate.fragment) SilcoLaneSettings.warpFragmentMask() else null
            MmkvManager.encodeServerConfig(guid, p)
            MmkvManager.setSelectServer(guid)
            val (number, total) = attempts?.next()
                ?: (index + 1 to candidates.size)
            _status.value = Status(
                if (_status.value.lane == Lane.SMART) Lane.SMART else Lane.WARP,
                connecting = true,
                message = str(
                    context, R.string.silco_warp_connecting_attempt,
                    number, total, candidate.label
                )
            )
            LogUtil.i(
                AppConfig.TAG,
                "SilcoConnect: WARP Connecting - attempt $number/$total - ${candidate.label} " +
                    "precheck=${pre?.stage ?: "none"}${pre?.let { " ${it.ms}ms" } ?: ""}"
            )
            val ping = startCoreAndProve(
                context, startVpn,
                timeoutMs = when {
                    pre?.stage == "tls" && !candidate.fragment -> 6_000
                    index == 0 -> 12_000
                    else -> 8_000
                },
                probeDelayMs = 700
            )
            if (ping != null) {
                if (generation != warpGeneration) return null
                LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP MASQUE candidate proved ${candidate.label}")
                return ping
            }
            LogUtil.w(
                AppConfig.TAG,
                "SilcoConnect: WARP MASQUE candidate failed ${candidate.label}: $lastProofDetail"
            )
        }
        return null
    }

    // ── One-tap auto connect / reconnect last (main-screen owned) ───────

    /** Which connect tool is running ("auto"/"last"), null when idle.
     *  Single-job lock: One-tap and Reconnect can never run together. */
    private val _toolRunning = MutableStateFlow<String?>(null)
    val toolRunning: StateFlow<String?> = _toolRunning
    private val toolLock = AtomicBoolean(false)

    /** UDP-transport profile: a TCP connect probe can never reach
     *  it, so sweep-based ranking must not filter it out as dead
     *  (an all-Hysteria2 sub gave Smart zero candidates). */
    internal fun isUdpProfile(p: ProfileItem): Boolean =
        p.configType == EConfigType.HYSTERIA2 ||
            p.configType == EConfigType.HYSTERIA ||
            p.configType == EConfigType.WIREGUARD ||
            p.configType == EConfigType.MASQUE ||
            p.network.orEmpty().trim().lowercase() in setOf("kcp", "quic")

    internal fun isConnectableProfile(p: ProfileItem, allowPlain: Boolean = allowPlainVless()): Boolean {
        if (p.configType != EConfigType.VLESS) return true
        // Plain VLESS toggle (default ON, like Veloce): ON lets
        // plain configs be candidates; OFF refuses them here and
        // at manual connect. Core acceptance is separate (see
        // report): current Xray rejects plain VLESS to public IPs.
        if (allowPlain) return true
        val security = p.security.orEmpty().trim().lowercase()
        if (security == "tls" || security == "reality") return true
        val encryption = p.method.orEmpty().trim().lowercase()
        if (encryption.isNotEmpty() && encryption != "none") return true
        // OFF means refuse plain VLESS, full stop (the settings
        // summary promises exactly that). The old host check let
        // domain/private-IP plain configs through with the toggle
        // off, in Smart/one-tap and at manual connect alike.
        return false
    }

    private fun toolStatus(context: Context, resId: Int, name: String) {
        ensureStateWatcher(context)
        if (!isPersistedConnecting()) newWidgetSession()
        persistConnecting(Lane.NONE)
        _status.value = Status(
            Lane.NONE, connecting = true,
            message = str(context, resId, name)
        )
    }

    /**
     * One-tap: sync Emergency, TCP-shortlist connectable candidates,
     * prove through the real core, connect lowest proven ping.
     * [onCandidate] fires before each proof so main can navigate to
     * that config's subscription tab and show it selected, live.
     */
    suspend fun oneTapAutoConnect(
        context: Context, start: () -> Unit, onCandidate: (String) -> Unit
    ): String {
        if (!toolLock.compareAndSet(false, true)) {
            return str(context, R.string.silco_auto_no_answer)
        }
        registerConnectJob(currentCoroutineContext()[Job])
        _toolRunning.value = "auto"
        val previousGuid = MmkvManager.getSelectServer()
        var connectedGuid: String? = null
        var coreTouched = false
        var pingScope: CoroutineScope? = null
        try {
            onNormalConfigConnect(context)
            toolStatus(context, R.string.silco_auto_connecting_name, "…")
            currentCoroutineContext().ensureActive()
            cleanupReadySubs()
            if (!emergencyFresh()) syncEmergency(context)
            currentCoroutineContext().ensureActive()
            val preWinner = consumePreConnectWinner()
            val guids = (listOfNotNull(preWinner) +
                MmkvManager.decodeAllServerList().take(1200)).distinct()
            if (guids.isEmpty()) return str(context, R.string.silco_auto_no_emergency)
            val timeout = MmkvManager.decodeSettingsInt("silco_ping_timeout", 3000)
                .coerceIn(200, 10_000)
            val samples = MmkvManager.decodeSettingsInt("silco_ping_samples", 1).coerceIn(1, 3)
            val endpoints = LinkedHashMap<Pair<String, Int>, MutableList<String>>()
            val udpGuids = mutableListOf<String>()
            var skippedPlainVless = 0
            for (guid in guids) {
                val profile = MmkvManager.decodeServerConfig(guid) ?: continue
                if (!isConnectableProfile(profile)) { skippedPlainVless++; continue }
                // UDP protocols have no TCP listener: TCP probe would
                // always fail and skip them. Prove via core instead.
                if (profile.configType == EConfigType.HYSTERIA2 ||
                    profile.configType == EConfigType.HYSTERIA ||
                    profile.configType == EConfigType.WIREGUARD ||
                    profile.configType == EConfigType.MASQUE
                ) { udpGuids += guid; continue }
                val host = profile.server.orEmpty().trim()
                val port = profile.serverPort?.toIntOrNull()
                if (host.isEmpty() || port == null || port !in 1..65535) continue
                endpoints.getOrPut(host to port) { mutableListOf() } += guid
            }
            if (skippedPlainVless > 0) {
                LogUtil.i(
                    AppConfig.TAG,
                    "SilcoConnect: one-tap skipped $skippedPlainVless plain-VLESS public configs"
                )
            }
            if (endpoints.isEmpty() && udpGuids.isEmpty()) return str(context, R.string.silco_auto_no_answer)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            pingScope = scope
            val gate = Semaphore(32)
            val deferreds = endpoints.map { (endpoint, endpointGuids) ->
                scope.async {
                    gate.withPermit {
                        val vals = mutableListOf<Long>()
                        repeat(samples) {
                            ensureActive()
                            val v = SpeedtestManager.socketConnectTime(
                                endpoint.first, endpoint.second, timeout
                            ).let { if (it == 0L) 1L else it }
                            if (!isActive) return@withPermit endpointGuids.first() to -1L
                            if (v > 0) vals += v
                        }
                        vals.sort()
                        val delayMs = if (vals.isEmpty()) -1L else vals[vals.size / 2]
                        // TCP ranking only; stored ping stays real-delay.
                        endpointGuids.first() to delayMs
                    }
                }
            }
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline && deferreds.any { !it.isCompleted }) {
                currentCoroutineContext().ensureActive()
                delay(250)
            }
            currentCoroutineContext().ensureActive()
            val results = deferreds.filter { it.isCompleted && !it.isCancelled }
                .mapNotNull { runCatching { it.await() }.getOrNull() }
            deferreds.forEach { it.cancel() }
            val histories = smartHistories()
            val rankedTcp = results.filter { it.second > 0 }
                .sortedByScore { (guid, ms) ->
                    val p = MmkvManager.decodeServerConfig(guid)
                    if (p == null) ms.toDouble()
                    else ms + disconnectPenalty(context, p) +
                        if (preferStableEnabled()) {
                            smartHistoryFor(histories, p).disconnects * 220.0
                        } else 0.0
                }
            // Pre-connect winner is proven first, even if this
            // sweep's TCP probe missed it; then the best others.
            val candidates = (listOfNotNull(
                preWinner?.let { w -> w to (results.firstOrNull { it.first == w }?.second ?: 0L) }
            ) + rankedTcp.filter { it.first != preWinner } +
                udpGuids.filter { it != preWinner }.map { it to 0L }).take(5)
            if (candidates.isEmpty()) return str(context, R.string.silco_auto_no_answer)
            val proven = mutableListOf<Pair<String, Long>>()
            var runningGuid: String? = null
            for ((guid, _) in candidates) {
                currentCoroutineContext().ensureActive()
                if (MmkvManager.decodeServerConfig(guid) == null) continue
                MmkvManager.setSelectServer(guid)
                onCandidate(guid)
                val name = MmkvManager.decodeServerConfig(guid)?.remarks.orEmpty()
                toolStatus(context, R.string.silco_auto_connecting_name, name)
                coreTouched = true
                var corePing = startCoreAndProve(context, start, timeoutMs = 6_000, probeDelayMs = 400)
                if (corePing == null && autoRetryEnabled()) {
                    currentCoroutineContext().ensureActive()
                    corePing = startCoreAndProve(context, start, timeoutMs = 6_000, probeDelayMs = 400)
                }
                currentCoroutineContext().ensureActive()
                if (corePing != null) { proven += guid to corePing; runningGuid = guid }
                else runningGuid = null
            }
            if (proven.isEmpty()) return str(context, R.string.silco_auto_no_answer)
            val ranked = proven.sortedBy { it.second }
            var winner: Pair<String, Long>? = null
            if (ranked.first().first == runningGuid) {
                winner = ranked.first()
            } else {
                for ((guid, _) in ranked) {
                    currentCoroutineContext().ensureActive()
                    if (MmkvManager.decodeServerConfig(guid) == null) continue
                    MmkvManager.setSelectServer(guid)
                    onCandidate(guid)
                    val corePing = startCoreAndProve(context, start, timeoutMs = 6_000, probeDelayMs = 400)
                    currentCoroutineContext().ensureActive()
                    if (corePing != null) { winner = guid to corePing; break }
                }
            }
            val (guid, corePing) = winner
                ?: return str(context, R.string.silco_auto_no_answer)
            currentCoroutineContext().ensureActive()
            MmkvManager.setSelectServer(guid)
            onCandidate(guid)
            connectedGuid = guid
            MmkvManager.encodeSettings("silco_last_guid", guid)
            MmkvManager.encodeSettings("silco_last_ping", corePing)
            val profile = MmkvManager.decodeServerConfig(guid)
            val name = profile?.remarks?.ifBlank { profile.server.orEmpty() }.orEmpty()
            val msg = str(context, R.string.silco_auto_connected, name, corePing)
            _status.value = Status(Lane.NONE, connected = true, message = msg, pingMs = corePing)
            persistConnected(Lane.NONE)
            startLiveMonitor(context)
            startAutoSwitchMonitor(context)
            return msg
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A throw anywhere above (MMKV, startVpn, sync) must
            // fail the tool, not crash MainActivity's launch.
            LogUtil.e(AppConfig.TAG, "SilcoConnect: one-tap failed", e)
            return str(context, R.string.silco_auto_no_answer)
        } finally {
            pingScope?.cancel()
            if (connectedGuid == null) {
                // Only tear down/restore while this tool still owns
                // the status: a manual connect/disconnect that
                // landed meanwhile owns the core and selection now.
                // A cleared status (disconnect raced the proof)
                // still needs our core stopped; a connected claim
                // or another lane's claim owns the core now.
                val otherOwnsCore = _status.value.connected ||
                    _status.value.lane != Lane.NONE || cycleActive()
                if (!otherOwnsCore) {
                    if (coreTouched) runCatching { LauncherManager.stopService(context) }
                    val restore = previousGuid.orEmpty()
                    if (MmkvManager.getSelectServer().orEmpty() != restore) {
                        runCatching { MmkvManager.setSelectServer(restore) }
                    }
                    if (_status.value.connecting) clear()
                }
            }
            _toolRunning.value = null
            toolLock.set(false)
        }
    }

    /** Reconnect last server, same lock/proof/navigation as one-tap. */
    suspend fun reconnectLast(
        context: Context, start: () -> Unit, onCandidate: (String) -> Unit
    ): String {
        if (!toolLock.compareAndSet(false, true)) {
            return str(context, R.string.silco_auto_no_answer)
        }
        registerConnectJob(currentCoroutineContext()[Job])
        _toolRunning.value = "last"
        var proven = false
        try {
            val guid = MmkvManager.decodeSettingsString("silco_last_guid")
                ?.takeIf { it.isNotBlank() }
                ?: MmkvManager.getSelectServer()?.takeIf { it.isNotBlank() }
                ?: return str(context, R.string.silco_last_none)
            val p = MmkvManager.decodeServerConfig(guid)
                ?: return str(context, R.string.silco_last_gone)
            if (!isConnectableProfile(p)) {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: last server is plain VLESS to public IP; skipped")
                return str(context, R.string.silco_auto_no_answer)
            }
            onNormalConfigConnect(context)
            MmkvManager.setSelectServer(guid)
            onCandidate(guid)
            toolStatus(context, R.string.silco_last_connecting_name, p.remarks)
            var corePing = startCoreAndProve(context, start, timeoutMs = 30_000)
            if (corePing == null && autoRetryEnabled()) {
                // Auto-retry: same config once more before giving up.
                corePing = startCoreAndProve(context, start, timeoutMs = 30_000)
            }
            corePing ?: return str(context, R.string.silco_auto_no_answer)
            proven = true
            MmkvManager.encodeSettings("silco_last_ping", corePing)
            val msg = str(context, R.string.silco_last_restored, p.remarks) +
                str(context, R.string.silco_last_ping_suffix, corePing)
            _status.value = Status(Lane.NONE, connected = true, message = msg, pingMs = corePing)
            persistConnected(Lane.NONE)
            startLiveMonitor(context)
            startAutoSwitchMonitor(context)
            return msg
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "SilcoConnect: reconnect-last failed", e)
            return str(context, R.string.silco_auto_no_answer)
        } finally {
            if (!proven && _status.value.lane == Lane.NONE &&
                _status.value.connecting && !cycleActive()
            ) clear()
            _toolRunning.value = null
            toolLock.set(false)
        }
    }


    // ── Smart Connection ─────────────────────────────────────────────────
    // Emergency -> Psiphon -> WARP -> CDN, in that order, until one gives
    // real traffic proof. Inner lanes keep their own proof gates; Smart
    // only orchestrates, frames status, and scores configs.

    @Volatile private var smartGeneration = 0
    @Volatile private var smartActive = false
    @Volatile private var smartStage: SmartScoring.Stage = SmartScoring.Stage.EMERGENCY
    private const val KEY_SMART_HISTORY = "silco_smart_history"

    /** How Smart treats the Emergency sync on this tap. */
    enum class SmartSyncMode { BLOCKING, BACKGROUND, SKIP }

    /**
     * Connect-first rule (phone log 2027-01-01 21:06): with 217
     * Emergency configs from 31 subs already present, Smart still
     * blocked ~30s on sync before connecting in ~1s. Configs
     * present = connect with them now and sync in the background
     * (throttled to one attempt per 30 min so a failing sync on a
     * weak net is not refetched on every tap). Nothing present =
     * blocking sync, there is nothing to connect with. Fresh =
     * no sync at all.
     */
    internal fun smartEmergencySyncMode(
        existingCount: Int,
        fresh: Boolean,
        lastAttemptAt: Long,
        now: Long
    ): SmartSyncMode = when {
        existingCount <= 0 -> SmartSyncMode.BLOCKING
        fresh -> SmartSyncMode.SKIP
        lastAttemptAt > 0 && now - lastAttemptAt < 30 * 60_000L ->
            SmartSyncMode.SKIP
        else -> SmartSyncMode.BACKGROUND
    }

    private const val KEY_EMERGENCY_SYNC_ATTEMPT =
        "silco_emergency_sync_attempt_at"
    private val emergencyBgScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var emergencyBgJob: Job? = null

    /**
     * Background Emergency sync for Smart connect-first. One at a
     * time; the sync itself is serialized by emergencyLock and
     * never prunes the selected config, so it can land while the
     * proven connection is already carrying traffic.
     */
    private fun launchEmergencyBackgroundSync(context: Context): Job {
        emergencyBgJob?.takeIf { it.isActive }?.let { return it }
        val appContext = context.applicationContext
        runCatching {
            MmkvManager.encodeSettings(
                KEY_EMERGENCY_SYNC_ATTEMPT, System.currentTimeMillis()
            )
        }
        LogUtil.i(
            AppConfig.TAG,
            "SilcoConnect: Smart Emergency sync in background, connecting first"
        )
        return emergencyBgScope.launch {
            // Let the connect proof (about a second on the phone)
            // use the weak link first; sync traffic follows.
            delay(3_000)
            runCatching { syncEmergency(appContext) }
                .onFailure {
                    LogUtil.w(
                        AppConfig.TAG,
                        "SilcoConnect: background Emergency sync failed: ${it.message}"
                    )
                }
        }.also { emergencyBgJob = it }
    }

    /**
     * History identity: SHA-256 over the full connection identity.
     * The old key was a 32-bit hashCode of type/host/port/network/
     * security only, so different configs on one endpoint (other
     * UUID, path, SNI, flow) shared one history and random 32-bit
     * collisions merged strangers. The credential itself is only
     * hash input, never stored.
     */
    internal fun smartKey(p: ProfileItem): String {
        val raw = p.duplicateIdentity()
            .copy(chainAfterGuid = null, chainAfterRemarks = null)
            .toString()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    /** Pre-fix key, read-only fallback so old history still counts. */
    private fun legacySmartKey(p: ProfileItem): String {
        val raw = listOf(
            p.configType.name, p.server.orEmpty().lowercase(),
            p.serverPort.orEmpty(), p.network.orEmpty().lowercase(),
            p.security.orEmpty().lowercase()
        ).joinToString("|")
        return raw.hashCode().toUInt().toString(16)
    }

    private fun smartHistoryFor(
        histories: Map<String, SmartScoring.History>, p: ProfileItem
    ): SmartScoring.History =
        histories[smartKey(p)] ?: histories[legacySmartKey(p)]
        ?: SmartScoring.History()

    private fun smartHistories(): MutableMap<String, SmartScoring.History> {
        val out = mutableMapOf<String, SmartScoring.History>()
        MmkvManager.decodeSettingsString(KEY_SMART_HISTORY).orEmpty()
            .lineSequence().mapNotNull { SmartScoring.History.parse(it) }
            .forEach { out[it.first] = it.second }
        return out
    }

    private val smartHistoryLock = Any()

    private fun recordSmart(
        p: ProfileItem, pingMs: Long? = null, success: Boolean? = null,
        disconnect: Boolean = false, speedMbps: Double? = null
    ) {
        // Read-modify-write of the whole history blob: concurrent
        // recorders (monitor + Smart + disconnect) lost updates.
        synchronized(smartHistoryLock) {
        runCatching<Unit> {
            val all = smartHistories()
            val key = smartKey(p)
            val old = all[key] ?: all[legacySmartKey(p)]
                ?: SmartScoring.History()
            // Remove-then-put moves the entry to the newest end:
            // takeLast(400) below evicts by last update, not by
            // first insertion (a frequently updated old entry used
            // to be evicted while stale new ones survived).
            all.remove(key)
            all[key] = old.copy(
                pingMs = pingMs?.takeIf { it > 0 } ?: old.pingMs,
                speedMbps = speedMbps?.takeIf { it > 0 } ?: old.speedMbps,
                successes = old.successes + if (success == true) 1 else 0,
                failures = old.failures + if (success == false) 1 else 0,
                disconnects = old.disconnects + if (disconnect) 1 else 0,
                lastSuccessAt = if (success == true) System.currentTimeMillis()
                    else old.lastSuccessAt
            )
            // Same real events feed per-config health.
            when {
                disconnect -> ConfigHealthManager.recordDisconnect(p)
                success == true -> ConfigHealthManager.recordProof(p, pingMs, true)
                success == false -> ConfigHealthManager.recordProof(p, pingMs, false)
                pingMs != null -> ConfigHealthManager.recordPing(p, pingMs)
            }
            MmkvManager.encodeSettings(
                KEY_SMART_HISTORY,
                all.entries.toList().takeLast(400).joinToString("\n") { it.value.serialize(it.key) }
            )
        }
        }
    }

    /** User disconnected a proven Smart config: stability history learns. */
    // (health recording happens inside recordSmart)
    fun recordSmartDisconnect() {
        val guid = MmkvManager.getSelectServer().orEmpty()
        val p = MmkvManager.decodeServerConfig(guid) ?: return
        // Psiphon/WARP stage wins select system profiles; their
        // disconnect must not pollute config history/health.
        if (p.systemProfile == true || isSystemLaneRemarks(p.remarks)) return
        recordSmart(p, disconnect = true)
    }

    private fun smartStatus(context: Context, stage: SmartScoring.Stage,
                            attempt: Int, total: Int, detail: String = "") {
        smartStage = stage
        _status.value = Status(
            Lane.SMART, connecting = true,
            message = SmartScoring.statusLine(stage, attempt, total, detail)
        )
        LogUtil.i(AppConfig.TAG, "SilcoConnect: ${_status.value.message}")
    }

    private fun smartSwitch(context: Context, stage: SmartScoring.Stage) {
        smartStage = stage
        persistConnecting(Lane.SMART)
        val name = when (stage) {
            SmartScoring.Stage.EMERGENCY -> "Emergency"
            SmartScoring.Stage.PSIPHON -> "Psiphon"
            SmartScoring.Stage.WARP -> "WARP"
            SmartScoring.Stage.CDN -> "CDN"
        }
        _status.value = Status(
            Lane.SMART, connecting = true,
            message = str(context, R.string.silco_smart_switching, name)
        )
        LogUtil.i(AppConfig.TAG, "SilcoConnect: Smart switching to $name")
    }

    /**
     * Rank connectable candidates by composite score after a real TCP
     * ping sweep, then prove through the core in ranked order.
     * Returns winner guid to ping, or null. [stage] frames status.
     */
    private suspend fun smartProveCandidates(
        context: Context, start: () -> Unit, onCandidate: (String) -> Unit,
        stage: SmartScoring.Stage, guids: List<String>, maxProve: Int,
        triedKeys: MutableSet<String> = mutableSetOf()
    ): Pair<String, Long>? {
        val histories = smartHistories()
        // Distinct server identities only, and never one already
        // proven dead in this Smart run: 20 subs carry the same
        // configs, and proving the identical failure 3x12s was
        // most of the 93s Smart connect (log 2026-12-29 18:56).
        // Identity is the FULL duplicateIdentity, not smartKey:
        // smartKey (type/host/port/network/security) collapsed
        // genuinely different candidates on one endpoint (other
        // UUID, path, SNI, flow), so one failure blocked them all
        // for the whole run. smartKey stays the history key only.
        val profiles = guids.mapNotNull { g ->
            MmkvManager.decodeServerConfig(g)?.takeIf { isConnectableProfile(it) }?.let { g to it }
        }.distinctBy { it.second.duplicateIdentity() }
            .filter { it.second.duplicateIdentity().toString() !in triedKeys }
        if (profiles.isEmpty()) return null

        suspend fun proveOne(
            index: Int, total: Int, guid: String, p: ProfileItem
        ): Pair<String, Long>? {
            currentCoroutineContext().ensureActive()
            if (MmkvManager.decodeServerConfig(guid) == null) return null
            triedKeys += p.duplicateIdentity().toString()
            MmkvManager.setSelectServer(guid)
            onCandidate(guid)
            smartStatus(context, stage, index, total, p.remarks)
            // Short proof: a healthy config passes in ~1-2s; a
            // dead one must not hold Smart for 12s. No same-config
            // retry here: the next distinct config is faster.
            val ping = startCoreAndProve(
                context, start, timeoutMs = 6_000, probeDelayMs = 400
            )
            currentCoroutineContext().ensureActive()
            if (ping != null) {
                recordSmart(p, pingMs = ping, success = true)
                MmkvManager.encodeSettings("silco_last_guid", guid)
                MmkvManager.encodeSettings("silco_last_ping", ping)
                return guid to ping
            }
            recordSmart(p, success = false)
            LogUtil.w(AppConfig.TAG,
                "SilcoConnect: Smart $stage candidate failed ${p.remarks}: $lastProofDetail")
            return null
        }

        // Pre-connect winner first, immediately, no sweep at all:
        // it was already TCP-proven in the background. Sweeping
        // 168 configs before touching it threw that away.
        val preWinner = if (profiles.any { it.first == peekPreConnectWinner() }) {
            consumePreConnectWinner()
        } else null
        val rest = if (preWinner != null) {
            val winner = profiles.first { it.first == preWinner }
            proveOne(1, maxProve, winner.first, winner.second)?.let { return it }
            profiles.filter { it.first != preWinner }
        } else profiles
        if (rest.isEmpty()) return null

        // Shortlist by history/stored delay first, then a bounded
        // parallel TCP sweep of at most 24 — never all 168.
        val shortlist = rest.sortedByScore { (_, p) ->
            rankingScore(context, p, smartHistoryFor(histories, p))
        }.take(24)
        val timeout = MmkvManager.decodeSettingsInt("silco_ping_timeout", 3000)
            .coerceIn(200, 1_200)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val gate = Semaphore(24)
        val deferreds = shortlist.map { (guid, p) ->
            scope.async {
                gate.withPermit {
                    val host = p.server.orEmpty().trim()
                    val port = p.serverPort?.toIntOrNull()
                    if (isUdpProfile(p)) {
                        // UDP transport: no TCP probe can reach it.
                        // Rank it by remembered ping (neutral 900
                        // when unknown) and let the core proof
                        // decide; never store a fake test delay.
                        val remembered = smartHistoryFor(histories, p).pingMs
                            .takeIf { it > 0 } ?: 900L
                        return@withPermit guid to remembered
                    }
                    val v = if (host.isEmpty() || port == null || port !in 1..65535) -1L
                        else SpeedtestManager.socketConnectTime(host, port, timeout)
                            .let { if (it == 0L) 1L else it }
                    // TCP sweep ranks candidates; green ping is
                    // stored only from the real core proof.
                    guid to v
                }
            }
        }
        val pings = try {
            val deadline = System.currentTimeMillis() + 4_000
            while (System.currentTimeMillis() < deadline && deferreds.any { !it.isCompleted }) {
                currentCoroutineContext().ensureActive(); delay(100)
            }
            deferreds.filter { it.isCompleted && !it.isCancelled }
                .mapNotNull { runCatching { it.await() }.getOrNull() }.toMap()
        } finally {
            scope.cancel()
        }
        val reachable = shortlist.filter { (pings[it.first] ?: -1) > 0 }
        if (reachable.isEmpty()) return null
        val ranked = reachable.sortedByScore { (guid, p) ->
            val h = smartHistoryFor(histories, p)
            rankingScore(context, p, h.copy(pingMs = pings[guid] ?: h.pingMs))
        }.take(maxProve)
        ranked.forEachIndexed { index, (guid, p) ->
            proveOne(index + 1, ranked.size, guid, p)?.let { return it }
        }
        return null
    }

    suspend fun connectSmart(
        context: Context, start: () -> Unit, onCandidate: (String) -> Unit
    ): String {
        if (!toolLock.compareAndSet(false, true)) {
            return str(context, R.string.silco_smart_failed)
        }
        registerConnectJob(currentCoroutineContext()[Job])
        _toolRunning.value = "smart"
        val generation = ++smartGeneration
        smartActive = true
        setMode(Mode.SMART)
        beginConnecting(context, Lane.SMART)
        // Frame inner Psiphon/WARP status into Smart live, and keep the
        // persisted mode SMART while inner lanes claim their own.
        val frameScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val frameJob = frameScope.launch {
            status.collect { st ->
                if (!smartActive || generation != smartGeneration) return@collect
                if (_mode.value != Mode.SMART) setMode(Mode.SMART)
                // A delayed collect must not overwrite a disconnect
                // clear() or the Smart win claim that landed after
                // this snapshot was emitted.
                if ((st.lane == Lane.PSIPHON || st.lane == Lane.WARP) &&
                    _status.value.lane == st.lane
                ) {
                    val stage = if (st.lane == Lane.PSIPHON)
                        SmartScoring.Stage.PSIPHON else SmartScoring.Stage.WARP
                    smartStage = stage
                    _status.value = Status(
                        Lane.SMART, connecting = st.connecting,
                        connected = st.connected,
                        message = SmartScoring.smartFrame(stage, st.message),
                        countryCode = st.countryCode, pingMs = st.pingMs, countryName = st.countryName
                    )
                }
            }
        }
        fun alive() = generation == smartGeneration && smartActive
        try {
            for (stage in SmartScoring.STAGE_ORDER) {
                currentCoroutineContext().ensureActive()
                if (!alive()) return str(context, R.string.silco_smart_failed)
                smartSwitch(context, stage)
                var wonPing = 0L
                val won: String? = when (stage) {
                    SmartScoring.Stage.EMERGENCY -> {
                        // Subscriptions one by one (Alireza 2026-12-29):
                        // test -> sort -> connect inside ONE sub; if that
                        // sub gives no traffic, move to the NEXT sub.
                        // Never test every config in the app at once,
                        // and Psiphon/WARP stay last. Emergency first.
                        onNormalConfigConnect(context)
                        val existingEmergencyId = MmkvManager
                            .decodeSubscriptions()
                            .firstOrNull {
                                it.subscription.remarks == EMERGENCY_NAME
                            }?.guid
                        val existingCount = existingEmergencyId?.let {
                            MmkvManager.decodeServerList(it).size
                        } ?: 0
                        if (existingCount == 0) {
                            _status.value = Status(
                                Lane.SMART, connecting = true,
                                message = str(context, R.string.silco_smart_adding_emergency)
                            )
                            LogUtil.i(AppConfig.TAG,
                                "SilcoConnect: Smart adding Emergency servers (none present)")
                            cleanupReadySubs()
                        }
                        // Connect-first: configs present means the
                        // sync runs in the background and the proven
                        // configs connect now (30s sync block before
                        // a 1s connect, log 2027-01-01 21:06). Only
                        // an empty Emergency syncs blocking.
                        val lastSyncAttempt = runCatching {
                            MmkvManager.decodeSettingsLong(
                                KEY_EMERGENCY_SYNC_ATTEMPT, 0L
                            )
                        }.getOrDefault(0L)
                        val syncMode = smartEmergencySyncMode(
                            existingCount, emergencyFresh(),
                            lastSyncAttempt, System.currentTimeMillis()
                        )
                        var backgroundSync: Job? = null
                        when (syncMode) {
                            SmartSyncMode.BLOCKING -> {
                                LogUtil.i(AppConfig.TAG,
                                    "SilcoConnect: Smart checking Emergency for updates ($existingCount present)")
                                syncEmergency(context)
                            }
                            SmartSyncMode.BACKGROUND -> {
                                LogUtil.i(AppConfig.TAG,
                                    "SilcoConnect: Smart Emergency $existingCount present, " +
                                        "connecting first, sync in background")
                                backgroundSync =
                                    launchEmergencyBackgroundSync(context)
                            }
                            SmartSyncMode.SKIP -> LogUtil.i(AppConfig.TAG,
                                "SilcoConnect: Smart Emergency fresh/recent " +
                                    "($existingCount present), sync skipped")
                        }
                        currentCoroutineContext().ensureActive()
                        // One proof per distinct server identity in
                        // the whole Smart run: the same config in
                        // 20 subs must not burn 3x12s proving the
                        // identical failure (log 2026-12-29 18:56).
                        val smartTriedKeys = mutableSetOf<String>()
                        suspend fun tryEmergencySubs(): String? {
                        val subs = MmkvManager.decodeSubscriptions()
                            .sortedBy {
                                if (it.subscription.remarks == EMERGENCY_NAME) 0 else 1
                            }
                        var smartWon: String? = null
                        for (sub in subs) {
                            currentCoroutineContext().ensureActive()
                            if (!alive()) break
                            val guids = MmkvManager.decodeServerList(sub.guid)
                                .filter { guid ->
                                    MmkvManager.decodeServerConfig(guid)
                                        ?.systemProfile != true
                                }
                            if (guids.isEmpty()) continue
                            val subName = sub.subscription.remarks
                                .ifBlank { "Subscription" }
                            LogUtil.i(AppConfig.TAG,
                                "SilcoConnect: Smart testing subscription " +
                                    "$subName (${guids.size} configs)")
                            _status.value = Status(
                                Lane.SMART, connecting = true,
                                message = str(
                                    context, R.string.silco_smart_switching, subName
                                )
                            )
                            val result = smartProveCandidates(
                                context, start, onCandidate, stage, guids, 3,
                                smartTriedKeys
                            )
                            if (result != null) {
                                val (guid, ping) = result
                                wonPing = ping
                                val name = MmkvManager.decodeServerConfig(guid)
                                    ?.remarks.orEmpty()
                                smartWon = str(
                                    context, R.string.silco_smart_connected,
                                    subName, "$name - ${ping}ms"
                                )
                                break
                            }
                            LogUtil.w(AppConfig.TAG,
                                "SilcoConnect: Smart subscription $subName " +
                                    "gave no traffic, next subscription")
                            runCatching { LauncherManager.stopService(context) }
                        }
                        return smartWon
                        }
                        var emergencyWon = tryEmergencySubs()
                        if (emergencyWon == null && backgroundSync != null &&
                            alive()
                        ) {
                            // Existing configs all dead: the
                            // background sync may already carry
                            // fresh ones. Wait for it (bounded),
                            // then one more Emergency pass before
                            // Psiphon. Identities already proven
                            // dead stay skipped via smartTriedKeys.
                            val synced = kotlinx.coroutines.withTimeoutOrNull(
                                25_000
                            ) {
                                backgroundSync.join()
                                true
                            } ?: false
                            currentCoroutineContext().ensureActive()
                            if (synced && alive()) {
                                LogUtil.i(AppConfig.TAG,
                                    "SilcoConnect: Smart Emergency retrying after background sync")
                                emergencyWon = tryEmergencySubs()
                            }
                        }
                        emergencyWon
                    }
                    SmartScoring.Stage.PSIPHON -> {
                        val msg = connectPsiphon(context, start)
                        if (alive() && _status.value.connected) msg else null
                    }
                    SmartScoring.Stage.WARP -> {
                        val msg = connectWarp(context, start, preserveSmart = true)
                        if (alive() && _status.value.connected) msg else null
                    }
                    SmartScoring.Stage.CDN -> {
                        // CDN fronting leased for this stage only:
                        // the persisted user toggle is never flipped
                        // (a mid-stage user toggle or process death
                        // used to be clobbered / left fronting on).
                        val wasEnabled = SilcoCdnFronting.storedEnabled()
                        SilcoCdnFronting.acquireSmartLease()
                        var cdnWon = false
                        try {
                            val guids = SilcoCdnFronting.eligibleProfiles().map { it.first }
                            val cdnResult = smartProveCandidates(context, start, onCandidate, stage, guids, 5)
                            cdnWon = cdnResult != null
                            cdnResult
                                ?.let { (guid, ping) ->
                                    wonPing = ping
                                    val name = MmkvManager.decodeServerConfig(guid)?.remarks.orEmpty()
                                    str(context, R.string.silco_smart_connected,
                                        "CDN", "$name - ${ping}ms")
                                }
                        } finally {
                            SilcoCdnFronting.releaseSmartLease()
                            if (!wasEnabled && cdnWon) {
                                // Winner needs fronting to keep working; keep on.
                                SilcoCdnFronting.setEnabled(true)
                                LogUtil.i(AppConfig.TAG,
                                    "SilcoConnect: Smart CDN won, CDN fronting stays on")
                            }
                        }
                    }
                }
                if (won != null && alive()) {
                    smartActive = false
                    setMode(Mode.SMART)
                    val prev = _status.value
                    val detail = prev.message
                    _status.value = Status(
                        Lane.SMART, connected = true,
                        message = if (stage == SmartScoring.Stage.PSIPHON ||
                            stage == SmartScoring.Stage.WARP) {
                            if (detail.startsWith("Smart")) detail else won
                        } else won,
                        // Keep the proven ping/country of the
                        // winning stage; dropping them blanked
                        // the widget/bar until the next probe.
                        countryCode = prev.countryCode,
                        // Emergency/CDN wins carry their proven
                        // ping in the result, not in prev (a
                        // Connecting status with ping 0).
                        pingMs = if (wonPing > 0) wonPing else prev.pingMs,
                        countryName = prev.countryName
                    )
                    persistConnected(Lane.SMART)
                    LogUtil.i(AppConfig.TAG, "SilcoConnect: Smart connected via $stage")
                    startLiveMonitor(context)
                    return _status.value.message
                }
                if (!alive()) return str(context, R.string.silco_smart_failed)
                LogUtil.w(AppConfig.TAG, "SilcoConnect: Smart stage $stage gave no traffic, switching")
                // Clean slate before next stage.
                runCatching { LauncherManager.stopService(context) }
                if (stage == SmartScoring.Stage.PSIPHON) runCatching { PsiphonManager.stop() }
                if (stage == SmartScoring.Stage.WARP) {
                    AetherCore.onTunnelDied = null
                    runCatching { AetherCore.stop() }
                }
            }
            val msg = str(context, R.string.silco_smart_failed)
            persistDisconnected()
            runCatching {
                com.v2ray.ang.receiver.WidgetProvider.refreshAll(
                    context, com.v2ray.ang.receiver.SilcoWidgetState.OFF
                )
            }
            _status.value = Status(Lane.SMART, message = msg)
            return msg
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            LogUtil.e(AppConfig.TAG, "SilcoConnect: connectSmart failed", e)
            val msg = str(context, R.string.silco_smart_failed)
            if (alive()) {
                persistDisconnected()
                _status.value = Status(Lane.SMART, message = msg)
            }
            return msg
        } finally {
            frameJob.cancel()
            if (generation == smartGeneration) smartActive = false
            _toolRunning.value = null
            toolLock.set(false)
        }
    }

    fun disconnectSmart(context: Context, sendStop: Boolean = true) {
        exitSelectedCycle(resetMode = _mode.value == Mode.DEFAULT)
        smartGeneration++
        smartActive = false
        psiGeneration++
        warpGeneration++
        // Manual disconnect is final: no auto-reconnect zombie.
        cancelWarpReconnect()
        AetherCore.onTunnelDied = null
        LogUtil.i(AppConfig.TAG, "SilcoConnect: Smart disconnect requested")
        recordSmartDisconnect()
        if (sendStop) com.v2ray.ang.helper.MessageHelper.sendMsg2Service(
            context, AppConfig.MSG_STATE_STOP, "manual"
        )
        PsiphonManager.stop()
        runCatching { AetherCore.stop() }
        clear()
    }

    fun disconnectWarp(context: Context, sendStop: Boolean = true) {
        exitSelectedCycle(resetMode = _mode.value == Mode.DEFAULT)
        warpGeneration++
        // Release the captured start callback (it closes over the
        // Activity) instead of retaining it for the process life.
        warpStartVpn = null
        // Manual disconnect is final: cancel any pending
        // auto-reconnect before it can fire.
        cancelWarpReconnect()
        AetherCore.onTunnelDied = null
        LogUtil.i(AppConfig.TAG, "SilcoConnect: WARP disconnect requested")
        AetherCore.cancel()
        if (sendStop) com.v2ray.ang.helper.MessageHelper.sendMsg2Service(
            context, AppConfig.MSG_STATE_STOP, "manual"
        )
        clear()
    }

    private data class WarpAccount(
        val privateKey: String,
        val peerPublicKey: String,
        val endpointHost: String,
        val addressV4: String,
        val addressV6: String,
        val reserved: List<Int>
    )

    private val warpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        // Whole-call cap (DNS+connect+read): per-phase timeouts alone let a
        // slow-drip response hold Emergency sync / WARP registration forever.
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    private fun warpApi(
        method: String, path: String, body: JSONObject?, token: String = "",
        userAgent: String = "okhttp/3.12.1", clientVersion: String = "a-6.10-2158"
    ): JSONObject? {
        val builder = Request.Builder()
            .url("https://api.cloudflareclient.com$path")
            .header("User-Agent", userAgent)
            .header("CF-Client-Version", clientVersion)
        if (token.isNotEmpty()) builder.header("Authorization", "Bearer $token")
        val reqBody = body?.toString()?.toRequestBody("application/json".toMediaType())
        when (method) {
            "POST" -> builder.post(reqBody ?: return null)
            "PATCH" -> builder.patch(reqBody ?: return null)
            else -> builder.get()
        }
        return try {
            warpClient.newCall(builder.build()).execute().use { res ->
                if (!res.isSuccessful) { LogUtil.w(AppConfig.TAG, "WARP api $method $path HTTP ${res.code}"); return null }
                val json = JSONObject(res.body?.string().orEmpty())
                json.optJSONObject("result") ?: json
            }
        } catch (e: Exception) {
            null
        }
    }

    /** wgcf-style free WARP registration, ported from V2rayAG warp.dart. */
    private fun registerWarp(): WarpAccount? {
        val priv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = ((priv[31].toInt() and 127) or 64).toByte()
        val pub = x25519PublicKey(priv)
        val created = warpApi(
            "POST", "/v0a2158/reg", JSONObject()
                .put("key", Base64.encodeToString(pub, Base64.NO_WRAP))
                .put("install_id", "")
                .put("fcm_token", "")
                .put("tos", Instant.now().toString())
                .put("model", "PC")
                .put("serial_number", UUID.randomUUID().toString())
                .put("locale", "en_US")
        ) ?: return null
        val id = created.optString("id")
        val token = created.optString("token")
        if (id.isEmpty() || token.isEmpty()) return null
        val enabled = warpApi("PATCH", "/v0a2158/reg/$id", JSONObject().put("warp_enabled", true), token)
            ?: return null
        val fin = warpApi("GET", "/v0a2158/reg/$id", null, token) ?: enabled
        if (fin.optBoolean("warp_enabled") != true && enabled.optBoolean("warp_enabled") != true) return null
        SilcoLaneSettings.onWarpRegistered(id, token)
        return try {
            val cfg = fin.getJSONObject("config")
            val peer = cfg.getJSONArray("peers").getJSONObject(0)
            val endpoint = peer.getJSONObject("endpoint")
            val addrs = cfg.getJSONObject("interface").getJSONObject("addresses")
            val reserved = try {
                val cid = Base64.decode(cfg.optString("client_id"), Base64.DEFAULT)
                if (cid.size >= 3) listOf(cid[0].toInt() and 0xff, cid[1].toInt() and 0xff, cid[2].toInt() and 0xff)
                else return null
            } catch (e: Exception) { return null }
            val host = endpoint.optString("v4").substringBefore(":").ifBlank { "162.159.192.1" }
            WarpAccount(
                privateKey = Base64.encodeToString(priv, Base64.NO_WRAP),
                peerPublicKey = peer.optString("public_key"),
                endpointHost = host,
                addressV4 = addrs.optString("v4").substringBefore("/"),
                addressV6 = addrs.optString("v6").substringBefore("/"),
                reserved = reserved
            ).takeIf { it.peerPublicKey.isNotBlank() && it.addressV4.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    /** RFC 7748 X25519 public key, pure Kotlin port of V2rayAG's. */
    private fun x25519PublicKey(privateKey: ByteArray): ByteArray {
        val k = privateKey.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()
        val p = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        val a24 = BigInteger.valueOf(121665)
        fun decode(b: ByteArray): BigInteger {
            var v = BigInteger.ZERO
            for (i in 31 downTo 0) v = v.shiftLeft(8) + BigInteger.valueOf(b[i].toLong() and 0xff)
            return v
        }
        val u = ByteArray(32).also { it[0] = 9 }
        val x1 = decode(u) and (BigInteger.ONE.shiftLeft(255) - BigInteger.ONE)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0
        val scalar = decode(k)
        for (t in 254 downTo 0) {
            val bit = if (scalar.testBit(t)) 1 else 0
            swap = swap xor bit
            if (swap == 1) {
                var tmp = x2; x2 = x3; x3 = tmp
                tmp = z2; z2 = z3; z3 = tmp
            }
            swap = bit
            val a = (x2 + z2).mod(p)
            val aa = (a * a).mod(p)
            val b = (x2 - z2).mod(p)
            val bb = (b * b).mod(p)
            val e = (aa - bb).mod(p)
            val c = (x3 + z3).mod(p)
            val d = (x3 - z3).mod(p)
            val da = (d * a).mod(p)
            val cb = (c * b).mod(p)
            x3 = ((da + cb) * (da + cb)).mod(p)
            z3 = (x1 * ((da - cb) * (da - cb)).mod(p)).mod(p)
            x2 = (aa * bb).mod(p)
            z2 = (e * ((aa + a24 * e).mod(p))).mod(p)
        }
        if (swap == 1) {
            var tmp = x2; x2 = x3; x3 = tmp
            tmp = z2; z2 = z3; z3 = tmp
        }
        var result = (x2 * z2.modPow(p - BigInteger.TWO, p)).mod(p)
        val out = ByteArray(32)
        for (i in 0 until 32) {
            out[i] = (result and BigInteger.valueOf(0xff)).toByte()
            result = result.shiftRight(8)
        }
        return out
    }

    // ── Emergency subscription ───────────────────────────────────────────

    /** Mother subscription in Alireza's sub repo; the app reads it live. */
    const val EMERGENCY_NAME = "Silco Emergency"

    /** First registry number of the encrypted era (43+). */
    const val EMERGENCY_FIRST_FRESH_NUMBER = 43
    const val EMERGENCY_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/sub.enc"
    const val EMERGENCY_SOURCES_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/sources.enc"
    const val EMERGENCY_REGISTRY_URL =
        "https://cdn.jsdelivr.net/gh/alireza-spec/V2rayAGsub@main/emergency-registry.enc"
    // Raw GitHub is primary: jsDelivr caches @main for hours, so a
    // renewed mother (old subs removed, new numbers added) kept
    // serving the dead old links and the new subs never arrived
    // (phone 2026-12-27: only old sub 12 remained). jsDelivr stays
    // as fallback, cache-busted.
    private const val EMERGENCY_RAW_BASE =
        "https://raw.githubusercontent.com/alireza-spec/V2rayAGsub/main/"

    /** Superscript digits for the Emergency sub number: 1 -> ¹, 100 -> ¹⁰⁰. */
    fun superscript(number: Int): String {
        val digits = charArrayOf('⁰', '¹', '²', '³', '⁴', '⁵', '⁶', '⁷', '⁸', '⁹')
        return number.coerceAtLeast(1).toString().map { digits[it - '0'] }.joinToString("")
    }

    /**
     * Emergency config naming (Alireza's rule): keep only the initial part
     * of the server name, drop a trailing provider suffix such as
     * "-refgift_290795587_1798114098", then append the bracket with the
     * sub's permanent number, e.g. "Tun PRO 🇩🇪 (SilcoNG Emergency ¹)".
     * Nothing else in the config changes.
     */
    fun emergencyRemarks(original: String, subNumber: Int): String {
        var name = original.trim()
        // Drop an earlier bracket in any form (superscript, plain digits
        // or bare) so re-syncs never stack "(SilcoNG Emergency ¹) (… ²)".
        name = name.replace(
            Regex("""\s*\(SilcoNG Emergency(?:\s*[⁰¹²³⁴⁵⁶⁷⁸⁹0-9]+)?\)\s*$"""), ""
        ).trim()
        // Provider refgift junk in every position seen in the subs:
        // "Tun PRO 🇩🇪-refgift_290795587_1798114098|2GB|29D",
        // "Tun PRO - refgift_...", "Tun PRO_refgift...", "[refgift_...]".
        // Everything from the marker on is provider data, not the name.
        name = name.replace(
            Regex("""(?i)[\s\-_|\[(]*refgift(?=[_\d\s|\])]|$).*$"""), ""
        ).trim()
        // Everything after flag/emoji + dash is provider junk
        // ("Tun PRO 🇩🇪-something|2GB|29D" -> "Tun PRO 🇩🇪").
        name = name.replace(Regex("""(?<=[^\x00-\x7F])\s*-.*$"""), "").trim()
        name = name.replace(Regex("""-[A-Za-z]+_\d+_\d+(?:\|.*)?\s*$"""), "").trim()
        // Trailing separators left by the cuts above.
        name = name.trimEnd(' ', '-', '_', '|', '·', '•', '(', '[').trim()
        if (name.isBlank()) name = "Emergency Server"
        return "$name (SilcoNG Emergency ${superscript(subNumber)})"
    }

    /** Sub number already carried by an Emergency bracket, if any. */
    internal fun emergencyBracketNumber(remarks: String): Int? {
        val match = Regex("""\(SilcoNG Emergency\s*([⁰¹²³⁴⁵⁶⁷⁸⁹0-9]+)\)\s*$""")
            .find(remarks.trim()) ?: return null
        val superscriptDigits = "⁰¹²³⁴⁵⁶⁷⁸⁹"
        val plain = match.groupValues[1].map { ch ->
            val idx = superscriptDigits.indexOf(ch)
            if (idx >= 0) '0' + idx else ch
        }.joinToString("")
        return plain.toIntOrNull()?.takeIf { it > 0 }
    }

    /** Bracket numbers present in the Emergency group (whole-sub presence). */
    internal fun emergencyPresentNumbers(remarks: List<String>): Set<Int> =
        remarks.mapNotNull { emergencyBracketNumber(it) }.toSet()

    /**
     * Whole-sub presence rule (user order 2026-12-26): a sub counts as
     * present if ANY of its configs remain (partial delete = present,
     * never re-added, no duplicates). Only wholly missing subs import.
     * Deleted everything = all missing = all import again, no limit.
     */
    internal fun emergencyMissingNumbers(
        present: Set<Int>,
        fetchedNumbers: List<Int>
    ): List<Int> = fetchedNumbers.filter { it !in present }

    /** Bracket numbers in the group that the current mother no
     *  longer carries (sub replaced/removed in the repo): their
     *  configs are pruned so only current subs remain. */
    internal fun emergencyRemovedNumbers(
        present: Set<Int>,
        currentNumbers: Collection<Int>
    ): Set<Int> = present - currentNumbers.toSet()

    /**
     * Permanent sub numbers live in emergency-registry.enc (ciphertext)
     * in the sub repo; decrypted in memory only
     * ("<number>\t<url>" per line). A link keeps its number forever; new
     * subs continue after the highest number, never restart at 1. Links
     * missing from the registry continue after the highest known number
     * in mother-file order.
     */
    private fun parseEmergencyRegistry(registryText: String?): Map<String, Int> {
        val registered = mutableMapOf<String, Int>()
        registryText?.lines()?.forEach { line ->
            val parts = line.trim().split(Regex("""\s+"""), limit = 2)
            val number = parts.getOrNull(0)?.toIntOrNull()
            val url = parts.getOrNull(1)?.trim()
            if (number != null && number > 0 && !url.isNullOrBlank()) {
                registered[url] = number
            }
        }
        return registered
    }

    /**
     * True only when the registry carries an exact, uniquely numbered
     * entry for EVERY mother link. Anything less (fetch failed, stale
     * CDN copy, a new sub not registered yet, two links sharing one
     * number) means permanent numbers cannot be trusted this sync:
     * importing would renumber/rename under invented numbers and
     * pruning would delete healthy subs, so sync must abort whole.
     */
    internal fun emergencyRegistryCoversAll(
        links: List<String>,
        registryText: String?
    ): Boolean {
        if (links.isEmpty()) return true
        if (registryText.isNullOrBlank()) return false
        val registered = parseEmergencyRegistry(registryText)
        val numbers = links.map { registered[it] ?: return false }
        return numbers.distinct().size == numbers.size
    }

    const val KEY_EMERGENCY_LOCAL_REGISTRY = "silco_emergency_local_registry"

    /**
     * Number assignment with a persisted local registry.
     * A number invented for a link the remote registry does not
     * carry yet is persisted locally and reused forever, so a
     * later partial registry (different link set/order) can never
     * renumber existing subs and prune healthy configs by their
     * old bracket. Local assignments win over a later differing
     * remote number for the same link (renaming/pruning existing
     * configs would be destructive); duplicate numbers from any
     * source never collapse two subs into one: the later link
     * gets a fresh persisted number above every known maximum.
     * Returns link -> number plus the full local registry text
     * to persist.
     */
    /** Local-registry key for a sub link: its SHA-256, never the
     *  link itself. The mother/sub links must not sit in settings
     *  (backup/export would carry them), yet numbering must stay
     *  stable per link forever. */
    internal fun emergencyLinkKey(link: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(link.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    internal fun emergencyNumbersWithLocal(
        links: List<String>,
        registryText: String?,
        localText: String?
    ): Pair<Map<String, Int>, String> {
        val registered = parseEmergencyRegistry(registryText)
        // Local entries are keyed by link hash; raw-link entries
        // from older builds are migrated to hashes on write.
        val local = mutableMapOf<String, Int>()
        parseEmergencyRegistry(localText).forEach { (key, number) ->
            local[if (key.startsWith("http")) emergencyLinkKey(key) else key] =
                number
        }
        // Fresh subs start at 43: numbers 1..42 belonged to the
        // leaked plaintext era and are never reused, even if a
        // stale registry/local entry still carries one.
        var next = maxOf(
            EMERGENCY_FIRST_FRESH_NUMBER,
            ((registered.values + local.values).maxOrNull() ?: 0) + 1
        )
        val claimed = mutableSetOf<Int>()
        val result = linkedMapOf<String, Int>()
        for (link in links) {
            val candidate = (local[emergencyLinkKey(link)] ?: registered[link])
                ?.takeIf { it >= EMERGENCY_FIRST_FRESH_NUMBER }
            val number = if (candidate != null && candidate !in claimed) {
                candidate
            } else {
                while (next in claimed) next++
                next++
            }
            claimed += number
            result[link] = number
            local[emergencyLinkKey(link)] = number
        }
        val localOut = local.entries.sortedBy { it.value }
            .joinToString("\n") { "${it.value}\t${it.key}" }
        return result to localOut
    }

    fun emergencyNumbers(links: List<String>, registryText: String?): Map<String, Int> =
        emergencyNumbersWithLocal(links, registryText, null).first

    /**
     * Rename newly imported Emergency configs. [subNumber] null =
     * direct/merged mother configs with no owning sub: they keep
     * a cleaned name with NO bracket, never the smallest real
     * sub's number (which masked them as that sub for presence,
     * pruning and dedupe).
     */
    private fun renameEmergencyConfigs(
        guid: String, beforeRemarks: Map<String, String>, subNumber: Int?
    ) {
        MmkvManager.decodeServerList(guid)
            .forEach { serverGuid ->
                val profile = MmkvManager.decodeServerConfig(serverGuid) ?: return@forEach
                // New row, or an existing unbracketed row the append
                // dedupe reused and overwrote with the raw remarks:
                // both belong to this import and take its bracket.
                // (Guid-only "new" left a merged-first row unbracketed
                // forever, so its sub counted missing every sync.)
                val isNew = beforeRemarks[serverGuid] != profile.remarks
                // Legacy rows (imported before naming, or by a generic
                // subscription update) still carry refgift junk or a
                // plain-digit bracket: clean them too, keeping the sub
                // number their bracket already carries.
                val needsClean = profile.remarks.contains("refgift", ignoreCase = true) ||
                    Regex("""\(SilcoNG Emergency\s*[0-9]+\)\s*$""").containsMatchIn(profile.remarks.trim())
                if (!isNew && !needsClean) return@forEach
                // Untouched legacy row: keep only the bracket it
                // already carries, never this import's number (its
                // owning sub is unknown; a fake bracket would mask
                // it as that sub for presence/pruning).
                val number = if (isNew) subNumber
                    else emergencyBracketNumber(profile.remarks)
                val cleaned = if (number != null) {
                    emergencyRemarks(profile.remarks, number)
                } else {
                    // Cleaned name, bracket stripped, no fake sub.
                    emergencyRemarks(profile.remarks, 1)
                        .replace(
                            Regex("""\s*\(SilcoNG Emergency[^)]*\)\s*$"""), ""
                        ).trim()
                }
                if (cleaned != profile.remarks) {
                    profile.remarks = cleaned
                    MmkvManager.encodeServerConfig(serverGuid, profile)
                }
            }
    }


    /**
     * Mother-file suffix assignment: configs of one sub share one
     * credential and land contiguously in mother order. When the
     * credential-group count exactly equals the absent-sub count,
     * groups zip to absent numbers in link order and every row
     * takes its bracket (119 suffix-less rows, phone 2026-12-31
     * 14:36). Any mismatch assigns nothing: a guessed suffix
     * blocks that sub's honest re-import.
     */
    internal fun emergencyMotherSuffixes(
        credentialsInOrder: List<String>, absentInLinkOrder: List<Int>
    ): Map<String, Int> {
        val groups = credentialsInOrder.filter { it.isNotBlank() }
            .distinct()
        if (groups.isEmpty() || groups.size != absentInLinkOrder.size) {
            return emptyMap()
        }
        return groups.zip(absentInLinkOrder).toMap()
    }

    private fun assignMotherSuffixes(
        guid: String, beforeRemarks: Map<String, String>,
        absentInLinkOrder: List<Int>
    ): Boolean {
        val rows = MmkvManager.decodeServerList(guid).mapNotNull { g ->
            MmkvManager.decodeServerConfig(g)?.let { g to it }
        }.filter { (g, profile) ->
            beforeRemarks[g] != profile.remarks &&
                emergencyBracketNumber(profile.remarks) == null
        }
        val byCredential = emergencyMotherSuffixes(
            rows.map { it.second.password.orEmpty() },
            absentInLinkOrder
        )
        if (byCredential.isEmpty()) return false
        rows.forEach { (g, profile) ->
            val number = byCredential[profile.password.orEmpty()]
                ?: return@forEach
            profile.remarks = emergencyRemarks(profile.remarks, number)
            MmkvManager.encodeServerConfig(g, profile)
        }
        LogUtil.i(AppConfig.TAG,
            "SilcoConnect: Emergency mother suffixes assigned " +
                "for subs $absentInLinkOrder")
        return true
    }

    // Serializes Emergency sync/ensure: Smart + one-tap + manual +
    // the 24h worker racing created duplicate Emergency subs and
    // interleaved import/prune/rename over the same group.
    private val emergencyLock = Any()
    // Separate brief lock for ensure: the UI's ensure must not wait
    // behind a whole 90s sync holding emergencyLock.
    private val emergencyCreateLock = Any()

    /**
     * Creates the Emergency subscription record if missing and returns its
     * GUID, without any network work, so the UI can switch to the Emergency
     * tab immediately on tap while [syncEmergency] fetches the servers.
     */
    fun ensureEmergencySubscription(): String = synchronized(emergencyCreateLock) {
        val existing = MmkvManager.decodeSubscriptions()
            .firstOrNull { it.subscription.remarks == EMERGENCY_NAME }
        if (existing != null) {
            // Preserve the stored record (usage, last-updated): rewriting
            // a fresh item every sync wiped them. Enforced in place:
            // auto-update off, and NO mother link stored on the record
            // at all — sync reads the internal constants, so no list,
            // hold menu, edit screen, export or backup can ever show
            // or copy it. Existing installs are migrated here.
            if (existing.subscription.autoUpdate ||
                existing.subscription.url.isNotEmpty()
            ) {
                existing.subscription.autoUpdate = false
                existing.subscription.url = ""
                MmkvManager.encodeSubscription(existing.guid, existing.subscription)
            }
            return@synchronized existing.guid
        }
        val guid = Utils.getUuid()
        MmkvManager.encodeSubscription(
            guid,
            SubscriptionItem(
                remarks = EMERGENCY_NAME,
                // Never stored: the mother link lives only in the
                // internal constants syncEmergency fetches.
                url = "",
                enabled = true,
                // syncEmergency is the only updater: a generic auto-update
                // would replace the renamed configs with the merged
                // file's raw refgift names and no superscript bracket.
                autoUpdate = false
            )
        )
        guid
    }

    /**
     * Dead Emergency sub decision from its Subscription-Userinfo header
     * (upload/download/total/expire). Exhausted (used >= total) or
     * expired subs are dead; missing/unknown data is NOT dead, so a
     * panel without the header never loses healthy configs.
     */
    fun emergencySubDead(userInfo: String?, nowSeconds: Long): Boolean {
        val info = com.v2ray.ang.handler.SubscriptionInfoParser.parse(
            userInfo, null, null, null
        ) ?: return false
        if (info.expireProvided && info.expire > 0 && info.expire <= nowSeconds) return true
        if (info.totalProvided && info.total > 0 &&
            info.upload + info.download >= info.total
        ) return true
        return false
    }

    /**
     * The mother subscription contains many subscription links. Every link
     * is opened and all of its configs are collected under the single
     * "Silco Emergency" subscription (10 links x 10 configs = 100 configs).
     * The mother URL is never stored on the record nor shown anywhere;
     * re-syncing re-reads the repo, so repo changes flow into the app.
     */
    /** Crash-proof entry: any failure (network, storage, parse,
     *  deleted-mid-sync, even an Error) becomes a failure message
     *  for a toast, never a crash dialog on the Update tap. */
    /** Remove EXACT duplicates inside Emergency only: same type,
     *  server, port and credential/transport fields. Same name or
     *  server with a different UUID is a different sub's quota and
     *  is always kept. The selected config is never removed. */
    internal fun dedupeEmergencyExact(guid: String): Int {
        val selected = MmkvManager.getSelectServer()
        val seen = mutableMapOf<String, String>()
        // Identities that exist WITH a sub bracket. A merged-file
        // copy carries no bracket; it is the same quota as its
        // bracketed twin, never a second one. Importing the
        // mother file on top of 133 bracketed configs inflated
        // the group to 168 (phone log 2026-12-29 18:56) because
        // the old key treated bracketed/unbracketed as distinct.
        val bracketedIdentities = mutableSetOf<String>()
        val rows = MmkvManager.decodeServerList(guid).mapNotNull { serverGuid ->
            MmkvManager.decodeServerConfig(serverGuid)?.let { serverGuid to it }
        }
        rows.forEach { (_, p) ->
            if (emergencyBracketNumber(p.remarks) != null) {
                bracketedIdentities += VeloceLogic.emergencyIdentity(p)
            }
        }
        val dupes = mutableListOf<String>()
        rows.forEach { (serverGuid, p) ->
            // Bracket number + the FULL duplicateIdentity: the
            // same config in two different subs is two quotas and
            // must survive; fields the old key omitted (alpn,
            // fingerprint, obfs, headers, chain, ...) also make
            // configs distinct. duplicateIdentity() is a data
            // class copy, so equality/hash cover every field.
            val identity = VeloceLogic.emergencyIdentity(p)
            val bracket = emergencyBracketNumber(p.remarks)
            if (bracket == null && identity in bracketedIdentities &&
                serverGuid != selected
            ) {
                dupes += serverGuid
                return@forEach
            }
            val key = (bracket?.toString() ?: "-") + "|" + identity
            val kept = seen[key]
            when {
                kept == null -> seen[key] = serverGuid
                serverGuid == selected && kept != selected -> {
                    dupes += kept
                    seen[key] = serverGuid
                }
                serverGuid != selected -> dupes += serverGuid
            }
        }
        // Safety net: cleanup must never empty the group. If a
        // future identity bug marks every row a duplicate, keep
        // the first row instead of wiping Emergency whole.
        if (dupes.size >= rows.size && rows.isNotEmpty()) {
            dupes.remove(rows.first().first)
        }
        if (dupes.isNotEmpty()) {
            MmkvManager.removeServers(dupes, guid)
            LogUtil.i(AppConfig.TAG,
                "SilcoConnect: Emergency removed ${dupes.size} exact duplicates")
        }
        return dupes.size
    }

    /** Suffix number for an unbracketed Emergency row, or null
     *  to keep it unbracketed. Only a single absent sub can be
     *  assigned honestly; guessing among several absent subs
     *  stamps the wrong suffix and blocks that sub's re-import. */
    internal fun emergencySuffixNumber(absent: Set<Int>): Int? =
        absent.singleOrNull()

    /** Every Emergency row should carry its sub suffix, but a
     *  missing suffix is NEVER a reason to delete a config.
     *  Mother-file imports land unbracketed whenever several
     *  subs are absent, and the old cleanup then removed every
     *  one of them in the same sync (133 rows 2026-12-29 22:19,
     *  then 119 rows leaving 0 total 2026-12-31 12:13).
     *  Standing rule: an empty/failed/partial sync never deletes
     *  existing Emergency configs. Unbracketed rows are kept;
     *  when their sub later fetches cleanly, the bracketed
     *  import lands and dedupe removes the unbracketed twin
     *  (proven duplicate, bracketed quota kept). */
    private fun enforceEmergencySuffix(
        guid: String, absent: Set<Int>, complete: Boolean
    ) {
        val rows = MmkvManager.decodeServerList(guid).mapNotNull { g ->
            MmkvManager.decodeServerConfig(g)?.let { g to it }
        }
        val number = emergencySuffixNumber(absent)
        var kept = 0
        rows.forEach { (g, profile) ->
            if (emergencyBracketNumber(profile.remarks) != null) {
                return@forEach
            }
            if (number != null) {
                profile.remarks =
                    emergencyRemarks(profile.remarks, number)
                MmkvManager.encodeServerConfig(g, profile)
            } else {
                kept++
            }
        }
        if (kept > 0) {
            LogUtil.i(AppConfig.TAG,
                "SilcoConnect: Emergency kept $kept suffix-less rows " +
                    "(absent $absent, complete=$complete); " +
                    "never deleted by cleanup")
        }
    }

    private const val KEY_EMERGENCY_LAST_SYNC = "silco_emergency_last_sync_at"

    private fun markEmergencySynced() {
        runCatching {
            MmkvManager.encodeSettings(
                KEY_EMERGENCY_LAST_SYNC, System.currentTimeMillis()
            )
        }
    }

    /** True when Emergency configs exist and synced recently:
     *  Smart must connect in seconds, not re-fetch 20 subs first
     *  (93s connect, phone log 2026-12-29 18:56). Manual update
     *  still always syncs. */
    fun emergencyFresh(): Boolean {
        val at = runCatching {
            MmkvManager.decodeSettingsLong(KEY_EMERGENCY_LAST_SYNC, 0L)
        }.getOrDefault(0L)
        return at > 0 && System.currentTimeMillis() - at < 3 * 60 * 60_000L
    }

    fun syncEmergency(context: Context): String = try {
        synchronized(emergencyLock) { syncEmergencyLocked(context) }
    } catch (error: Throwable) {
        LogUtil.e(AppConfig.TAG, "SilcoConnect: Emergency sync failed", error)
        runCatching { DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS) }
        runCatching { str(context, R.string.silco_emergency_none) }
            .getOrDefault("Emergency update failed")
    }

    private data class EmergencyFetch(
        val link: String,
        val text: String?,
        val dead: Boolean = false,
        val failed: Boolean = false,
        val deadlineSkipped: Boolean = false
    )

    private fun syncEmergencyLocked(context: Context): String {
        LogUtil.i(AppConfig.TAG, "SilcoConnect: Emergency sync started")
        val guid = ensureEmergencySubscription()
        // Clean earlier mother-on-top inflation first (168 rows
        // for 133 quotas, phone log 2026-12-29 21:02): loose
        // identity now matches unbracketed copies to bracketed
        // twins, so this actually reduces the group.
        dedupeEmergencyExact(guid)
        // Mother file lists the subscription links; sub.enc is the merged
        // fallback the repo workflow rebuilds every 6 hours.
        val mother = fetchMotherText("sources.enc", EMERGENCY_SOURCES_URL)
            ?: fetchMotherText("sub.enc", EMERGENCY_URL)
            ?: run {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: Emergency mother subscription fetch failed")
                DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
                return str(context, R.string.silco_emergency_mother_failed)
            }
        // Cap: a hostile/corrupt mother file must not turn sync
        // into thousands of fetches held in memory (real count: 10).
        val links = urlRegex.findAll(mother).map { it.value.trimEnd('.', ',', ')') }
            .filter { it != EMERGENCY_URL }.distinct().take(100).toList()
        val registryText = fetchMotherText("emergency-registry.enc", EMERGENCY_REGISTRY_URL)
        // Registry fetch FAILED (null/blank): numbers cannot be
        // trusted, abort whole and keep existing configs untouched.
        // Registry fetched but not covering every link (e.g. the 20
        // fresh subs replaced the old 10 on 2026-12-29): proceed.
        // Registered links keep their permanent numbers, new links
        // get fresh numbers above the registry maximum, removed
        // subs are pruned by bracket number, existing configs of
        // kept subs are never deleted.
        if (links.isNotEmpty() && registryText.isNullOrBlank()) {
            LogUtil.w(AppConfig.TAG,
                "SilcoConnect: Emergency registry fetch failed, " +
                    "sync aborted, nothing changed")
            DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
            return str(context, R.string.silco_emergency_mother_failed)
        }
        if (!emergencyRegistryCoversAll(links, registryText)) {
            LogUtil.i(AppConfig.TAG,
                "SilcoConnect: Emergency registry covers part of " +
                    "${links.size} mother links; new links get fresh numbers")
        }
        val (numbers, localRegistryOut) = emergencyNumbersWithLocal(
            links, registryText,
            MmkvManager.decodeSettingsString(KEY_EMERGENCY_LOCAL_REGISTRY)
        )
        // Persist invented numbers BEFORE any import/prune, so
        // even a crash mid-sync cannot renumber next time.
        MmkvManager.encodeSettings(KEY_EMERGENCY_LOCAL_REGISTRY, localRegistryOut)
        var total = 0
        var first = true
        // Configs written directly in the mother file, if any.
        val direct = mother.lines().filter { line ->
            listOf("vless://", "vmess://", "ss://", "trojan://", "hysteria2://", "hy2://")
                .any { line.trim().startsWith(it) }
        }
        if (direct.isNotEmpty()) {
            if (MmkvManager.decodeSubscription(guid) == null) {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: Emergency deleted mid-sync, aborting")
                return str(context, R.string.silco_emergency_none)
            }
            val before = MmkvManager.decodeServerList(guid).associateWith {
                MmkvManager.decodeServerConfig(it)?.remarks.orEmpty()
            }
            total += AngConfigManager.importBatchConfig(direct.joinToString("\n"), guid, true).first
            renameEmergencyConfigs(guid, before, null)
            first = false
        }
        // Fetch every sub first and hash the whole source. Unchanged
        // hash + configs already present = nothing to add, return at
        // once (no duplicates, no churn). Changed = import append-only;
        // append dedupe keeps existing GUIDs/pings and adds only the
        // genuinely new configs.
        val syncDeadline = System.currentTimeMillis() + 90_000
        val fetched = mutableListOf<Pair<String, String>>()
        val deadNumbers = mutableSetOf<Int>()
        val failedNumbers = mutableSetOf<Int>()
        var skippedDead = 0
        var deadlineHit = false
        // Bounded parallel fetch: 31 subs one by one took ~30s on
        // the phone; four at a time is weak-net friendly (no
        // 16/32-way burst competing with the connect itself) and
        // cuts that to roughly a quarter. Results are collected
        // in mother-link order, so numbering/import/prune logic
        // below sees exactly what the sequential fetch produced.
        fun fetchOne(link: String): EmergencyFetch {
            if (System.currentTimeMillis() > syncDeadline) {
                return EmergencyFetch(link, null, deadlineSkipped = true)
            }
            var (text, userInfo) = fetchTextWithUserInfo(link)
            if (text == null) {
                // One retry, then log by number: a silently skipped
                // sub (no. 29, phone log 2026-12-29 07:10) left
                // 19/20 subs present with no trace of the missing one.
                val retry = fetchTextWithUserInfo(link)
                text = retry.first
                userInfo = retry.second
            }
            if (text == null) {
                LogUtil.w(AppConfig.TAG,
                    "SilcoConnect: Emergency sub ${numbers[link]} fetch failed, kept for next sync")
                return EmergencyFetch(link, null, failed = true)
            }
            // All Emergency subs answer with usage headers (user
            // confirmed), so a missing header is suspicious: retry
            // once. Still missing = keep the sub (never drop healthy
            // configs on absent data) but log it, not silent health.
            if (userInfo.isNullOrBlank()) {
                val retry = fetchTextWithUserInfo(link)
                if (retry.first != null) {
                    text = retry.first
                    userInfo = retry.second
                }
                if (userInfo.isNullOrBlank()) {
                    LogUtil.w(AppConfig.TAG,
                        "SilcoConnect: Emergency sub ${numbers[link]} sent no usage header after retry, kept unchecked")
                }
            }
            // Exhausted/expired sub: its configs are never imported and
            // its existing Emergency configs are pruned below. Unknown
            // usage (no header) keeps the sub.
            if (emergencySubDead(userInfo, System.currentTimeMillis() / 1000)) {
                return EmergencyFetch(link, null, dead = true)
            }
            return EmergencyFetch(link, text)
        }
        val fetchPool = java.util.concurrent.Executors.newFixedThreadPool(4) { r ->
            Thread(r, "silco-emergency-fetch").apply { isDaemon = true }
        }
        try {
            val futures = links.map { link ->
                fetchPool.submit<EmergencyFetch> { fetchOne(link) }
            }
            for ((index, future) in futures.withIndex()) {
                val waitMs = syncDeadline - System.currentTimeMillis()
                val result = if (waitMs <= 0) null else runCatching {
                    future.get(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                }.getOrNull()
                if (result == null) {
                    // Deadline: partial result, prune guards below
                    // keep every existing config.
                    LogUtil.w(AppConfig.TAG, "SilcoConnect: Emergency sync deadline hit, returning partial result")
                    deadlineHit = true
                    futures.drop(index).forEach { it.cancel(true) }
                    break
                }
                when {
                    result.deadlineSkipped -> deadlineHit = true
                    result.failed -> numbers[result.link]?.let {
                        failedNumbers += it
                    }
                    result.dead -> {
                        skippedDead++
                        numbers[result.link]?.let { deadNumbers += it }
                    }
                    result.text != null -> fetched.add(result.link to result.text)
                }
            }
        } finally {
            fetchPool.shutdownNow()
        }
        // Deleted while fetching (up to ~90s): prune/import below
        // would resurrect the group the user just removed.
        if (MmkvManager.decodeSubscription(guid) == null) {
            LogUtil.w(AppConfig.TAG, "SilcoConnect: Emergency deleted mid-sync, aborting")
            return str(context, R.string.silco_emergency_none)
        }
        // Never prune when nothing healthy was fetched: if every
        // sub reports dead at once (provider incident / header
        // change), existing configs stay until replacements land.
        if (skippedDead > 0 && fetched.isNotEmpty()) {
            LogUtil.i(AppConfig.TAG,
                "SilcoConnect: Emergency skipped $skippedDead exhausted/expired subscriptions")
            // Prune only configs carrying a dead sub's bracket number;
            // other subs' configs, pings and favourites stay untouched.
            val selectedGuid = MmkvManager.getSelectServer()
            val deadGuids = MmkvManager.decodeServerList(guid).filter { serverGuid ->
                // Never prune the selected (possibly connected)
                // config out from under the running core.
                if (serverGuid == selectedGuid) return@filter false
                val remarks = MmkvManager.decodeServerConfig(serverGuid)?.remarks.orEmpty()
                emergencyBracketNumber(remarks) in deadNumbers
            }
            if (deadGuids.isNotEmpty()) {
                MmkvManager.removeServers(deadGuids, guid)
                LogUtil.i(AppConfig.TAG,
                    "SilcoConnect: Emergency pruned ${deadGuids.size} configs of dead subscriptions")
            }
        }
        // Never prune on an empty fetch: host down must not
        // delete existing Emergency configs. Removed-sub prune
        // also needs complete accounting (every mother link
        // fetched, dead or failed): a truncated/corrupt mother
        // list or a deadline cut must not delete healthy subs
        // that simply were not in the partial list.
        val accounted = fetched.size + skippedDead + failedNumbers.size
        if (fetched.isNotEmpty() && !deadlineHit && accounted >= links.size) run {
            val presentBefore = emergencyPresentNumbers(
                MmkvManager.decodeServerList(guid).map {
                    MmkvManager.decodeServerConfig(it)?.remarks.orEmpty()
                }
            )
            val removedNumbers = emergencyRemovedNumbers(presentBefore, numbers.values)
            if (removedNumbers.isNotEmpty()) {
                val selectedGuid = MmkvManager.getSelectServer()
                val removedGuids = MmkvManager.decodeServerList(guid).filter { serverGuid ->
                    if (serverGuid == selectedGuid) return@filter false
                    val remarks = MmkvManager.decodeServerConfig(serverGuid)?.remarks.orEmpty()
                    emergencyBracketNumber(remarks) in removedNumbers
                }
                if (removedGuids.isNotEmpty()) {
                    MmkvManager.removeServers(removedGuids, guid)
                    LogUtil.i(AppConfig.TAG,
                        "SilcoConnect: Emergency pruned ${removedGuids.size} configs " +
                            "of removed subs $removedNumbers")
                }
            }
        }
        val sourceHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest((mother + deadNumbers.sorted().joinToString(",") +
                fetched.joinToString("") { it.second })
                .toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        // Whole-sub presence: present bracket numbers are skipped
        // entirely (partial delete still counts present, so deleted
        // configs of a present sub never come back as duplicates).
        // Only wholly missing subs import. This replaces the old
        // unchanged-hash early return, which wrongly blocked
        // re-adding subs the user had deleted entirely.
        val presentNumbers = emergencyPresentNumbers(
            MmkvManager.decodeServerList(guid).map {
                MmkvManager.decodeServerConfig(it)?.remarks.orEmpty()
            }
        )
        val fetchedNumbers = fetched.map { numbers[it.first] ?: 1 }
        val missingNumbers = emergencyMissingNumbers(presentNumbers, fetchedNumbers)
        val existingCount = MmkvManager.decodeServerList(guid).size
        val absentCurrent = numbers.values.toSet() - presentNumbers
        if (missingNumbers.isEmpty() && fetched.isNotEmpty() &&
            absentCurrent.isEmpty()
        ) {
            dedupeEmergencyExact(guid)
            enforceEmergencySuffix(
                guid, absentCurrent,
                failedNumbers.isEmpty() && fetched.size >= links.size
            )
            MmkvManager.encodeSettings("silco_emergency_source_hash", sourceHash)
            LogUtil.i(AppConfig.TAG,
                "SilcoConnect: Emergency all ${fetched.size} fetched subs already present, " +
                    "$existingCount configs kept, nothing added" +
                    if (failedNumbers.isEmpty()) ""
                    else ", fetch failed for $failedNumbers")
            // Fresh only when complete: a failed sub must be
            // retried next Smart tap, not hidden for 3 hours.
            if (failedNumbers.isEmpty() && !deadlineHit) markEmergencySynced()
            DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
            return str(context, R.string.silco_no_new_configs)
        }
        LogUtil.i(AppConfig.TAG,
            "SilcoConnect: Emergency present $presentNumbers, adding missing $missingNumbers")
        for ((link, text) in fetched.filter { (numbers[it.first] ?: 1) in missingNumbers }) {
            if (MmkvManager.decodeSubscription(guid) == null) {
                LogUtil.w(AppConfig.TAG, "SilcoConnect: Emergency deleted mid-sync, aborting")
                return str(context, R.string.silco_emergency_none)
            }
            val before = MmkvManager.decodeServerList(guid).associateWith {
                MmkvManager.decodeServerConfig(it)?.remarks.orEmpty()
            }
            total += AngConfigManager.importBatchConfig(text, guid, true).first
            renameEmergencyConfigs(guid, before, numbers[link] ?: 1)
            first = false
        }
        if (fetched.isNotEmpty() || direct.isNotEmpty()) {
            MmkvManager.encodeSettings("silco_emergency_source_hash", sourceHash)
        }
        if (first) {
            // Every individual sub link failed (host down), but the
            // mother merged file (sub.enc) still carries the configs:
            // import from it instead of leaving Emergency empty.
            val merged = fetchMotherText("sub.enc", EMERGENCY_URL)
            val mergedConfigs = merged?.lines()?.filter { line ->
                listOf("vless://", "vmess://", "ss://", "trojan://", "hysteria2://", "hy2://")
                    .any { line.trim().startsWith(it) }
            }.orEmpty()
            if (mergedConfigs.isNotEmpty() &&
                MmkvManager.decodeSubscription(guid) != null
            ) {
                // Clean any earlier merged-on-top inflation first,
                // then import; dedupe after keeps only genuinely
                // new configs (missing subs), never duplicates.
                dedupeEmergencyExact(guid)
                val beforeCount = MmkvManager.decodeServerList(guid).size
                val before = MmkvManager.decodeServerList(guid).associateWith {
                    MmkvManager.decodeServerConfig(it)?.remarks.orEmpty()
                }
                AngConfigManager.importBatchConfig(
                    mergedConfigs.joinToString("\n"), guid, true
                )
                // Only genuinely new configs land (present quotas
                // resolve to their bracketed rows and are skipped
                // on write). When exactly one sub is absent, those
                // new configs are that sub's: bracket them with
                // its number so it counts present next sync
                // instead of re-importing the mother file forever.
                val absent = numbers.values.toSet() - presentNumbers
                val absentInLinkOrder = links.mapNotNull { numbers[it] }
                    .filter { it in absent }
                if (!assignMotherSuffixes(guid, before, absentInLinkOrder)) {
                    renameEmergencyConfigs(
                        guid, before, absent.singleOrNull()
                    )
                }
                dedupeEmergencyExact(guid)
                enforceEmergencySuffix(guid, absent, false)
                val count = MmkvManager.decodeServerList(guid).size
                LogUtil.i(AppConfig.TAG,
                    "SilcoConnect: Emergency mother merged file, " +
                        "added ${count - beforeCount} configs, " +
                        "$count total after dedupe, absent $absent")
                if (failedNumbers.isEmpty() && !deadlineHit) {
                    markEmergencySynced()
                }
                DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
                return if (count > 0) {
                    str(context, R.string.silco_emergency_ready, count, links.size)
                } else {
                    str(context, R.string.silco_emergency_none)
                }
            }
            // Nothing fetched (host down / all subs unreachable):
            // existing configs are NEVER deleted by an update tap.
            // A plain sub update here replaced the whole group
            // with the empty result and wiped every config.
            val kept = MmkvManager.decodeServerList(guid).size
            LogUtil.w(AppConfig.TAG,
                "SilcoConnect: Emergency fetch empty, kept $kept existing configs")
            DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
            return if (kept > 0) {
                str(context, R.string.silco_no_new_configs)
            } else {
                str(context, R.string.silco_emergency_none)
            }
        }
        dedupeEmergencyExact(guid)
        enforceEmergencySuffix(
            guid, numbers.values.toSet() - emergencyPresentNumbers(
                MmkvManager.decodeServerList(guid).map {
                    MmkvManager.decodeServerConfig(it)?.remarks.orEmpty()
                }
            ),
            failedNumbers.isEmpty() && fetched.size >= links.size
        )
        val count = MmkvManager.decodeServerList(guid).size
        LogUtil.i(
            AppConfig.TAG,
            "SilcoConnect: Emergency sync finished, $count configs, " +
                "${fetched.size}/${links.size} subs fetched" +
                if (failedNumbers.isEmpty()) "" else ", failed $failedNumbers"
        )
        if (failedNumbers.isEmpty() && !deadlineHit) markEmergencySynced()
        // Final explicit refresh so renamed configs show even if the last
        // storage write landed inside the collector's debounce window.
        DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
        return if (count > 0) str(context, R.string.silco_emergency_ready, count, links.size)
        else str(context, R.string.silco_emergency_none)
    }

    /** Capped body read: an unbounded string() on a hostile or
     *  broken endpoint is an OOM on a 4 GB phone. Real subs are
     *  far below this cap. */
    private fun readBodyCapped(res: okhttp3.Response): String? =
        res.body?.let { res.peekBody(10L * 1024 * 1024).string() }

    /** Body + Subscription-Userinfo header of one Emergency sub link. */
    private fun fetchTextWithUserInfo(url: String): Pair<String?, String?> = try {
        warpClient.newCall(
            Request.Builder().url(url).header("User-Agent", "SilcoNG").build()
        ).execute().use { res ->
            if (res.isSuccessful) readBodyCapped(res) to res.header("Subscription-Userinfo")
            else null to null
        }
    } catch (e: Exception) {
        null to null
    }

    private fun fetchText(url: String): String? = try {
        warpClient.newCall(
            Request.Builder().url(url).header("User-Agent", "SilcoNG")
                .header("Cache-Control", "no-cache").build()
        ).execute().use { res -> if (res.isSuccessful) readBodyCapped(res) else null }
    } catch (e: Exception) {
        null
    }

    /** Mother/registry fetch: raw GitHub first (no CDN cache),
     *  jsDelivr cache-busted as fallback. The repo carries only
     *  AES-GCM ciphertext (.enc); each mirror's body is decrypted
     *  in memory and a plaintext/legacy or tampered body is
     *  rejected, then the next mirror is tried. There is NO
     *  plaintext fallback: both mirrors failing keeps the
     *  existing Emergency configs untouched. */
    private fun fetchMotherText(file: String, cdnUrl: String): String? {
        val logical = when (file) {
            "sources.enc" -> "sources"
            "sub.enc" -> "sub"
            "emergency-registry.enc" -> "registry"
            else -> return null
        }
        val bust = System.currentTimeMillis()
        return EmergencyCrypto.decrypt(
            logical, fetchText("$EMERGENCY_RAW_BASE$file?t=$bust")
        ) ?: EmergencyCrypto.decrypt(
            logical, fetchText("$cdnUrl?t=$bust")
        )
    }

    /** Removes the retired SilcoNG ready subscriptions; Emergency replaces them. */
    fun cleanupReadySubs() {
        // Legacy subscription names as stored by v1.0.0; data match, not UI text.
        val names = setOf("SilcoNG آماده ۱", "SilcoNG آماده ۲", "SilcoNG آماده ۳")
        val urls = setOf(
            "https://cdn.jsdelivr.net/gh/morpheusadam/free-vpn@main/best.txt",
            "https://cdn.jsdelivr.net/gh/MatinGhanbari/v2ray-configs@main/subscription/v2ray/super-sub.txt",
            "https://cdn.jsdelivr.net/gh/ebrasha/free-v2ray-public-list@main/vless_configs.txt",
            "https://raw.githubusercontent.com/morpheusadam/free-vpn/main/best.txt",
            "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscription/v2ray/super-sub.txt",
            "https://raw.githubusercontent.com/ebrasha/free-v2ray-public-list/main/vless_configs.txt"
        )
        MmkvManager.decodeSubscriptions()
            .filter { it.subscription.remarks in names || it.subscription.url in urls }
            .forEach { MmkvManager.removeSubscription(it.guid) }
        removeKeylessWarpProfiles()
    }

    /** MahsaNG "Create new": register a fresh WARP identity into the
     *  locked profile without connecting. Blocking; call off-main. */
    fun createWarpIdentity(): Boolean {
        val account = registerWarp() ?: return false
        val existing = MmkvManager.decodeAllServerList().firstOrNull {
            MmkvManager.decodeServerConfig(it)?.remarks == WARP_REMARKS
        }
        val profile = ProfileItem(configType = EConfigType.WIREGUARD).apply {
            remarks = WARP_REMARKS
            systemProfile = true
            server = account.endpointHost
            serverPort = "2408"
            secretKey = account.privateKey
            publicKey = account.peerPublicKey
            localAddress = listOfNotNull(
                account.addressV4.takeIf { it.isNotBlank() }?.plus("/32"),
                account.addressV6.takeIf { it.isNotBlank() }?.plus("/128")
            ).joinToString(",")
            reserved = account.reserved.joinToString(",")
            mtu = 1280
        }
        val guid = if (existing != null) {
            MmkvManager.encodeServerConfig(existing, profile); existing
        } else MmkvManager.encodeServerConfig("", profile)
        SilcoLaneSettings.applyWarpSettings(guid)
        return true
    }

    /** v1.0.0 left a keyless MASQUE "SilcoNG WARP" profile that could never
     *  connect; delete it so only the real registered WireGuard one remains. */
    fun removeKeylessWarpProfiles() {
        MmkvManager.decodeAllServerList()
            .filter { guid ->
                val profile = MmkvManager.decodeServerConfig(guid)
                profile?.remarks == WARP_REMARKS &&
                    (profile.configType != EConfigType.WIREGUARD || profile.secretKey.isNullOrBlank())
            }
            .forEach { MmkvManager.removeServer(it, force = true) }
    }

    // ── Subscription import helpers ──────────────────────────────────────

    private val urlRegex = Regex("""https?://[^\s"'<>]+""")

    /** Detects subscription links in pasted text; one sub per link.
     *  Only the newly added subscriptions are fetched (in parallel,
     *  commits serialized in AngConfigManager); existing subs are
     *  never refetched by an import. */
    fun importSubscriptionLinks(text: String): Int {
        val links = urlRegex.findAll(text)
            .map { Utils.cleanSubscriptionUrl(it.value.trimEnd('.', ',', ')')) }
            .distinct().toList()
        val existing = MmkvManager.decodeSubscriptions()
            .map { Utils.cleanSubscriptionUrl(it.subscription.url) }.toSet()
        val added = mutableListOf<SubscriptionCache>()
        for (link in links) {
            if (link in existing) continue
            // Remarks carry the host only, never the full link.
            val name = try {
                java.net.URI(link).host ?: "import sub"
            } catch (e: Exception) { "import sub" }
            val item = SubscriptionItem(
                remarks = name, url = link, enabled = true, autoUpdate = true
            )
            val guid = Utils.getUuid()
            MmkvManager.encodeSubscription(guid, item)
            added.add(SubscriptionCache(guid, item))
        }
        LogUtil.i(AppConfig.TAG, "SilcoConnect: imported ${added.size} subscription links")
        if (added.isNotEmpty()) AngConfigManager.updateConfigViaSubs(added)
        DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
        return added.size
    }

    fun createSubscriptionProfile(name: String, rawUrl: String): Boolean {
        val url = Utils.cleanSubscriptionUrl(rawUrl)
        if (name.isBlank() || !url.startsWith("http")) return false
        val item = SubscriptionItem(
            remarks = name.trim(), url = url, enabled = true, autoUpdate = true
        )
        val guid = Utils.getUuid()
        MmkvManager.encodeSubscription(guid, item)
        LogUtil.i(AppConfig.TAG, "SilcoConnect: subscription profile created")
        // Fetch only this new subscription, not every existing one.
        AngConfigManager.updateConfigViaSubs(listOf(SubscriptionCache(guid, item)))
        DataChangeBus.notify(DataChangeBus.Reason.SUBSCRIPTIONS)
        return true
    }

    private fun selectProfile(type: EConfigType, remarks: String, server: String, port: String) {
        val existing = MmkvManager.decodeAllServerList().firstOrNull {
            MmkvManager.decodeServerConfig(it)?.remarks == remarks
        }
        // Always rewrite: a stale profile from an older build (wrong port,
        // wrong type, leftover credentials) must never be reused as-is.
        val profile = (existing?.let { MmkvManager.decodeServerConfig(it) }
            ?: ProfileItem(configType = type)).apply {
            this.remarks = remarks
            this.systemProfile = remarks in MmkvManager.SYSTEM_REMARKS
            this.server = server
            this.serverPort = port
            this.username = null
            this.password = null
        }
        val guid = if (existing != null && profile.configType == type) {
            MmkvManager.encodeServerConfig(existing, profile)
            existing
        } else {
            if (existing != null) MmkvManager.removeServer(existing, force = true)
            MmkvManager.encodeServerConfig("", profile.copy(configType = type))
        }
        MmkvManager.setSelectServer(guid)
    }

    const val PSIPHON_REMARKS = "SilcoNG Psiphon"
    const val WARP_REMARKS = "SilcoNG WARP"
    const val WARP_MASQUE_REMARKS = "SilcoNG WARP MASQUE"
    /** Aether SOCKS profile, separate from the WG WARP identity. */
    const val AETHER_REMARKS = "SilcoNG WARP Aether"
    private const val KEY_WARP_MASQUE_HOST = "silco_warp_masque_host"
}
