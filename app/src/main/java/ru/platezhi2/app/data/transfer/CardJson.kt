package ru.platezhi2.app.data.transfer

import org.json.JSONArray
import org.json.JSONObject
import ru.platezhi2.app.core.DueDates
import ru.platezhi2.app.core.Format
import ru.platezhi2.app.data.model.Card
import ru.platezhi2.app.data.model.Payment
import java.time.LocalDate
import java.util.Base64

/**
 * Разбор и запись карточек и оплат в JSON.
 *
 * Один и тот же формат используется для копии в облаке и архива на устройстве.
 * Ключевое отличие от прежних версий: пишутся устойчивый [Card.uid], время
 * создания и изменения, а удаления — «надгробьем» ([Card.deleted]). Без этого
 * слияние между устройствами невозможно, а после загрузки из облака карточка
 * «рождалась» заново.
 */
object CardJson {

    const val VERSION = 4

    /** Снимок: карточки с оплатами и служебные поля слияния. */
    data class Snapshot(
        val deviceId: String,
        val revision: Long,
        val updatedAt: Long,
        val cards: List<CardWithPayments>,
    )

    /**
     * Карточка вместе с её оплатами и, если она была вшита в копию,
     * байтами значка-картинки.
     */
    class CardWithPayments(
        val card: Card,
        val payments: List<Payment>,
        val imageBytes: ByteArray? = null,
    ) {
        fun copy(
            card: Card = this.card,
            payments: List<Payment> = this.payments,
            imageBytes: ByteArray? = this.imageBytes,
        ): CardWithPayments = CardWithPayments(card, payments, imageBytes)
    }

    fun snapshotToJson(
        snapshot: Snapshot,
        includeImages: Boolean,
        readImage: (String?) -> ByteArray?,
    ): String {
        val root = JSONObject()
        root.put("version", VERSION)
        root.put("deviceId", snapshot.deviceId)
        root.put("revision", snapshot.revision)
        root.put("updatedAt", snapshot.updatedAt)
        root.put(
            "cards",
            JSONArray().apply {
                snapshot.cards.forEach { put(cardToJson(it.card, it.payments, includeImages, readImage)) }
            },
        )
        return root.toString(2)
    }

    fun cardToJson(
        card: Card,
        history: List<Payment>,
        includeImages: Boolean,
        readImage: (String?) -> ByteArray?,
    ): JSONObject = JSONObject().apply {
        put("uid", card.uid)
        put("title", card.title)
        put("amountMinor", card.amountMinor)
        put("dueDay", card.dueDay)
        put("dueMonth", card.dueMonth)
        put("recurrence", card.recurrence.key)
        put("icon", card.icon)
        put("note", card.note)
        put("reminderEnabled", card.reminderEnabled)
        put("reminderDaysBefore", card.reminderDaysBefore)
        put("reminderHour", card.reminderHour)
        put("reminderMinute", card.reminderMinute)
        put("createdAt", card.createdAt)
        put("updatedAt", card.updatedAt)
        put("deleted", card.deleted)
        if (includeImages) {
            readImage(card.imagePath)
                ?.let { bytes -> put("image", Base64.getEncoder().encodeToString(bytes)) }
        }
        put(
            "payments",
            JSONArray().apply {
                history.sortedBy { it.periodEpochDay }.forEach { payment -> put(paymentToJson(payment)) }
            },
        )
    }

    fun paymentToJson(payment: Payment): JSONObject = JSONObject().apply {
        put("uid", payment.uid)
        put("period", LocalDate.ofEpochDay(payment.periodEpochDay).toString())
        put("paidAt", LocalDate.ofEpochDay(payment.paidAtEpochDay).toString())
        put("amountMinor", payment.amountMinor)
        put("createdAt", payment.createdAt)
        put("updatedAt", payment.updatedAt)
        put("deleted", payment.deleted)
    }

