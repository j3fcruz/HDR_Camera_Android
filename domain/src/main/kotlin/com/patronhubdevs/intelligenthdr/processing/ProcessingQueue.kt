package com.patronhubdevs.intelligenthdr.processing

import kotlin.math.min

enum class JobState { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED;
    val terminal: Boolean get() = this == SUCCEEDED || this == FAILED || this == CANCELLED
    companion object {
        /** Reads a stored state name. An unknown or missing value (corrupt row, or written by a newer build) becomes FAILED instead of crashing the Queue screen. */
        fun parseOrFailed(name: String?): JobState = entries.firstOrNull { it.name == name } ?: FAILED
    }
}

data class ProcessingJob(
    val id: Long, val sessionId: String, val state: JobState, val attempts: Int, val maxAttempts: Int,
    val progress: Float, val error: String?, val notBeforeMs: Long, val cancelRequested: Boolean,
    val createdMs: Long, val updatedMs: Long,
)

/** Persistence port. A Room-backed implementation must make [replace] a single atomic compare-and-set (UPDATE ... WHERE state = :expected). */
interface JobStore {
    fun insert(job: ProcessingJob): ProcessingJob            // assigns the id
    fun get(id: Long): ProcessingJob?
    fun replace(expectedState: JobState, job: ProcessingJob): Boolean
    fun all(): List<ProcessingJob>
}

fun interface Clock { fun nowMs(): Long }

class InMemoryJobStore : JobStore {
    private val rows = LinkedHashMap<Long, ProcessingJob>(); private var next = 1L
    @Synchronized override fun insert(job: ProcessingJob): ProcessingJob { val j = job.copy(id = next++); rows[j.id] = j; return j }
    @Synchronized override fun get(id: Long) = rows[id]
    @Synchronized override fun replace(expectedState: JobState, job: ProcessingJob): Boolean {
        val cur = rows[job.id] ?: return false
        if (cur.state != expectedState) return false
        rows[job.id] = job; return true
    }
    @Synchronized override fun all() = rows.values.toList()
}

/**
 * Durable-job state machine: QUEUED -> RUNNING -> SUCCEEDED | FAILED | CANCELLED (and RUNNING -> QUEUED for retry / restart recovery).
 * Every transition is a compare-and-set on the stored state, so concurrent workers can never claim a job twice.
 */
