package ru.platezhi2.app.data.sync

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.util.UUID

private val Context.deviceStore by preferencesDataStore(name = "device")

/**
 * Имя и идентификатор этого устройства.
 *
 * Нужны журналу изменений и слиянию: по ним видно, кто именно изменил запись.
 * Идентификатор создаётся один раз и больше не меняется.
 */
class DeviceId(private val context: Context) {

    private object Keys {
        val ID = stringPreferencesKey("device_id")
        val NAME = stringPreferencesKey("device_name")
    }

    private var cached: String? = null

    /** Идентификатор устройства; при первом обращении создаётся. */
    suspend fun value(): String {
        cached?.let { return it }
        val existing = context.deviceStore.data.first()[Keys.ID]
        if (!existing.isNullOrBlank()) {
            cached = existing
            return existing
        }
        val created = UUID.randomUUID().toString().replace("-", "").take(16)
        context.deviceStore.edit { it[Keys.ID] = created }
        cached = created
        return created
    }

    /** Понятное имя устройства для журнала: «телефон», «планшет». */
    suspend fun name(): String {
        val existing = context.deviceStore.data.first()[Keys.NAME]
        return existing?.takeIf { it.isNotBlank() } ?: "устройство"
    }

    suspend fun setName(name: String) {
        context.deviceStore.edit { it[Keys.NAME] = name.trim() }
    }
}
