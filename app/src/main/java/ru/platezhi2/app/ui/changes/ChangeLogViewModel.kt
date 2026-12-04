package ru.platezhi2.app.ui.changes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import ru.platezhi2.app.core.AppContainer
import ru.platezhi2.app.data.sync.ChangeEntry

/** История изменений приложения. */
class ChangeLogViewModel(private val container: AppContainer) : ViewModel() {

    private val _entries = MutableStateFlow<List<ChangeEntry>>(emptyList())
    val entries: StateFlow<List<ChangeEntry>> = _entries.asStateFlow()

    init {
        viewModelScope.launch {
            _entries.value = container.changeLog.read()
        }
    }
}
