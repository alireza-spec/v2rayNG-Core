package com.v2ray.ang.ui.mobile.main.component

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.v2ray.ang.R
import com.v2ray.ang.core.SilcoConnect
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.Utils
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TELEGRAM_CHANNEL = "https://t.me/V2rayAG"

/** Consumption gradient: green at start, yellow near the end, red at the end/expired. */
internal fun usageBarColor(fraction: Float?, expired: Boolean): Color {
    val green = Color(0xFF30A46C)
    val yellow = Color(0xFFF5D90A)
    val red = Color(0xFFE5484D)
    if (expired) return red
    val f = (fraction ?: 0f).coerceIn(0f, 1f)
    // Exact anchors: Compose lerp() interpolates in a perceptual color
    // space and does not return the anchor color itself at t=0/1, so
    // 0% / 70% / 100% drifted off green/yellow/red. Interpolate the
    // sRGB channels directly; anchors stay exact, gradient stays smooth.
    fun mix(a: Color, b: Color, t: Float): Color = Color(
        red = a.red + (b.red - a.red) * t,
        green = a.green + (b.green - a.green) * t,
        blue = a.blue + (b.blue - a.blue) * t,
        alpha = 1f,
    )
    return when {
        f <= 0f -> green
        f < 0.7f -> mix(green, yellow, f / 0.7f)
        f == 0.7f -> yellow
        f < 1f -> mix(yellow, red, (f - 0.7f) / 0.3f)
        else -> red
    }
}

/**
 * Per-subscription usage header (volume bar + expiry) with Telegram, info
 * and refresh actions. Shown for every real subscription except Emergency
 * and URL-less groups. Values come only from the panel's
 * Subscription-Userinfo header; missing data is shown honestly.
 */
@Composable
internal fun SubscriptionUsageHeader(
    groupId: String,
    subscription: SubscriptionItem?,
    // Rows are read only inside the info dialog (collected there), so
    // ping-result flushes that replace the row list do not recompose
    // this header on every flush.
    groupStateFlow: StateFlow<ServerGroupUiState>,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    if (groupId.isEmpty() || subscription == null) return
    if (subscription.url.isEmpty()) return
    if (subscription.remarks == SilcoConnect.EMERGENCY_NAME) return

    val context = LocalContext.current
    var showInfo by remember(groupId) { mutableStateOf(false) }
    val info = subscription.usageInfo
    // No defined volume and no defined time: no header section at all.
    // While real info is being fetched, show a loading skeleton only:
    // never an invented bar, percent or number.
    if (info == null || !info.isDefined) {
        if (refreshing) SubscriptionUsageSkeleton()
        return
    }
    val fraction = info.usedFraction
    val expired = info.expire > 0 && info.expire * 1000L < System.currentTimeMillis()
    val barColor = usageBarColor(fraction, expired)
    // Header numbers/date follow the same panel language as the
    // info dialog (saved panel choice wins, else the app
    // language, Auto = system) instead of always Latin digits.
    // Re-read on recomposition, so toggling the language in the
    // dialog updates the header when the dialog closes.
    val fa = panelIsFa(MmkvManager.decodeSettingsString(PREF_SUB_PANEL_LANG))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.sub_usage_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(
                onClick = { Utils.openUri(context, TELEGRAM_CHANNEL) },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_telegram_24dp),
                    contentDescription = stringResource(R.string.sub_usage_telegram),
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = { showInfo = true }, modifier = Modifier.size(36.dp)) {
                Icon(
                    painterResource(R.drawable.ic_info_24dp),
                    contentDescription = stringResource(R.string.sub_usage_info),
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onRefresh, enabled = !refreshing, modifier = Modifier.size(36.dp)) {
                if (refreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        painterResource(R.drawable.ic_refresh_24dp),
                        contentDescription = stringResource(R.string.sub_usage_refresh),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = usageSummaryText(subscription, fa),
                style = MaterialTheme.typography.bodySmall,
                color = if (expired) barColor else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = expirySummaryText(subscription, fa),
                style = MaterialTheme.typography.bodySmall,
                color = if (expired) barColor else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        // No real fraction (expiry-only panel): no bar at all, never 0%.
        if (fraction != null) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = barColor,
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f),
            )
        }
    }

    if (showInfo) {
        val groupState by groupStateFlow.collectAsStateWithLifecycle()
        SubscriptionInfoDialog(
            subscription = subscription,
            rows = groupState.rows,
            refreshing = refreshing,
            onRefresh = onRefresh,
            onDismiss = { showInfo = false },
        )
    }
}

