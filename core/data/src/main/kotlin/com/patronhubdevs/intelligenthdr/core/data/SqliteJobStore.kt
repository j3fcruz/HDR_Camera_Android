package com.patronhubdevs.intelligenthdr.core.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.patronhubdevs.intelligenthdr.processing.JobState
import com.patronhubdevs.intelligenthdr.processing.JobStore
import com.patronhubdevs.intelligenthdr.processing.ProcessingJob

/**
 * Durable [JobStore] in `patronhub_camera.db` (framework SQLite, no extra dependencies). [replace] is a single atomic
 * `UPDATE ... WHERE id = ? AND state = ?`, which is exactly the compare-and-set the queue's concurrency guarantees rely on.
 */
class SqliteJobStore(context: Context) : JobStore {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE jobs (id INTEGER PRIMARY KEY AUTOINCREMENT, session TEXT NOT NULL, state TEXT NOT NULL, attempts INTEGER NOT NULL, " +
                    "max_attempts INTEGER NOT NULL, progress REAL NOT NULL, error TEXT, not_before INTEGER NOT NULL, cancel_requested INTEGER NOT NULL, " +
                    "created INTEGER NOT NULL, updated INTEGER NOT NULL)"
            )
            db.execSQL("CREATE INDEX jobs_state ON jobs(state)")
        }
        // Migration foundation: add `if (oldVersion < N)` steps here when the schema changes. Version 1 has no predecessors.
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { /* no migrations yet */ }
        // Installing an older build over a newer database must not crash the app. Nothing is dropped or rewritten: the schema is unchanged since v1,
        // and rows with a state this build does not know are read as FAILED (JobState.parseOrFailed).
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { /* keep data as is */ }
    }

    override fun insert(job: ProcessingJob): ProcessingJob {
        val id = helper.writableDatabase.insertOrThrow("jobs", null, job.toValues())
        return job.copy(id = id)
    }

    override fun get(id: Long): ProcessingJob? =
        helper.readableDatabase.query("jobs", null, "id = ?", arrayOf(id.toString()), null, null, null).use { c -> if (c.moveToFirst()) c.toJob() else null }

    override fun replace(expectedState: JobState, job: ProcessingJob): Boolean =
        helper.writableDatabase.update("jobs", job.toValues(), "id = ? AND state = ?", arrayOf(job.id.toString(), expectedState.name)) == 1

    override fun all(): List<ProcessingJob> =
        helper.readableDatabase.query("jobs", null, null, null, null, null, "created ASC, id ASC").use { c ->
            val out = ArrayList<ProcessingJob>(c.count)
            while (c.moveToNext()) out += c.toJob()
            out
        }

    /** Removes finished rows (succeeded / failed / cancelled). Returns how many were deleted. */
    fun deleteTerminal(): Int = helper.writableDatabase.delete("jobs", "state IN (?, ?, ?)", arrayOf(JobState.SUCCEEDED.name, JobState.FAILED.name, JobState.CANCELLED.name))

    private fun ProcessingJob.toValues() = ContentValues().apply {
        put("session", sessionId); put("state", state.name); put("attempts", attempts); put("max_attempts", maxAttempts)
        put("progress", progress.toDouble()); put("error", error); put("not_before", notBeforeMs)
        put("cancel_requested", if (cancelRequested) 1 else 0); put("created", createdMs); put("updated", updatedMs)
    }

    private fun Cursor.toJob() = ProcessingJob(
        id = getLong(getColumnIndexOrThrow("id")), sessionId = getString(getColumnIndexOrThrow("session")),
        state = JobState.parseOrFailed(getString(getColumnIndexOrThrow("state"))), attempts = getInt(getColumnIndexOrThrow("attempts")),
        maxAttempts = getInt(getColumnIndexOrThrow("max_attempts")), progress = getDouble(getColumnIndexOrThrow("progress")).toFloat(),
        error = getString(getColumnIndexOrThrow("error")), notBeforeMs = getLong(getColumnIndexOrThrow("not_before")),
        cancelRequested = getInt(getColumnIndexOrThrow("cancel_requested")) != 0,
        createdMs = getLong(getColumnIndexOrThrow("created")), updatedMs = getLong(getColumnIndexOrThrow("updated")),
    )

    private companion object { const val DB_NAME = "patronhub_camera.db"; const val DB_VERSION = 1 }
}
