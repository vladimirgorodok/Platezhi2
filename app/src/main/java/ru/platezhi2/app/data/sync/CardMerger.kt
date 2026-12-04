package ru.platezhi2.app.data.sync

import ru.platezhi2.app.data.model.Card
import ru.platezhi2.app.data.model.Payment
import ru.platezhi2.app.data.transfer.CardJson
import java.util.UUID

/**
 * Слияние данных двух устройств.
 *
 * Прежняя синхронизация просто заменяла всё целиком: правка на телефоне
 * пропадала после загрузки с планшета. Здесь по каждой записи побеждает та,
 * что изменена позже; удаления переносятся «надгробьями», поэтому не воскресают
 * из копии другого устройства.
 *
 * Ключ слияния — устойчивый [Card.uid]. У копий, записанных прежними версиями
 * приложения (формат без uid), его нет: таким карточкам uid присваивается
 * перед слиянием по совпадению названия, суммы и числа месяца
 * ([assignUids]). Иначе загруженная из облака карточка попадала бы в слияние,
 * но не сохранялась — снаружи это выглядело как «загружено 15, а списка нет».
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
     * Ключ сопоставления карточек без uid.
     *
     * Используется и как запасной ключ слияния, и при присвоении uid старым
     * копиям. Название приводится к нижнему регистру, лишние пробелы убираются.
     */
    fun fallbackKey(card: Card): String = buildString {
        append(card.title.trim().lowercase().replace(Regex("\\s+"), " ")).append('|')
        append(card.amountMinor).append('|')
        append(card.dueDay).append('|')
        append(card.dueMonth)
    }

    /**
     * Присваивает устойчивые uid карточкам из старой копии.
     *
     * Если такая же карточка уже есть локально — берём её uid, чтобы записи
     * слились, а не размножились. Если карточки нет — выдаём новый uid, один
     * на все одинаковые записи внутри копии.
     */
    fun assignUids(
        local: List<CardJson.CardWithPayments>,
        remote: List<CardJson.CardWithPayments>,
    ): List<CardJson.CardWithPayments> {
        // Карточки без uid тоже участвуют: их собственный uid присвоим ниже.
        val byFallback = HashMap<String, String>()
        local.forEach { record ->
            if (record.card.uid.isNotBlank()) {
                byFallback.putIfAbsent(fallbackKey(record.card), record.card.uid)
            }
        }
        return remote.map { record ->
            val card = record.card
            if (card.uid.isNotBlank()) {
                record
            } else {
                val key = fallbackKey(card)
                val uid = byFallback.getOrPut(key) { newUid() }
                record.copy(card = card.copy(uid = uid))
            }
        }
    }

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
        return "card:${fallbackKey(record.card)}"
    }

    fun newUid(): String = UUID.randomUUID().toString().replace("-", "").take(16)
}
