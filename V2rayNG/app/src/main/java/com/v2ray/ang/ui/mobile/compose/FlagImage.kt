package com.v2ray.ang.ui.mobile.compose

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private val flagClipShape = RoundedCornerShape(3.dp)
private val flagBorderColor = Color.White.copy(alpha = 0.18f)

/**
 * Process-wide flag sprite, decoded exactly once off the main thread.
 *
 * The sprite is 2560x2560 (673 KB PNG, ~26 MB as ARGB_8888). Decoding it per
 * FlagImage composition — as a plain remember{} does — re-decodes on the main
 * thread for every list row that scrolls into view and allocates a fresh
 * ~26 MB bitmap per row, which is the server-list scroll jank/OOM risk.
 * inSampleSize = 2 halves each side (1280x1280, ~6.5 MB retained, 80 px
 * cells), still ~1:1 for the 20 dp-tall flags drawn from it.
 */
private object FlagSpriteCache {
    private val _bitmap = MutableStateFlow<ImageBitmap?>(null)
    val bitmap: StateFlow<ImageBitmap?> = _bitmap.asStateFlow()

    @Volatile
    private var loadStarted = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Starts the one shared decode. Every visible flag row used to
     * launch its own effect + IO coroutine before the sprite landed,
     * all queueing on the same lock; now rows just collect [bitmap].
     */
    fun ensureLoaded(context: Context) {
        if (_bitmap.value != null || loadStarted) return
        synchronized(this) {
            if (_bitmap.value != null || loadStarted) return
            loadStarted = true
        }
        val appContext = context.applicationContext
        scope.launch {
            _bitmap.value = runCatching {
                val options = BitmapFactory.Options().apply { inSampleSize = 2 }
                val bytes = android.util.Base64.decode(appContext.assets.open("flags_sprite.png.b64").bufferedReader().readText(), android.util.Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
            }.getOrNull()
        }
    }
}

/** Crisp flag artwork from bundled sprite; Iran cell is the exact Lion and Sun state flag. */
@Composable
fun FlagImage(code: String, height: Dp = 18.dp, modifier: Modifier = Modifier) {
    val cc = remember(code) { code.lowercase() }
    val entry = flagSpriteIndex[cc]
    val aspect = entry?.second ?: 1.5f
    val needsSprite = entry != null
    val sprite by FlagSpriteCache.bitmap.collectAsStateWithLifecycle()
    if (needsSprite && sprite == null) {
        val context = LocalContext.current
        LaunchedEffect(Unit) { FlagSpriteCache.ensureLoaded(context) }
    }
    Canvas(modifier.size(height * aspect, height).clip(flagClipShape)) {
        if (entry != null && sprite != null) {
            val bmp = sprite ?: return@Canvas
            val cell = bmp.width / 16
            val idx = entry.first
            val fh = (cell / aspect).toInt().coerceAtMost(cell)
            drawImage(
                image = bmp,
                srcOffset = IntOffset((idx % 16) * cell, (idx / 16) * cell + (cell - fh) / 2),
                srcSize = IntSize(cell, fh),
                dstSize = IntSize(size.width.toInt(), size.height.toInt())
            )
        } else {
            drawRect(Color(0xFF374151))
        }
        drawRect(flagBorderColor, style = Stroke(1f))
    }
}

private val whitespaceRun = Regex("\\s+")

/**
 * Extract flag-emoji country code from text, return code to cleaned text.
 *
 * Allocation-light char scan (a regional indicator is the surrogate pair
 * D83C + DDE6..DDFF): no codePoints() IntArray/stream and no per-call Regex
 * compile, so it is safe to run while building list rows. Callers rendering
 * rows should still precompute it once per row, not per recomposition.
 */
fun extractFlag(text: String): Pair<String?, String> {
    var i = 0
    while (i + 3 < text.length) {
        if (text[i] == '\uD83C' && text[i + 1] in '\uDDE6'..'\uDDFF' &&
            text[i + 2] == '\uD83C' && text[i + 3] in '\uDDE6'..'\uDDFF'
        ) {
            val code = "${'A' + (text[i + 1] - '\uDDE6')}${'A' + (text[i + 3] - '\uDDE6')}"
            val cleaned = text.replace(text.substring(i, i + 4), "")
                .replace(whitespaceRun, " ").trim()
            return code to cleaned
        }
        i++
    }
    return null to text
}
