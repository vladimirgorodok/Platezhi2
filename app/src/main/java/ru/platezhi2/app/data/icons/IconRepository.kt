package ru.platezhi2.app.data.icons

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.platezhi2.app.media.ImageStore
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Логотипы брендов для платежей.
 *
 * Локальный набор ([BrandLogos]) — основной источник: он работает всегда, не
 * требует интернета и всегда чёткий. Сеть — запасной путь, когда бренда в наборе нет.
 *
 * Запасной путь проверяет несколько адресов подряд: apple-touch-icon самой
 * страницы даёт картинку приличного размера, favicon-сервисы — меньше; duckduckgo
 * отвечает по адресу с расширением .ico (внутри лежит PNG), а .png отдаёт 404.
 */
class IconRepository(
    private val context: Context,
    private val images: ImageStore,
    private val http: OkHttpClient = defaultClient(),
) {

    companion object {
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Ищет логотип по названию платежа или домену.
     *
     * Сначала пробует локальный набор; если там нет — качает из сети.
     * Возвращает путь к сохранённой картинке либо null.
     */
    suspend fun resolve(query: String): String? = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext null

        // Локальный набор: приоритет.
        val local = BrandLogos.detect(q)
            ?: BrandLogos.forDomain(domainOf(q))
            ?: BrandLogos.search(q).firstOrNull()
        if (local != null) {
            saveLocal(domainOf(q).ifBlank { local.domains.first() }, local.resId)?.let { return@withContext it }
        }

        val domain = domainOf(q)
        if (domain.isBlank()) return@withContext null
        download(domain)
    }

    private fun domainOf(query: String): String {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.contains('.')) return q.substringAfter("://").substringBefore('/')
        return ""
    }

    private suspend fun download(domain: String): String? {
        for (candidate in candidateUrls(domain)) {
            val bytes = fetch(candidate) ?: continue
            if (LogoBytes.isPlaceholder(bytes)) continue
            val png = LogoBytes.toPng(bytes) ?: continue
            if (png.size < 200) continue
            images.saveBytes(png)?.let { return it }
        }
        return null
    }

    /** Адреса, где ищем логотип, по порядку. */
    private fun candidateUrls(domain: String): List<String> = listOf(
        "https://$domain/apple-touch-icon.png",
        "https://icons.duckduckgo.com/ip3/$domain.ico",
    )

    private fun fetch(url: String): ByteArray? = runCatching {
        val request = Request.Builder().url(url).header("User-Agent", "Platezhi2/1.18").get().build()
        http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body?.bytes()
        }
    }.getOrNull()

    /** Сохраняет локальный векторный логотип картинкой. */
    private fun saveLocal(domain: String, resId: Int): String? = runCatching {
        val drawable = ContextCompat.getDrawable(context, resId) ?: return@runCatching null
        val size = 256
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        kotlinx.coroutines.runBlocking { images.saveBytes(out.toByteArray()) }
    }.getOrNull()
}
