package ru.platezhi2.app.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Хранилище журнала изменений.
 *
 * Лежит отдельным файлом рядом с данными: журнал не должен теряться при
 * обновлении и не должен раздувать копию платежей.
 */
class ChangeLogStore(private val file: File) {

    suspend fun read(): List<ChangeEntry> = withContext(Dispatchers.IO) {
        runCatching {
            if (!file.isFile) return@runCatching emptyList()
            val array = JSONArray(file.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { index ->
                val o = array.optJSONObject(index) ?: return@mapNotNull null
                ChangeEntry(
                    id = o.optString("id"),
                    cardUid = o.optString("cardUid").ifBlank { null },
                    action = runCatching { ChangeEntry.Action.valueOf(o.optString("action")) }
                        .getOrDefault(ChangeEntry.Action.CHANGED),
                    title = o.optString("title"),
                    detail = o.optString("detail"),
                    deviceName = o.optString("deviceName"),
                    at = o.optLong("at"),
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun write(entries: List<ChangeEntry>): Unit = withContext(Dispatchers.IO) {
        runCatching {
            file.parentFile?.mkdirs()
            val array = JSONArray()
            entries.forEach { entry ->
                array.put(
                    JSONObject().apply {
                        put("id", entry.id)
                        entry.cardUid?.let { put("cardUid", it) }
                        put("action", entry.action.name)
                        put("title", entry.title)
                        put("detail", entry.detail)
                        put("deviceName", entry.deviceName)
                        put("at", entry.at)
                    }
                )
            }
            file.writeText(array.toString(), Charsets.UTF_8)
        }
    }

    /** Добавляет запись и сохраняет. */
    suspend fun append(
        action: ChangeEntry.Action,
        title: String,
        detail: String,
        deviceName: String,
        cardUid: String? = null,
    ) {
        val current = read()
        write(
            ChangeLog.add(
                log = current,
                action = action,
                title = title,
                detail = detail,
                deviceName = deviceName,
                cardUid = cardUid,
            )
        )
    }
}
