package com.mobiinfer.demo.market

import android.content.Context
import android.os.SystemClock
import com.mobiinfer.demo.ScannedModelRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Application-scoped download runner for third-party market entries so a
 * download survives activity recreation. Progress is exposed as a StateFlow
 * the market page renders directly.
 */
object MarketDownloadManager {
    enum class Status { RUNNING, COMPLETED, FAILED, CANCELLED }

    data class State(
        val modelId: String,
        val status: Status,
        val fraction: Float = 0f,
        val message: String = "",
        val error: String? = null,
    )

    private const val PROGRESS_INTERVAL_MS = 150L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states.asStateFlow()

    fun stateFor(modelId: String): State? = _states.value[modelId]

    fun isActive(modelId: String): Boolean = jobs[modelId]?.isActive == true

    fun start(context: Context, entry: MarketEntry) {
        if (isActive(entry.id)) return
        val appContext = context.applicationContext
        update(entry.id) { State(entry.id, Status.RUNNING, 0f, "") }
        val job = scope.launch {
            var lastEmit = 0L
            try {
                MarketDownloader.download(appContext, entry) { progress ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastEmit >= PROGRESS_INTERVAL_MS || progress.fraction >= 1f) {
                        lastEmit = now
                        update(entry.id) {
                            State(entry.id, Status.RUNNING, progress.fraction, progress.message)
                        }
                    }
                }
                ScannedModelRegistry.refresh(appContext)
                update(entry.id) { State(entry.id, Status.COMPLETED, 1f, "") }
            } catch (e: CancellationException) {
                update(entry.id) { it.copy(status = Status.CANCELLED) }
                throw e
            } catch (e: Exception) {
                update(entry.id) {
                    State(entry.id, Status.FAILED, it.fraction, it.message, e.message ?: e.javaClass.simpleName)
                }
            } finally {
                jobs.remove(entry.id)
            }
        }
        jobs[entry.id] = job
    }

    fun cancel(modelId: String) {
        jobs[modelId]?.cancel()
    }

    fun clear(modelId: String) {
        if (!isActive(modelId)) _states.update { it - modelId }
    }

    private fun update(modelId: String, transform: (State) -> State) {
        _states.update { current ->
            val existing = current[modelId] ?: State(modelId, Status.RUNNING)
            current + (modelId to transform(existing))
        }
    }
}
