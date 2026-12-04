package ru.platezhi2.app.data.icons

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/**
 * Разбор ответов сервисов с логотипами.
 *
 * Ответы приходят в разных форматах: PNG напрямую, ICO-контейнер (внутри которого
 * лежит PNG, который Android не декодирует) или JPEG. Всё это нужно привести
 * к единому виду, иначе логотип просто не покажется.
 */
object LogoBytes {

    /** PNG-заголовок: 89 50 4E 47. */
    fun isPng(bytes: ByteArray): Boolean =
        bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()

    /** ICO-контейнер: заголовок 00 00 01 00. */
    fun isIco(bytes: ByteArray): Boolean =
        bytes.size >= 6 && bytes[0] == 0.toByte() && bytes[1] == 0.toByte() &&
            bytes[2] == 1.toByte() && bytes[3] == 0.toByte()

    /** JPEG-заголовок: FF D8 FF. */
    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

    /**
     * Приводит ответ сервиса к PNG.
     *
     * DuckDuckGo отдаёт ICO-контейнер, внутри которого лежит PNG — его достаём сами.
     * JPEG перерисовываем, потому что сохранять его под именем .png нельзя.
     */
    fun toPng(bytes: ByteArray): ByteArray? {
        if (isIco(bytes)) return extractPngFromIco(bytes)
        if (isPng(bytes)) return bytes
        if (isJpeg(bytes)) return jpegToPng(bytes)
        return null
    }

    /**
     * Достаёт самую крупную картинку из ICO.
     *
     * Внутри контейнера лежат кадры: это либо PNG (тогда отдаём как есть), либо BMP
     * (тогда перерисовываем через BitmapFactory).
     */
    fun extractPngFromIco(bytes: ByteArray): ByteArray? {
        if (!isIco(bytes)) return null
        val count = readShort(bytes, 4)
        var best: ByteArray? = null
        var bestArea = 0
        for (i in 0 until count) {
            val offset = 6 + i * 16
            if (offset + 16 > bytes.size) break
            val width = bytes[offset].toInt() and 0xFF
            val height = bytes[offset + 1].toInt() and 0xFF
            val size = readInt(bytes, offset + 8)
            val dataOffset = readInt(bytes, offset + 12)
            if (size <= 0 || dataOffset < 0 || dataOffset + size > bytes.size) continue
            val area = maxOf(width, 1) * maxOf(height, 1)
            if (area <= bestArea) continue
            val chunk = bytes.copyOfRange(dataOffset, dataOffset + size)
            if (isPng(chunk)) {
                bestArea = area
                best = chunk
            } else {
                val bitmap = decode(chunk)
                if (bitmap != null) {
                    val png = bitmapToPng(bitmap)
                    if (png != null) {
                        bestArea = area
                        best = png
                    }
                    bitmap.recycle()
                }
            }
        }
        return best
    }

    /** Картинка выглядит как заглушка «логотипа нет» — такую лучше не сохранять. */
    fun isPlaceholder(bytes: ByteArray): Boolean {
        if (bytes.size < 200) return true
        val bitmap = decode(bytes) ?: return false
        val w = bitmap.width
        val h = bitmap.height
        bitmap.recycle()
        // Заглушка обычно 16×16 или 32×32: такая картинка в значке 40dp смотрится мыльно.
        return w <= 32 && h <= 32
    }

    private fun jpegToPng(bytes: ByteArray): ByteArray? {
        val bitmap = decode(bytes) ?: return null
        val png = bitmapToPng(bitmap)
        bitmap.recycle()
        return png
    }

    private fun bitmapToPng(bitmap: Bitmap): ByteArray? = runCatching {
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }.getOrNull()

    private fun decode(bytes: ByteArray): Bitmap? =
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()

    private fun readShort(bytes: ByteArray, at: Int): Int =
        if (at + 2 > bytes.size) 0 else
            (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun readInt(bytes: ByteArray, at: Int): Int {
        if (at + 4 > bytes.size) return 0
        return (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or
            ((bytes[at + 3].toInt() and 0xFF) shl 24)
    }
}
