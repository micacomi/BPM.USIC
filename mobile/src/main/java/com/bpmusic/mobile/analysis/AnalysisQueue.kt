package com.bpmusic.mobile.analysis

import android.content.Context
import android.net.Uri
import com.bpmusic.mobile.data.TrackLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

data class AnalysisProgress(val done: Int, val total: Int, val running: Boolean) {
    val fraction: Float get() = if (total == 0) 1f else done.toFloat() / total
}

/**
 * Analyses the unanalysed part of the library in the background, one file at a
 * time. Deliberately serial and low priority: decoding audio is CPU heavy and
 * the user is probably trying to use the app while this runs.
 *
 * In production, move this into a WorkManager job with a `requiresCharging`
 * constraint so a 2000 track library does not eat someone's battery.
 */
class AnalysisQueue(
    context: Context,
    private val library: TrackLibrary,
    private val scope: CoroutineScope,
) {
    private val analyzer = BpmAnalyzer(context)
    private var job: Job? = null

    private val _progress = MutableStateFlow(AnalysisProgress(0, 0, false))
    val progress: StateFlow<AnalysisProgress> = _progress

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.Default) {
            val pending = library.pendingAnalysis()
            _progress.value = AnalysisProgress(0, pending.size, true)
            pending.forEachIndexed { index, track ->
                if (!isActive) return@launch
                val result = runCatching { analyzer.analyze(Uri.parse(track.uri)) }.getOrNull()
                if (result != null) {
                    library.updateAnalysis(
                        id = track.id,
                        bpm = result.bpm,
                        beatOffsetSec = result.beatOffsetSec,
                        confidence = result.confidence,
                    )
                }
                _progress.value = AnalysisProgress(index + 1, pending.size, true)
                yield()
            }
            _progress.value = _progress.value.copy(running = false)
        }
    }

    fun cancel() {
        job?.cancel()
        _progress.value = _progress.value.copy(running = false)
    }
}
