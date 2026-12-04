package ru.platezhi2.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.platezhi2.app.core.AppContainer
import ru.platezhi2.app.core.DueDates
import ru.platezhi2.app.core.DueInfo
import ru.platezhi2.app.core.Format
import ru.platezhi2.app.data.model.Card
import ru.platezhi2.app.data.model.Payment
import ru.platezhi2.app.data.model.Recurrence
import ru.platezhi2.app.data.sync.ChangeEntry
import ru.platezhi2.app.reminders.Reminders
import java.time.LocalDate
import java.time.YearMonth

/** Строка главного экрана: карточка, её срок в выбранном месяце и оплата за этот период. */
data class CardRow(
    val card: Card,
    val due: DueInfo,
    val periodPayment: Payment?,
    val lastPayment: Payment?,
)

data class HomeState(
    val month: YearMonth = YearMonth.now(),
    val cardCount: Int = 0,
    val rows: List<CardRow> = emptyList(),
    val totalUnpaid: Long = 0L,
    val totalPaid: Long = 0L,
    val unpaidCount: Int = 0,
    val overdueCount: Int = 0,
    /** Прозрачность иконки-подложки строки, проценты (из настроек). */
    val backdropTransparency: Int = 90,
    /** Данные загружены: до этого пустой список не показываем, чтобы не мигало. */
    val loaded: Boolean = false,
) {
    val isCurrentMonth: Boolean get() = month == YearMonth.now()
}

class HomeViewModel(private val container: AppContainer) : ViewModel() {

    /** Выбранный месяц для фильтра и агрегации в верхнем поле. */
    private val selectedMonth = MutableStateFlow(YearMonth.now())

    private val _conflictCount = MutableStateFlow(0)

    /** Сколько конфликтов слияния ждёт решения. */
    val conflictCount: StateFlow<Int> = _conflictCount.asStateFlow()

    init {
        viewModelScope.launch {
            // Перечитываем после каждого изменения данных: слияние могло добавить новые.
            container.paymentRepository.changes.collect {
                _conflictCount.value = container.conflictStore.read().size
            }
        }
    }

    val state: StateFlow<HomeState> = combine(
        container.paymentRepository.observeCards(),
        container.paymentRepository.observePayments(),
        selectedMonth,
        container.settingsRepository.settings,
    ) { cards, payments, month, settings ->
        buildState(cards, payments, month, settings.backdropTransparency)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeState())

    // ---- Выбор месяца ----

    fun previousMonth() {
        selectedMonth.value = selectedMonth.value.minusMonths(1)
    }

    fun nextMonth() {
        selectedMonth.value = selectedMonth.value.plusMonths(1)
    }

    fun currentMonth() {
        selectedMonth.value = YearMonth.now()
    }

    private fun buildState(
        cards: List<Card>,
        payments: List<Payment>,
        month: YearMonth,
        backdropTransparency: Int = 90,
    ): HomeState {
        val today = LocalDate.now()
        val byCard = payments.groupBy { it.cardId }

        val rows = cards.mapNotNull { card ->
            val history = byCard[card.id].orEmpty()
            // Раньше появления карточки платежей быть не может: иначе новая
            // подписка «задним числом» показывала просрочки за прошлые месяцы.
            val start = DueDates.startDay(card, history, today)
            if (month < YearMonth.from(start)) return@mapNotNull null
            val period = periodInMonth(card, history, month) ?: return@mapNotNull null
            val periodPayment = DueDates.paymentForPeriod(card, history, period)
            val paid = if (card.recurrence == Recurrence.NONE) {
                periodPayment != null || history.isNotEmpty()
            } else {
                periodPayment != null
            }
            CardRow(
                card = card,
                due = DueInfo(
                    date = period,
                    paid = paid,
                    // Срок, прошедший ещё до появления карточки, просрочкой не считается.
                    overdue = DueDates.isOverdue(card, history, period, paid, today),
                    daysLeft = period.toEpochDay() - today.toEpochDay(),
                ),
                periodPayment = periodPayment,
                lastPayment = history.maxByOrNull { it.paidAtEpochDay },
            )
        }

        val unpaid = rows.filter { !it.due.paid }
        val paid = rows.filter { it.due.paid }

        return HomeState(
            month = month,
            cardCount = cards.size,
            rows = rows,
            totalUnpaid = unpaid.sumOf { it.card.amountMinor },
            totalPaid = paid.sumOf { it.periodPayment?.amountMinor ?: it.card.amountMinor },
            unpaidCount = unpaid.size,
            overdueCount = unpaid.count { it.due.overdue },
            backdropTransparency = backdropTransparency,
            loaded = true,
        )
    }

