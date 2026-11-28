package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.processing.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

private var failures = 0; private var checks = 0
private fun check(c: Boolean, m: String) { checks++; if (!c) { failures++; println("  FAIL: $m") } }
private inline fun <reified T : Throwable> throws(m: String, f: () -> Unit) { checks++; try { f(); failures++; println("  FAIL (no exception): $m") } catch (e: Throwable) { if (e !is T) { failures++; println("  FAIL (wrong exception ${e.javaClass.simpleName}): $m") } } }

private class FakeClock(var now: Long = 1_000L) : Clock { override fun nowMs() = now }

fun runQueueTests(): Int {
    println("[processing queue]")
    run {
        val clk = FakeClock(); val q = ProcessingQueue(InMemoryJobStore(), clk)
        val a = q.enqueue("A"); clk.now += 10; val b = q.enqueue("B"); clk.now += 10; val c = q.enqueue("C")
        check(q.claimNext()?.id == a.id && q.claimNext()?.id == b.id && q.claimNext()?.id == c.id && q.claimNext() == null, "FIFO claim order, then empty")
        check(q.get(a.id)!!.state == JobState.RUNNING && q.get(a.id)!!.attempts == 1, "claim marks RUNNING and counts the attempt")
        throws<IllegalArgumentException>("blank session") { q.enqueue(" ") }
        throws<IllegalArgumentException>("maxAttempts 0") { q.enqueue("x", 0) }
    }
    run {
        val clk = FakeClock(); val q = ProcessingQueue(InMemoryJobStore(), clk)
        val j = q.enqueue("S"); q.claimNext()
        check(q.progress(j.id, 0.4f) && q.progress(j.id, 0.2f) && q.get(j.id)!!.progress == 0.4f, "progress never goes backwards")
        check(q.progress(j.id, 9f) && q.get(j.id)!!.progress == 1f, "progress clamped to 1")
        val done = q.complete(j.id)
        check(done.state == JobState.SUCCEEDED && done.progress == 1f && !q.progress(j.id, 0.5f), "complete -> SUCCEEDED, no progress afterwards")
        throws<IllegalStateException>("double complete") { q.complete(j.id) }
        val k = q.enqueue("T"); throws<IllegalStateException>("complete a QUEUED job") { q.complete(k.id) }
        throws<IllegalStateException>("unknown job") { q.fail(999, "x") }
    }
    run { // retry with exponential backoff, then terminal failure
        val clk = FakeClock(10_000L); val q = ProcessingQueue(InMemoryJobStore(), clk, 2_000L, 300_000L)
        val j = q.enqueue("R", maxAttempts = 3)
        q.claimNext(); var s = q.fail(j.id, "boom")
        check(s.state == JobState.QUEUED && s.notBeforeMs == 12_000L && s.error == "boom", "1st failure re-queued with 2 s backoff")
        check(q.claimNext() == null, "not claimable before notBefore")
        clk.now = 12_000L; check(q.claimNext()?.attempts == 2, "claimable once backoff elapsed; attempt 2")
        s = q.fail(j.id, "boom2"); check(s.notBeforeMs == 12_000L + 4_000L, "2nd failure backs off 4 s")
        clk.now = 100_000L; q.claimNext(); s = q.fail(j.id, "boom3")
        check(s.state == JobState.FAILED && s.attempts == 3, "attempts exhausted -> FAILED")
        val n = q.enqueue("N"); q.claimNext(); check(q.fail(n.id, "fatal", retryable = false).state == JobState.FAILED, "non-retryable fails immediately")
        check(q.backoffMs(1) == 2_000L && q.backoffMs(2) == 4_000L && q.backoffMs(3) == 8_000L && q.backoffMs(40) == 300_000L && q.backoffMs(Int.MAX_VALUE) == 300_000L, "backoff doubles and is capped (no overflow)")
    }
    run { // cancellation
        val clk = FakeClock(); val q = ProcessingQueue(InMemoryJobStore(), clk)
        val a = q.enqueue("A"); check(q.requestCancel(a.id)!!.state == JobState.CANCELLED && q.claimNext() == null, "QUEUED job cancels immediately and is never claimed")
        val b = q.enqueue("B"); q.claimNext()
        val r = q.requestCancel(b.id)!!; check(r.state == JobState.RUNNING && r.cancelRequested && q.isCancelRequested(b.id), "RUNNING job gets a cooperative flag")
        check(q.complete(b.id).state == JobState.CANCELLED, "finishing a cancel-requested job ends CANCELLED, not SUCCEEDED")
        val c = q.enqueue("C"); q.claimNext(); q.requestCancel(c.id); check(q.acknowledgeCancel(c.id).state == JobState.CANCELLED, "acknowledgeCancel")
        val d = q.enqueue("D"); q.claimNext(); throws<IllegalStateException>("acknowledge without request") { q.acknowledgeCancel(d.id) }
        q.requestCancel(d.id); check(q.fail(d.id, "x").state == JobState.CANCELLED, "failure of a cancel-requested job is CANCELLED, never retried")
        check(q.requestCancel(a.id)!!.state == JobState.CANCELLED && q.requestCancel(12345) == null, "cancel on terminal/unknown is harmless")
    }
    run { // restart recovery
        val clk = FakeClock(); val store = InMemoryJobStore(); val q = ProcessingQueue(store, clk)
        val a = q.enqueue("A", 3); q.claimNext()                       // killed while RUNNING, attempts 1/3
        val b = q.enqueue("B", 1); q.claimNext()                       // killed while RUNNING, attempts 1/1
        val c = q.enqueue("C", 3); q.claimNext(); q.requestCancel(c.id) // killed while cancel requested
        val d = q.enqueue("D", 3)                                       // still queued
        check(q.recoverAfterRestart() == 3, "three interrupted jobs recovered")
        check(q.get(a.id)!!.state == JobState.QUEUED && q.get(b.id)!!.state == JobState.FAILED && q.get(c.id)!!.state == JobState.CANCELLED && q.get(d.id)!!.state == JobState.QUEUED, "retry / fail / cancel / untouched")
        check(q.pendingCount() == 2, "pending count excludes terminal jobs")
        check(q.recoverAfterRestart() == 0, "idempotent")
    }
    run { // concurrency: every job is claimed exactly once
        val q = ProcessingQueue(InMemoryJobStore(), Clock { System.nanoTime() / 1_000_000 })
        val total = 300; repeat(total) { q.enqueue("job$it") }
        val seen = ConcurrentHashMap<Long, Int>(); val claims = AtomicLong(); val pool = Executors.newFixedThreadPool(8); val start = CountDownLatch(1)
        repeat(8) { pool.submit { start.await(); while (true) { val j = q.claimNext() ?: break; seen.merge(j.id, 1, Int::plus); claims.incrementAndGet() } } }
        start.countDown(); pool.shutdown(); pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)
        check(claims.get() == total.toLong() && seen.size == total && seen.values.all { it == 1 }, "8 racing workers: $total jobs claimed exactly once (claims=${claims.get()}, distinct=${seen.size})")
    }
    run { // stored state parsing (F-05)
        check(JobState.entries.all { JobState.parseOrFailed(it.name) == it }, "every known state round-trips")
        check(JobState.parseOrFailed("PAUSED") == JobState.FAILED && JobState.parseOrFailed("") == JobState.FAILED && JobState.parseOrFailed(null) == JobState.FAILED, "unknown / empty / null state reads as FAILED, no exception")
        check(JobState.parseOrFailed("running") == JobState.FAILED, "state names are case-sensitive; a wrong case is treated as corrupt")
    }
    println("[processing queue] $checks checks, $failures failed")
    return failures
}
