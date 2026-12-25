package com.example.convoscribe.ui.list

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.convoscribe.data.AppGraph
import com.example.convoscribe.data.ListRow
import com.example.convoscribe.data.groupByDay
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.example.convoscribe.pipeline.ProcessingService
import com.example.convoscribe.ui.detail.DetailViewModel
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalCoroutinesApi::class)
class ListViewModel(app: Application) : AndroidViewModel(app) {
    private companion object { const val TAG = "ConvoScribe" }

    private val repo = AppGraph.repo(app)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query

    val rows: StateFlow<List<ListRow>> = _query
        .flatMapLatest { repo.observeAll(it.trim()) }
        .map { groupByDay(it, System.currentTimeMillis(), ZoneId.systemDefault()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setQuery(q: String) { _query.value = q }

    fun delete(id: Long) {
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Only a row the queue may be working on needs a cancel (it would flash the notification otherwise).
                val c = repo.get(id)
                if (c != null && c.status in DetailViewModel.PROCESSING) ProcessingService.cancel(ctx, id)
                repo.delete(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not delete conversation $id", e)
            }
        }
    }
}