    /** Читает снимок. Поддерживает и прежние форматы (без uid и надгробий). */
    fun parse(text: String): Snapshot {
        val trimmed = text.removePrefix("\uFEFF").trim()
        require(trimmed.isNotEmpty()) { "Файл пуст" }
        val isObject = trimmed.startsWith("{")
        val array: JSONArray = if (isObject) {
            val root = JSONObject(trimmed)
            root.optJSONArray("cards") ?: JSONArray().put(root)
        } else {
            JSONArray(trimmed)
        }

        val cards = ArrayList<CardWithPayments>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            cards += readCard(o)
        }
        val root = if (isObject) runCatching { JSONObject(trimmed) }.getOrNull() else null
        return Snapshot(
            deviceId = root?.optString("deviceId").orEmpty(),
            revision = root?.optLong("revision") ?: 0L,
            updatedAt = root?.optLong("updatedAt") ?: 0L,
            cards = cards,
        )
    }

    private fun readCard(o: JSONObject): CardWithPayments {
        val dueDay = o.optInt("dueDay", 0)
        val dueMonth = o.optInt("dueMonth", 0)
        val card = Card(
            uid = o.optString("uid"),
            title = o.optString("title").takeIf { it.isNotBlank() }
                ?: o.optString("name").takeIf { it.isNotBlank() }
                ?: "",
            amountMinor = if (o.has("amountMinor")) o.optLong("amountMinor") else amountToMinor(o.optString("amount")),
            dueDay = dueDay.coerceIn(1, 31),
            dueMonth = if (dueMonth in 1..12) dueMonth else 1,
            recurrence = ImportParser.recurrenceFrom(o.optString("recurrence")),
            icon = ImportParser.normalizeIcon(o.optString("icon")),
            note = o.optString("note"),
            reminderEnabled = o.optBoolean("reminderEnabled", false),
            reminderDaysBefore = o.optInt("reminderDaysBefore", 1).coerceIn(0, 60),
            reminderHour = o.optInt("reminderHour", 9).coerceIn(0, 23),
            reminderMinute = o.optInt("reminderMinute", 0).coerceIn(0, 59),
            createdAt = o.optLong("createdAt"),
            updatedAt = o.optLong("updatedAt"),
            deleted = o.optBoolean("deleted", false),
        )

        val imageBytes = o.optString("image").takeIf { it.isNotBlank() }
            ?.let { encoded -> runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() }

        val payments = ArrayList<Payment>()
        val arrayPayments = o.optJSONArray("payments")
        if (arrayPayments != null) {
            for (j in 0 until arrayPayments.length()) {
                val p = arrayPayments.optJSONObject(j) ?: continue
                val period = ImportParser.parseDateOrNull(p.optString("period"))
                val paidAt = ImportParser.parseDateOrNull(p.optString("paidAt"))
                    ?: ImportParser.parseDateOrNull(p.optString("paidDate"))
                    ?: period
                    ?: continue
                payments += Payment(
                    uid = p.optString("uid"),
                    periodEpochDay = (period ?: paidAt).toEpochDay(),
                    paidAtEpochDay = paidAt.toEpochDay(),
                    amountMinor = if (p.has("amountMinor")) p.optLong("amountMinor") else card.amountMinor,
                    createdAt = p.optLong("createdAt"),
                    updatedAt = p.optLong("updatedAt"),
                    deleted = p.optBoolean("deleted", false),
                )
            }
        } else {
            // Формат предыдущей версии: единый флаг «оплачено до».
            val paidUntil = o.optLong("paidUntil", 0L)
            if (paidUntil > 0L) {
                payments += Payment(
                    periodEpochDay = paidUntil,
                    paidAtEpochDay = paidUntil,
                    amountMinor = card.amountMinor,
                )
            } else if (o.optBoolean("paid", false)) {
                val paidAt = LocalDate.now()
                payments += Payment(
                    periodEpochDay = DueDates.periodForPaidDate(card, paidAt).toEpochDay(),
                    paidAtEpochDay = paidAt.toEpochDay(),
                    amountMinor = card.amountMinor,
                )
            }
        }
        return CardWithPayments(card, ImportParser.dedupePayments(payments), imageBytes)
    }

    private fun amountToMinor(text: String): Long = Format.parseAmountToMinor(text) ?: 0L
}
