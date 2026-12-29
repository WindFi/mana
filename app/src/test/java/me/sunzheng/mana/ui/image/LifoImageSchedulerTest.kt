package me.sunzheng.mana.ui.image

import coil3.network.NetworkClient
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LifoImageSchedulerTest {

    @Test
    fun scheduler_grantsQueuedWaitersInStrictLifoOrder() = runBlocking {
        val scheduler = LifoPermitScheduler(maxPermits = 1)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val order = Collections.synchronizedList(mutableListOf<Int>())

        val holder = launch(Dispatchers.Default) {
            scheduler.withPermit {
                firstEntered.complete(Unit)
                releaseFirst.await()
            }
        }
        firstEntered.await()

        val waiters = (1..3).map { id ->
            launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                scheduler.withPermit {
                    order.add(id)
                }
            }
        }
        waitUntil { scheduler.waitingCount() == 3 }

        releaseFirst.complete(Unit)
        holder.join()
        waiters.forEach { it.join() }

        assertEquals(listOf(3, 2, 1), order.toList())
        assertEquals(0, scheduler.activePermitCount())
        assertEquals(0, scheduler.waitingCount())
    }

    @Test
    fun scheduler_enforcesMaxConcurrencyOfFour() = runBlocking {
        val scheduler = LifoPermitScheduler(maxPermits = LifoPermitScheduler.DEFAULT_NETWORK_PERMITS)
        val current = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)

        val jobs = (1..20).map {
            async(Dispatchers.Default) {
                scheduler.withPermit {
                    val now = current.incrementAndGet()
                    maxObserved.updateAndGet { prev -> maxOf(prev, now) }
                    delay(15L)
                    current.decrementAndGet()
                }
            }
        }
        jobs.awaitAll()

        assertTrue("maxObserved=${maxObserved.get()} exceeded 4", maxObserved.get() <= 4)
        assertEquals(0, scheduler.activePermitCount())
        assertEquals(0, scheduler.waitingCount())
    }

    @Test
    fun scheduler_removesCancelledWaiterWithoutLeakingPermit() = runBlocking {
        val scheduler = LifoPermitScheduler(maxPermits = 1)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val completedIds = Collections.synchronizedList(mutableListOf<Int>())

        val holder = launch(Dispatchers.Default) {
            scheduler.withPermit {
                firstEntered.complete(Unit)
                releaseFirst.await()
            }
        }
        firstEntered.await()

        val firstWaiter = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit { completedIds.add(1) }
        }
        val cancelledWaiter = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit { completedIds.add(2) }
        }
        val lastWaiter = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit { completedIds.add(3) }
        }
        waitUntil { scheduler.waitingCount() == 3 }

        cancelledWaiter.cancel(CancellationException("scrolled off-screen"))
        cancelledWaiter.join()
        waitUntil { scheduler.waitingCount() == 2 }

        releaseFirst.complete(Unit)
        holder.join()
        firstWaiter.join()
        lastWaiter.join()

        assertEquals(listOf(3, 1), completedIds.toList())
        assertEquals(0, scheduler.activePermitCount())
        assertEquals(0, scheduler.waitingCount())
    }

    @Test
    fun scheduler_alreadyCancelledCoroutineFailsFastWithoutAcquiringPermit() = runBlocking {
        val scheduler = LifoPermitScheduler(maxPermits = 1)
        var blockExecuted = false

        val job = async(start = CoroutineStart.LAZY) {
            scheduler.withPermit {
                blockExecuted = true
            }
        }
        job.cancel(CancellationException("pre-cancelled"))
        val error = runCatching { job.await() }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertTrue(!blockExecuted)
        assertEquals(0, scheduler.activePermitCount())
        assertEquals(0, scheduler.waitingCount())
    }

    @Test
    fun scheduler_cancellationGrantRaceNeverLeaksPermit() = runBlocking {
        val scheduler = LifoPermitScheduler(maxPermits = 2)
        val completed = AtomicInteger(0)

        repeat(200) { round ->
            val jobs = (0 until 12).map { idx ->
                launch(Dispatchers.Default) {
                    runCatching {
                        scheduler.withPermit {
                            if ((round + idx) % 3 == 0) {
                                delay(1L)
                            }
                            completed.incrementAndGet()
                        }
                    }
                }
            }
            jobs.forEachIndexed { idx, job ->
                if (idx % 2 == 0) {
                    job.cancel(CancellationException("race-$round-$idx"))
                }
            }
            jobs.forEach { it.join() }
        }

        // Verify full capacity remains available after intense cancellation churn.
        val probeActive = AtomicInteger(0)
        val probeMax = AtomicInteger(0)
        val probes = (1..2).map {
            async(Dispatchers.Default) {
                scheduler.withPermit {
                    val now = probeActive.incrementAndGet()
                    probeMax.updateAndGet { prev -> maxOf(prev, now) }
                    delay(20L)
                    probeActive.decrementAndGet()
                }
            }
        }
        probes.awaitAll()
        assertEquals(2, probeMax.get())
        assertEquals(0, scheduler.activePermitCount())
        assertEquals(0, scheduler.waitingCount())
    }

    @Test
    fun lifoNetworkClient_delegatesAndReleasesPermitOnException() = runBlocking {
        val scheduler = LifoPermitScheduler(maxPermits = 1)
        val requestCount = AtomicInteger(0)
        val fakeDelegate = object : NetworkClient {
            override suspend fun <T> executeRequest(
                request: NetworkRequest,
                block: suspend (response: NetworkResponse) -> T,
            ): T {
                val count = requestCount.incrementAndGet()
                if (count == 1) {
                    throw IllegalStateException("boom")
                }
                return block(NetworkResponse(code = 200))
            }
        }
        val client = LifoNetworkClient(delegate = fakeDelegate, scheduler = scheduler)
        val request = NetworkRequest(url = "https://example.com/image.png")

        val failure = runCatching {
            client.executeRequest(request) { it.code }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(0, scheduler.activePermitCount())

        val statusCode = client.executeRequest(request) { it.code }
        assertEquals(200, statusCode)
        assertEquals(0, scheduler.activePermitCount())
        assertEquals(0, scheduler.waitingCount())
    }

    @Test
    fun lifoThreadPoolExecutor_executesQueuedTasksInDescendingOrder() {
        val executor = LifoThreadPoolExecutor(poolSize = 1, threadNamePrefix = "test-lifo-decode")
        val blockerStarted = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val allDone = CountDownLatch(4)
        val order = Collections.synchronizedList(mutableListOf<Int>())

        try {
            executor.execute {
                blockerStarted.countDown()
                releaseBlocker.await(5, TimeUnit.SECONDS)
                allDone.countDown()
            }
            assertTrue(blockerStarted.await(5, TimeUnit.SECONDS))

            listOf(1, 2, 3).forEach { id ->
                executor.execute {
                    order.add(id)
                    allDone.countDown()
                }
            }
            releaseBlocker.countDown()
            assertTrue(allDone.await(5, TimeUnit.SECONDS))
            assertEquals(listOf(3, 2, 1), order.toList())
        } finally {
            executor.shutdownNow()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out waiting for condition")
            }
            delay(5L)
        }
    }
}
