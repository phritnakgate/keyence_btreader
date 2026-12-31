package org.bkkz.keyence_btreader.presentation.log_screen

import android.content.ContentValues
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.local.AppDatabase
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.databinding.ActivityLogBinding
import java.text.DateFormat
import java.util.Date

class LogScreenActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLogBinding
    private val viewModel: LogScreenViewModel by viewModels {
        viewModelFactory {
            initializer { LogScreenViewModel(BarcodeRepository(AppDatabase.getDatabase(applicationContext).barcodeDao())) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityLogBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val pad = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(pad.left, pad.top, pad.right, pad.bottom)
            insets
        }

        val adapter = LogAdapter()
        with(binding) {
            toolbar.setNavigationOnClickListener { finish() }
            recyclerviewLog.adapter = adapter
            edttxtSearchBarcode.doAfterTextChanged { viewModel.onSearchQueryChanged(it.toString()) }
            btnFilterClear.setOnClickListener {
                edttxtSearchBarcode.text?.clear()
                viewModel.clearFilters()
            }
            searchDate.setOnClickListener { pickDates(false) }
            btnLogExport.setOnClickListener { pickDates(true) }
            btnLogClear.setOnClickListener { confirmDelete() }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val format = DateFormat.getDateInstance(DateFormat.SHORT)
                viewModel.state.collect { state ->
                    val top = adapter.currentList.firstOrNull()?.id
                    val records = state.filteredLogRecords
                    adapter.submitList(records) {
                        if (records.isNotEmpty() && top != records.first().id) binding.recyclerviewLog.scrollToPosition(0)
                    }
                    binding.searchDate.text =
                        if (state.searchStartDate != null && state.searchEndDate != null) {
                            getString(
                                R.string.log_range,
                                format.format(Date(state.searchStartDate)),
                                format.format(Date(state.searchEndDate)),
                            )
                        } else {
                            getString(R.string.select_dates)
                        }
                }
            }
        }
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.alert_del_log_title)
            .setMessage(R.string.alert_del_log_desc)
            .setPositiveButton(R.string.confirm) { _, _ ->
                lifecycleScope.launch {
                    try {
                        viewModel.clearAllLogs()
                    } catch (error: android.database.sqlite.SQLiteException) {
                        Log.e("LogScreen", "Delete failed", error)
                        message(R.string.delete_failed)
                    }
                }
            }.setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun pickDates(export: Boolean) {
        val picker =
            MaterialDatePicker.Builder
                .dateRangePicker()
                .setTitleText(if (export) R.string.export_csv else R.string.select_dates)
                .build()
        picker.addOnPositiveButtonClickListener { selection ->
            val range = localDayRange(selection.first, selection.second)
            if (export) exportCsv(range) else viewModel.onDateRangeSelected(range)
        }
        picker.show(supportFragmentManager, "dates")
    }

    private fun exportCsv(range: LongRange) {
        binding.btnLogExport.isEnabled = false
        lifecycleScope.launch {
            try {
                val records = viewModel.recordsForExport(range)
                if (records.isEmpty()) {
                    message(R.string.empty_export)
                    return@launch
                }
                withContext(Dispatchers.IO) { saveCsv(records, range) }
                MaterialAlertDialogBuilder(this@LogScreenActivity)
                    .setTitle(R.string.alert_file_log_title)
                    .setMessage(R.string.alert_file_log_desc)
                    .setPositiveButton(R.string.confirm, null)
                    .show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("LogScreen", "CSV export failed", error)
                message(R.string.export_failed)
            } finally {
                binding.btnLogExport.isEnabled = true
            }
        }
    }

    private fun saveCsv(
        records: List<BarcodeLogRecord>,
        range: LongRange,
    ) {
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "LogExport_${System.currentTimeMillis()}.csv")
                put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/KeyenceLogs")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri = checkNotNull(contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { writeCsv(it, records, range) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(contentResolver.update(uri, values, null, null) > 0)
        } catch (error: Exception) {
            contentResolver.delete(uri, null, null)
            throw error
        }
    }

    private fun message(id: Int) = Toast.makeText(this, id, Toast.LENGTH_SHORT).show()
}
