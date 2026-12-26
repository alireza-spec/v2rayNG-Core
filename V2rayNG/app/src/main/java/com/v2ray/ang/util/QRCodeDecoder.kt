package com.v2ray.ang.util

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import java.nio.ByteBuffer
import java.util.EnumMap

/**
 * QR code decoder utility.
 */
object QRCodeDecoder {
    // Private: shared mutable hints must never be mutated by callers
    // while camera/gallery decodes read them on other threads.
    private val HINTS: MutableMap<DecodeHintType, Any?> = EnumMap(DecodeHintType::class.java)

    /** One instance per serial camera analyzer. ZXing can read the packed luminance plane directly. */
    internal class CameraFrameDecoder {
        private val reader = QRCodeReader()
        private var pixels = ByteArray(0)

        fun decode(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int): String? {
            if (width <= 0 || height <= 0 || rowStride < width || (height - 1L) * rowStride + width > buffer.remaining()) return null
            // Long math + cap: width*height as Int overflows on a bogus
            // frame size and would allocate a wrong/tiny plane or OOM.
            val total = width.toLong() * height
            if (total > 16_777_216L) return null
            if (pixels.size != total.toInt()) pixels = ByteArray(total.toInt())
            val plane = buffer.duplicate()
            if (rowStride == width) {
                plane.get(pixels)
            } else {
                for (row in 0 until height) {
                    plane.position(buffer.position() + row * rowStride)
                    plane.get(pixels, row * width, width)
                }
            }
            val source = PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false)
            return try {
                reader.decode(BinaryBitmap(HybridBinarizer(source)), HINTS).text
            } catch (_: ReaderException) {
                null
            }
        }
    }

    /**
     * Creates a QR code bitmap from the given text.
     *
     * @param text The text to encode in the QR code.
     * @param size The size of the QR code bitmap.
     * @return The generated QR code bitmap, or null if an error occurs.
     */
    fun createQRCode(text: String, size: Int = 800): Bitmap? {
        if (size !in 1..4096) return null
        val pixels = encodePixels(text, size) ?: return null
        // createBitmap can throw/OOM on a low-RAM phone; a failed QR
        // share must return null, never crash the caller.
        return runCatching {
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, size, 0, 0, size, size)
            }
        }.getOrNull()
    }

    /** Pure ZXing encode (no Android types): ARGB pixels, black on white. */
    internal fun encodePixels(text: String, size: Int): IntArray? =
        if (size !in 1..4096) null else runCatching {
        val hints = mapOf(EncodeHintType.CHARACTER_SET to Charsets.UTF_8)
        val bitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        IntArray(size * size) { i ->
            if (bitMatrix.get(i % size, i / size)) 0xff000000.toInt() else 0xffffffff.toInt()
        }
    }.getOrNull()

    /**
     * Pure ZXing decode of ARGB pixels. Tries both binarizers and the
     * inverted image, so a downloaded/screenshot QR (dark or light
     * theme, photo or gallery image) extracts back to its text.
     */
    internal fun decodePixels(pixels: IntArray, width: Int, height: Int): String? {
        // Long math: width*height as Int can overflow negative and
        // wave a short pixel array into RGBLuminanceSource.
        if (width <= 0 || height <= 0 || pixels.size.toLong() < width.toLong() * height) return null
        val source = RGBLuminanceSource(width, height, pixels)
        val reader = QRCodeReader()
        val attempts = listOf(
            BinaryBitmap(HybridBinarizer(source)),
            BinaryBitmap(GlobalHistogramBinarizer(source)),
            BinaryBitmap(HybridBinarizer(source.invert())),
            BinaryBitmap(GlobalHistogramBinarizer(source.invert()))
        )
        for (bitmap in attempts) {
            try {
                return reader.decode(bitmap, HINTS).text
            } catch (_: ReaderException) {
                reader.reset()
            } catch (_: RuntimeException) {
                // Corrupt dimensions/pixels from a gallery image must
                // fail this attempt, not crash the import flow.
                reader.reset()
            }
        }
        return null
    }

    /** Read only the dimensions first: decoding also needs an IntArray and a luminance plane. */
    fun syncDecodeQRCode(resolver: ContentResolver, uri: Uri): String? =
        // openInputStream throws SecurityException/FileNotFound when
        // the picker's grant was revoked or the file vanished.
        runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            if (options.outWidth <= 0 || options.outHeight <= 0) return@runCatching null

            options.inJustDecodeBounds = false
            options.inSampleSize = qrSampleSize(options.outWidth, options.outHeight)
            val bitmap = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
            try {
                syncDecodeQRCode(bitmap)
            } finally {
                // The decoded bitmap is ours alone; free its native
                // memory now instead of waiting for GC on 4 GB phones.
                bitmap?.recycle()
            }
        }.getOrNull()

    // Bound the bitmap and pixel buffers without shrinking tall phone screenshots unnecessarily.
    internal fun qrSampleSize(width: Int, height: Int): Int {
        var w = width.toLong()
        var h = height.toLong()
        var sample = 1
        while (sample < 64 && w * h > 2048L * 2048) {
            sample *= 2
            w = (w + 1) / 2
            h = (h + 1) / 2
        }
        return sample
    }

    private fun syncDecodeQRCode(bitmap: Bitmap?): String? {
        return bitmap?.let {
            runCatching {
                val pixels = IntArray(it.width * it.height).also { array ->
                    it.getPixels(array, 0, it.width, 0, 0, it.width, it.height)
                }
                decodePixels(pixels, it.width, it.height)
            }.getOrNull()
        }
    }

    init {
        // Keep decoding hints focused on QR codes and enable TRY_HARDER + UTF-8 charset for better success rate.
        HINTS[DecodeHintType.TRY_HARDER] = true
        HINTS[DecodeHintType.POSSIBLE_FORMATS] = listOf(BarcodeFormat.QR_CODE)
        HINTS[DecodeHintType.CHARACTER_SET] = Charsets.UTF_8.name()
    }
}
