package ru.platezhi2.app.data.sync

import ru.platezhi2.app.data.model.Card
import ru.platezhi2.app.data.model.Payment
import ru.platezhi2.app.data.transfer.CardJson

/**
 * Слияние данных двух устройств.
 *
 * Прежняя синхронизация просто заменяла всё целиком: правка на телефоне
 * пропадала после загрузки с планшета. Здесь по каждой записи побеждает та,
 * что изменена позже; удаления переносятся «надгробьями», поэтому не воскресают
 * из копии другого устройства. Устойчивый [Card.uid] — ключ слияния: локальный
 * id меняется при импорте и для этого не годится.
 */
object CardMerger {

    data class MergeResult(
        val cards: List<CardJson.CardWithPayments>,
        /** Конфликты: запись менялась на обоих устройствах одновременно. */
        val conflicts: List<Conflict>,
    )

    /** Конфликт одной записи: две версии с одинаковым временем изменения. */
    data class Conflict(
        val uid: String,
        val title: String,
        val local: CardJson.CardWithPayments,
        val remote: CardJson.CardWithPayments,
    )

    /**
     * Сливает локальный и удалённый списки записей.
     *
     * @param preferRemoteOnConflict что выбрать при равном времени: true — удалённый,
     *   false — локальный. null — оставить локальный и записать конфликт в список.
     */
    fun merge(
        local: List<CardJson.CardWithPayments>,
        remote: List<CardJson.CardWithPayments>,
        preferRemoteOnConflict: Boolean? = null,
    ): MergeResult {
        val conflicts = ArrayList<Conflict>()
        val result = LinkedHashMap<String, CardJson.CardWithPayments>()

        local.forEach { record -> result[mergeKey(record)] = record }

        remote.forEach { record ->
            val key = mergeKey(record)
            val mine = result[key]
            if (mine == null) {
                result[key] = record
                return@forEach
            }
            val merged = mergeCard(mine, record, conflicts, preferRemoteOnConflict)
            result[key] = merged
        }

        return MergeResult(result.values.toList(), conflicts)
    }

    private fun mergeCard(
        local: CardJson.CardWithPayments,
        remote: CardJson.CardWithPayments,
        conflicts: MutableList<Conflict>,
        preferRemote: Boolean?,
    ): CardJson.CardWithPayments {
        val localTime = local.card.updatedAt
        val remoteTime = remote.card.updatedAt

        val cardWinner = when {
            remoteTime > localTime -> remote.card
            remoteTime < localTime -> local.card
            // Время совпало: если содержимое разное — это конфликт.
            else -> {
                val different = !sameCard(local.card, remote.card)
                if (different && preferRemote == null) {
                    conflicts += Conflict(local.card.uid, local.card.title, local, remote)
                }
                if (preferRemote == true) remote.card else local.card
            }
        }

        // Оплаты сливаются отдельно: они редко меняются одновременно с карточкой.
        val payments = mergePayments(local.payments, remote.payments)
        return CardJson.CardWithPayments(cardWinner, payments)
    }

    /** Слияние оплат по периоду: у одного периода — одна строка. */
    private fun mergePayments(local: List<Payment>, remote: List<Payment>): List<Payment> {
        val byPeriod = LinkedHashMap<Long, Payment>()
        local.forEach { byPeriod[it.periodEpochDay] = it }
        remote.forEach { payment ->
            val mine = byPeriod[payment.periodEpochDay]
            byPeriod[payment.periodEpochDay] = when {
                mine == null -> payment
                payment.updatedAt > mine.updatedAt -> payment
                payment.updatedAt < mine.updatedAt -> mine
                else -> if (payment.deleted && !mine.deleted) payment else mine
            }
        }
        return byPeriod.values.toList()
    }

    private fun sameCard(a: Card, b: Card): Boolean =
        a.title == b.title &&
            a.amountMinor == b.amountMinor &&
            a.dueDay == b.dueDay &&
            a.dueMonth == b.dueMonth &&
            a.recurrence == b.recurrence &&
            a.icon == b.icon &&
            a.imagePath == b.imagePath &&
            a.note == b.note &&
            a.reminderEnabled == b.reminderEnabled &&
            a.reminderDaysBefore == b.reminderDaysBefore &&
            a.reminderHour == b.reminderHour &&
            a.reminderMinute == b.reminderMinute &&
            a.deleted == b.deleted

    /**
     * Ключ слияния: устойчивый uid, а если его нет (старые копии) —
     * сочетание названия, суммы и числа месяца.
     */
    private fun mergeKey(record: CardJson.CardWithPayments): String {
        val uid = record.card.uid
        if (uid.isNotBlank()) return "uid:$uid"
        val card = record.card
        return "card:${card.title.trim().lowercase()}|${card.amountMinor}|${card.dueDay}|${card.dueMonth}"
    }
}
