package ru.platezhi2.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import ru.platezhi2.app.data.model.Payment

/** Таблица оплат: много строк на одну карточку. */
@Entity(
    tableName = "payments",
    foreignKeys = [
        ForeignKey(
            entity = CardEntity::class,
            parentColumns = ["id"],
            childColumns = ["cardId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("cardId"), Index("uid")],
)
data class PaymentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    /** Устойчивый идентификатор оплаты: нужен для слияния между устройствами. */
    val uid: String = "",
    val cardId: Long,
    val periodEpochDay: Long,
    val paidAtEpochDay: Long,
    val amountMinor: Long,
    val createdAt: Long,
    val updatedAt: Long = 0L,
    /** «Надгробье»: оплата снята, но запись нужна для слияния. */
    val deleted: Boolean = false,
)

fun PaymentEntity.toDomain(): Payment = Payment(
    id = id,
    uid = uid,
    cardId = cardId,
    periodEpochDay = periodEpochDay,
    paidAtEpochDay = paidAtEpochDay,
    amountMinor = amountMinor,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deleted = deleted,
)

fun Payment.toEntity(): PaymentEntity = PaymentEntity(
    id = id,
    uid = uid,
    cardId = cardId,
    periodEpochDay = periodEpochDay,
    paidAtEpochDay = paidAtEpochDay,
    amountMinor = amountMinor,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deleted = deleted,
)
