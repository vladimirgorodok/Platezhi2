package ru.platezhi2.app.data.sync

/**
 * Журнал изменений приложения.
 *
 * Нужен, чтобы было видно, что и когда менялось и пришло с другого устройства:
 * «платёж добавлен на телефоне», «оплата снята на планшете». Журнал складывается
 * рядом с данными и переживает перезапуск.
 */
data class ChangeEntry(
    val id: String,
    val cardUid: String?,
    val action: Action,
    val title: String,
    val detail: String,
    val deviceName: String,
    val at: Long,
) {
    enum class Action(val title: String) {
        ADDED("добавлен"),
        CHANGED("изменён"),
        DELETED("удалён"),
        PAID("оплачен"),
        UNPAID("оплата снята"),
        MERGED("слит с другого устройства"),
        RESTORED("восстановлен из копии"),
    }
}

/**
 * Правила ведения журнала: свежие записи впереди, старые не храним бесконечно.
 */
object ChangeLog {

    const val MAX_ENTRIES = 300

    fun add(
        log: List<ChangeEntry>,
        action: ChangeEntry.Action,
        title: String,
        detail: String,
        deviceName: String,
        cardUid: String? = null,
        at: Long = System.currentTimeMillis(),
    ): List<ChangeEntry> {
        val entry = ChangeEntry(
            id = "$at-${(0..9999).random()}",
            cardUid = cardUid,
            action = action,
            title = title,
            detail = detail,
            deviceName = deviceName,
            at = at,
        )
        return (listOf(entry) + log).take(MAX_ENTRIES)
    }

    /** Последние записи для экрана. */
    fun recent(log: List<ChangeEntry>, limit: Int = 100): List<ChangeEntry> = log.take(limit)
}
