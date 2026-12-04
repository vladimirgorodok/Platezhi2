package ru.platezhi2.app.ui.conflicts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import ru.platezhi2.app.core.AppContainer
import ru.platezhi2.app.data.sync.ChangeEntry
import ru.platezhi2.app.data.sync.StoredConflict

/** Разрешение конфликтов слияния: выбор варианта карточки. */
class ConflictsViewModel(private val container: AppContainer) : ViewModel() {

    private val _conflicts = MutableStateFlow<List<StoredConflict>>(emptyList())
    val conflicts: StateFlow<List<StoredConflict>> = _conflicts.asStateFlow()

    init {
        viewModelScope.launch { _conflicts.value = container.conflictStore.read() }
    }

    /** Оставить локальный вариант и убрать конфликт из списка. */
    fun keepLocal(uid: String) = resolve(uid, keepRemote = false)

    /** Взять вариант с другого устройства. */
    fun keepRemote(uid: String) = resolve(uid, keepRemote = true)

    private fun resolve(uid: String, keepRemote: Boolean) {
        viewModelScope.launch {
            val current = _conflicts.value
            val conflict = current.firstOrNull { it.uid == uid } ?: return@launch
            val chosen = if (keepRemote) conflict.remote else conflict.local

            // Помечаем выбор временем «сейчас + 1»: он должен победить обе версии
            // при следующем слиянии с облаком.
            val now = System.currentTimeMillis()
            container.paymentRepository.upsertCard(
                chosen.card.copy(updatedAt = now, deleted = false)
            )
            chosen.payments.forEach { payment ->
                container.paymentRepository.upsertPayment(payment.copy(updatedAt = now))
            }
            container.changeLog.append(
                action = ChangeEntry.Action.CHANGED,
                title = chosen.card.title,
                detail = if (keepRemote) "конфликт: выбран вариант с другого устройства"
                else "конфликт: оставлен вариант этого устройства",
                deviceName = container.deviceId.name(),
                cardUid = chosen.card.uid.ifBlank { null },
            )

            val remaining = current.filterNot { it.uid == uid }
            container.conflictStore.write(remaining)
            _conflicts.value = remaining
            // Выбор должен уехать на другое устройство при следующем обмене.
            container.paymentRepository.markChanged()
        }
    }
}
