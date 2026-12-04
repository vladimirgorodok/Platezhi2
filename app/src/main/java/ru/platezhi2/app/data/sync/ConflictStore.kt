package ru.platezhi2.app.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ru.platezhi2.app.data.transfer.CardJson
import java.io.File

/**
 * Конфликты слияния: одна и та же карточка менялась на двух устройствах одновременно.
 *
 * Хранятся между запусками, чтобы пользователь мог спокойно выбрать вариант,
 * а не решать в момент обмена с облаком.
 */
data class StoredConflict(
    val uid: String,
    val title: String,
    val local: CardJson.CardWithPayments,
    val remote: CardJson.CardWithPayments,
)

/** Хранилище конфликтов на устройстве. */
class ConflictStore(private val file: File) {

    suspend fun read(): List<StoredConflict> = withContext(Dispatchers.IO) {
        runCatching {
            if (!file.isFile) return@runCatching emptyList()
            val array = JSONArray(file.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { index ->
                val o = array.optJSONObject(index) ?: return@mapNotNull null
                val local = readSide(o.optJSONObject("local")) ?: return@mapNotNull null
                val remote = readSide(o.optJSONObject("remote")) ?: return@mapNotNull null
                StoredConflict(o.optString("uid"), o.optString("title"), local, remote)
            }
        }.getOrDefault(emptyList())
    }

    suspend fun write(conflicts: List<StoredConflict>): Unit = withContext(Dispatchers.IO) {
        runCatching {
            file.parentFile?.mkdirs()
            val array = JSONArray()
            conflicts.forEach { conflict ->
                array.put(
                    JSONObject().apply {
                        put("uid", conflict.uid)
                        put("title", conflict.title)
                        put("local", sideToJson(conflict.local))
                        put("remote", sideToJson(conflict.remote))
                    }
                )
            }
            file.writeText(array.toString(), Charsets.UTF_8)
        }
    }

    suspend fun clear() = write(emptyList())

    private fun sideToJson(side: CardJson.CardWithPayments): JSONObject =
        CardJson.cardToJson(side.card, side.payments, includeImages = false, readImage = { null })

    private fun readSide(obj: JSONObject?): CardJson.CardWithPayments? {
        if (obj == null) return null
        // Одинокая карточка без обёртки cards[] — оборачиваем, чтобы переиспользовать разбор.
        val wrapper = JSONObject().put("cards", JSONArray().put(obj))
        return CardJson.parse(wrapper.toString()).cards.firstOrNull()
    }
}
