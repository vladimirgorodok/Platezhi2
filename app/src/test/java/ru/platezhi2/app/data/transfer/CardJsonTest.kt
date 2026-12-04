package ru.platezhi2.app.data.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.platezhi2.app.data.model.Card
import ru.platezhi2.app.data.model.Payment
import ru.platezhi2.app.data.model.Recurrence

/**
 * Формат снимка (v4).
 *
 * Проверяем главное: время создания и изменения, устойчивый uid и «надгробья»
 * удалений переживают запись и чтение. Без этого после обмена с облаком карточка
 * «рождалась» заново и ломалась история месяцев.
 */
class CardJsonTest {

    private fun card(
        uid: String = "u1",
        title: String = "Интернет",
        createdAt: Long = 111L,
        updatedAt: Long = 222L,
        deleted: Boolean = false,
        note: String = "оплатить до 10-го",
    ) = Card(
        uid = uid,
        title = title,
        amountMinor = 80_000L,
        dueDay = 10,
        dueMonth = 3,
        recurrence = Recurrence.MONTHLY,
        icon = "📶",
        note = note,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deleted = deleted,
    )

    private fun roundTrip(snapshot: CardJson.Snapshot): CardJson.Snapshot =
        CardJson.parse(
            CardJson.snapshotToJson(snapshot, includeImages = false, readImage = { null })
        )

    @Test
    fun `uid время и заметка переживают запись и чтение`() {
        val original = CardJson.Snapshot(
            deviceId = "dev1",
            revision = 7L,
            updatedAt = 999L,
            cards = listOf(CardJson.CardWithPayments(card(), emptyList())),
        )

        val parsed = roundTrip(original)

        assertEquals("dev1", parsed.deviceId)
        assertEquals(7L, parsed.revision)
        val restored = parsed.cards.first().card
        assertEquals("u1", restored.uid)
        assertEquals(111L, restored.createdAt)
        assertEquals(222L, restored.updatedAt)
        assertEquals("оплатить до 10-го", restored.note)
    }

    @Test
    fun `надгробье удаления переживает запись и чтение`() {
        val original = CardJson.Snapshot(
            deviceId = "dev1",
            revision = 1L,
            updatedAt = 1L,
            cards = listOf(CardJson.CardWithPayments(card(deleted = true), emptyList())),
        )

        val restored = roundTrip(original).cards.first().card

        assertTrue(restored.deleted)
    }

    @Test
    fun `оплаты с uid и временем читаются`() {
        val payment = Payment(
            uid = "pay1",
            periodEpochDay = 100L,
            paidAtEpochDay = 101L,
            amountMinor = 80_000L,
            createdAt = 50L,
            updatedAt = 60L,
        )
        val original = CardJson.Snapshot(
            deviceId = "dev1",
            revision = 1L,
            updatedAt = 1L,
            cards = listOf(CardJson.CardWithPayments(card(), listOf(payment))),
        )

        val restored = roundTrip(original).cards.first().payments.first()

        assertEquals("pay1", restored.uid)
        assertEquals(100L, restored.periodEpochDay)
        assertEquals(60L, restored.updatedAt)
    }

    @Test
    fun `старый формат без uid читается`() {
        val legacy = """
            {"version":3,"cards":[
              {"title":"Телефон","amountMinor":55000,"dueDay":19,"recurrence":"MONTHLY",
               "payments":[{"period":"2025-10-19","paidAt":"2025-10-20","amountMinor":55000}]}
            ]}
        """.trimIndent()

        val parsed = CardJson.parse(legacy)

        assertEquals(1, parsed.cards.size)
        val card = parsed.cards.first().card
        assertEquals("Телефон", card.title)
        assertEquals("", card.uid)
        assertEquals(1, parsed.cards.first().payments.size)
    }

    @Test
    fun `плоский список карточек предыдущей версии читается`() {
        val legacy = """[{"name":"Связь","amount":"15,50","dueDay":5}]"""

        val parsed = CardJson.parse(legacy)

        assertEquals(1, parsed.cards.size)
        assertEquals("Связь", parsed.cards.first().card.title)
        assertEquals(1_550L, parsed.cards.first().card.amountMinor)
    }
}
