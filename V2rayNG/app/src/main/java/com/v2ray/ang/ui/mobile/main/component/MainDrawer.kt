package com.v2ray.ang.ui.mobile.main.component

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.AppDivider
import com.v2ray.ang.ui.mobile.compose.LocalDarkTheme
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar

// Drawer icons all render at a fixed 24dp (see MainDrawerContent) and each
// Silco drawable is optically normalised inside its 24dp box (~20dp glyph,
// centred): official Psiphon P (medium), WARP cloud, CDN globe-nodes,
// Emergency beacon, Tools wrench. No generic shield/error/cloud duplicates.
enum class MainDestination(@DrawableRes val iconRes: Int, @StringRes val labelRes: Int) {
    Subscriptions(R.drawable.ic_subscriptions_24dp, R.string.title_sub_setting),
    PerAppProxy(R.drawable.ic_per_apps_24dp, R.string.per_app_proxy_settings),
    Routing(R.drawable.ic_routing_24dp, R.string.routing_settings_title),
    UserAssets(R.drawable.ic_file_24dp, R.string.title_user_asset_setting),
    Settings(R.drawable.ic_settings_24dp, R.string.title_settings),
    Logcat(R.drawable.ic_logcat_24dp, R.string.silco_logs_title),
    CheckUpdate(R.drawable.ic_check_update_24dp, R.string.update_check_for_update),
    BackupRestore(R.drawable.ic_restore_24dp, R.string.title_configuration_backup_restore),
    About(R.drawable.ic_about_24dp, R.string.title_about),
    SilcoExtras(R.drawable.ic_tools_24dp, R.string.silco_extras_title),
    SilcoWarp(R.drawable.ic_warp_logo, R.string.silco_warp_settings),
    SilcoPsiphon(R.drawable.ic_psiphon_logo, R.string.silco_psiphon_settings),
    SilcoCdn(R.drawable.ic_cdn_24dp, R.string.silco_cdn_settings),
    SilcoEmergency(R.drawable.ic_emergency_24dp, R.string.silco_emergency_title)
}

internal val primaryDrawerItems = listOf(
    MainDestination.Subscriptions,
    MainDestination.PerAppProxy,
    MainDestination.Routing,
    MainDestination.UserAssets,
    MainDestination.Settings,
    MainDestination.SilcoExtras,
    MainDestination.SilcoWarp,
    MainDestination.SilcoPsiphon,
    MainDestination.SilcoCdn,
    MainDestination.SilcoEmergency,
    MainDestination.Logcat
)

internal val drawerItems = primaryDrawerItems + listOf(
    MainDestination.CheckUpdate,
    MainDestination.BackupRestore,
    MainDestination.About
)

@Composable
fun MainDrawerContent(drawerState: DrawerState, onNavigate: (MainDestination) -> Unit) {
    val drawerScrollState = rememberScrollState()

    ModalDrawerSheet(
        drawerState = drawerState,
        modifier = Modifier.fillMaxWidth(0.75f),
        drawerContainerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(drawerScrollState)
                .verticalScrollbar(drawerScrollState)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(198.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val isDarkTheme = LocalDarkTheme.current
                    var showPanel by remember { mutableStateOf(false) }
                    if (showPanel) {
                        OwnerPanel { showPanel = false }
                    }
                    Image(
                        painter = painterResource(R.mipmap.ic_launcher_foreground),
                        contentDescription = null,
                        modifier = Modifier.size(112.dp).pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = { showPanel = true })
                        },
                        colorFilter = if (isDarkTheme) {
                            ColorFilter.tint(Color.White, BlendMode.SrcIn)
                        } else {
                            null
                        }
                    )
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.silcong_developed_by),
                        modifier = Modifier.padding(top = 3.dp),
                        // Small, light credit line; letterSpacing stays 0 so the
                        // Persian translation's joined letters are not broken up.
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            letterSpacing = 0.sp
                        ),
                        fontWeight = FontWeight.Light,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            drawerItems.forEachIndexed { index, item ->
                if (index == primaryDrawerItems.size) AppDivider()
                NavigationDrawerItem(
                    label = { Text(stringResource(item.labelRes)) },
                    selected = false,
                    onClick = { onNavigate(item) },
                    icon = {
                        Icon(
                            painterResource(item.iconRes),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp)
                        )
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )
            }
        }
    }
}


