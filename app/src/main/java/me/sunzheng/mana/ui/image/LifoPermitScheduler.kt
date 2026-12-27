package me.sunzheng.mana.ui.image

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure Kotlin LIFO concurrency permit scheduler backed by [CompletableDeferred] and [ArrayDeque].
 *
 * Designed so newly visible image requests preempt older off-screen queued requests.
 * Handles cancellation-vs-grant races strictly under a single monitor lock so permits never leak.
 */
internal class LifoPermitScheduler(
    private val maxPermits: Int = DEFAULT_NETWORK_PERMITS,
) {
    init {
        require(maxPermits > 0) { "maxPermits must be > 0, got $maxPermits" }
    }

    private class Waiter(
        val deferred: CompletableDeferred<Unit> = CompletableDeferred(),
        var granted: Boolean = false,
    )

    private val lock = Any()
    private var activePermits = 0
    private val waiters = ArrayDeque<Waiter>()

    suspend fun <T> withPermit(block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        acquire()
        return try {
            block()
        } finally {
            release()
        }
    }

    private suspend fun acquire() {
        val waiter: Waiter? = synchronized(lock) {
            if (activePermits < maxPermits) {
                activePermits += 1
                null
            } else {
                Waiter().also { waiters.addLast(it) }
            }
        }
        if (waiter == null) return

        try {
            waiter.deferred.await()
        } catch (e: CancellationException) {
            val needRelease = synchronized(lock) {
                if (waiter.granted) {
                    true
                } else {
                    waiters.remove(waiter)
                    false
                }
            }
            if (needRelease) {
                release()
            }
            throw e
        }
    }

    private fun release() {
        val next: Waiter? = synchronized(lock) {
            if (waiters.isNotEmpty()) {
                waiters.removeLast().also { it.granted = true }
            } else {
                activePermits = (activePermits - 1).coerceAtLeast(0)
                null
            }
        }
        next?.deferred?.complete(Unit)
    }

    internal fun activePermitCount(): Int = synchronized(lock) { activePermits }

    internal fun waitingCount(): Int = synchronized(lock) { waiters.size }

    companion object {
        /**
         * Kept <= OkHttp's default maxRequestsPerHost (5) so Retrofit API calls sharing the host
         * always retain headroom.
         */
        const val DEFAULT_NETWORK_PERMITS = 4
        const val DEFAULT_DECODER_THREADS = 2
    }
}

private class LifoPriorityRunnable(
    private val delegate: Runnable,
    private val sequence: Long,
) : Runnable, Comparable<LifoPriorityRunnable> {

    override fun run() {
        delegate.run()
    }

    override fun compareTo(other: LifoPriorityRunnable): Int =
        other.sequence.compareTo(this.sequence)
}

/**
 * Bounded daemon [ThreadPoolExecutor] ordered by descending monotonic sequence number (LIFO).
 */
internal class LifoThreadPoolExecutor(
    poolSize: Int,
    keepAliveSeconds: Long = 30L,
    threadNamePrefix: String = "mana-image-decode",
) : ThreadPoolExecutor(
    poolSize,
    poolSize,
    keepAliveSeconds,
    TimeUnit.SECONDS,
    PriorityBlockingQueue<Runnable>(),
    daemonThreadFactory(threadNamePrefix),
) {
    private val sequenceGenerator = AtomicLong(0L)

    init {
        require(poolSize > 0) { "poolSize must be > 0, got $poolSize" }
        allowCoreThreadTimeOut(true)
    }

    override fun execute(command: Runnable) {
        val wrapped = if (command is LifoPriorityRunnable) {
            command
        } else {
            LifoPriorityRunnable(command, sequenceGenerator.incrementAndGet())
        }
        super.execute(wrapped)
    }
}

internal fun createLifoDecoderDispatcher(
    poolSize: Int = LifoPermitScheduler.DEFAULT_DECODER_THREADS,
    threadNamePrefix: String = "mana-image-decode",
): CoroutineDispatcher = LifoThreadPoolExecutor(
    poolSize = poolSize,
    threadNamePrefix = threadNamePrefix,
).asCoroutineDispatcher()

private fun daemonThreadFactory(prefix: String): ThreadFactory {
    val index = AtomicInteger(1)
    return ThreadFactory { runnable ->
        Thread(runnable, "$prefix-${index.getAndIncrement()}").apply {
            isDaemon = true
        }
    }
}
