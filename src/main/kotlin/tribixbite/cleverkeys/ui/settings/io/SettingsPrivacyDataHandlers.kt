package tribixbite.cleverkeys.ui.settings.io

import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tribixbite.cleverkeys.IoFailureClassifier
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SafOutput
import tribixbite.cleverkeys.SwipePerformanceStats
import tribixbite.cleverkeys.SettingsActivity

/**
 * "Export failed: <reason>" toast shared by the privacy-data exporters (perf stats, swipe data).
 * The reason is the localized [IoFailureClassifier] category; the exception is logged.
 */
internal fun SettingsActivity.toastExportFailed(e: Exception) {
    android.util.Log.w(SettingsActivity.TAG, "Privacy data export failed", e)
    Toast.makeText(
        this, getString(R.string.common_export_failed_detail, ioFailureText(e)), Toast.LENGTH_SHORT
    ).show()
}

/**
 * View collected swipe data in a dialog with pagination
 */
internal fun SettingsActivity.viewCollectedData() {
    collectedDataSearchQuery = ""
    collectedDataCurrentPage = 0
    loadCollectedDataPage()
    showCollectedDataViewer = true
}

/** What [loadCollectedDataPage] read for one page; [stats] only when they were not loaded yet. */
private class CollectedDataPage(
    val totalCount: Int,
    val rows: List<tribixbite.cleverkeys.ml.SwipeMLData>,
    val stats: tribixbite.cleverkeys.ml.SwipeMLDataStore.DataStatistics?,
)

/**
 * Load a page of collected data based on current search/pagination state
 */
internal fun SettingsActivity.loadCollectedDataPage() {
    val _self = this
    lifecycleScope.launch {
        try {
            // The state is read here and written below, both on the main thread.
            val query = collectedDataSearchQuery
            val page = collectedDataCurrentPage
            val pageSize = collectedDataPageSize
            val statsNeeded = collectedDataStats == null
            val loaded = withContext(Dispatchers.IO) {
                val dataStore = tribixbite.cleverkeys.ml.SwipeMLDataStore.getInstance(_self)
                CollectedDataPage(
                    totalCount = dataStore.countSearchResults(query),
                    rows = if (query.isEmpty()) {
                        dataStore.loadPaginatedData(pageSize, page * pageSize)
                    } else {
                        dataStore.searchByWord(query, pageSize, page * pageSize)
                    },
                    stats = if (statsNeeded) dataStore.getStatistics() else null,
                )
            }
            // Another page or search was asked for meanwhile: its own load shows the result.
            if (query != collectedDataSearchQuery || page != collectedDataCurrentPage) return@launch
            collectedDataTotalCount = loaded.totalCount
            collectedDataList = loaded.rows
            loaded.stats?.let { collectedDataStats = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(SettingsActivity.TAG, "Loading collected swipe data failed", e)
            Toast.makeText(
                _self, getString(R.string.privacy_error_loading_data, ioFailureText(e)), Toast.LENGTH_SHORT
            ).show()
        }
    }
}

/**
 * View performance statistics in a dialog
 */
internal fun SettingsActivity.viewPerfStats() {
    try {
        val stats = SwipePerformanceStats.getInstance(this)
        perfStatsSummary = stats.formatSummary()
        showPerfStatsViewer = true
    } catch (e: Exception) {
        android.util.Log.w(SettingsActivity.TAG, "Loading performance stats failed", e)
        Toast.makeText(
            this, getString(R.string.privacy_error_loading_stats, ioFailureText(e)), Toast.LENGTH_SHORT
        ).show()
    }
}

/**
 * Export performance statistics to JSON file
 */
internal fun SettingsActivity.exportPerfStats() {
    try {
        val sdf = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
        val filename = "perf_stats_${sdf.format(java.util.Date())}.json"
        perfStatsExportLauncher.launch(filename)
    } catch (e: Exception) {
        toastFilePickerFailed(e)
    }
}

/**
 * Erase every stored swipe trace, once `DeleteCollectedDataDialog` was confirmed, then have
 * Privacy read its totals again (`collectedRefreshKey`).
 */
internal fun SettingsActivity.deleteCollectedData() {
    val appContext = applicationContext
    val viewModel = settingsViewModel
    // The ViewModel's scope: a rotation during the delete still ends in the message and the re-read.
    // The activity it started from is gone by then, so nothing below may refer to one.
    viewModel.viewModelScope.launch {
        try {
            // Waits for the store's queued writes too, so not on the main thread.
            withContext(Dispatchers.IO) {
                tribixbite.cleverkeys.ml.SwipeMLDataStore.getInstance(appContext).clearAllData()
            }
            Toast.makeText(appContext, R.string.privacy_delete_data_done, Toast.LENGTH_SHORT).show()
            viewModel.collectedRefreshKey++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(SettingsActivity.TAG, "Deleting collected swipe data failed", e)
            val reason = appContext.getString(IoFailureClassifier.classify(e).messageRes)
            Toast.makeText(
                appContext,
                appContext.getString(R.string.privacy_delete_data_error, reason),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

internal fun SettingsActivity.performPerfStatsExport(uri: Uri) {
    val _self = this
    lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) {
                SafOutput.open("the export file") { mode -> contentResolver.openOutputStream(uri, mode) }.use { outputStream ->
                    val stats = SwipePerformanceStats.getInstance(_self)
                    val json = org.json.JSONObject().apply {
                        put("export_timestamp", System.currentTimeMillis())
                        put("total_predictions", stats.getTotalPredictions())
                        put("total_inference_time_ms", stats.getTotalInferenceTime())
                        put("average_inference_time_ms", stats.getAverageInferenceTime())
                        put("total_selections", stats.getTotalSelections())
                        put("top1_selections", stats.getTop1Selections())
                        put("top3_selections", stats.getTop3Selections())
                        put("top1_accuracy_pct", stats.getTop1Accuracy())
                        put("top3_accuracy_pct", stats.getTop3Accuracy())
                        put("model_load_time_ms", stats.getModelLoadTime())
                        put("days_tracked", stats.getDaysSinceStart())
                        put("first_stat_timestamp", stats.getFirstStatTimestamp())
                    }
                    java.io.OutputStreamWriter(outputStream, Charsets.UTF_8).use { writer ->
                        writer.write(json.toString(2))
                    }
                }
            }
            Toast.makeText(_self, R.string.privacy_perf_stats_exported, Toast.LENGTH_SHORT).show()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            toastExportFailed(e)
        }
    }
}