    /** Срок оплаты карточки внутри выбранного месяца (null — в этом месяце платежа нет). */
    private fun periodInMonth(card: Card, history: List<Payment>, month: YearMonth): LocalDate? {
        if (card.recurrence != Recurrence.NONE) return DueDates.dueInMonth(card, month)
        // Разовый платёж: показываем в месяце его периода, а если оплат ещё нет — в текущем месяце.
        val periods = history.map { LocalDate.ofEpochDay(it.periodEpochDay) }
        periods.firstOrNull { YearMonth.from(it) == month }?.let { return it }
        if (periods.isEmpty() && month == YearMonth.now()) {
            return DueDates.dueInMonth(card, month)
        }
        return null
    }

    /** Оплатить период строки (в выбранном месяце) или сохранить изменённую дату/сумму. */
    fun savePayment(row: CardRow, paidAtEpochDay: Long, amountMinor: Long) {
        viewModelScope.launch {
            val repo = container.paymentRepository
            val existing = row.periodPayment
            repo.savePayment(
                Payment(
                    id = existing?.id ?: 0L,
                    uid = existing?.uid ?: "",
                    cardId = row.card.id,
                    periodEpochDay = row.due.date.toEpochDay(),
                    paidAtEpochDay = paidAtEpochDay,
                    amountMinor = amountMinor,
                    createdAt = existing?.createdAt ?: 0L,
                )
            )
            container.changeLog.append(
                action = ChangeEntry.Action.PAID,
                title = row.card.title,
                detail = "оплачено за ${Format.dayMonth(row.due.date)}",
                deviceName = container.deviceId.name(),
                cardUid = row.card.uid.ifBlank { null },
            )
            // Оплата закрывает текущий период — напоминание нужно перенести
            // на следующий неоплаченный, а не выключать совсем.
            Reminders.schedule(
                container.appContext,
                row.card,
                repo.getPaymentsFor(row.card.id),
            )
        }
    }

    /** Снять отметку об оплате за период строки. */
    fun clearPayment(row: CardRow) {
        viewModelScope.launch {
            val repo = container.paymentRepository
            val existing = row.periodPayment
            // Удаляем именно найденную оплату: её дата периода могла отличаться
            // от числа месяца карточки (данные, перенесённые из старого приложения).
            if (existing != null) {
                repo.deletePayment(existing)
            } else {
                repo.deletePaymentForPeriod(row.card.id, row.due.date.toEpochDay())
            }
            container.changeLog.append(
                action = ChangeEntry.Action.UNPAID,
                title = row.card.title,
                detail = "оплата снята за ${Format.dayMonth(row.due.date)}",
                deviceName = container.deviceId.name(),
                cardUid = row.card.uid.ifBlank { null },
            )
            Reminders.schedule(
                container.appContext,
                row.card,
                repo.getPaymentsFor(row.card.id),
            )
        }
    }

    fun delete(card: Card) {
        viewModelScope.launch {
            Reminders.cancel(container.appContext, card)
            container.changeLog.append(
                action = ChangeEntry.Action.DELETED,
                title = card.title,
                detail = "карточка удалена",
                deviceName = container.deviceId.name(),
                cardUid = card.uid.ifBlank { null },
            )
            container.paymentRepository.deleteCard(card)
        }
    }

    /** Пересчитать все напоминания — вызывается при старте приложения. */
    fun rescheduleReminders() {
        viewModelScope.launch {
            Reminders.rescheduleAll(
                container.appContext,
                container.paymentRepository.getCards(),
                container.paymentRepository.getPayments(),
            )
        }
    }
}
