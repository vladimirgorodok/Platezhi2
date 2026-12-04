package ru.platezhi2.app.data.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.platezhi2.app.data.model.Card
import ru.platezhi2.app.data.model.Payment
import ru.platezhi2.app.data.repo.PaymentRepository
import ru.platezhi2.app.data.sync.CardMerger
import ru.platezhi2.app.data.sync.ChangeEntry
import ru.platezhi2.app.data.sync.ChangeLogStore
import ru.platezhi2.app.data.sync.ConflictStore
import ru.platezhi2.app.data.sync.DeviceId
import ru.platezhi2.app.data.sync.StoredConflict
import ru.platezhi2.app.media.ImageScaling
import ru.platezhi2.app.media.ImageStore

/**
 * Копии данных: текст для облака и архива на устройстве плюс импорт из текста.
 *
 * Данные состоят из двух частей: карточки платежей и история оплат по ним.
 * Поддерживается импорт:
 *  - JSON собственного формата (карточки + вложенная история оплат);
 *  - JSON предыдущей версии (плоский список карточек);
 *  - CSV собственного формата и CSV старого приложения «Платежи» ([ImportParser]).
 *
 * Отдельно есть слияние ([mergeFromText]): оно не заменяет данные, а соединяет
 * их с локальными по времени изменения — так правка на телефоне не пропадает
 * после загрузки с планшета.
 */