// Lockout state lives outside the composition: dismissing and
// reopening the panel used to reset failures and the delay.
private object OwnerPanelLock {
    @Volatile var failures = 0
    @Volatile var lockUntilMs = 0L
    fun secondsLeft(): Int =
        ((lockUntilMs - System.currentTimeMillis() + 999) / 1000)
            .toInt().coerceAtLeast(0)
}

@Composable
private fun OwnerPanel(onBack: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var unlocked by remember { mutableStateOf(false) }
    var stats by remember { mutableStateOf("") }
    // Brief lockout after repeated failures (attempt delay). The
    // stored check stays SHA-256 of the password: only that hash
    // exists in the app, so a salted slow hash cannot be derived
    // without the plaintext and would break the existing password.
    var lockSecondsLeft by remember {
        mutableStateOf(OwnerPanelLock.secondsLeft())
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.runtime.LaunchedEffect(lockSecondsLeft) {
        if (lockSecondsLeft > 0) {
            kotlinx.coroutines.delay(1_000)
            lockSecondsLeft--
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onBack) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!unlocked) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        singleLine = true,
                        enabled = lockSecondsLeft == 0,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                            autoCorrectEnabled = false
                        ),
                        visualTransformation = PasswordVisualTransformation()
                    )
                    if (lockSecondsLeft > 0) {
                        Text(
                            stringResource(R.string.silco_owner_try_again, lockSecondsLeft),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Button(
                        enabled = lockSecondsLeft == 0 && input.isNotEmpty(),
                        onClick = {
                            val attempt = input
                            input = "" // cleared on success AND failure
                            val hash = MessageDigest.getInstance("SHA-256")
                                .digest(attempt.toByteArray())
                                .joinToString("") { "%02x".format(it) }
                            if (MessageDigest.isEqual(
                                    hash.toByteArray(),
                                    "6e25f7516e54e5f1ca3a8e1c8b76d04b24e5b6c32d5f8f28e2b0b9f191df932e"
                                        .toByteArray()
                                )
                            ) {
                                OwnerPanelLock.failures = 0
                                OwnerPanelLock.lockUntilMs = 0L
                                unlocked = true
                                scope.launch {
                                    stats = withContext(Dispatchers.IO) {
                                        var conn: HttpURLConnection? = null
                                        try {
                                            conn = URL("https://api.github.com/repos/alireza-spec/v2rayNG-Core/releases?per_page=20")
                                                .openConnection() as HttpURLConnection
                                            conn.connectTimeout = 10_000
                                            conn.readTimeout = 15_000
                                            conn.setRequestProperty("User-Agent", "SilcoNG")
                                            val arr = org.json.JSONArray(
                                                conn.inputStream.bufferedReader().readText()
                                            )
                                            buildString {
                                                for (i in 0 until arr.length()) {
                                                    val r = arr.getJSONObject(i)
                                                    val assets = r.getJSONArray("assets")
                                                    var total = 0
                                                    for (j in 0 until assets.length()) {
                                                        total += assets.getJSONObject(j)
                                                            .optInt("download_count")
                                                    }
                                                    append(r.optString("tag_name"))
                                                        .append(": ").append(total).append("\n")
                                                }
                                            }
                                        } catch (e: Exception) {
                                            "-"
                                        } finally {
                                            conn?.disconnect()
                                        }
                                    }
                                }
                            } else {
                                OwnerPanelLock.failures++
                                // Growing delay: 2s, 5s, 10s, then 30s.
                                lockSecondsLeft = when {
                                    OwnerPanelLock.failures >= 5 -> 30
                                    OwnerPanelLock.failures == 4 -> 10
                                    OwnerPanelLock.failures == 3 -> 5
                                    OwnerPanelLock.failures == 2 -> 2
                                    else -> 0
                                }
                                OwnerPanelLock.lockUntilMs =
                                    System.currentTimeMillis() +
                                        lockSecondsLeft * 1000L
                            }
                        }
                    ) { Text(stringResource(R.string.action_ok)) }
                } else {
                    Text(stats.ifEmpty { "..." })
                }
                Button(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            }
        }
    }
}
