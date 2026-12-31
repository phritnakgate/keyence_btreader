package org.bkkz.keyence_btreader.presentation.log_screen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.presentation.log_screen.state.LogState

class LogScreenViewModel(
    private val repository: BarcodeRepository,
) : ViewModel() {
    private val filters = MutableStateFlow(LogState())
    val state =
        combine(repository.observeLogs(), filters) { records, filter ->
            val range =
                if (filter.searchStartDate != null && filter.searchEndDate != null) {
                    filter.searchStartDate..filter.searchEndDate
                } else {
                    null
                }
            filter.copy(filteredLogRecords = filterLogs(records, filter.searchQuery.orEmpty(), range))
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LogState())

    fun clearFilters() {
        filters.value = LogState()
    }

    suspend fun clearAllLogs() = repository.clearLogs()

    fun onSearchQueryChanged(query: String) {
        filters.update { it.copy(searchQuery = query) }
    }

    fun onDateRangeSelected(range: LongRange) {
        filters.update { it.copy(searchStartDate = range.first, searchEndDate = range.last) }
    }

    suspend fun recordsForExport(range: LongRange) = repository.getRecordsForCsv(range.first, range.last)
}