class ProcessingQueue(
    private val store: JobStore, private val clock: Clock,
    private val baseBackoffMs: Long = 2_000L, private val maxBackoffMs: Long = 300_000L,
) {
    init { require(baseBackoffMs > 0 && maxBackoffMs >= baseBackoffMs) }

    fun enqueue(sessionId: String, maxAttempts: Int = 3): ProcessingJob {
        require(sessionId.isNotBlank() && maxAttempts >= 1)
        val now = clock.nowMs()
        return store.insert(ProcessingJob(0, sessionId, JobState.QUEUED, 0, maxAttempts, 0f, null, 0L, false, now, now))
    }

    /** Oldest runnable QUEUED job -> RUNNING (attempt counted). Safe under concurrent callers. */
    fun claimNext(): ProcessingJob? {
        repeat(8) {
            val now = clock.nowMs()
            val cand = store.all().filter { it.state == JobState.QUEUED && it.notBeforeMs <= now }.minWithOrNull(compareBy({ it.createdMs }, { it.id })) ?: return null
            val claimed = cand.copy(state = JobState.RUNNING, attempts = cand.attempts + 1, progress = 0f, error = null, updatedMs = now)
            if (store.replace(JobState.QUEUED, claimed)) return claimed
        }
        return null
    }

    fun progress(id: Long, p: Float): Boolean {
        repeat(8) {
            val j = store.get(id) ?: return false
            if (j.state != JobState.RUNNING) return false
            val np = p.coerceIn(0f, 1f).coerceAtLeast(j.progress)  // never goes backwards
            if (store.replace(JobState.RUNNING, j.copy(progress = np, updatedMs = clock.nowMs()))) return true
        }
        return false
    }

    fun complete(id: Long): ProcessingJob = transition(id, "complete") { j, now ->
        if (j.cancelRequested) j.copy(state = JobState.CANCELLED, updatedMs = now)
        else j.copy(state = JobState.SUCCEEDED, progress = 1f, error = null, updatedMs = now)
    }

    /** Retryable failures go back to QUEUED with exponential backoff until [ProcessingJob.maxAttempts]; otherwise FAILED. */
    fun fail(id: Long, error: String, retryable: Boolean = true): ProcessingJob = transition(id, "fail") { j, now ->
        when {
            j.cancelRequested -> j.copy(state = JobState.CANCELLED, error = error, updatedMs = now)
            retryable && j.attempts < j.maxAttempts -> j.copy(state = JobState.QUEUED, progress = 0f, error = error, notBeforeMs = now + backoffMs(j.attempts), updatedMs = now)
            else -> j.copy(state = JobState.FAILED, error = error, updatedMs = now)
        }
    }

    /** QUEUED jobs cancel immediately; RUNNING jobs get a cooperative flag the worker must honour via [acknowledgeCancel]. Terminal jobs are unchanged. */
    fun requestCancel(id: Long): ProcessingJob? {
        repeat(8) {
            val j = store.get(id) ?: return null
            val now = clock.nowMs()
            val n = when (j.state) {
                JobState.QUEUED -> j.copy(state = JobState.CANCELLED, updatedMs = now)
                JobState.RUNNING -> if (j.cancelRequested) return j else j.copy(cancelRequested = true, updatedMs = now)
                else -> return j
            }
            if (store.replace(j.state, n)) return n
        }
        return store.get(id)
    }

    fun acknowledgeCancel(id: Long): ProcessingJob = transition(id, "acknowledgeCancel") { j, now ->
        check(j.cancelRequested) { "cancel was not requested for job $id" }
        j.copy(state = JobState.CANCELLED, updatedMs = now)
    }

    fun isCancelRequested(id: Long): Boolean = store.get(id)?.cancelRequested == true

    /** Call once at process start: jobs left RUNNING by a killed process are retried, or failed if out of attempts. */
    fun recoverAfterRestart(): Int {
        var n = 0
        for (j in store.all().filter { it.state == JobState.RUNNING }) {
            val now = clock.nowMs()
            val r = when {
                j.cancelRequested -> j.copy(state = JobState.CANCELLED, updatedMs = now)
                j.attempts < j.maxAttempts -> j.copy(state = JobState.QUEUED, progress = 0f, error = "interrupted", notBeforeMs = 0L, updatedMs = now)
                else -> j.copy(state = JobState.FAILED, error = "interrupted; attempts exhausted", updatedMs = now)
            }
            if (store.replace(JobState.RUNNING, r)) n++
        }
        return n
    }

    fun pendingCount(): Int = store.all().count { !it.state.terminal }
    fun get(id: Long): ProcessingJob? = store.get(id)

    fun backoffMs(attempts: Int): Long {
        var d = baseBackoffMs; var i = 1
        while (i < attempts && d < maxBackoffMs) { d = min(maxBackoffMs, d * 2); i++ }
        return min(d, maxBackoffMs)
    }

    private fun transition(id: Long, op: String, build: (ProcessingJob, Long) -> ProcessingJob): ProcessingJob {
        repeat(8) {
            val j = store.get(id) ?: throw IllegalStateException("$op: unknown job $id")
            check(j.state == JobState.RUNNING) { "$op: job $id is ${j.state}, expected RUNNING" }
            val n = build(j, clock.nowMs())
            if (store.replace(JobState.RUNNING, n)) return n
        }
        throw IllegalStateException("$op: job $id changed concurrently")
    }
}