class TransferManager(
    private val repo: PaymentRepository,
    private val images: ImageStore,
    private val deviceId: DeviceId,
    private val changeLog: ChangeLogStore,
    private val conflicts: ConflictStore,
) {

    companion object {
        private const val BOM = "\uFEFF"

        /** Больше этой картинки в копию не встраиваем (иначе копия станет огромной). */
        private const val MAX_IMAGE_BYTES = 3 * 1024 * 1024

        /** Сколько карточек и конфликтов принесла операция. */
        data class ImportResult(val cards: Int, val conflicts: Int = 0)
    }

    // ------------------------------------------------------------------
    // Экспорт
    // ------------------------------------------------------------------

    /**
     * Текст копии для облака.
     *
     * Значки-картинки в него не вшиваются: для них есть отдельный архив значков.
     * Так файл данных остаётся совсем маленьким и уходит на Диск мгновенно даже
     * на слабом мобильном интернете.
     */
    suspend fun snapshotJson(): String = buildJsonText(includeImages = false)

    /**
     * Текст копии для архива на устройстве. Значки вшиваются: копия должна быть
     * полной, чтобы данные вернулись даже без Яндекс Диска.
     */
    suspend fun archiveJson(): String = buildJsonText(includeImages = true)

    private suspend fun buildJsonText(includeImages: Boolean): String {
        val cards = repo.getAllCards()
        val payments = repo.getAllPayments().groupBy { it.cardId }
        val snapshot = CardJson.Snapshot(
            deviceId = deviceId.value(),
            revision = 0L,
            updatedAt = System.currentTimeMillis(),
            cards = cards.map { card ->
                CardJson.CardWithPayments(card, payments[card.id].orEmpty())
            },
        )
        return withContext(Dispatchers.IO) {
            CardJson.snapshotToJson(snapshot, includeImages) { path ->
                kotlinx.coroutines.runBlocking { images.readBytes(path) }
                    ?.let { bytes -> ImageScaling.shrink(bytes) ?: bytes }
                    ?.takeIf { it.size <= MAX_IMAGE_BYTES }
            }
        }
    }

    // ------------------------------------------------------------------
    // Импорт
    // ------------------------------------------------------------------

    /** Импорт из готового текста копии с полной заменой данных. */
    suspend fun importFromText(raw: String, replaceAll: Boolean): ImportResult = withContext(Dispatchers.IO) {
        val snapshot = parseAny(raw)
        val meaningful = snapshot.cards.filter {
            it.card.title.isNotBlank() || it.card.amountMinor != 0L || it.payments.isNotEmpty()
        }
        if (meaningful.isEmpty()) error("Не удалось распознать формат файла")

        val prepared = meaningful.map { withImageFile(it) }

        val seen = if (replaceAll) HashSet() else repo.getAllCards().mapTo(HashSet()) { CardKeys.loose(it) }
        val toInsert = ArrayList<CardJson.CardWithPayments>()
        prepared.forEach { imported ->
            val key = if (replaceAll) {
                CardKeys.full(ImportParser.ParsedCard(imported.card, imported.payments))
            } else {
                CardKeys.loose(imported.card)
            }
            if (seen.add(key)) toInsert.add(imported)
        }

        val buildPayments: (List<Long>) -> List<Payment> = { ids ->
            val payments = ArrayList<Payment>()
            toInsert.forEachIndexed { index, imported ->
                val cardId = ids.getOrNull(index) ?: return@forEachIndexed
                imported.payments.forEach { payment -> payments += payment.copy(cardId = cardId) }
            }
            payments
        }

        // Очистка/вставка идут одной транзакцией: если запись сорвётся,
        // прежние данные останутся на месте.
        val cards = toInsert.map { it.card }
        val count = if (replaceAll) repo.replaceAll(cards, buildPayments) else repo.appendAll(cards, buildPayments)
        changeLog.append(
            action = ChangeEntry.Action.RESTORED,
            title = "Загрузка копии",
            detail = if (replaceAll) "заменено карточек: $count" else "добавлено карточек: $count",
            deviceName = deviceId.name(),
        )
        ImportResult(count)
    }

    /**
     * Слияние данных из другого устройства с локальными.
     *
     * Возвращает, сколько карточек пришло и сколько конфликтов обнаружено.
     * Ничего не стирает: удаления переносятся только явными «надгробьями».
     */
    suspend fun mergeFromText(raw: String): ImportResult = withContext(Dispatchers.IO) {
        val remote = parseAny(raw)
        val localCards = repo.getAllCards()
        val localPayments = repo.getAllPayments().groupBy { it.cardId }
        val local = localCards.map { card ->
            CardJson.CardWithPayments(card, localPayments[card.id].orEmpty())
        }
        val remotePrepared = remote.cards.map { withImageFile(it) }

        // Копии прежних версий записаны без uid: присваиваем их до слияния,
        // иначе карточка попадёт в результат, но не сохранится.
        val remoteWithUids = CardMerger.assignUids(local, remotePrepared)

        val merged = CardMerger.merge(local, remoteWithUids)
        applyMerged(merged.cards)
        // Конфликты покажем отдельным экраном: пользователь выберет вариант сам.
        conflicts.write(
            merged.conflicts.map { conflict ->
                StoredConflict(conflict.uid, conflict.title, conflict.local, conflict.remote)
            }
        )
        // Журнал: видно, что данные пришли с другого устройства.
        if (remoteWithUids.isNotEmpty()) {
            changeLog.append(
                action = ChangeEntry.Action.MERGED,
                title = "Слияние с другим устройством",
                detail = "карточек: ${remoteWithUids.size}, конфликтов: ${merged.conflicts.size}",
                deviceName = deviceId.name(),
            )
        }
        ImportResult(remoteWithUids.size, merged.conflicts.size)
    }

    /** Применяет слитый список записей к базе, сохраняя устойчивые uid и время. */
    private suspend fun applyMerged(merged: List<CardJson.CardWithPayments>) {
        val now = System.currentTimeMillis()
        val byUid = repo.getAllCards().associateBy { it.uid }
        // Записи без uid до сюда доходить не должны (assignUids), но на всякий
        // случай выдаём uid: лучше сохранить, чем молча потерять карточку.
        val prepared = merged.map { record ->
            if (record.card.uid.isBlank()) {
                record.copy(card = record.card.copy(uid = CardMerger.newUid()))
            } else {
                record
            }
        }
        val mergedUids = prepared.map { it.card.uid }.toSet()

        prepared.forEach { record ->
            val card = record.card
            val existing = byUid[card.uid]
            val toSave = card.copy(
                id = existing?.id ?: 0L,
                createdAt = if (card.createdAt == 0L) (existing?.createdAt ?: now) else card.createdAt,
                updatedAt = if (card.updatedAt == 0L) now else card.updatedAt,
            )
            val cardId = repo.upsertCard(toSave)

            val existingPayments = repo.getAllPayments()
                .filter { it.cardId == cardId }
                .associateBy { it.uid.ifBlank { periodKey(it) } }
            record.payments.forEach { payment ->
                val key = payment.uid.ifBlank { periodKey(payment) }
                val current = existingPayments[key]
                repo.upsertPayment(
                    payment.copy(
                        id = current?.id ?: 0L,
                        cardId = cardId,
                        uid = payment.uid.ifBlank { PaymentRepository.newUid() },
                        createdAt = if (payment.createdAt == 0L) (current?.createdAt ?: now) else payment.createdAt,
                        updatedAt = if (payment.updatedAt == 0L) now else payment.updatedAt,
                    )
                )
            }
        }

        // Карточек нет в слитом наборе — значит они удалены на другом устройстве.
        // Помечаем «надгробьем», чтобы не воскресли из старой копии.
        byUid.values
            .filter { it.uid.isNotBlank() && it.uid !in mergedUids && !it.deleted }
            .forEach { repo.deleteCard(it) }

        // upsert намеренно не шлёт событие (чтобы не зациклить синхронизацию),
        // поэтому об изменении сообщаем здесь: иначе баннер конфликтов и очередь
        // выгрузки не узнали бы о слиянии.
        repo.markChanged()
    }

    private fun periodKey(payment: Payment): String = "p:${payment.periodEpochDay}"

    private fun withImageFile(record: CardJson.CardWithPayments): CardJson.CardWithPayments {
        val bytes = record.imageBytes ?: return record
        val path = kotlinx.coroutines.runBlocking { images.saveBytes(bytes) } ?: return record
        return record.copy(card = record.card.copy(imagePath = path))
    }

    private fun parseAny(raw: String): CardJson.Snapshot {
        val text = raw.removePrefix(BOM).trim()
        if (text.isEmpty()) error("Файл пуст")
        return if (text.startsWith("[") || text.startsWith("{")) {
            CardJson.parse(text)
        } else {
            val parsed = ImportParser.parseCsv(text)
            CardJson.Snapshot(
                deviceId = "",
                revision = 0L,
                updatedAt = System.currentTimeMillis(),
                cards = parsed.map { CardJson.CardWithPayments(it.card, it.payments) },
            )
        }
    }
}
