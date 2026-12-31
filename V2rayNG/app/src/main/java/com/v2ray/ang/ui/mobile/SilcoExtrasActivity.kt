package com.v2ray.ang.ui.mobile

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.core.PsiphonManager
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.DataChangeBus
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.FlagImage
import com.v2ray.ang.ui.mobile.compose.SettingsListItem
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.QRCodeDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.io.encoding.Base64

/**
 * SilcoNG extras: one-tap auto connect, WARP / Psiphon / Emergency screens
 * and the Tools screen. Tools are grouped into collapsible sections in the
 * same style as the v2rayNG settings screen; every tool shows its own busy
 * state and its result inline under the tool, with the latest status pinned
 * at the top. Core/engine untouched.
 */
class SilcoExtrasActivity : BaseComponentActivity() {

    private val vpnPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { if (it.resultCode == RESULT_OK) LauncherManager.startService(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    private fun startVpn() {
        runCatching {
            val intent = VpnService.prepare(this)
            if (intent == null) LauncherManager.startService(this) else vpnPermission.launch(intent)
        }
    }

    /**
     * Connect belongs on the main screen, not in settings: claim the lane
     * as connecting synchronously so main's first frame already shows
     * Connecting, hand the lane back as the activity result and close.
     * MainActivity owns the attempt itself (VPN permission, duplicate
     * guard). Already connecting/connected on this lane: just go to main
     * and show that state, never reset the claim. Another lane connecting
     * owns the main screen; its claim is left untouched.
     */
    /** One-tap/Reconnect belong on main too: it navigates to the target
     *  subscription tab, shows the config + live status with Cancel. */
    private fun requestToolOnMain(tool: String) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_CONNECT_TOOL, tool))
        finish()
    }

    private fun requestConnectOnMain(lane: SilcoConnect.Lane) {
        val status = SilcoConnect.status.value
        if (!status.connecting && !(status.connected && status.lane == lane)) {
            SilcoConnect.beginConnecting(this, lane)
        }
        setResult(RESULT_OK, Intent().putExtra(EXTRA_CONNECT_LANE, lane.name))
        finish()
    }

    @Composable
    override fun ScreenContent() {
        val scope = rememberCoroutineScope()
        var status by rememberSaveable { mutableStateOf("") }
        // Top status notice in every section fades on its
        // own after 10 seconds (a newer status restarts it).
        LaunchedEffect(status) {
            if (status.isNotEmpty()) {
                delay(10_000)
                status = ""
            }
        }
        val section = intent?.getStringExtra(EXTRA_SECTION) ?: SECTION_TOOLS
        // Header icons, each scoped to its own section only:
        // Psiphon / WARP search + reset, CDN reset only,
        // Tools search only (never a reset).
        val laneScope = when (section) {
            SECTION_PSIPHON -> SilcoLaneSearch.Scope.PSIPHON
            SECTION_WARP -> SilcoLaneSearch.Scope.WARP
            SECTION_CDN -> SilcoLaneSearch.Scope.CDN
            else -> SilcoLaneSearch.Scope.TOOLS
        }
        var laneSearchActive by rememberSaveable { mutableStateOf(false) }
        var laneSearchQuery by rememberSaveable { mutableStateOf("") }
        var showLaneResetConfirm by rememberSaveable { mutableStateOf(false) }
        var laneResetTick by rememberSaveable { mutableIntStateOf(0) }
        var autoOpen by remember { mutableStateOf(MmkvManager.decodeSettingsBool(KEY_AUTO_OPEN, false)) }
        var pingTimeout by rememberSaveable {
            mutableIntStateOf(
                MmkvManager.decodeSettingsInt(KEY_PING_TIMEOUT, 3000)
                    .let { if (it in TIMEOUT_OPTIONS) it else 3000 }
            )
        }
        var pingSamples by rememberSaveable {
            mutableIntStateOf(MmkvManager.decodeSettingsInt(KEY_PING_SAMPLES, 1).coerceIn(1, 3))
        }
        // Per-tool state: one tool running never greys out the others, and
        // each result stays visible inline under its own tool.
        val busyTools = remember { mutableStateMapOf<String, Boolean>() }
        // Stored job per running tool so a running tool can be cancelled
        // (one-tap auto connect); removed in runTool's finally.
        val toolJobs = remember { mutableMapOf<String, Job>() }
        val results = remember { mutableStateMapOf<String, String>() }
        fun isBusy(id: String) = busyTools[id] == true

        var textInput by rememberSaveable { mutableStateOf("") }
        var portInput by rememberSaveable { mutableStateOf("") }
        var domainInput by rememberSaveable { mutableStateOf("") }
        var hostInput by rememberSaveable { mutableStateOf("") }
        var locationInput by rememberSaveable { mutableStateOf("") }
        var vlessInput by rememberSaveable { mutableStateOf("") }
        var extractInput by rememberSaveable { mutableStateOf("") }
        var downloadInput by rememberSaveable { mutableStateOf("") }
        var hunterInput by rememberSaveable { mutableStateOf("") }
        var echInput by rememberSaveable { mutableStateOf("") }
        // WireGuard text holds a private key: never in saved state.
        var wgInput by remember { mutableStateOf("") }
        var wgPendingSave by remember { mutableStateOf<String?>(null) }
        var ovpnInput by remember { mutableStateOf("") }
        var ovpnPendingSave by remember { mutableStateOf<String?>(null) }
        var subLinkName by remember { mutableStateOf("") }
        var subLinkInput by remember { mutableStateOf("") }
        var qrBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
        var qrInput by rememberSaveable { mutableStateOf("") }

        var connectionExpanded by rememberSaveable { mutableStateOf(false) }
        var networkExpanded by rememberSaveable { mutableStateOf(false) }
        var textExpanded by rememberSaveable { mutableStateOf(false) }
        var qrExpanded by rememberSaveable { mutableStateOf(false) }
        var configExpanded by rememberSaveable { mutableStateOf(false) }
        var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }

        /**
         * Runs one tool with its own busy flag and a hard time bound, so no
         * tool can leave the screen stuck. [alsoBusy] marks tools that must
         * not run at the same time (the two connect actions). The result is
         * stored inline under the tool and mirrored to the status at the top.
         */
        fun runTool(
            id: String,
            titleRes: Int,
            timeoutMs: Long,
            alsoBusy: List<String> = emptyList(),
            block: suspend () -> String
        ) {
            if (isBusy(id)) return
            val keys = listOf(id) + alsoBusy
            keys.forEach { busyTools[it] = true }
            status = getString(R.string.silco_tool_running, getString(titleRes))
            val job = scope.launch {
                try {
                    val result = withTimeoutOrNull(timeoutMs) {
                        withContext(Dispatchers.IO) {
                            runCatching { block() }.getOrElse { e ->
                                // A timeout must stay a timeout, not become
                                // a generic error string.
                                if (e is CancellationException) throw e
                                LogUtil.e(AppConfig.TAG, "SilcoExtras tool $id failed", e)
                                getString(
                                    R.string.silco_error_detail,
                                    e.message ?: e.javaClass.simpleName
                                )
                            }
                        }
                    } ?: getString(R.string.silco_tool_timeout, getString(titleRes))
                    results[id] = result
                    status = result
                } catch (e: CancellationException) {
                    // User cancel (or leaving the screen): never leave the
                    // pinned status stuck on "running". Selection/core
                    // cleanup for auto connect lives in autoConnect's
                    // own finally.
                    val cancelled = getString(R.string.silco_cancel)
                    results[id] = cancelled
                    status = cancelled
                    throw e
                } finally {
                    keys.forEach { busyTools[it] = false }
                    if (toolJobs[id] == coroutineContext[Job]) toolJobs.remove(id)
                }
            }
            toolJobs[id] = job
        }

        fun cancelTool(id: String) {
            toolJobs[id]?.cancel()
        }

        // QR -> text: pick a QR image from gallery/files, decode it
        // off the main thread, show the extracted text inline.
        val qrImagePicker = rememberLauncherForActivityResult(
            ActivityResultContracts.GetContent()
        ) { uri: Uri? ->
            if (uri != null) {
                runTool("qrdec", R.string.silco_tool_qr_decode, 30_000) {
                    decodeQrImage(uri)
                }
            }
        }

        fun wgInvalid(error: SilcoWireGuardConvert.Error): String = getString(
            R.string.silco_tool_wg_invalid,
            getString(
                when (error) {
                    SilcoWireGuardConvert.Error.EMPTY -> R.string.silco_tool_wg_err_empty
                    SilcoWireGuardConvert.Error.FORMAT -> R.string.silco_tool_wg_err_format
                    SilcoWireGuardConvert.Error.INTERFACE -> R.string.silco_tool_wg_err_interface
                    SilcoWireGuardConvert.Error.PEER -> R.string.silco_tool_wg_err_peer
                    SilcoWireGuardConvert.Error.KEY -> R.string.silco_tool_wg_err_key
                }
            )
        )

        // WireGuard .conf -> exact text: bytes decoded as strict
        // UTF-8 and shown/copied unchanged (no trim or rewrite),
        // so text -> .conf later returns the identical file.
        val wgFilePicker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri: Uri? ->
            if (uri != null) {
                results.remove("wgsave")
                runTool("wgfile", R.string.silco_tool_wg, 30_000) {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("open failed")
                    val text = bytes.toString(Charsets.UTF_8)
                    // Strict: re-encoding must reproduce the file
                    // bytes exactly, else it was not UTF-8 text.
                    if (!text.toByteArray(Charsets.UTF_8).contentEquals(bytes)) {
                        wgInvalid(SilcoWireGuardConvert.Error.FORMAT)
                    } else {
                        SilcoWireGuardConvert.validate(text)?.let { wgInvalid(it) } ?: text
                    }
                }
            }
        }
        // WireGuard text -> .conf download via SAF: the pasted
        // text is written byte for byte, nothing added.
        val wgSaveLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { uri: Uri? ->
            val text = wgPendingSave
            wgPendingSave = null
            if (uri != null && text != null) {
                runTool("wgsave", R.string.silco_tool_wg_download, 30_000) {
                    val out = contentResolver.openOutputStream(uri, "wt")
                        ?: throw IllegalStateException("open failed")
                    out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    getString(R.string.silco_tool_wg_saved)
                }
            }
        }

        fun ovpnInvalid(error: SilcoOpenVpnConvert.Error): String = getString(
            R.string.silco_tool_ovpn_invalid,
            getString(
                when (error) {
                    SilcoOpenVpnConvert.Error.EMPTY -> R.string.silco_tool_wg_err_empty
                    SilcoOpenVpnConvert.Error.FORMAT -> R.string.silco_tool_wg_err_format
                    SilcoOpenVpnConvert.Error.REMOTE -> R.string.silco_tool_ovpn_err_remote
                    SilcoOpenVpnConvert.Error.BLOCK -> R.string.silco_tool_ovpn_err_block
                }
            )
        )

        // OpenVPN .ovpn -> exact text: bytes decoded as strict
        // UTF-8 and shown/copied unchanged (no trim or rewrite),
        // so text -> .ovpn later returns the identical file.
        val ovpnFilePicker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri: Uri? ->
            if (uri != null) {
                results.remove("ovpnsave")
                runTool("ovpnfile", R.string.silco_tool_ovpn, 30_000) {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("open failed")
                    val text = bytes.toString(Charsets.UTF_8)
                    // Strict: re-encoding must reproduce the file
                    // bytes exactly, else it was not UTF-8 text.
                    if (!text.toByteArray(Charsets.UTF_8).contentEquals(bytes)) {
                        ovpnInvalid(SilcoOpenVpnConvert.Error.FORMAT)
                    } else {
                        SilcoOpenVpnConvert.validate(text)?.let { ovpnInvalid(it) } ?: text
                    }
                }
            }
        }
        // OpenVPN text -> .ovpn download via SAF: the pasted
        // text is written byte for byte, nothing added.
        val ovpnSaveLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { uri: Uri? ->
            val text = ovpnPendingSave
            ovpnPendingSave = null
            if (uri != null && text != null) {
                runTool("ovpnsave", R.string.silco_tool_ovpn_download, 30_000) {
                    val out = contentResolver.openOutputStream(uri, "wt")
                        ?: throw IllegalStateException("open failed")
                    out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    getString(R.string.silco_tool_ovpn_saved)
                }
            }
        }

        Scaffold(
            topBar = {
                AppTopBar(
                    title = stringResource(
                        when (section) {
                            SECTION_WARP -> R.string.silco_warp_title
                            SECTION_PSIPHON -> R.string.silco_psiphon_title
                            SECTION_CDN -> R.string.silco_cdn_title
                            else -> R.string.silco_extras_title
                        }
                    ),
                    onBackClick = { finish() },
                    isSearchActive = laneSearchActive,
                    searchQuery = laneSearchQuery,
                    onSearchQueryChange = { laneSearchQuery = it },
                    onSearchClose = {
                        laneSearchActive = false
                        laneSearchQuery = ""
                    },
                    searchPlaceholder = stringResource(
                        if (laneScope == SilcoLaneSearch.Scope.TOOLS)
                            R.string.silco_search_tools
                        else R.string.silco_search_settings
                    ),
                    actions = {
                        // Neat header icons: same 24dp size and
                        // place in every section. CDN Fronting:
                        // reset only. Tools: search only.
                        if (laneScope != SilcoLaneSearch.Scope.CDN) IconButton(onClick = {
                            laneSearchActive = !laneSearchActive
                            if (!laneSearchActive) laneSearchQuery = ""
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_search_24dp),
                                contentDescription = stringResource(
                                    if (laneScope == SilcoLaneSearch.Scope.TOOLS)
                                        R.string.silco_search_tools
                                    else R.string.silco_search_settings
                                ),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        if (laneScope != SilcoLaneSearch.Scope.TOOLS) IconButton(
                            onClick = { showLaneResetConfirm = true }
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_restore_24dp),
                                contentDescription = stringResource(
                                    R.string.silco_reset_settings_title
                                ),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                )
            }
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                if (showLaneResetConfirm && laneScope != SilcoLaneSearch.Scope.TOOLS) {
                    AlertDialog(
                        onDismissRequest = { showLaneResetConfirm = false },
                        title = { Text(stringResource(R.string.silco_reset_settings_title)) },
                        text = {
                            Text(
                                stringResource(
                                    when (laneScope) {
                                        SilcoLaneSearch.Scope.PSIPHON ->
                                            R.string.silco_reset_psiphon_confirm
                                        SilcoLaneSearch.Scope.WARP ->
                                            R.string.silco_reset_warp_confirm
                                        SilcoLaneSearch.Scope.CDN ->
                                            R.string.silco_reset_cdn_confirm
                                        // Tools has no reset; unreachable.
                                        SilcoLaneSearch.Scope.TOOLS ->
                                            R.string.silco_reset_cdn_confirm
                                    }
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showLaneResetConfirm = false
                                SettingsManager.resetLaneSettingsToDefault(
                                    when (laneScope) {
                                        SilcoLaneSearch.Scope.PSIPHON ->
                                            SettingsManager.LaneSettingsScope.PSIPHON
                                        SilcoLaneSearch.Scope.WARP ->
                                            SettingsManager.LaneSettingsScope.WARP
                                        SilcoLaneSearch.Scope.CDN ->
                                            SettingsManager.LaneSettingsScope.CDN
                                        // Tools has no reset; unreachable.
                                        SilcoLaneSearch.Scope.TOOLS ->
                                            SettingsManager.LaneSettingsScope.CDN
                                    }
                                )
                                // Recompose the section so every row
                                // reloads its default value.
                                laneResetTick++
                                status = getString(R.string.silco_reset_section_done)
                            }) {
                                Text(stringResource(R.string.silco_reset_settings_title))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showLaneResetConfirm = false }) {
                                Text(stringResource(R.string.action_cancel))
                            }
                        }
                    )
                }
                if (laneSearchActive && laneSearchQuery.isNotBlank()) {
                    // Live search inside this section only, including
                    // options in collapsed section cards.
                    val laneResults = SilcoLaneSearch.entriesFor(laneScope).mapNotNull { entry ->
                        val title = stringResource(entry.title)
                        if (SettingsSearch.matches(
                                laneSearchQuery, title, null, "", entry.keywords
                            )
                        ) entry to title else null
                    }
                    Column(
                        Modifier.weight(1f).fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        if (laneResults.isEmpty()) {
                            Text(stringResource(R.string.silco_search_no_results))
                        }
                        laneResults.forEach { (entry, title) ->
                            TextButton(onClick = {
                                laneSearchActive = false
                                laneSearchQuery = ""
                                // Open the (possibly collapsed)
                                // Tools group holding this result.
                                when (entry.group) {
                                    "connection" -> connectionExpanded = true
                                    "network" -> networkExpanded = true
                                    "text" -> textExpanded = true
                                    "qr" -> qrExpanded = true
                                    "config" -> configExpanded = true
                                    "diagnostics" -> diagnosticsExpanded = true
                                }
                            }) {
                                Text(
                                    title,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    return@Column
                }
                // Latest status, pinned at the top so it is always visible.
                if (status.isNotEmpty()) {
                    Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                        GlassCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (busyTools.values.any { it }) {
                                    CircularProgressIndicator(
                                        Modifier.size(18.dp), strokeWidth = 2.dp
                                    )
                                    Spacer(Modifier.width(10.dp))
                                }
                                // Capped: a long result stays inline under its
                                // tool (full text + copy); the pinned bar must
                                // never swallow the screen on a small phone.
                                SelectionContainer(Modifier.weight(1f)) {
                                    Text(
                                        status,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (isBusy("auto")) {
                                    TextButton(onClick = { cancelTool("auto") }) {
                                        Text(
                                            stringResource(R.string.silco_cancel),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                TextButton(onClick = { status = "" }) {
                                    Text(stringResource(R.string.action_close))
                                }
                            }
                        }
                    }
                }
                val scrollState = rememberScrollState()
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScrollbar(scrollState)
                        .verticalScroll(scrollState)
                        .padding(bottom = 16.dp)
                ) {
                  key(laneResetTick) {
                    when (section) {
                        SECTION_WARP -> {
                            val silcoStatus by SilcoConnect.status.collectAsState()
                            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                GlassCard {
                                    Text(
                                        stringResource(R.string.silco_warp_title),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(stringResource(R.string.silco_warp_desc))
                                    // Live connecting/connected message
                                    // rides inside LaneStateControls.
                                    Spacer(Modifier.height(8.dp))
                                    LaneStateControls(
                                        lane = SilcoConnect.Lane.WARP,
                                        status = silcoStatus,
                                        connectText = stringResource(R.string.silco_warp_connect),
                                        connectedTitle = stringResource(
                                            R.string.silco_warp_connected_title
                                        ),
                                        connectingTitle = stringResource(
                                            R.string.silco_warp_connecting_title
                                        ),
                                        onConnect = {
                                            requestConnectOnMain(SilcoConnect.Lane.WARP)
                                        },
                                        onDisconnect = {
                                            SilcoConnect.cancelConnectJob()
                                            SilcoConnect.disconnectWarp(
                                                this@SilcoExtrasActivity
                                            )
                                            val msg = getString(
                                                R.string.silco_warp_disconnected_msg
                                            )
                                            results["warp"] = msg
                                            status = msg
                                        }
                                    )
                                    ResultBox(results["warp"]) {
                                        status = getString(R.string.silco_tool_copied)
                                    }
                                }
                            }
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                WarpSettingsSection { status = it }
                            }
                        }

                        SECTION_PSIPHON -> {
                            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                GlassCard {
                                    Text(
                                        stringResource(R.string.silco_psiphon_title),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(stringResource(R.string.silco_psiphon_desc))
                                    val psiState by PsiphonManager.state.collectAsState()
                                    val silcoStatus by SilcoConnect.status.collectAsState()
                                    if (SilcoConnect.laneUiState(
                                            silcoStatus, SilcoConnect.Lane.PSIPHON
                                        ) == SilcoConnect.LaneUiState.DISCONNECTED
                                    ) Text(
                                        when {
                                            // Only the proof-gated SilcoConnect claim counts as
                                            // connected; a bare Psiphon tunnel carries no
                                            // device traffic until the VPN core is proven.
                                            silcoStatus.lane == SilcoConnect.Lane.PSIPHON && silcoStatus.connected ->
                                                stringResource(R.string.silco_psiphon_connected)
                                            silcoStatus.lane == SilcoConnect.Lane.PSIPHON && silcoStatus.connecting ->
                                                // Wild Mode attempt counter rides
                                                // in the status message.
                                                silcoStatus.message.ifBlank {
                                                    stringResource(R.string.silco_psiphon_connecting)
                                                }
                                            psiState is PsiphonManager.State.Connected ->
                                                stringResource(R.string.silco_psiphon_connecting)
                                            psiState is PsiphonManager.State.Connecting ->
                                                stringResource(R.string.silco_psiphon_connecting)
                                            else -> stringResource(R.string.silco_psiphon_disconnected)
                                        }
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    LaneStateControls(
                                        lane = SilcoConnect.Lane.PSIPHON,
                                        status = silcoStatus,
                                        connectText = stringResource(
                                            R.string.silco_psiphon_connect
                                        ),
                                        connectedTitle = stringResource(
                                            R.string.silco_psiphon_connected_title
                                        ),
                                        connectingTitle = stringResource(
                                            R.string.silco_psiphon_connecting_title
                                        ),
                                        onConnect = {
                                            requestConnectOnMain(SilcoConnect.Lane.PSIPHON)
                                        },
                                        onDisconnect = {
                                            SilcoConnect.cancelConnectJob()
                                            SilcoConnect.disconnectPsiphon(
                                                this@SilcoExtrasActivity
                                            )
                                            val msg = getString(
                                                R.string.silco_psiphon_disconnected_msg
                                            )
                                            results["psiphon"] = msg
                                            status = msg
                                        }
                                    )
                                    ResultBox(results["psiphon"]) {
                                        status = getString(R.string.silco_tool_copied)
                                    }
                                }
                            }
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                PsiphonSettingsSection { status = it }
                            }
                        }

                        SECTION_CDN -> {
                            SilcoCdnSection(
                                onStatus = { status = it },
                                onOpenPsiphon = {
                                    startActivity(
                                        Intent(
                                            this@SilcoExtrasActivity,
                                            SilcoExtrasActivity::class.java
                                        ).putExtra(EXTRA_SECTION, SECTION_PSIPHON)
                                    )
                                }
                            )
                        }

                        // No Emergency section: the drawer item syncs and
                        // shows the Emergency tab in the config list directly.
                        else -> {
                            // ── Connection ───────────────────────────────
                            ToolGroup(
                                title = stringResource(R.string.silco_tools_section_connection),
                                iconRes = R.drawable.ic_flash_on_24dp,
                                expanded = connectionExpanded,
                                busy = listOf("auto", "ip", "speed", "ping", "last").any { isBusy(it) },
                                onExpandedChange = { connectionExpanded = it }
                            ) {
                                val toolRunning by SilcoConnect.toolRunning.collectAsState()
                                ToolItem(
                                    title = stringResource(R.string.silco_auto_title),
                                    iconRes = R.drawable.ic_flash_on_24dp,
                                    desc = stringResource(R.string.silco_auto_desc),
                                    buttonText = stringResource(R.string.silco_auto_connect),
                                    busy = toolRunning != null,
                                    result = results["auto"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = { requestToolOnMain("auto") }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_ip),
                                    iconRes = R.drawable.ic_globe_24dp,
                                    desc = stringResource(R.string.silco_tool_ip_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("ip"),
                                    result = results["ip"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = { runTool("ip", R.string.silco_tool_ip, 20_000) { ipInfo() } }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_speed),
                                    iconRes = R.drawable.ic_stopwatch_24dp,
                                    desc = stringResource(R.string.silco_tool_speed_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("speed"),
                                    result = results["speed"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("speed", R.string.silco_tool_speed, 60_000) { speedTest() }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_ping),
                                    iconRes = R.drawable.ic_refresh_24dp,
                                    desc = stringResource(R.string.silco_tool_ping_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("ping"),
                                    result = results["ping"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool(
                                            "ping", R.string.silco_tool_ping,
                                            pingTimeout.toLong() * pingSamples + 10_000
                                        ) { manualPing() }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_last),
                                    iconRes = R.drawable.ic_restore_24dp,
                                    desc = stringResource(R.string.silco_tool_last_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = toolRunning != null,
                                    result = results["last"],
                                    divider = false,
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = { requestToolOnMain("last") }
                                )
                                SettingsSwitchItem(
                                    title = stringResource(R.string.silco_auto_open),
                                    summary = stringResource(R.string.silco_auto_open_desc),
                                    checked = autoOpen,
                                    onCheckedChange = {
                                        autoOpen = it
                                        MmkvManager.encodeSettings(KEY_AUTO_OPEN, it)
                                    }
                                )
                                HorizontalDivider(
                                    Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                )
                                Text(
                                    stringResource(R.string.silco_delay_settings),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                                )
                                Text(
                                    stringResource(R.string.silco_delay_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 2.dp)
                                )
                                // Full-width rows with the current value as the
                                // summary; tapping opens a picker, like Settings.
                                SettingsListItem(
                                    title = stringResource(R.string.silco_delay_timeout),
                                    entries = TIMEOUT_OPTIONS.map { stringResource(R.string.silco_tool_ms, it) },
                                    values = TIMEOUT_OPTIONS.map { it.toString() },
                                    selectedValue = pingTimeout.toString(),
                                    onSelected = { value ->
                                        value.toIntOrNull()?.let {
                                            pingTimeout = it
                                            MmkvManager.encodeSettings(KEY_PING_TIMEOUT, it)
                                        }
                                    }
                                )
                                SettingsListItem(
                                    title = stringResource(R.string.silco_delay_samples),
                                    entries = listOf("1", "2", "3"),
                                    values = listOf("1", "2", "3"),
                                    selectedValue = pingSamples.toString(),
                                    onSelected = { value ->
                                        value.toIntOrNull()?.let {
                                            pingSamples = it.coerceIn(1, 3)
                                            MmkvManager.encodeSettings(KEY_PING_SAMPLES, pingSamples)
                                        }
                                    }
                                )
                            }
                            // ── Network ──────────────────────────────────
                            ToolGroup(
                                title = stringResource(R.string.silco_tools_section_network),
                                iconRes = R.drawable.ic_globe_24dp,
                                expanded = networkExpanded,
                                busy = listOf("ipscan", "dns", "port", "domain", "host", "location", "download", "hunter").any { isBusy(it) },
                                onExpandedChange = { networkExpanded = it }
                            ) {
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_ipscan),
                                    iconRes = R.drawable.ic_scan_24dp,
                                    desc = stringResource(R.string.silco_tool_ipscan_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("ipscan"),
                                    result = results["ipscan"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("ipscan", R.string.silco_tool_ipscan, 15_000) { ipScanner() }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_dns),
                                    iconRes = R.drawable.ic_routing_24dp,
                                    desc = stringResource(R.string.silco_tool_dns_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("dns"),
                                    result = results["dns"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("dns", R.string.silco_tool_dns, 15_000) { dnsLatency() }
                                    }
                                )
                                SilcoDnsScannerSection { status = it }
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_hunter),
                                    iconRes = R.drawable.ic_search_24dp,
                                    desc = stringResource(R.string.silco_tool_hunter_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("hunter"),
                                    result = results["hunter"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = { runTool("hunter", R.string.silco_tool_hunter, 25_000) { dnsHunter(hunterInput) } },
                                    inputContent = {
                                        ToolInputField(
                                            value = hunterInput, onValueChange = { hunterInput = it },
                                            labelRes = R.string.silco_tool_hunter_input, enabled = !isBusy("hunter"),
                                        )
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_port),
                                    iconRes = R.drawable.ic_lock_24dp,
                                    desc = stringResource(R.string.silco_tool_port_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("port"),
                                    result = results["port"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("port", R.string.silco_tool_port, 20_000) {
                                            portCheck(portInput)
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = portInput, onValueChange = { portInput = it },
                                            labelRes = R.string.silco_tool_port_input, enabled = !isBusy("port"),
                                        )
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_domain),
                                    iconRes = R.drawable.ic_search_24dp,
                                    desc = stringResource(R.string.silco_tool_domain_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("domain"),
                                    result = results["domain"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("domain", R.string.silco_tool_domain, 20_000) {
                                            domainCheck(domainInput)
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = domainInput, onValueChange = { domainInput = it },
                                            labelRes = R.string.silco_tool_domain_input, enabled = !isBusy("domain"),
                                        )
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_host),
                                    iconRes = R.drawable.ic_shield_24dp,
                                    desc = stringResource(R.string.silco_tool_host_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("host"),
                                    result = results["host"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("host", R.string.silco_tool_host, 20_000) {
                                            hostFinder(hostInput)
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = hostInput, onValueChange = { hostInput = it },
                                            labelRes = R.string.silco_tool_host_input, enabled = !isBusy("host"),
                                        )
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_location),
                                    iconRes = R.drawable.ic_globe_24dp,
                                    desc = stringResource(R.string.silco_tool_location_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("location"),
                                    result = results["location"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("location", R.string.silco_tool_location, 20_000) {
                                            locationFinder(locationInput)
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = locationInput, onValueChange = { locationInput = it },
                                            labelRes = R.string.silco_tool_location_input, enabled = !isBusy("location"),
                                        )
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_download),
                                    iconRes = R.drawable.ic_cloud_download_24dp,
                                    desc = stringResource(R.string.silco_tool_download_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("download"),
                                    result = results["download"],
                                    divider = false,
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("download", R.string.silco_tool_download, 310_000) {
                                            downloadFile(downloadInput)
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = downloadInput, onValueChange = { downloadInput = it },
                                            labelRes = R.string.silco_tool_download_input, enabled = !isBusy("download"),
                                        )
                                    }
                                )
                            }

                            // ── Text & Base64 ────────────────────────────
                            ToolGroup(
                                title = stringResource(R.string.silco_tools_section_text_qr),
                                iconRes = R.drawable.ic_lock_24dp,
                                expanded = textExpanded,
                                busy = listOf("b64enc", "b64dec").any { isBusy(it) },
                                onExpandedChange = { textExpanded = it }
                            ) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    ToolInputField(
                                        value = textInput,
                                        onValueChange = { textInput = it },
                                        labelRes = R.string.silco_tool_text_input,
                                        enabled = !isBusy("b64enc") && !isBusy("b64dec"),
                                        singleLine = false, minLines = 2, maxLines = 6,
                                        keyboardType = KeyboardType.Text
                                    )
                                }
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_b64enc),
                                    iconRes = R.drawable.ic_lock_24dp,
                                    desc = stringResource(R.string.silco_tool_b64enc_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("b64enc"),
                                    result = results["b64enc"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("b64enc", R.string.silco_tool_b64enc, 10_000) {
                                            base64Tool(textInput, true)
                                        }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_b64dec),
                                    iconRes = R.drawable.ic_privacy_24dp,
                                    desc = stringResource(R.string.silco_tool_b64dec_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("b64dec"),
                                    result = results["b64dec"],
                                    divider = false,
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("b64dec", R.string.silco_tool_b64dec, 10_000) {
                                            base64Tool(textInput, false)
                                        }
                                    }
                                )
                            }

                            // ── QR Code (separate from Base64) ───────────
                            ToolGroup(
                                title = stringResource(R.string.silco_tools_section_qr),
                                iconRes = R.drawable.ic_qu_scan_24dp,
                                expanded = qrExpanded,
                                busy = listOf("qr", "qrdec", "qrsave").any { isBusy(it) },
                                onExpandedChange = { qrExpanded = it }
                            ) {
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_qr),
                                    iconRes = R.drawable.ic_qu_scan_24dp,
                                    desc = stringResource(R.string.silco_tool_qr_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("qr"),
                                    result = results["qr"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        // Capture the input: a timed-out
                                        // encode finishing late must not
                                        // overwrite a newer input's state.
                                        val input = qrInput
                                        runTool("qr", R.string.silco_tool_qr, 15_000) {
                                            makeQr(input) { bmp ->
                                                if (qrInput == input) qrBitmap = bmp
                                            }
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = qrInput,
                                            onValueChange = { qrInput = it; qrBitmap = null },
                                            labelRes = R.string.silco_tool_qr_input,
                                            enabled = !isBusy("qr"),
                                            singleLine = false, minLines = 2, maxLines = 6,
                                            keyboardType = KeyboardType.Text
                                        )
                                    },
                                    extraContent = {
                                        qrBitmap?.let { bitmap ->
                                            Column(
                                                Modifier.fillMaxWidth().padding(top = 10.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Image(
                                                    bitmap.asImageBitmap(),
                                                    contentDescription = stringResource(R.string.silco_tool_qr),
                                                    modifier = Modifier.size(220.dp)
                                                        .clip(RoundedCornerShape(12.dp))
                                                        .background(Color.White)
                                                        .padding(8.dp)
                                                )
                                                Spacer(Modifier.height(10.dp))
                                                OutlinedButton(
                                                    onClick = {
                                                        runTool(
                                                            "qrsave",
                                                            R.string.silco_tool_qr_download,
                                                            30_000
                                                        ) { saveQrBitmap(bitmap) }
                                                    },
                                                    enabled = !isBusy("qrsave")
                                                ) {
                                                    if (isBusy("qrsave")) {
                                                        CircularProgressIndicator(
                                                            Modifier.size(16.dp),
                                                            strokeWidth = 2.dp
                                                        )
                                                        Spacer(Modifier.width(8.dp))
                                                    } else {
                                                        Icon(
                                                            painterResource(R.drawable.ic_cloud_download_24dp),
                                                            contentDescription = null,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                        Spacer(Modifier.width(6.dp))
                                                    }
                                                    Text(stringResource(R.string.silco_tool_qr_download))
                                                }
                                                results["qrsave"]?.let { saved ->
                                                    Text(
                                                        saved,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(top = 6.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_qr_decode),
                                    iconRes = R.drawable.ic_image_24dp,
                                    desc = stringResource(R.string.silco_tool_qr_decode_desc),
                                    buttonText = stringResource(R.string.silco_tool_qr_choose),
                                    busy = isBusy("qrdec"),
                                    result = results["qrdec"],
                                    divider = false,
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        // No picker installed / launch
                                        // refused must not crash the tap.
                                        runCatching { qrImagePicker.launch("image/*") }
                                            .onFailure {
                                                status = getString(
                                                    R.string.silco_qr_decode_failed
                                                )
                                            }
                                    }
                                )
                            }

                            // ── Config ───────────────────────────────────
                            ToolGroup(
                                title = stringResource(R.string.silco_tools_section_config),
                                iconRes = R.drawable.ic_settings_24dp,
                                expanded = configExpanded,
                                busy = listOf("vlessmod", "extract", "ech", "wgfile", "wgsave", "ovpnfile", "ovpnsave", "sublink", "subextract").any { isBusy(it) },
                                onExpandedChange = { configExpanded = it }
                            ) {
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_vlessmod),
                                    iconRes = R.drawable.ic_edit_24dp,
                                    desc = stringResource(R.string.silco_tool_vlessmod_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("vlessmod"),
                                    result = results["vlessmod"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("vlessmod", R.string.silco_tool_vlessmod, 10_000) {
                                            vlessModifier(vlessInput)
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = vlessInput, onValueChange = { vlessInput = it },
                                            labelRes = R.string.silco_tool_vless_input, enabled = !isBusy("vlessmod"),
                                            singleLine = false, minLines = 3, maxLines = 8, keyboardType = KeyboardType.Ascii,
                                        )
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_ech),
                                    iconRes = R.drawable.ic_lock_24dp,
                                    desc = stringResource(R.string.silco_tool_ech_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("ech"),
                                    result = results["ech"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = { runTool("ech", R.string.silco_tool_ech, 25_000) { echFetch(echInput) } },
                                    inputContent = {
                                        ToolInputField(
                                            value = echInput, onValueChange = { echInput = it },
                                            labelRes = R.string.silco_tool_ech_input, enabled = !isBusy("ech"),
                                        )
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_wg),
                                    iconRes = R.drawable.ic_file_24dp,
                                    desc = stringResource(R.string.silco_tool_wg_desc),
                                    buttonText = stringResource(R.string.silco_tool_wg_download),
                                    busy = isBusy("wgsave"),
                                    result = results["wgfile"] ?: results["wgsave"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        results.remove("wgfile")
                                        val error = SilcoWireGuardConvert.validate(wgInput)
                                        if (error != null) {
                                            results["wgsave"] = wgInvalid(error)
                                            status = wgInvalid(error)
                                        } else {
                                            wgPendingSave = wgInput
                                            runCatching { wgSaveLauncher.launch("wireguard.conf") }
                                                .onFailure {
                                                    wgPendingSave = null
                                                    status = getString(
                                                        R.string.silco_error_detail,
                                                        it.message ?: it.javaClass.simpleName
                                                    )
                                                }
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = wgInput, onValueChange = { wgInput = it },
                                            labelRes = R.string.silco_tool_wg_input, enabled = !isBusy("wgsave"),
                                            singleLine = false, minLines = 4, maxLines = 10, keyboardType = KeyboardType.Ascii,
                                        )
                                    },
                                    extraContent = {
                                        Spacer(Modifier.height(8.dp))
                                        OutlinedButton(
                                            onClick = {
                                                runCatching {
                                                    wgFilePicker.launch(arrayOf("*/*"))
                                                }.onFailure {
                                                    status = getString(
                                                        R.string.silco_error_detail,
                                                        it.message ?: it.javaClass.simpleName
                                                    )
                                                }
                                            },
                                            enabled = !isBusy("wgfile"),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            if (isBusy("wgfile")) {
                                                CircularProgressIndicator(
                                                    Modifier.size(16.dp), strokeWidth = 2.dp
                                                )
                                                Spacer(Modifier.width(8.dp))
                                            } else {
                                                Icon(
                                                    painterResource(R.drawable.ic_file_24dp),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(Modifier.width(6.dp))
                                            }
                                            Text(stringResource(R.string.silco_tool_wg_choose))
                                        }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_ovpn),
                                    iconRes = R.drawable.ic_file_24dp,
                                    desc = stringResource(R.string.silco_tool_ovpn_desc),
                                    buttonText = stringResource(R.string.silco_tool_ovpn_download),
                                    busy = isBusy("ovpnsave"),
                                    result = results["ovpnfile"] ?: results["ovpnsave"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        results.remove("ovpnfile")
                                        val error = SilcoOpenVpnConvert.validate(ovpnInput)
                                        if (error != null) {
                                            results["ovpnsave"] = ovpnInvalid(error)
                                            status = ovpnInvalid(error)
                                        } else {
                                            ovpnPendingSave = ovpnInput
                                            runCatching { ovpnSaveLauncher.launch("openvpn.ovpn") }
                                                .onFailure {
                                                    ovpnPendingSave = null
                                                    status = getString(
                                                        R.string.silco_error_detail,
                                                        it.message ?: it.javaClass.simpleName
                                                    )
                                                }
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = ovpnInput, onValueChange = { ovpnInput = it },
                                            labelRes = R.string.silco_tool_ovpn_input, enabled = !isBusy("ovpnsave"),
                                            singleLine = false, minLines = 4, maxLines = 10, keyboardType = KeyboardType.Ascii,
                                        )
                                    },
                                    extraContent = {
                                        Spacer(Modifier.height(8.dp))
                                        OutlinedButton(
                                            onClick = {
                                                runCatching {
                                                    ovpnFilePicker.launch(arrayOf("*/*"))
                                                }.onFailure {
                                                    status = getString(
                                                        R.string.silco_error_detail,
                                                        it.message ?: it.javaClass.simpleName
                                                    )
                                                }
                                            },
                                            enabled = !isBusy("ovpnfile"),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            if (isBusy("ovpnfile")) {
                                                CircularProgressIndicator(
                                                    Modifier.size(16.dp), strokeWidth = 2.dp
                                                )
                                                Spacer(Modifier.width(8.dp))
                                            } else {
                                                Icon(
                                                    painterResource(R.drawable.ic_file_24dp),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(Modifier.width(6.dp))
                                            }
                                            Text(stringResource(R.string.silco_tool_ovpn_choose))
                                        }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_sublink),
                                    iconRes = R.drawable.ic_description_24dp,
                                    desc = stringResource(R.string.silco_tool_sublink_desc),
                                    buttonText = stringResource(R.string.silco_tool_sublink_create),
                                    busy = isBusy("sublink"),
                                    result = results["sublink"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("sublink", R.string.silco_tool_sublink, 10_000) {
                                            val link = SilcoSubLink.encode(subLinkName, subLinkInput)
                                            if (link == null) {
                                                getString(R.string.silco_tool_sublink_invalid)
                                            } else {
                                                // Box holds only the link itself.
                                                link
                                            }
                                        }
                                    },
                                    inputContent = {
                                        Column {
                                            ToolInputField(
                                                value = subLinkName,
                                                onValueChange = { subLinkName = it },
                                                labelRes = R.string.silco_tool_sublink_name,
                                                enabled = !isBusy("sublink"),
                                            )
                                            Spacer(Modifier.height(8.dp))
                                            ToolInputField(
                                                value = subLinkInput,
                                                onValueChange = { subLinkInput = it },
                                                labelRes = R.string.silco_tool_sublink_input,
                                                enabled = !isBusy("sublink"),
                                                singleLine = false, minLines = 4, maxLines = 10,
                                                keyboardType = KeyboardType.Ascii,
                                            )
                                        }
                                    },
                                    extraContent = {
                                        Spacer(Modifier.height(8.dp))
                                        OutlinedButton(
                                            onClick = {
                                                runTool(
                                                    "subextract",
                                                    R.string.silco_tool_sublink_extract, 10_000
                                                ) {
                                                    val decoded =
                                                        SilcoSubLink.decode(subLinkInput)
                                                    if (decoded == null) {
                                                        getString(
                                                            R.string.silco_tool_sublink_invalid
                                                        )
                                                    } else {
                                                        decoded.name + "\n" +
                                                            decoded.configs.joinToString("\n")
                                                    }
                                                }
                                            },
                                            enabled = !isBusy("subextract"),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                stringResource(
                                                    R.string.silco_tool_sublink_extract
                                                )
                                            )
                                        }
                                        ResultBox(results["subextract"]) {
                                            status = getString(R.string.silco_tool_copied)
                                        }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_extract),
                                    iconRes = R.drawable.ic_description_24dp,
                                    desc = stringResource(R.string.silco_tool_extract_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("extract"),
                                    result = results["extract"],
                                    divider = false,
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("extract", R.string.silco_tool_extract, 30_000) {
                                            extractConfigs(extractInput)
                                        }
                                    },
                                    inputContent = {
                                        ToolInputField(
                                            value = extractInput, onValueChange = { extractInput = it },
                                            labelRes = R.string.silco_tool_extract_input, enabled = !isBusy("extract"),
                                            singleLine = false, minLines = 3, maxLines = 8, keyboardType = KeyboardType.Ascii,
                                        )
                                    }
                                )
                            }

                            // ── Diagnostics ──────────────────────────────
                            ToolGroup(
                                title = stringResource(R.string.silco_tools_section_diagnostics),
                                iconRes = R.drawable.ic_shield_24dp,
                                expanded = diagnosticsExpanded,
                                busy = listOf("leak", "selftest").any { isBusy(it) },
                                onExpandedChange = { diagnosticsExpanded = it }
                            ) {
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_leak),
                                    iconRes = R.drawable.ic_shield_24dp,
                                    desc = stringResource(R.string.silco_tool_leak_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("leak"),
                                    result = results["leak"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("leak", R.string.silco_tool_leak, 25_000) { leakTest() }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_tool_selftest),
                                    iconRes = R.drawable.ic_check_update_24dp,
                                    desc = stringResource(R.string.silco_tool_selftest_desc),
                                    buttonText = stringResource(R.string.silco_tool_run),
                                    busy = isBusy("selftest"),
                                    result = results["selftest"],
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        runTool("selftest", R.string.silco_tool_selftest, 20_000) {
                                            selfTest()
                                        }
                                    }
                                )
                                ToolItem(
                                    title = stringResource(R.string.silco_logs_open),
                                    iconRes = R.drawable.ic_logcat_24dp,
                                    desc = stringResource(R.string.silco_tool_logs_desc),
                                    buttonText = stringResource(R.string.silco_tool_open),
                                    busy = false,
                                    result = null,
                                    divider = false,
                                    onCopy = { status = getString(R.string.silco_tool_copied) },
                                    onRun = {
                                        startActivity(
                                            Intent(this@SilcoExtrasActivity, LogcatActivity::class.java)
                                        )
                                    }
                                )
                            }
                        }
                    }
                  }
                }
            }
        }
    }

    /**
     * Top-of-settings lane controls, exactly by state:
     * disconnected shows only Connect; connecting shows the live
     * state plus a working Disconnect (cancels the attempt job);
     * connected shows a green non-clickable card with the exit
     * flag and a separate Disconnect. Nothing overlaps.
     */
    @Composable
    private fun LaneStateControls(
        lane: SilcoConnect.Lane,
        status: SilcoConnect.Status,
        connectText: String,
        connectedTitle: String,
        connectingTitle: String,
        onConnect: () -> Unit,
        onDisconnect: () -> Unit
    ) {
        when (SilcoConnect.laneUiState(status, lane)) {
            SilcoConnect.LaneUiState.DISCONNECTED -> {
                Button(
                    onClick = onConnect,
                    // Another lane connecting owns main; wait for it.
                    enabled = !status.connecting,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Text(connectText, maxLines = 2)
                }
            }
            SilcoConnect.LaneUiState.CONNECTING -> {
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp), strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        status.message.ifBlank { connectingTitle },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onDisconnect,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Text(stringResource(R.string.silco_disconnect), maxLines = 2)
                }
            }
            SilcoConnect.LaneUiState.CONNECTED -> {
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF2E7D32))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (status.countryCode.length == 2) {
                        FlagImage(code = status.countryCode, height = 20.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        connectedTitle,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                if (status.message.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        status.message,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onDisconnect,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Text(stringResource(R.string.silco_disconnect), maxLines = 2)
                }
            }
        }
    }

    @Composable
    private fun GlassCard(content: @Composable () -> Unit) {
        // surface == background in both schemes, so the card needs its own
        // container tone plus a border or it is invisible in light and dark.
        Column(
            Modifier.fillMaxWidth().padding(bottom = 12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    RoundedCornerShape(20.dp)
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) { content() }
    }

    /**
     * One collapsible tool group as its own card, Settings-style but clearly
     * separated: icon chip + bold header, animated expand, and a spinner in
     * the header while any tool inside runs (visible even when collapsed).
     */
    @Composable
    private fun ToolGroup(
        title: String,
        iconRes: Int,
        expanded: Boolean,
        busy: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        content: @Composable () -> Unit
    ) {
        val chevron by animateFloatAsState(
            if (expanded) 180f else 0f, label = "toolGroupChevron"
        )
        Column(
            Modifier.fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    RoundedCornerShape(20.dp)
                )
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable { onExpandedChange(!expanded) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painterResource(iconRes),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Icon(
                    painterResource(R.drawable.ic_expand_more_24dp),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp).rotate(chevron),
                    tint = MaterialTheme.colorScheme.secondary
                )
            }
            AnimatedVisibility(expanded) {
                Column(Modifier.padding(bottom = 8.dp)) { content() }
            }
        }
    }

    /**
     * Shared tool input: never autocorrects or capitalises (configs, hosts
     * and Base64 must reach the tool exactly as pasted), locked while its
     * tool runs, with a clear action on single-line fields.
     */
    @Composable
    private fun ToolInputField(
        value: String,
        onValueChange: (String) -> Unit,
        labelRes: Int,
        enabled: Boolean,
        singleLine: Boolean = true,
        minLines: Int = 1,
        maxLines: Int = 1,
        keyboardType: KeyboardType = KeyboardType.Uri
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(stringResource(labelRes)) },
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                autoCorrectEnabled = false,
                capitalization = KeyboardCapitalization.None
            ),
            trailingIcon = if (singleLine && value.isNotEmpty()) {
                {
                    IconButton(onClick = { onValueChange("") }, enabled = enabled) {
                        Icon(
                            painterResource(R.drawable.ic_delete_24dp),
                            contentDescription = stringResource(R.string.action_clear),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else null,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
    }

    /** Inline result under a tool: selectable, capped height, copy action. */
    @Composable
    private fun ResultBox(result: String?, onCopy: () -> Unit) {
        if (result.isNullOrEmpty()) return
        val clipboard = LocalClipboardManager.current
        Column(
            Modifier.fillMaxWidth().padding(top = 10.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 2.dp)
        ) {
            // Capped + scrollable: a long config/IP list must not stretch the
            // page (or the composition) without bound on a small phone; the
            // copy action always copies the full result.
            SelectionContainer {
                Text(
                    result,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                )
            }
            TextButton(
                onClick = {
                    clipboard.setText(AnnotatedString(result))
                    onCopy()
                },
                modifier = Modifier.align(Alignment.End)
            ) {
                Icon(
                    painterResource(R.drawable.ic_copy),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.silco_tool_copy))
            }
        }
    }

    @Composable
    private fun RunButton(
        busy: Boolean,
        buttonText: String,
        onRun: () -> Unit,
        modifier: Modifier = Modifier,
        onCancel: (() -> Unit)? = null
    ) {
        // While a cancellable tool runs its button becomes Cancel (still
        // enabled); other tools keep the disabled Running state.
        val cancellable = busy && onCancel != null
        OutlinedButton(
            onClick = if (busy && onCancel != null) onCancel else onRun,
            enabled = !busy || cancellable,
            modifier = modifier
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            // One line: the longer busy label must not wrap the button taller
            // and squeeze the title beside it on a narrow screen.
            Text(
                when {
                    cancellable -> stringResource(R.string.silco_cancel)
                    busy -> stringResource(R.string.silco_tool_running_short)
                    else -> buttonText
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    /**
     * One tool row, settings-style: icon chip + title with its own Run
     * button (spinner only on this tool while it runs), description full
     * width underneath so it is never squeezed or clipped, optional input
     * above a full-width Run button, and the result inline underneath.
     */
    @Composable
    private fun ToolItem(
        title: String,
        iconRes: Int,
        desc: String?,
        buttonText: String,
        busy: Boolean,
        result: String?,
        onCopy: () -> Unit,
        onRun: () -> Unit,
        onCancel: (() -> Unit)? = null,
        divider: Boolean = true,
        inputContent: (@Composable () -> Unit)? = null,
        extraContent: (@Composable () -> Unit)? = null
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painterResource(iconRes),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.secondary
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                if (inputContent == null) {
                    RunButton(busy, buttonText, onRun, onCancel = onCancel)
                }
            }
            if (!desc.isNullOrEmpty()) {
                Text(
                    desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(start = 52.dp, top = 4.dp)
                )
            }
            if (inputContent != null) {
                Spacer(Modifier.height(10.dp))
                inputContent()
                Spacer(Modifier.height(8.dp))
                RunButton(busy, buttonText, onRun, Modifier.fillMaxWidth(), onCancel)
            }
            ResultBox(result, onCopy)
            extraContent?.invoke()
        }
        if (divider) {
            HorizontalDivider(
                Modifier.padding(start = 68.dp, end = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
        }
    }

    // ── Connection tools ─────────────────────────────────────────────────

    /**
     * TCP connect time, at least 1ms on success: socketConnectTime can
     * return 0 for a sub-millisecond connect, which every tool here would
     * otherwise read as failure (they all test `> 0`).
     */
    private fun tcpMs(host: String, port: Int, timeoutMs: Int): Long =
        SpeedtestManager.socketConnectTime(host, port, timeoutMs)
            .let { if (it == 0L) 1L else it }

    /** Bounded HTTP client for the tools; every call has connect/read/call caps. */
    private fun httpClient(callTimeoutSec: Long = 15): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(callTimeoutSec, TimeUnit.SECONDS)
            .build()

    private fun fetchJson(url: String, accept: String = "application/json"): JSONObject? {
        val request = Request.Builder().url(url)
            .header("User-Agent", "SilcoNG")
            .header("Accept", accept)
            .build()
        return httpClient().newCall(request).execute().use { res ->
            if (!res.isSuccessful) null
            else res.body?.string()?.takeIf { it.isNotBlank() }
                ?.let { runCatching { JSONObject(it) }.getOrNull() }
        }
    }

    /**
     * Real exit IP + location. The core's own IP API (through the local
     * proxy) is tried first so proxy-only mode is measured correctly; the
     * direct HTTPS lookup is the fallback and enriches city/ISP.
     */
    private fun ipInfo(): String {
        val remote = runCatching { SpeedtestManager.getRemoteIPInfo() }.getOrNull()
        val remoteIp = remote?.ipAddress?.takeIf { it.isNotBlank() }
        if (remoteIp != null) {
            locationFor(remoteIp)?.let { return it }
            return getString(
                R.string.silco_ip_info, remoteIp,
                remote.country ?: getString(R.string.silco_unknown)
            )
        }
        return locationFor(null) ?: getString(R.string.silco_ip_failed)
    }

    /** HTTPS location lookup (ipwho.is), parsed into readable lines. */
    private fun locationFor(ip: String?): String? {
        // The API takes an IP literal; anything else is not looked up (and
        // form-encoding would mangle an IPv6 literal's colons).
        if (!ip.isNullOrBlank() && !SilcoToolLogic.isIpv4(ip) && !SilcoToolLogic.isIpv6(ip)) {
            return null
        }
        val path = ip?.substringBefore('%').orEmpty()
        val json = fetchJson("https://ipwho.is/$path") ?: return null
        if (!json.optBoolean("success", false)) return null
        val unknown = getString(R.string.silco_unknown)
        val cityRegion = listOf(json.optString("city"), json.optString("region"))
            .filter { it.isNotBlank() }.joinToString(", ").ifEmpty { unknown }
        val isp = json.optJSONObject("connection")?.optString("isp")
            ?.takeIf { it.isNotBlank() } ?: unknown
        val sec = json.optJSONObject("security")
        val verdict = if (sec == null) getString(R.string.silco_ip_clean_unknown) else when (
            SilcoNetToolsLogic.cleanVerdict(
                sec.optBoolean("proxy"), sec.optBoolean("vpn"),
                sec.optBoolean("tor"), sec.optBoolean("hosting")
            )
        ) {
            SilcoNetToolsLogic.CleanVerdict.CLEAN -> getString(R.string.silco_ip_clean)
            SilcoNetToolsLogic.CleanVerdict.HOSTING -> getString(R.string.silco_ip_hosting)
            SilcoNetToolsLogic.CleanVerdict.FLAGGED -> getString(R.string.silco_ip_flagged)
        }
        return getString(
            R.string.silco_location_result,
            json.optString("ip").ifEmpty { ip ?: unknown },
            json.optString("country").ifEmpty { unknown },
            cityRegion,
            isp
        ) + "\n" + verdict
    }

    private fun locationFinder(input: String): String {
        val target = input.trim()
        if (target.isEmpty()) return locationFor(null) ?: getString(R.string.silco_location_none)
        // Accept a bare IP/host, or a pasted URL/host:port; validate first.
        val parsed = SilcoToolLogic.parseHostPorts(target, listOf(443))
        if (parsed.error != null) {
            return getString(R.string.silco_tool_invalid_host, target)
        }
        // The location API takes IPs, so a hostname is resolved first.
        val ip = if (SilcoToolLogic.isIpv4(parsed.host) || SilcoToolLogic.isIpv6(parsed.host)) {
            parsed.host
        } else {
            runCatching { InetAddress.getByName(parsed.host).hostAddress }.getOrNull()
                ?: return getString(R.string.silco_tool_invalid_host, target)
        }
        return locationFor(ip) ?: getString(R.string.silco_location_none)
    }

    /**
     * Download speed with hard bounds: at most ~8 seconds of reading (or
     * 10 MB), connect/read/call timeouts, so a dead or trickling link
     * reports a result or an error instead of hanging forever.
     */
    /** Real speed test through the current connection (core SOCKS):
     *  download, upload, ping under load. Saved per selected config. */
    private suspend fun speedTest(): String {
        if (!MmkvManager.decodeSettingsBool(
                com.v2ray.ang.AppConfig.PREF_REAL_SPEED_TEST_ENABLED, true
            )
        ) return getString(R.string.silco_speed_disabled)
        // The test runs through the core SOCKS inbound; with nothing
        // connected it can only fail (or measure a stale core) and
        // must not record a failure against the selected config.
        if (!com.v2ray.ang.core.CoreServiceManager.isRunning()) {
            return getString(R.string.connection_not_connected)
        }
        val guid = MmkvManager.getSelectServer()
        val profile = guid?.let { MmkvManager.decodeServerConfig(it) }
        return try {
            val r = com.v2ray.ang.handler.RealSpeedTestManager.run()
            profile?.let {
                com.v2ray.ang.handler.ConfigHealthManager.recordSpeed(
                    it, r.downloadMbps, r.uploadMbps, r.loadedPingMs
                )
            }
            val fmt = { v: Double -> "%.1f".format(java.util.Locale.US, v) }
            buildString {
                append(getString(R.string.silco_speed_download, fmt(r.downloadMbps)))
                append("\n")
                append(getString(R.string.silco_speed_upload, fmt(r.uploadMbps)))
                if (r.loadedPingMs > 0) {
                    append("\n")
                    append(getString(R.string.silco_speed_loaded_ping, r.loadedPingMs))
                }
                profile?.let {
                    val hist = com.v2ray.ang.handler.ConfigHealthManager
                        .recordFor(it)?.speedHistory.orEmpty()
                    if (hist.size > 1) {
                        append("\n")
                        append(getString(R.string.silco_speed_history, hist.size))
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.message ==
                com.v2ray.ang.handler.RealSpeedTestManager.ALREADY_RUNNING
            ) {
                return getString(R.string.silco_speed_already_running)
            }
            profile?.let {
                com.v2ray.ang.handler.ConfigHealthManager.recordSpeedFailure(it)
            }
            getString(R.string.silco_speed_failed, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun manualPing(): String {
        val guid = MmkvManager.getSelectServer() ?: return getString(R.string.silco_no_server_selected)
        val p = MmkvManager.decodeServerConfig(guid) ?: return getString(R.string.silco_server_not_found)
        val host = p.server.orEmpty().trim()
        val port = p.serverPort?.toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535 ||
            !SilcoToolLogic.isValidHostOrIp(host)
        ) {
            return getString(R.string.silco_ping_invalid_server, p.remarks)
        }
        // UDP protocols have no TCP listener; TCP ping would
        // overwrite their real delay with a false failure.
        if (p.configType.name in setOf("WIREGUARD", "HYSTERIA2", "HYSTERIA", "MASQUE")) {
            return getString(R.string.silco_ping_no_answer, p.remarks)
        }
        val timeout = MmkvManager.decodeSettingsInt(KEY_PING_TIMEOUT, 3000).coerceIn(200, 10_000)
        val samples = MmkvManager.decodeSettingsInt(KEY_PING_SAMPLES, 1).coerceIn(1, 3)
        val vals = (1..samples)
            .map { tcpMs(host, port, timeout) }
            .filter { it > 0 }.sorted()
        if (vals.isEmpty()) return getString(R.string.silco_ping_no_answer, p.remarks)
        val median = vals[vals.size / 2]
        // TCP tool result only; stored row ping is real-delay only.
        MmkvManager.encodeSettings(KEY_LAST_PING, median)
        return getString(R.string.silco_ping_result, p.remarks, median)
    }

    // ── Network tools ────────────────────────────────────────────────────

    /** Clean-IP scanner: parallel real TCP connect times to Cloudflare ranges. */
    private suspend fun ipScanner(): String {
        val candidates = listOf(
            "104.16.0.1", "104.17.0.1", "104.18.0.1", "104.19.0.1", "104.20.0.1",
            "104.21.0.1", "104.22.0.1", "104.24.0.1", "104.25.0.1", "104.26.0.1",
            "104.27.0.1", "172.64.0.1", "172.65.0.1", "172.66.0.1", "172.67.0.1",
            "162.159.0.1", "162.159.1.1", "188.114.96.1", "188.114.97.1", "190.93.244.1"
        )
        val results = coroutineScope {
            candidates.map { ip ->
                async(Dispatchers.IO) { ip to tcpMs(ip, 443, 1500) }
            }.awaitAll()
        }.filter { it.second > 0 }.sortedBy { it.second }.take(8)
        if (results.isEmpty()) return getString(R.string.silco_ipscan_none)
        return getString(
            R.string.silco_ipscan_best,
            results.joinToString("\n") { "${it.first} — " + getString(R.string.silco_tool_ms, it.second) }
        )
    }

    /** DNS latency: parallel real UDP queries, response ID/QR verified. */
    private suspend fun dnsLatency(): String {
        val resolvers = listOf("1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "94.140.14.14")
        val results = coroutineScope {
            resolvers.map { dns ->
                async(Dispatchers.IO) { dns to dnsQueryMs(dns) }
            }.awaitAll()
        }.filter { it.second > 0 }.sortedBy { it.second }
        if (results.isEmpty()) return getString(R.string.silco_dns_none)
        return getString(
            R.string.silco_dns_latency,
            results.joinToString("\n") { "${it.first} — " + getString(R.string.silco_tool_ms, it.second) }
        )
    }

    private fun dnsQueryMs(dns: String): Long {
        val t0 = System.currentTimeMillis()
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 2000
                // Connected socket: only this resolver's packets are
                // delivered, so a stray/spoofed datagram cannot fake a
                // fast answer. The query ID is random per query.
                socket.connect(InetAddress.getByName(dns), 53)
                val id = kotlin.random.Random.nextInt(0, 65536)
                val query = byteArrayOf(
                    (id shr 8).toByte(), id.toByte(), 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                    0x07, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(),
                    'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
                    0x03, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
                    0x00, 0x00, 0x01, 0x00, 0x01
                )
                socket.send(DatagramPacket(query, query.size))
                val buf = ByteArray(512)
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                // A reply only counts if it answers our query (matching ID,
                // QR bit set); a stray packet is not a DNS answer.
                val ok = packet.length >= query.size &&
                    buf[0] == query[0] && buf[1] == query[1] &&
                    (buf[2].toInt() and 0x80) != 0 &&
                    (buf[2].toInt() and 0x02) == 0 && // not truncated
                    (buf[3].toInt() and 0x0F) == 0 && // rcode NOERROR
                    // Zero-answer NOERROR is not a working resolver.
                    buf[4].toInt() == 0 && buf[5].toInt() == 1 &&
                    ((buf[6].toInt() and 0xFF) shl 8 or
                        (buf[7].toInt() and 0xFF)) > 0 &&
                    // The question section must echo ours, not some other query.
                    (12 until query.size).all { buf[it] == query[it] }
                if (ok) (System.currentTimeMillis() - t0).coerceAtLeast(1) else -1L
            }
        } catch (e: Exception) {
            -1L
        }
    }

    /**
     * Port checker. Accepts `host`, `host:port`, `host:80,443`,
     * `https://host:8443/path` and `[ipv6]:port`; explicit ports are the
     * ones scanned, otherwise the common set is scanned in parallel.
     */
    private suspend fun portCheck(input: String): String {
        if (input.isBlank()) return getString(R.string.silco_tool_enter_host)
        val parsed = SilcoToolLogic.parseHostPorts(input, DEFAULT_PORTS)
        when (parsed.error) {
            SilcoToolLogic.ParseError.EMPTY -> return getString(R.string.silco_tool_enter_host)
            SilcoToolLogic.ParseError.INVALID_HOST ->
                return getString(R.string.silco_tool_invalid_host, input.trim())
            SilcoToolLogic.ParseError.INVALID_PORT ->
                return getString(R.string.silco_tool_invalid_port, input.trim())
            null -> Unit
        }
        // Resolve once: per-port connects would each repeat the (unbounded)
        // DNS lookup, up to 32 times for one check.
        val address = runCatching { InetAddress.getByName(parsed.host).hostAddress }
            .getOrNull()?.substringBefore('%')
            ?: return getString(R.string.silco_tool_invalid_host, parsed.host)
        val open = coroutineScope {
            parsed.ports.map { port ->
                async(Dispatchers.IO) {
                    port to tcpMs(address, port, 1500)
                }
            }.awaitAll()
        }.filter { it.second > 0 }.sortedBy { it.first }
        return if (open.isEmpty()) getString(R.string.silco_port_none, parsed.host)
        else getString(
            R.string.silco_port_open, parsed.host,
            open.joinToString { "${it.first} (" + getString(R.string.silco_tool_ms, it.second) + ")" }
        )
    }

    /** Domain checker: the entered domains (host[:port] list) or defaults, in parallel. */
    private suspend fun domainCheck(input: String): String {
val defaults = SilcoNetToolsLogic.DOMAIN_DEFAULTS
        val (targets, invalid) = SilcoToolLogic.parseHostList(input, defaults)
        val lines = coroutineScope {
            targets.map { (host, port) ->
                async(Dispatchers.IO) {
                    val ms = tcpMs(host, port, 2500)
                    if (ms > 0) getString(R.string.silco_domain_reachable, host, ms)
                    else getString(R.string.silco_domain_unreachable, host)
                }
            }.awaitAll()
        }
        return (lines + invalid.map { getString(R.string.silco_tool_invalid_host, it) })
            .joinToString("\n")
    }

    /**
     * Host / SNI finder: a real TLS handshake to a Cloudflare edge IP with
     * each host as SNI, in parallel. A host that completes the handshake is
     * usable as a clean SNI/host; a bare TCP answer proves nothing.
     */
    private suspend fun hostFinder(input: String): String {
        val defaults = listOf(
            "speed.cloudflare.com", "www.cloudflare.com", "cdn.cloudflare.net",
            "workers.dev", "pages.dev"
        )
        val (targets, invalid) = SilcoToolLogic.parseHostList(input, defaults)
        // An IP literal cannot be an SNI host name; report it as invalid
        // instead of a misleading "no answer".
        val (hostTargets, ipTargets) = targets.partition { (host, _) ->
            !SilcoToolLogic.isIpv4(host) && !SilcoToolLogic.isIpv6(host)
        }
        val lines = coroutineScope {
            hostTargets.map { (host, port) ->
                async(Dispatchers.IO) {
                    val ms = tlsSniMs(host, port)
                    if (ms > 0) getString(R.string.silco_host_answered, host, ms)
                    else getString(R.string.silco_host_no_answer, host)
                }
            }.awaitAll()
        }
        return (lines + (invalid + ipTargets.map { it.first })
            .map { getString(R.string.silco_tool_invalid_host, it) })
            .joinToString("\n")
    }

    private fun tlsSniMs(host: String, port: Int): Long {
        val t0 = System.currentTimeMillis()
        var socket: SSLSocket? = null
        return try {
            socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket.connect(InetSocketAddress("104.16.0.1", port), 2500)
            socket.soTimeout = 2500
            socket.sslParameters = socket.sslParameters.apply {
                serverNames = listOf(SNIHostName(host))
                // The certificate must actually be valid for this SNI;
                // a handshake with an unrelated default cert proves the
                // host is NOT usable as a clean SNI.
                endpointIdentificationAlgorithm = "HTTPS"
            }
            socket.startHandshake()
            (System.currentTimeMillis() - t0).coerceAtLeast(1)
        } catch (e: Exception) {
            -1L
        } finally {
            runCatching { socket?.close() }
        }
    }

    /** DNS Hunter: same domain via Iranian + global resolvers, compared. */
    private suspend fun dnsHunter(input: String): String {
        val domain = SilcoNetToolsLogic.normalizeDomain(
            input.trim().ifEmpty { "google.com" }
        ) ?: return getString(R.string.silco_tool_invalid_host, input.trim())
        val lines = coroutineScope {
            SilcoNetToolsLogic.HUNTER_RESOLVERS.map { resolver ->
                async(Dispatchers.IO) {
                    val answers = runCatching {
                        DatagramSocket().use { socket ->
                            socket.soTimeout = 2500
                            socket.connect(InetAddress.getByName(resolver), 53)
                            val queryId = kotlin.random.Random.nextInt(65536)
                            val q = SilcoNetToolsLogic.buildDnsQuery(domain, queryId)!!
                            socket.send(DatagramPacket(q, q.size))
                            val buf = ByteArray(2048); val pkt = DatagramPacket(buf, buf.size)
                            socket.receive(pkt)
                            SilcoNetToolsLogic.parseDnsAnswers(buf, pkt.length, queryId)
                        }
                    }.getOrDefault(emptyList())
                    resolver to answers
                }
            }.awaitAll()
        }
        val answered = lines.filter { it.second.isNotEmpty() }
        val distinct = answered.map { it.second.toSet() }.distinct().size
        val body = lines.joinToString("\n") { (r, a) ->
            if (a.isEmpty()) getString(R.string.silco_hunter_none, r)
            else getString(R.string.silco_hunter_line, r, a.joinToString(", "))
        }
        // No answers at all (or only one resolver answering) is not
        // "resolvers agree".
        return body + "\n" + when {
            answered.isEmpty() -> getString(R.string.silco_hunter_no_answers)
            distinct > 1 -> getString(R.string.silco_hunter_diff)
            answered.size == 1 -> getString(R.string.silco_hunter_one_answer)
            else -> getString(R.string.silco_hunter_same)
        }
    }

    /** ECH fetcher: real HTTPS record via DoH; paste result into config ECH field. */
    private fun echFetch(input: String): String {
        val domain = SilcoNetToolsLogic.normalizeDomain(input)
            ?: return getString(R.string.silco_tool_invalid_host, input.trim())
        val json = fetchJson("https://cloudflare-dns.com/dns-query?name=$domain&type=HTTPS", "application/dns-json")
            ?: return getString(R.string.silco_ech_none, domain)
        val ech = SilcoNetToolsLogic.echFromDohText(json.toString())
            ?: return getString(R.string.silco_ech_none, domain)
        return getString(R.string.silco_ech_result, domain, ech)
    }

    /**
     * Download into the app's own Downloads directory (scoped storage: no
     * permission, always writable, removed with the app). The file name is
     * sanitised, existing files are never overwritten, and a partial file
     * from a failed/incomplete download is deleted.
     */
    private fun downloadFile(input: String): String {
        val raw = input.trim()
        if (raw.isEmpty()) return getString(R.string.silco_download_hint)
        val url = raw.toHttpUrlOrNull()
            ?: return getString(R.string.silco_tool_invalid_url, raw)
        if (url.scheme != "http" && url.scheme != "https") {
            return getString(R.string.silco_tool_invalid_url, raw)
        }
        val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(filesDir, Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() && !dir.mkdirs()) {
            return getString(R.string.silco_error_detail, dir.absolutePath)
        }
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url(url).header("User-Agent", "SilcoNG").build()
        var file: File? = null
        try {
            client.newCall(request).execute().use { res ->
                if (!res.isSuccessful) return getString(R.string.silco_download_failed, res.code)
                val body = res.body ?: return getString(R.string.silco_download_empty)
                // Name after redirects/Content-Disposition, not just the
                // pasted URL (".../download?id=1" carries no file name).
                val name = SilcoToolLogic.sanitizeFileName(
                    SilcoToolLogic.contentDispositionFileName(res.header("Content-Disposition"))
                        ?: res.request.url.pathSegments.lastOrNull().orEmpty(),
                    "silco-download"
                )
                var candidate = File(dir, name)
                var suffix = 1
                while (candidate.exists()) {
                    val dot = name.lastIndexOf('.')
                    candidate = if (dot > 0) {
                        File(dir, "${name.substring(0, dot)} ($suffix)${name.substring(dot)}")
                    } else {
                        File(dir, "$name ($suffix)")
                    }
                    suffix++
                }
                file = candidate
                val expected = body.contentLength()
                var written = 0L
                body.byteStream().use { stream ->
                    candidate.outputStream().use { out ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val n = stream.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            written += n
                        }
                    }
                }
                if (written <= 0) {
                    candidate.delete()
                    return getString(R.string.silco_download_empty)
                }
                if (expected > 0 && written < expected) {
                    candidate.delete()
                    return getString(R.string.silco_download_incomplete)
                }
            }
        } catch (e: Exception) {
            file?.delete()
            throw e
        }
        val saved = file ?: return getString(R.string.silco_download_empty)
        return getString(
            R.string.silco_download_done, saved.absolutePath,
            "%.1f".format(java.util.Locale.US, saved.length() / 1024.0)
        )
    }

    // ── Text & QR tools ──────────────────────────────────────────────────

    private fun base64Tool(input: String, encode: Boolean): String {
        // Encoding takes the text exactly as typed, so an all-space
        // payload is data, not empty input.
        if (if (encode) input.isEmpty() else input.isBlank()) {
            return getString(R.string.silco_text_empty)
        }
        return if (encode) {
            // Encode the text exactly as typed; trimming would silently
            // change the payload (leading/trailing spaces are data).
            val (standard, urlSafe) = SilcoToolLogic.base64Encode(input)
            getString(R.string.silco_b64_standard, standard) + "\n" +
                getString(R.string.silco_b64_urlsafe, urlSafe)
        } else {
            SilcoToolLogic.base64Decode(input)
                ?: getString(R.string.silco_decode_failed, getString(R.string.silco_b64_invalid))
        }
    }

    private fun makeQr(input: String, onBitmap: (android.graphics.Bitmap?) -> Unit): String {
        // Exact text: leading/trailing spaces are part of the payload.
        val text = input
        if (text.isEmpty()) {
            onBitmap(null)
            return getString(R.string.silco_text_empty)
        }
        // QR capacity is in bytes: 1800 Persian chars are ~3600
        // UTF-8 bytes and can never encode.
        if (text.toByteArray(Charsets.UTF_8).size > 1800) {
            onBitmap(null)
            return getString(R.string.silco_qr_too_long)
        }
        val bitmap = runCatching { QRCodeDecoder.createQRCode(text, 512) }.getOrNull()
        onBitmap(bitmap)
        return if (bitmap != null) getString(R.string.silco_qr_created)
        else getString(R.string.silco_qr_failed)
    }

    /** QR image -> text, using the same decoder as config import. */
    private fun decodeQrImage(uri: Uri): String {
        val text = runCatching {
            QRCodeDecoder.syncDecodeQRCode(contentResolver, uri)
        }.getOrNull()
        return text?.takeIf { it.isNotEmpty() }
            ?: getString(R.string.silco_qr_decode_failed)
    }

    /**
     * Saves the generated QR as a PNG the user can find again: gallery
     * (Pictures/SilcoNG) on Android 10+, app Pictures folder below that.
     * Honest result either way; a partial MediaStore row is removed.
     */
    private fun saveQrBitmap(bitmap: android.graphics.Bitmap): String {
        val name = "silco-qr-" + System.currentTimeMillis() + ".png"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/SilcoNG"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
            ) ?: return getString(R.string.silco_qr_save_failed)
            val written = runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                } ?: false
            }.getOrDefault(false)
            if (!written) {
                runCatching { contentResolver.delete(uri, null, null) }
                return getString(R.string.silco_qr_save_failed)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            val published = runCatching {
                contentResolver.update(uri, values, null, null)
            }.getOrDefault(0)
            if (published <= 0) {
                // Still pending = invisible in the gallery; do not
                // report a save nobody can find.
                runCatching { contentResolver.delete(uri, null, null) }
                return getString(R.string.silco_qr_save_failed)
            }
            return getString(
                R.string.silco_qr_saved,
                Environment.DIRECTORY_PICTURES + "/SilcoNG/" + name
            )
        }
        val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            ?: File(filesDir, Environment.DIRECTORY_PICTURES)
        if (!dir.exists() && !dir.mkdirs()) {
            return getString(R.string.silco_qr_save_failed)
        }
        val file = File(dir, name)
        val written = runCatching {
            file.outputStream().use { out ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
        }.getOrDefault(false)
        if (!written) {
            file.delete()
            return getString(R.string.silco_qr_save_failed)
        }
        return getString(R.string.silco_qr_saved, file.absolutePath)
    }

    // ── Config tools ─────────────────────────────────────────────────────

    /**
     * Config IP modifier: only the authority host (and port, when the
     * replacement carries one) changes. Userinfo, query (SNI/host/path…)
     * and the remark fragment are preserved exactly.
     */
    private fun vlessModifier(input: String): String {
        val lines = input.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return getString(R.string.silco_vless_hint)
        val configIndex = lines.indexOfFirst { it.contains("://") && it.contains("@") }
        if (configIndex < 0) return getString(R.string.silco_vless_hint)
        val config = lines[configIndex]
        val replacements = lines.filterIndexed { index, _ -> index != configIndex }
        if (replacements.isEmpty()) return getString(R.string.silco_vless_ips_hint)
        val modified = mutableListOf<String>()
        var invalid = (replacements.size - 100).coerceAtLeast(0)
        for (replacement in replacements.take(100)) {
            // Another config line is not a replacement host; extracting
            // its host silently would produce a config nobody asked for.
            val out = if (replacement.contains("://")) null
            else SilcoToolLogic.modifyConfigHost(config, replacement)
            if (out == null) invalid++ else modified += out
        }
        if (modified.isEmpty()) return getString(R.string.silco_vless_no_valid)
        val result = modified.distinct().joinToString("\n")
        return if (invalid > 0) {
            result + "\n" + getString(R.string.silco_vless_invalid_lines, invalid)
        } else result
    }

    /**
     * Extract configs from pasted text (also from a Base64 blob), import
     * them, and report found vs actually imported. Trailing punctuation
     * from chat/markdown and HTML entities are cleaned first.
     */
    private fun extractConfigs(input: String): String {
        if (input.isBlank()) return getString(R.string.silco_text_empty)
        val found = SilcoToolLogic.extractConfigs(input)
        if (found.isEmpty()) return getString(R.string.silco_extract_none)
        val (count, _) = AngConfigManager.importBatchConfig(found.joinToString("\n"), "", true)
        LogUtil.i(AppConfig.TAG, "SilcoExtras: extracted ${found.size} configs, imported $count")
        if (count > 0) DataChangeBus.notify(DataChangeBus.Reason.SERVERS)
        val head = if (count > 0) {
            getString(R.string.silco_extract_done, found.size, count)
        } else {
            getString(R.string.silco_extract_none_imported, found.size)
        }
        val listed = found.take(20).joinToString("\n")
        val more = if (found.size > 20) "\n…" else ""
        return head + "\n" + listed + more
    }

    // ── Diagnostics ──────────────────────────────────────────────────────

    /**
     * Real leak test: the actual exit IP/location, whether a VPN transport
     * is up, which DNS servers the VPN network itself uses versus the
     * physical network's (same resolver on both = DNS can bypass the
     * tunnel), and a global IPv6 address on the physical network with no
     * IPv6 inside the VPN (IPv6 leak risk).
     */
    private fun leakTest(): String {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val networks = cm?.allNetworks?.toList().orEmpty()
        fun caps(n: android.net.Network) = cm?.getNetworkCapabilities(n)
        fun link(n: android.net.Network) = cm?.getLinkProperties(n)
        val vpnNetwork = networks.firstOrNull {
            caps(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        val physical = networks.filter {
            it != vpnNetwork &&
                caps(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
        val vpnDns = vpnNetwork?.let { link(it)?.dnsServers }
            ?.mapNotNull { it.hostAddress }?.toSet().orEmpty()
        val physicalDns = physical.flatMap { link(it)?.dnsServers.orEmpty() }
            .mapNotNull { it.hostAddress }.toSet()
        val shownDns = if (vpnNetwork != null) vpnDns else physicalDns

        val lines = mutableListOf<String>()
        lines += ipInfo()
        lines += getString(
            R.string.silco_leak_vpn,
            getString(if (vpnNetwork != null) R.string.silco_yes else R.string.silco_no)
        )
        lines += getString(
            R.string.silco_leak_dns,
            shownDns.joinToString().ifEmpty { getString(R.string.silco_unknown) }
        )
        when {
            vpnNetwork == null -> lines += getString(R.string.silco_leak_no_vpn)
            vpnDns.isEmpty() -> lines += getString(R.string.silco_leak_dns_unknown)
            vpnDns.intersect(physicalDns).isNotEmpty() ->
                lines += getString(R.string.silco_leak_dns_possible)
            else -> lines += getString(R.string.silco_leak_ok)
        }
        if (vpnNetwork != null) {
            val physicalV6 = physical.flatMap { link(it)?.linkAddresses.orEmpty() }
                .mapNotNull { it.address.hostAddress }
                .any { it.contains(':') && !SilcoToolLogic.isPrivateOrLocalIp(it) }
            val vpnV6 = link(vpnNetwork)?.linkAddresses.orEmpty()
                .mapNotNull { it.address.hostAddress }
                .any { it.contains(':') && !SilcoToolLogic.isPrivateOrLocalIp(it) }
            if (physicalV6 && !vpnV6) lines += getString(R.string.silco_leak_ipv6_possible)
        }
        return lines.joinToString("\n")
    }

    private suspend fun selfTest(): String {
        val checks = mutableListOf<String>()
        checks += getString(
            R.string.silco_selftest_core,
            runCatching {
                if (com.v2ray.ang.core.CoreNativeManager.initCoreEnv(this)) {
                    getString(R.string.silco_selftest_ready)
                } else {
                    getString(R.string.silco_selftest_error, "native core unavailable")
                }
            }.getOrElse { getString(R.string.silco_selftest_error, it.message) }
        )
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val vpnUp = cm?.allNetworks?.any {
            cm.getNetworkCapabilities(it)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } == true
        checks += getString(
            R.string.silco_leak_vpn,
            getString(if (vpnUp) R.string.silco_yes else R.string.silco_no)
        )
        val (internetMs, dns) = coroutineScope {
            val internet = async(Dispatchers.IO) {
                tcpMs("1.1.1.1", 443, 2500)
            }
            val dnsResult = async(Dispatchers.IO) { dnsLatency() }
            internet.await() to dnsResult.await()
        }
        checks += getString(
            R.string.silco_selftest_internet,
            if (internetMs > 0) getString(R.string.silco_selftest_connected)
            else getString(R.string.silco_selftest_disconnected)
        )
        checks += "DNS: " + dns.lines().getOrNull(1).orEmpty()
            .ifEmpty { dns.lines().firstOrNull().orEmpty() }
        val selected = MmkvManager.getSelectServer()
            ?.let { MmkvManager.decodeServerConfig(it)?.remarks }
        checks += if (selected.isNullOrBlank()) {
            getString(R.string.silco_no_server_selected)
        } else {
            getString(R.string.silco_selftest_selected, selected)
        }
        return checks.joinToString("\n")
    }

    companion object {
        private const val KEY_LAST_GUID = "silco_last_guid"
        private const val KEY_LAST_PING = "silco_last_ping"
        private val TIMEOUT_OPTIONS = listOf(600, 1200, 2000, 3000)
        private val DEFAULT_PORTS = listOf(80, 443, 53, 8080, 8443, 2053, 2083, 2087, 2096, 8880)
        const val EXTRA_SECTION = "silco_section"
        /** Result extra: SilcoConnect.Lane name main should connect. */
        const val EXTRA_CONNECT_LANE = "silco_connect_lane"
        /** Result extra: connect tool ("auto"/"last") main should run. */
        const val EXTRA_CONNECT_TOOL = "silco_connect_tool"
        const val SECTION_TOOLS = "tools"
        const val SECTION_WARP = "warp"
        const val SECTION_PSIPHON = "psiphon"
        const val SECTION_CDN = "cdn"
        const val KEY_AUTO_OPEN = "silco_auto_open"
        private const val KEY_PING_TIMEOUT = "silco_ping_timeout"
        private const val KEY_PING_SAMPLES = "silco_ping_samples"
    }
}

/**
 * Pure parsing/validation for the Tools screen, kept free of Android APIs
 * so it is unit-testable: host[:port] parsing, Base64 (standard + URL-safe),
 * config extraction, config host replacement and file-name sanitising.
 */
internal object SilcoToolLogic {

    private const val MAX_LIST_TARGETS = 100

    enum class ParseError { EMPTY, INVALID_HOST, INVALID_PORT }

    data class HostPorts(
        val host: String,
        val ports: List<Int>,
        val error: ParseError? = null
    )

    private val HOSTNAME_LABEL = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")

    fun isIpv4(text: String): Boolean {
        val parts = text.split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.length == 1 || part[0] != '0') && part.toInt() in 0..255
        }
    }

    fun isIpv6(text: String): Boolean {
        // Optional zone id ("fe80::1%eth0"); the address part must be strict:
        // at most one "::", no stray leading/trailing single colon, an IPv4
        // tail only as the final group, and exactly 8 groups uncompressed.
        val address = text.substringBefore('%')
        if (text.contains('%') && text.substringAfter('%').let {
                it.isEmpty() || !it.all { c -> c.isLetterOrDigit() || c in "._-" }
            }
        ) return false
        if (!address.contains(':')) return false
        val compressions = address.split("::").size - 1
        if (compressions > 1) return false
        fun groupUnits(groups: List<String>, isTail: Boolean): Int? {
            var units = 0
            for ((index, group) in groups.withIndex()) {
                when {
                    group.isEmpty() -> return null
                    isIpv4(group) -> {
                        if (!isTail || index != groups.lastIndex) return null
                        units += 2
                    }
                    group.length <= 4 && group.all {
                        it.isDigit() || it.lowercaseChar() in 'a'..'f'
                    } -> units += 1
                    else -> return null
                }
            }
            return units
        }
        return if (compressions == 1) {
            val head = address.substringBefore("::")
            val tail = address.substringAfter("::")
            val headUnits = if (head.isEmpty()) 0
            else groupUnits(head.split(':'), isTail = false) ?: return false
            val tailUnits = if (tail.isEmpty()) 0
            else groupUnits(tail.split(':'), isTail = true) ?: return false
            // "::" stands for at least one all-zero group.
            headUnits + tailUnits <= 7
        } else {
            groupUnits(address.split(':'), isTail = true) == 8
        }
    }

    /** Punycode form of a (possibly internationalised) host name, or the input. */
    fun toAsciiHost(host: String): String =
        if (host.all { it.code < 128 }) host
        else runCatching { java.net.IDN.toASCII(host) }.getOrDefault(host)

    fun isValidHostOrIp(text: String): Boolean {
        val host = toAsciiHost(text.trim().trimEnd('.'))
        if (host.isEmpty() || host.length > 253) return false
        if (isIpv4(host) || isIpv6(host)) return true
        if (host.contains(':') || host.contains(' ') || host.contains('_')) return false
        // A dotted all-numeric name that is not a valid IPv4 is not a host.
        if (host.all { it.isDigit() || it == '.' }) return false
        return host.split('.').all { HOSTNAME_LABEL.matches(it) }
    }

    fun isPrivateOrLocalIp(text: String): Boolean {
        val ip = text.substringBefore('%').lowercase()
        if (isIpv4(ip)) {
            val o = ip.split('.').map { it.toInt() }
            return o[0] == 10 || o[0] == 127 || o[0] == 0 ||
                (o[0] == 192 && o[1] == 168) ||
                (o[0] == 172 && o[1] in 16..31) ||
                (o[0] == 169 && o[1] == 254) ||
                (o[0] == 100 && o[1] in 64..127) ||
                (o[0] == 192 && o[1] == 0 && o[2] == 0) ||
                (o[0] == 192 && o[1] == 0 && o[2] == 2) ||
                (o[0] == 198 && o[1] == 51 && o[2] == 100) ||
                (o[0] == 203 && o[1] == 0 && o[2] == 113) ||
                (o[0] == 198 && o[1] in 18..19) ||
                o[0] >= 224 // multicast + reserved, incl. 255.255.255.255
        }
        if (!isIpv6(ip)) return false
        // IPv4-mapped/compatible forms inherit the IPv4 verdict.
        val mapped = ip.substringAfterLast(':')
        if (isIpv4(mapped) && (ip.startsWith("::ffff:") || ip.startsWith("::"))) {
            return isPrivateOrLocalIp(mapped)
        }
        if (ip == "::" || ip == "::1") return true
        val firstGroup = ip.substringBefore(':').ifEmpty { "0" }.toIntOrNull(16) ?: return false
        return (firstGroup and 0xFFC0) == 0xFE80 || // fe80::/10 link-local
            (firstGroup and 0xFE00) == 0xFC00 || // fc00::/7 unique-local
            (firstGroup and 0xFF00) == 0xFF00 || // ff00::/8 multicast
            ip.startsWith("2001:db8:") || ip == "2001:db8::" // documentation
    }

    /**
     * Parses `host`, `host:port`, `host:80,443`, `scheme://user@host:8443/p`
     * and `[ipv6]:port`. A bare IPv6 address (several colons, no brackets)
     * is taken as the host with the default ports.
     */
    fun parseHostPorts(input: String, defaultPorts: List<Int>): HostPorts {
        var text = input.trim()
        if (text.isEmpty()) return HostPorts("", emptyList(), ParseError.EMPTY)
        text = text.replace(Regex("^[A-Za-z][A-Za-z0-9+.-]*://"), "")
        text = text.substringBefore('/').substringBefore('?').substringBefore('#')
        if (text.contains('@')) text = text.substringAfterLast('@')
        if (text.isEmpty()) return HostPorts("", emptyList(), ParseError.EMPTY)

        var host: String
        var portPart: String? = null
        var bracketed = false
        if (text.startsWith("[")) {
            bracketed = true
            val close = text.indexOf(']')
            if (close < 0) return HostPorts(text, emptyList(), ParseError.INVALID_HOST)
            host = text.substring(1, close)
            val rest = text.substring(close + 1)
            if (rest.isNotEmpty()) {
                if (!rest.startsWith(":")) return HostPorts(host, emptyList(), ParseError.INVALID_HOST)
                portPart = rest.substring(1)
            }
        } else if (text.count { it == ':' } == 1) {
            host = text.substringBefore(':')
            portPart = text.substringAfter(':')
        } else {
            host = text
        }
        host = toAsciiHost(host.trim().trimEnd('.'))
        // Brackets are IP-literal syntax; "[example.com]" is not a host.
        if (bracketed && !isIpv4(host) && !isIpv6(host)) {
            return HostPorts(host, emptyList(), ParseError.INVALID_HOST)
        }
        if (!isValidHostOrIp(host)) return HostPorts(host, emptyList(), ParseError.INVALID_HOST)

        if (portPart == null) return HostPorts(host, defaultPorts)
        // A colon was typed, so an empty port ("host:", "host:,") is an
        // error, not a silent fall-back to the default ports.
        val ports = portPart.split(',').map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { token -> if (token.all { it.isDigit() }) token.toIntOrNull() else null }
        if (ports.isEmpty() || ports.any { it == null || it !in 1..65535 } || ports.size > 32) {
            return HostPorts(host, emptyList(), ParseError.INVALID_PORT)
        }
        return HostPorts(host, ports.filterNotNull().distinct())
    }

    /**
     * Parses a host list (lines/commas/semicolons/spaces, each `host[:port]`),
     * falling back to [defaults] when the input is empty. Returns the valid
     * (host, port) targets plus the entries that did not parse.
     */
    fun parseHostList(
        input: String,
        defaults: List<String>
    ): Pair<List<Pair<String, Int>>, List<String>> {
        // Split on whitespace/semicolons first, then on commas — but a comma
        // between port numbers ("a.com:80,443") belongs to that entry, it
        // does not start a new one. Pure-number comma segments rejoin the
        // previous entry; every listed port becomes its own target.
        val allEntries = if (input.isBlank()) defaults
        else input.split(Regex("[\\s;]+")).filter { it.isNotBlank() }.flatMap { token ->
            val parts = mutableListOf<String>()
            for (segment in token.split(',')) {
                if (segment.isNotEmpty() && segment.all { it.isDigit() } &&
                    parts.isNotEmpty() && parts.last().contains(':')
                ) {
                    parts[parts.lastIndex] = parts.last() + "," + segment
                } else if (segment.isNotBlank()) {
                    parts += segment
                }
            }
            parts
        }
        val targets = mutableListOf<Pair<String, Int>>()
        val invalid = mutableListOf<String>()
        for (entry in allEntries.take(20)) {
            val parsed = parseHostPorts(entry, listOf(443))
            if (parsed.error != null) {
                invalid += entry
            } else {
                // Cap the expanded (host, port) targets: 20 entries of 32
                // ports each would otherwise fire 640 parallel connects.
                var dropped = false
                for (port in parsed.ports) {
                    if (targets.size >= MAX_LIST_TARGETS) {
                        dropped = true
                        break
                    }
                    targets += parsed.host to port
                }
                if (dropped) invalid += entry
            }
        }
        // Entries past the 20-entry cap are reported, not silently dropped
        // (bounded, so a huge paste cannot flood the result).
        invalid += allEntries.drop(20).take(20)
        return targets.distinct() to invalid
    }

    /** Standard Base64 and URL-safe (no padding) encodings of [text]. */
    fun base64Encode(text: String): Pair<String, String> {
        val bytes = text.encodeToByteArray()
        val standard = Base64.Default.encode(bytes)
        val urlSafe = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(bytes)
        return standard to urlSafe
    }

    /**
     * Decodes standard or URL-safe Base64, with or without padding, ignoring
     * whitespace. Returns null for anything that is not valid Base64 UTF-8.
     */
    fun base64Decode(text: String): String? {
        val cleaned = text.trimStart('\uFEFF').filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return null
        val padding = cleaned.length - cleaned.trimEnd('=').length
        val unpadded = cleaned.trimEnd('=')
        if (unpadded.isEmpty() || unpadded.contains('=')) return null
        // Padding, when present, must be exactly the amount the length needs.
        if (padding > 2) return null
        if (padding > 0 && (cleaned.length % 4 != 0 || unpadded.length % 4 != 4 - padding)) {
            return null
        }
        if (unpadded.length % 4 == 1) return null
        if (!unpadded.all {
                it.isLetterOrDigit() || it == '+' || it == '/' || it == '-' || it == '_'
            }
        ) return null
        // Standard and URL-safe alphabets do not mix in one blob.
        if (unpadded.any { it == '+' || it == '/' } &&
            unpadded.any { it == '-' || it == '_' }
        ) return null
        val standard = unpadded.replace('-', '+').replace('_', '/')
        return try {
            val bytes = Base64.Default.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
                .decode(standard)
            // Strict UTF-8: binary garbage is not decoded text (the lenient
            // decodeToString would silently substitute U+FFFD).
            java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            null
        }
    }

    private val CONFIG_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])(vless|vmess|ss|trojan|hysteria2|hy2|hysteria|tuic|socks5|socks4|socks|wireguard|masque|v2rayn)://[^\s"'<>`]+"""
    )

    /**
     * Finds share-link configs in free text. HTML entities are unescaped,
     * trailing chat/markdown punctuation is stripped, schemes are
     * lower-cased, duplicates removed. If nothing is found and the whole
     * text is a Base64 blob, it is decoded and searched again.
     */
    fun extractConfigs(text: String): List<String> = extractConfigs(text, depth = 0)

    private fun extractConfigs(text: String, depth: Int): List<String> {
        val unescaped = text
            .replace("&amp;", "&")
            .replace("&#38;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
        val found = CONFIG_REGEX.findAll(unescaped).map { match ->
            val raw = match.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}')
            val schemeEnd = raw.indexOf("://")
            raw.substring(0, schemeEnd).lowercase() + raw.substring(schemeEnd)
        }.distinct().take(500).toList()
        if (found.isNotEmpty() || depth >= 2) return found
        // No plain configs: the text may be a Base64 subscription blob, on
        // its own or labelled ("sub: <blob>"). Try the whole text, then
        // each long Base64-looking token in it.
        val candidates = (listOf(text.trim()) +
            Regex("[A-Za-z0-9+/=_-]{24,}").findAll(text).map { it.value }.take(10)).distinct()
        for (candidate in candidates) {
            val decoded = base64Decode(candidate) ?: continue
            if (decoded == candidate) continue
            val inner = extractConfigs(decoded, depth + 1)
            if (inner.isNotEmpty()) return inner
        }
        return emptyList()
    }

    /**
     * Replaces only the authority host of a share link, preserving userinfo,
     * path, query and fragment exactly. [replacement] is `host`,
     * `host:port` or `[ipv6]:port`; without a port the config's own port is
     * kept. Returns null when either side does not parse.
     */
    fun modifyConfigHost(config: String, replacement: String): String? {
        val schemeEnd = config.indexOf("://")
        if (schemeEnd <= 0) return null
        val rest = config.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        val suffix = rest.substring(authorityEnd)
        val at = authority.lastIndexOf('@')
        if (at < 0) return null
        val userinfo = authority.substring(0, at + 1)
        val oldHostPort = authority.substring(at + 1)
        val oldPort: String? = if (oldHostPort.startsWith("[")) {
            val close = oldHostPort.indexOf(']')
            if (close < 0) return null
            oldHostPort.substring(close + 1).removePrefix(":").ifEmpty { null }
        } else if (oldHostPort.count { it == ':' } == 1) {
            oldHostPort.substringAfter(':').ifEmpty { null }
        } else null
        if (oldPort != null && (oldPort.toIntOrNull() ?: 0) !in 1..65535) return null

        val parsed = parseHostPorts(replacement.trim(), emptyList())
        // One replacement line makes one config: a multi-port replacement
        // ("1.2.3.4:80,443") must not silently drop every port but the first.
        if (parsed.error != null || parsed.ports.size > 1) return null
        val newHost = if (isIpv6(parsed.host)) "[${parsed.host}]" else parsed.host
        val newPort = parsed.ports.firstOrNull()?.toString() ?: oldPort
        val portPart = if (newPort != null) ":$newPort" else ""
        return config.substring(0, schemeEnd + 3) + userinfo + newHost + portPart + suffix
    }

    /**
     * File name from a Content-Disposition header (`filename*=UTF-8''…`
     * wins over `filename="…"`), or null when the header carries none.
     * The result still goes through [sanitizeFileName] before use.
     */
    fun contentDispositionFileName(header: String?): String? {
        if (header.isNullOrBlank()) return null
        Regex("""(?i)filename\*\s*=\s*[^']*'[^']*'([^;]+)""").find(header)?.let { match ->
            val encoded = match.groupValues[1].trim().trim('"')
            val decoded = runCatching {
                java.net.URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
            }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        Regex("""(?i)filename\s*=\s*"([^"]+)"""").find(header)?.let {
            return it.groupValues[1].takeIf { name -> name.isNotBlank() }
        }
        Regex("""(?i)filename\s*=\s*([^;]+)""").find(header)?.let {
            return it.groupValues[1].trim().trim('"').takeIf { name -> name.isNotBlank() }
        }
        return null
    }

    /** Safe single file name: no paths, no illegal characters, bounded length. */
    fun sanitizeFileName(raw: String, fallback: String): String {
        var name = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        name = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim('.', ' ')
        if (name.isEmpty() || name == "." || name == "..") return fallback
        if (name.length > 120) {
            val dot = name.lastIndexOf('.')
            name = if (dot > 0 && name.length - dot <= 10) {
                name.substring(0, 120 - (name.length - dot)) + name.substring(dot)
            } else {
                name.substring(0, 120)
            }
        }
        return name
    }
}
