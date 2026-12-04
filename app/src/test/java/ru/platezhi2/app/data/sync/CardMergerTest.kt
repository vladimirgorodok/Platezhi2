package ru.platezhi2.app.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.platezhi2.app.data.model.Card
import ru.platezhi2.app.data.model.Payment
import ru.platezhi2.app.data.transfer.CardJson

/**
 * Слияние данных двух устройств.
 *
 * Главное, что проверяем: правка на одном устройстве не пропадает после обмена
 * с другим, удаления не воскресают, а одновременные правки попадают в конфликты.
 */
class CardMergerTest {

    private fun card(
        uid: String = "a1",
        title: String = "Интернет",
        amountMinor: Long = 80_000L,
        updatedAt: Long = 1_000L,
        deleted: Boolean = false,
        note: String = "",
    ) = Card(
        uid = uid,
        title = title,
        amountMinor = amountMinor,
        dueDay = 10,
        dueMonth = 1,
        note = note,
        updatedAt = updatedAt,
        createdAt = 500L,
        deleted = deleted,
    )

    private fun payment(
        uid: String = "p1",
        period: Long = 100L,
        amountMinor: Long = 80_000L,
        updatedAt: Long = 1_000L,
        deleted: Boolean = false,
    ) = Payment(
        uid = uid,
        periodEpochDay = period,
        paidAtEpochDay = period,
        amountMinor = amountMinor,
        updatedAt = updatedAt,
        deleted = deleted,
    )

    private fun record(card: Card, payments: List<Payment> = emptyList()) =
        CardJson.CardWithPayments(card, payments)

    @Test
    fun `правка на другом устройстве подхватывается`() {
        val local = record(card(updatedAt = 1_000L))
        val remote = record(card(updatedAt = 2_000L, title = "Интернет 100 Мбит"))

        val merged = CardMerger.merge(listOf(local), listOf(remote))

        assertEquals(1, merged.cards.size)
        assertEquals("Интернет 100 Мбит", merged.cards.first().card.title)
        assertTrue(merged.conflicts.isEmpty())
    }

    @Test
    fun `локальная более свежая правка не затирается старой копией`() {
        val local = record(card(updatedAt = 5_000L, title = "Мой новый тариф"))
        val remote = record(card(updatedAt = 1_000L, title = "Старое название"))

        val merged = CardMerger.merge(listOf(local), listOf(remote))

        assertEquals("Мой новый тариф", merged.cards.first().card.title)
    }

    @Test
    fun `карточка с другого устройства добавляется`() {
        val local = record(card(uid = "a1", title = "Интернет"))
        val remote = record(card(uid = "b2", title = "Связь"))

        val merged = CardMerger.merge(listOf(local), listOf(remote))

        assertEquals(2, merged.cards.size)
        assertEquals(setOf("Интернет", "Связь"), merged.cards.map { it.card.title }.toSet())
    }

    @Test
    fun `удаление переносится надгробьем и не воскресает`() {
        val tombstone = record(card(uid = "a1", updatedAt = 3_000L, deleted = true))
        val alive = record(card(uid = "a1", updatedAt = 1_000L, deleted = false))

        // Удаление сделано позже — оно побеждает, даже если приходит вторым.
        val merged = CardMerger.merge(listOf(alive), listOf(tombstone))

        assertTrue(merged.cards.first().card.deleted)
    }

    @Test
    fun `старое удаление не побеждает новую правку`() {
        val tombstone = record(card(uid = "a1", updatedAt = 1_000L, deleted = true))
        val edited = record(card(uid = "a1", updatedAt = 4_000L, deleted = false, title = "Снова нужен"))

        val merged = CardMerger.merge(listOf(edited), listOf(tombstone))

        assertEquals(false, merged.cards.first().card.deleted)
        assertEquals("Снова нужен", merged.cards.first().card.title)
    }

    @Test
    fun `оплаты сливаются по периоду`() {
        val local = record(card(), listOf(payment(period = 100L), payment(uid = "p2", period = 200L)))
        val remote = record(card(updatedAt = 1_000L), listOf(payment(period = 100L), payment(uid = "p3", period = 300L)))

        val merged = CardMerger.merge(listOf(local), listOf(remote))

        val periods = merged.cards.first().payments.map { it.periodEpochDay }.toSet()
        assertEquals(setOf(100L, 200L, 300L), periods)
    }

    @Test
    fun `одновременная правка попадает в конфликты`() {
        val local = record(card(updatedAt = 1_000L, title = "Интернет (мой)"))
        val remote = record(card(updatedAt = 1_000L, title = "Интернет (планшет)"))

        val merged = CardMerger.merge(listOf(local), listOf(remote))

        assertEquals(1, merged.conflicts.size)
        assertEquals("a1", merged.conflicts.first().uid)
    }

    @Test
    fun `одинаковые версии конфликтом не считаются`() {
        val local = record(card(updatedAt = 1_000L))
        val remote = record(card(updatedAt = 1_000L))

        val merged = CardMerger.merge(listOf(local), listOf(remote))

        assertTrue(merged.conflicts.isEmpty())
    }

    @Test
    fun `карточки без uid сливаются по названию регистру и сумме`() {
        val local = record(card(uid = "", title = "Халва", amountMinor = 80_000L, updatedAt = 1_000L))
        val remote = record(card(uid = "", title = "халва", amountMinor = 80_000L, updatedAt = 2_000L, note = "новая"))

        val merged = CardMerger.merge(listOf(local), listOf(remote))

        assertEquals(1, merged.cards.size)
        assertEquals(80_000L, merged.cards.first().card.amountMinor)
        assertEquals("новая", merged.cards.first().card.note)
    }

    @Test
    fun `карточки без uid с разной суммой остаются разными`() {
        val local = record(card(uid = "", title = "Халва", amountMinor = 80_000L, updatedAt = 1_000L))
        val remote = record(card(uid = "", title = "Халва", amountMinor = 90_000L, updatedAt = 2_000L))

        val merged = CardMerger.merge(listOf(local), listOf(remote))

        assertEquals(2, merged.cards.size)
    }

    @Test
    fun `старой копии без uid выдаются uid и она не теряется`() {
        // Именно этот случай: копия, записанная версией 1.17, приходит без uid.
        val legacy = listOf(
            record(card(uid = "", title = "Интернет", updatedAt = 0L)),
            record(card(uid = "", title = "Связь", amountMinor = 1_000L, updatedAt = 0L)),
        )

        val withUids = CardMerger.assignUids(local = emptyList(), remote = legacy)

        assertEquals(2, withUids.size)
        val uids = withUids.map { it.card.uid }
        assertTrue(uids.all { it.isNotBlank() })
        assertEquals(2, uids.toSet().size)

        // И после слияния такие карточки остаются в результате.
        val merged = CardMerger.merge(local = emptyList(), remote = withUids)
        assertEquals(2, merged.cards.size)
        assertTrue(merged.cards.all { it.card.uid.isNotBlank() })
    }

    @Test
    fun `старая копия не размножает карточку, которая уже есть локально`() {
        val local = record(card(uid = "a1", title = "Интернет", updatedAt = 5_000L))
        val legacy = record(card(uid = "", title = "интернет", updatedAt = 0L))

        val withUids = CardMerger.assignUids(listOf(local), listOf(legacy))
        val merged = CardMerger.merge(listOf(local), withUids)

        assertEquals(1, merged.cards.size)
        assertEquals("a1", merged.cards.first().card.uid)
    }
}
