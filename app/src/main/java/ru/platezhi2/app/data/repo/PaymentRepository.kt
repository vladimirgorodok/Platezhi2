package ru.platezhi2.app.data.repo

import androidx.room.withTransaction
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import ru.platezhi2.app.data.db.AppDatabase
import ru.platezhi2.app.data.db.CardDao
import ru.platezhi2.app.data.db.CardEntity
import ru.platezhi2.app.data.db.PaymentDao
import ru.platezhi2.app.data.db.PaymentEntity
import ru.platezhi2.app.data.db.toDomain
import ru.platezhi2.app.data.db.toEntity
import ru.platezhi2.app.data.model.Card
import ru.platezhi2.app.data.model.Payment
import java.util.UUID

/**
 * Репозиторий карточек и оплат.
 *
 * Карточка — шаблон платежа, оплат по ней может быть много.
 *
 * У каждой карточки и оплаты есть устойчивый [Card.uid]: он переживает загрузку
 * из облака и служит ключом слияния между устройствами. Удаление не стирает
 * запись сразу, а помечает её «надгробьем» ([Card.deleted]) — иначе копия
 * с другого устройства вернула бы её обратно.
 */
class PaymentRepository(
    private val db: AppDatabase,
    private val cardDao: CardDao,
    private val paymentDao: PaymentDao,
) {

    private val _changes = MutableSharedFlow<Unit>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Любое изменение данных: правка карточки, оплата, импорт. */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    private fun notifyChanged() {
        _changes.tryEmit(Unit)
    }

    /** Сообщает об изменении данных извне (слияние, разрешение конфликтов). */
    fun markChanged() {
        notifyChanged()
    }

    // ---- Карточки ----

    fun observeCards(): Flow<List<Card>> =
        cardDao.observeAll().map { list -> list.map(CardEntity::toDomain) }

    /** Карточки для интерфейса: удалённые не показываем. */
    suspend fun getCards(): List<Card> = cardDao.getActive().map(CardEntity::toDomain)

    /** Все карточки, включая надгробья: нужно для слияния и полной копии. */
    suspend fun getAllCards(): List<Card> = cardDao.getAll().map(CardEntity::toDomain)

    suspend fun getCard(id: Long): Card? = cardDao.getById(id)?.toDomain()

    suspend fun getCardByUid(uid: String): Card? =
        cardDao.getByUid(uid)?.toDomain()

    suspend fun saveCard(card: Card): Long {
        val now = System.currentTimeMillis()
        val normalized = card.copy(
            uid = card.uid.ifBlank { newUid() },
            createdAt = if (card.createdAt == 0L) now else card.createdAt,
            updatedAt = now,
        )
        val entity = normalized.toEntity()
        var id = 0L
        if (card.id != 0L && cardDao.update(entity) > 0) {
            id = card.id
        } else if (normalized.uid.isNotBlank()) {
            // Той же карточкой может быть строка с тем же uid: нашли — обновляем.
            val existing = cardDao.getByUid(normalized.uid)
            if (existing != null) {
                cardDao.update(entity.copy(id = existing.id))
                id = existing.id
            } else {
                id = cardDao.insert(entity.copy(id = 0L))
            }
        } else {
            id = cardDao.insert(entity.copy(id = 0L))
        }
        notifyChanged()
        return id
    }

    /** Помечает карточку удалённой («надгробье») — запись нужна слиянию. */
    suspend fun deleteCard(card: Card) {
        val now = System.currentTimeMillis()
        cardDao.getById(card.id)?.let { row ->
            cardDao.update(row.copy(deleted = true, updatedAt = now))
        }
        // Оплаты удалённой карточки тоже помечаем: иначе они вернутся с копией.
        paymentDao.getForCard(card.id).forEach { payment ->
            paymentDao.update(payment.copy(deleted = true, updatedAt = now))
        }
        notifyChanged()
    }

    /**
     * Записывает карточку, сохраняя её время изменения.
     *
     * Используется применением слияния: там нельзя переставлять updatedAt на
     * «сейчас», иначе результат слияния перестанет быть устойчивым.
     */
    suspend fun upsertCard(card: Card): Long {
        val normalized = card.copy(uid = card.uid.ifBlank { newUid() })
        val entity = normalized.toEntity()
        val id = if (normalized.id != 0L && cardDao.update(entity) > 0) {
            normalized.id
        } else {
            val existing = cardDao.getByUid(normalized.uid)
            if (existing != null) {
                cardDao.update(entity.copy(id = existing.id))
                existing.id
            } else {
                cardDao.insert(entity.copy(id = 0L))
            }
        }
        return id
    }

    /** Записывает оплату, сохраняя её время изменения (для применения слияния). */
    suspend fun upsertPayment(payment: Payment): Long {
        val normalized = payment.copy(uid = payment.uid.ifBlank { newUid() })
        val entity = normalized.toEntity()
        return if (normalized.id != 0L && paymentDao.update(entity) > 0) {
            normalized.id
        } else {
            val existing = paymentDao.getByUid(normalized.uid)
            if (existing != null) {
                paymentDao.update(entity.copy(id = existing.id))
                existing.id
            } else {
                paymentDao.insert(entity.copy(id = 0L))
            }
        }
    }

    // ---- Оплаты ----

    fun observePayments(): Flow<List<Payment>> =
        paymentDao.observeAll().map { list -> list.map(PaymentEntity::toDomain) }

    fun observePaymentsFor(cardId: Long): Flow<List<Payment>> =
        paymentDao.observeForCard(cardId).map { list -> list.map(PaymentEntity::toDomain) }

    /** Оплаты для интерфейса: снятые не показываем. */
    suspend fun getPayments(): List<Payment> = paymentDao.getActive().map(PaymentEntity::toDomain)

    /** Все оплаты, включая надгробья: нужно для слияния и полной копии. */
    suspend fun getAllPayments(): List<Payment> = paymentDao.getAll().map(PaymentEntity::toDomain)

    suspend fun getPaymentsFor(cardId: Long): List<Payment> =
        paymentDao.getForCard(cardId).map(PaymentEntity::toDomain)

    suspend fun addPayment(payment: Payment): Long {
        val now = System.currentTimeMillis()
        val normalized = payment.copy(
            uid = payment.uid.ifBlank { newUid() },
            createdAt = if (payment.createdAt == 0L) now else payment.createdAt,
            updatedAt = now,
        )
        val id = paymentDao.insert(normalized.toEntity())
        notifyChanged()
        return id
    }

    /** Создаёт оплату или обновляет уже существующую (дата и сумма в строке платежа). */
    suspend fun savePayment(payment: Payment): Long {
        val now = System.currentTimeMillis()
        val normalized = payment.copy(
            uid = payment.uid.ifBlank { newUid() },
            createdAt = if (payment.createdAt == 0L) now else payment.createdAt,
            updatedAt = now,
        )
        val entity = normalized.toEntity()
        val id = if (normalized.id != 0L && paymentDao.update(entity) > 0) {
            normalized.id
        } else if (normalized.uid.isNotBlank() && paymentDao.getByUid(normalized.uid) != null) {
            val existing = paymentDao.getByUid(normalized.uid)!!
            paymentDao.update(entity.copy(id = existing.id))
            existing.id
        } else {
            paymentDao.insert(entity.copy(id = 0L))
        }
        notifyChanged()
        return id
    }

    /** Снимает оплату — «надгробье», чтобы удаление дожило до слияния. */
    suspend fun deletePayment(payment: Payment) {
        val now = System.currentTimeMillis()
        val existing = if (payment.id != 0L) payment.toEntity() else paymentDao.getByUid(payment.uid)
        if (existing != null) {
            paymentDao.update(existing.copy(deleted = true, updatedAt = now))
        }
        notifyChanged()
    }

    suspend fun deletePaymentForPeriod(cardId: Long, periodEpochDay: Long) {
        val now = System.currentTimeMillis()
        paymentDao.getForCard(cardId)
            .filter { it.periodEpochDay == periodEpochDay }
            .forEach { paymentDao.update(it.copy(deleted = true, updatedAt = now)) }
        notifyChanged()
    }

    // ---- Массовые операции (импорт и слияние) ----

    /**
     * Полностью заменяет данные одной транзакцией.
     *
     * Если вставка сорвётся (например, из-за нехватки места), база останется
     * прежней — платежи не исчезнут. [paymentsFor] получает новые номера
     * карточек в том же порядке, что и переданный список.
     */
    suspend fun replaceAll(cards: List<Card>, paymentsFor: (List<Long>) -> List<Payment>): Int {
        val count = db.withTransaction {
            paymentDao.clear()
            cardDao.clear()
            val ids = insertCardsInternal(cards)
            insertPaymentsInternal(paymentsFor(ids))
            ids.size
        }
        notifyChanged()
        return count
    }

    /** Добавляет карточки с оплатами, не трогая существующие (одной транзакцией). */
    suspend fun appendAll(cards: List<Card>, paymentsFor: (List<Long>) -> List<Payment>): Int {
        val count = db.withTransaction {
            val ids = insertCardsInternal(cards)
            insertPaymentsInternal(paymentsFor(ids))
            ids.size
        }
        notifyChanged()
        return count
    }

    private suspend fun insertCardsInternal(cards: List<Card>): List<Long> {
        val now = System.currentTimeMillis()
        return cardDao.insertAll(
            cards.map { card ->
                card.copy(
                    id = 0L,
                    uid = card.uid.ifBlank { newUid() },
                    createdAt = if (card.createdAt == 0L) now else card.createdAt,
                    updatedAt = if (card.updatedAt == 0L) now else card.updatedAt,
                ).toEntity()
            }
        )
    }

    private suspend fun insertPaymentsInternal(payments: List<Payment>) {
        val now = System.currentTimeMillis()
        paymentDao.insertAll(
            payments.map { payment ->
                payment.copy(
                    id = 0L,
                    uid = payment.uid.ifBlank { newUid() },
                    createdAt = if (payment.createdAt == 0L) now else payment.createdAt,
                    updatedAt = if (payment.updatedAt == 0L) now else payment.updatedAt,
                ).toEntity()
            }
        )
    }

    companion object {
        fun newUid(): String = UUID.randomUUID().toString().replace("-", "").take(16)
    }
}
