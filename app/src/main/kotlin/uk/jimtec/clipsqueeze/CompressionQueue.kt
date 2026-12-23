package uk.jimtec.clipsqueeze

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

sealed interface JobState {
    data object Queued : JobState
    data class Running(val fraction: Float, val pass: Int) : JobState
    data class Done(val output: Uri, val bytes: Long, val overTarget: Boolean, val note: String?) : JobState
    data class Skipped(val reason: String) : JobState
    data class Failed(val message: String) : JobState
    data object Cancelled : JobState
}

data class CompressJob(
    val id: String = UUID.randomUUID().toString(),
    val info: VideoInfo,
    val settings: CompressSettings,
    val state: JobState = JobState.Queued,
) {
    val finished get() = state !is JobState.Queued && state !is JobState.Running
}

/** Shared by the screen and the service. Touched from the main thread only. */
object CompressionQueue {
    private val _jobs = MutableStateFlow<List<CompressJob>>(emptyList())
    val jobs: StateFlow<List<CompressJob>> = _jobs

    /** Set by the service while a job is running. */
    var cancelRunning: ((String) -> Unit)? = null

    fun add(newJobs: List<CompressJob>) = _jobs.update { it + newJobs }

    fun next(): CompressJob? = _jobs.value.firstOrNull { it.state is JobState.Queued }

    fun set(id: String, state: JobState) =
        _jobs.update { list -> list.map { if (it.id == id) it.copy(state = state) else it } }

    fun cancel(id: String) {
        when (_jobs.value.firstOrNull { it.id == id }?.state) {
            is JobState.Queued -> set(id, JobState.Cancelled)
            is JobState.Running -> cancelRunning?.invoke(id)
            else -> Unit
        }
    }

    /** Waiting jobs go first. Cancelling the running one makes the service start the next job straight away. */
    fun cancelAll() {
        val (waiting, others) = _jobs.value.partition { it.state is JobState.Queued }
        (waiting + others).forEach { cancel(it.id) }
    }

    /** Returns how many jobs were waiting. */
    fun failQueued(message: String): Int {
        val waiting = _jobs.value.filter { it.state is JobState.Queued }
        waiting.forEach { set(it.id, JobState.Failed(message)) }
        return waiting.size
    }

    fun clearFinished() = _jobs.update { list -> list.filterNot { it.finished } }

    fun remove(id: String) = _jobs.update { list -> list.filterNot { it.id == id && it.finished } }
}