@Composable
private fun usageSummaryText(subscription: SubscriptionItem, fa: Boolean): String {
    val info = subscription.usageInfo
    if (info == null || !info.hasVolume) return ""
    if (info.isUnlimited) {
        return if (info.usedKnown) {
            "${formatPanelTraffic(info.used, fa = fa)} / ${stringResource(R.string.sub_info_unlimited)}"
        } else stringResource(R.string.sub_info_unlimited)
    }
    return if (info.usedKnown) {
        "${formatPanelTraffic(info.used, fa = fa)} / ${formatPanelTraffic(info.total, fa = fa)}"
    } else formatPanelTraffic(info.total, fa = fa)
}

@Composable
private fun expirySummaryText(subscription: SubscriptionItem, fa: Boolean): String {
    val info = subscription.usageInfo
    if (info == null || info.expire <= 0) {
        return if (info != null && info.expireProvided) {
            stringResource(R.string.sub_usage_no_expiry)
        } else ""
    }
    // Same date rendering as the info dialog: Gregorian
    // yyyy-MM-dd HH:mm, digits localized to the panel language.
    // (Locale.getDefault() ignored the app/panel language and a
    // fa system locale could switch the calendar entirely.)
    val dateFormat = remember(fa) { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
    val date = remember(info.expire, fa) {
        localizePanelDigits(dateFormat.format(Date(info.expire * 1000L)), fa)
    }
    return if (info.expire * 1000L < System.currentTimeMillis()) {
        stringResource(R.string.sub_usage_expired) + " · " + date
    } else {
        date
    }
}

private const val PREF_SUB_PANEL_LANG = "pref_sub_panel_lang"

/** Panel language follows the APP language by default (explicit
 *  app language first, Auto = system). A saved panel choice wins. */
internal fun panelIsFa(saved: String?): Boolean =
    saved?.let { it == "fa" } ?: run {
        val appLang = com.v2ray.ang.handler.MmkvManager
            .decodeSettingsString(com.v2ray.ang.AppConfig.PREF_LANGUAGE)
        when {
            appLang.isNullOrBlank() || appLang == "auto" ->
                Locale.getDefault().language == "fa"
            // Bakhtiari (Persian script) reads the fa panel,
            // not English.
            else -> appLang == "fa" || appLang == "bqi-rIR"
        }
    }

/** Persian digits for FA panel numbers; Latin digits stay in EN. */
internal fun localizePanelDigits(text: String, fa: Boolean): String {
    if (!fa) return text
    val digits = "۰۱۲۳۴۵۶۷۸۹"
    return buildString(text.length) {
        for (c in text) append(if (c in '0'..'9') digits[c - '0'] else c)
    }.replace('%', '٪').replace('.', '٫')
}

/** One-decimal percent for the ring centre, e.g. 11.3% / ۱۱٫۳٪. */
internal fun formatPanelPercent(fraction: Float, fa: Boolean): String =
    localizePanelDigits(
        String.format(Locale.US, "%.1f%%", fraction.coerceIn(0f, 1f) * 100f),
        fa,
    )

/**
 * Panel traffic in GB with two decimals where it matters (0.23 GB),
 * trimmed (2 GB). Subscription volumes are GB-scale: generic unit
 * scaling rendered 242 MB of usage as "230.98 MB" beside a "2 GB"
 * total, which reads as a different quantity. TB only past 1024 GB.
 */
internal fun formatPanelTraffic(bytes: Long, fa: Boolean): String {
    var size = bytes.coerceAtLeast(0).toDouble() / (1024.0 * 1024.0 * 1024.0)
    var unit = "GB"
    if (size >= 1024.0) {
        size /= 1024.0
        unit = "TB"
    }
    val number = run {
        // Two decimals, trailing zeros trimmed only in the fraction:
        // 0.23 stays 0.23, 1.70 -> 1.7, 2.00 -> 2.
        val fixed = String.format(Locale.US, "%.2f", size)
        val dot = fixed.indexOf('.')
        if (dot < 0) fixed else {
            val fraction = fixed.substring(dot + 1).trimEnd('0')
            if (fraction.isEmpty()) fixed.substring(0, dot)
            else fixed.substring(0, dot) + "." + fraction
        }
    }
    return localizePanelDigits("$number $unit", fa)
}

@Composable
private fun SubscriptionInfoDialog(
    subscription: SubscriptionItem,
    rows: List<ServerRowUiModel>,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    // Design B (ring gauge), bilingual panel: follows app language
    // by default, selector at the top, choice persisted.
    var fa by remember {
        mutableStateOf(panelIsFa(MmkvManager.decodeSettingsString(PREF_SUB_PANEL_LANG)))
    }
    val locale = if (fa) Locale.forLanguageTag("fa") else Locale.ENGLISH
    val res = remember(fa) {
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        context.createConfigurationContext(config).resources
    }
    fun s(id: Int, vararg args: Any): String =
        if (args.isEmpty()) res.getString(id) else res.getString(id, *args)

    val scope = rememberCoroutineScope()
    fun copy(text: String) {
        if (text.isEmpty()) return
        Utils.setClipboard(context, text)
        Toast.makeText(context, s(R.string.sub_usage_copied), Toast.LENGTH_SHORT).show()
    }

    val info = subscription.usageInfo
    val dateFormat = remember(fa) { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
    fun dateText(millis: Long): String =
        localizePanelDigits(dateFormat.format(Date(millis)), fa)
    val now = System.currentTimeMillis()
    val expired = info != null && info.expire > 0 && info.expire * 1000L < now
    val daysLeft = if (info != null && info.expire > 0) {
        // Ceil: 23 hours left is 1 day, not 0.
        val remainingMs = info.expire * 1000L - now
        if (remainingMs <= 0) 0
        else ((remainingMs + 86_399_999L) / 86_400_000L).toInt()
    } else null
    // Emergency configs are locked: never copyable/shareable from here.
    val locked = subscription.remarks == SilcoConnect.EMERGENCY_NAME
    val fraction = info?.usedFraction

    CompositionLocalProvider(
        LocalLayoutDirection provides if (fa) LayoutDirection.Rtl else LayoutDirection.Ltr
    ) {
        Dialog(onDismissRequest = onDismiss) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // LazyColumn: a subscription can hold thousands of
                // configs; the old scrolling Column composed every
                // config row up front and froze opening this dialog.
                LazyColumn(
                    modifier = Modifier
                        .heightIn(max = 660.dp)
                        .padding(16.dp),
                ) {
                  item {
                    Column {
                    // Top row: language selector, Telegram, refresh.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                                )
                                .padding(3.dp),
                        ) {
                            LangChip("EN", selected = !fa) {
                                fa = false
                                MmkvManager.encodeSettings(PREF_SUB_PANEL_LANG, "en")
                            }
                            LangChip("فارسی", selected = fa) {
                                fa = true
                                MmkvManager.encodeSettings(PREF_SUB_PANEL_LANG, "fa")
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = { Utils.openUri(context, TELEGRAM_CHANNEL) },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_telegram_24dp),
                                contentDescription = s(R.string.sub_usage_telegram),
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = onRefresh,
                            enabled = !refreshing,
                            modifier = Modifier.size(36.dp),
                        ) {
                            if (refreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp), strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    painterResource(R.drawable.ic_refresh_24dp),
                                    contentDescription = s(R.string.sub_usage_refresh),
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = subscription.remarks,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(10.dp))

                    // Ring gauge card (design B).
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            )
                            .padding(horizontal = 16.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (fraction != null) {
                            val ringColor = usageBarColor(fraction, expired)
                            val trackColor =
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)
                            Box(
                                modifier = Modifier.size(190.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Canvas(modifier = Modifier.size(190.dp)) {
                                    val stroke = 18.dp.toPx()
                                    val inset = stroke / 2f
                                    val arcSize = androidx.compose.ui.geometry.Size(
                                        size.width - stroke, size.height - stroke,
                                    )
                                    drawArc(
                                        color = trackColor,
                                        startAngle = -90f,
                                        sweepAngle = 360f,
                                        useCenter = false,
                                        topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                                        size = arcSize,
                                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                                    )
                                    if (fraction > 0f) {
                                        drawArc(
                                            color = ringColor,
                                            startAngle = -90f,
                                            sweepAngle = 360f * fraction,
                                            useCenter = false,
                                            topLeft = androidx.compose.ui.geometry.Offset(
                                                inset, inset,
                                            ),
                                            size = arcSize,
                                            style = Stroke(
                                                width = stroke, cap = StrokeCap.Round,
                                            ),
                                        )
                                    }
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = formatPanelPercent(fraction, fa),
                                        style = MaterialTheme.typography.headlineLarge,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = s(R.string.sub_panel_used),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                        } else if (info != null && info.isUnlimited) {
                            Text(
                                text = s(R.string.sub_info_unlimited),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        // Real summary line only; missing parts are omitted.
                        val summary = buildList {
                            if (info != null && info.usedKnown) {
                                add(
                                    formatPanelTraffic(info.used, fa) + " " +
                                        s(R.string.sub_panel_used)
                                )
                            }
                            info?.remaining?.let { remaining ->
                                add(s(R.string.sub_usage_remaining, formatPanelTraffic(remaining, fa)))
                            }
                        }.joinToString("  ·  ")
                        if (summary.isNotEmpty()) {
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                        }
                        if (info != null && info.expire > 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (expired) {
                                    s(R.string.sub_usage_expired) + " · " +
                                        dateText(info.expire * 1000L)
                                } else {
                                    s(R.string.sub_usage_expires, dateText(info.expire * 1000L))
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (expired) usageBarColor(null, true)
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        } else if (info != null && info.expireProvided) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = s(R.string.sub_usage_no_expiry),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // Stat cards: only real values, per this subscription.
                    val stats = buildList {
                        if (info != null && info.hasVolume) {
                            add(
                                s(R.string.sub_usage_total) to
                                    if (info.total > 0) formatPanelTraffic(info.total, fa)
                                    else s(R.string.sub_info_unlimited)
                            )
                        }
                        info?.remaining?.let { remaining ->
                            add(
                                s(R.string.sub_usage_remaining_label) to
                                    formatPanelTraffic(remaining, fa)
                            )
                        }
                        if (daysLeft != null && (daysLeft >= 0 || expired)) {
                            add(
                                s(R.string.sub_panel_days_left) to
                                    if (expired) s(R.string.sub_usage_expired)
                                    else localizePanelDigits(daysLeft.toString(), fa)
                            )
                        }
                    }
                    if (stats.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            stats.forEach { (label, value) ->
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(
                                            MaterialTheme.colorScheme.surfaceVariant
                                                .copy(alpha = 0.55f)
                                        )
                                        .padding(vertical = 12.dp, horizontal = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = value,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    // Supplementary real info; unknown fields omitted.
                    val extras = buildList {
                        if (info != null && info.hasUpload) {
                            add(s(R.string.sub_usage_upload) to formatPanelTraffic(info.upload, fa))
                        }
                        if (info != null && info.hasDownload) {
                            add(
                                s(R.string.sub_usage_download) to
                                    formatPanelTraffic(info.download, fa)
                            )
                        }
                        if (subscription.lastConnectedAt > 0) {
                            add(
                                s(R.string.sub_usage_last_connection) to buildString {
                                    append(dateText(subscription.lastConnectedAt))
                                    subscription.lastConnectedConfig
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let { append(" · "); append(it) }
                                }
                            )
                        }
                        if (info != null && info.fetchedAt > 0) {
                            add(s(R.string.sub_usage_last_refresh) to dateText(info.fetchedAt))
                        }
                        add(
                            s(R.string.sub_usage_configs) to
                                localizePanelDigits(rows.size.toString(), fa)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    extras.forEach { (label, value) -> InfoRow(label, value) }
                    if (!locked) {
                        TextButton(onClick = { copy(subscription.url) }) {
                            Text(s(R.string.sub_usage_copy_link))
                        }
                    }

                    // Live config list for this subscription only.
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = s(R.string.sub_usage_configs),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        if (!locked) {
                            TextButton(onClick = {
                                // One MMKV decode per config: keep a
                                // large subscription off the main thread.
                                scope.launch {
                                    val links = withContext(Dispatchers.IO) {
                                        rows.map { AngConfigManager.shareConfigLink(it.guid) }
                                            .filter { it.isNotEmpty() }.joinToString("\n")
                                    }
                                    copy(links)
                                }
                            }) {
                                Text(s(R.string.sub_panel_copy_all))
                            }
                        }
                    }
                    }
                  }
                  items(rows, key = { it.guid }) { row ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (row.testDelayMillis > 0) {
                                            Color(0xFF30A46C).copy(alpha = 0.25f)
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                                .copy(alpha = 0.12f)
                                        }
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (row.testDelayMillis > 0) {
                                    Text(
                                        text = "✓",
                                        color = Color(0xFF30A46C),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = row.displayRemarks,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = buildString {
                                        append(row.typeDescription)
                                        if (row.statistics.isNotBlank()) {
                                            append(" · ")
                                            append(row.statistics)
                                        }
                                        if (row.testDelayMillis > 0) {
                                            append(" · ")
                                            append(
                                                localizePanelDigits(
                                                    row.testDelayMillis.toString(), fa,
                                                )
                                            )
                                            append(if (fa) " میلی‌ثانیه" else " ms")
                                        }
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!locked) {
                                IconButton(
                                    onClick = {
                                        copy(AngConfigManager.shareConfigLink(row.guid))
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_copy),
                                        contentDescription = s(R.string.sub_usage_copy_link),
                                        modifier = Modifier.size(20.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                  }
                  item {
                    Column {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text(s(R.string.sub_usage_close))
                        }
                    }
                    }
                  }
                }
            }
        }
    }
}

@Composable
private fun LangChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        color = if (selected) Color.White
        else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Color(0xFF4C9AFF) else Color.Transparent)
            .selectable(
                selected = selected,
                role = androidx.compose.ui.semantics.Role.RadioButton,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}


/** Loading placeholder while real subscription info is fetched. No fake progress. */
@Composable
private fun SubscriptionUsageSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.sub_usage_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.sub_usage_loading),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        // Empty track only: no fill until real numbers arrive.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
        )
    }
}
