package me.sunzheng.mana.appfunction.launch

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.PlayerNewIntentAction
import me.sunzheng.mana.appfunction.domain.ActivityLaunchResult
import me.sunzheng.mana.parseAllowedTargetRoute
import me.sunzheng.mana.resolvePlayerNewIntentAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AppFunctionLaunchPolicyTest {

    @Test
    fun launchCoordinator_resumedBeforeTimeout_returnsLaunchedAndUnregisters() = runBlocking {
        var unregistered = false
        var resumeCallback: (() -> Unit)? = null
        val coordinator = LaunchConfirmationCoordinator(
            mainDispatcher = Dispatchers.Unconfined,
            timeoutMs = 500L,
        )

        val result = coordinator.launchAndConfirm(
            registerResumeListener = { onResumed ->
                resumeCallback = onResumed
                return@launchAndConfirm { unregistered = true }
            },
            startActivity = { resumeCallback?.invoke() },
        )

        assertEquals(ActivityLaunchResult.Launched, result)
        assertTrue(unregistered)
    }

    @Test
    fun launchCoordinator_silentBalBlockTimeout_returnsBlockedAndUnregisters() = runBlocking {
        var unregistered = false
        val coordinator = LaunchConfirmationCoordinator(
            mainDispatcher = Dispatchers.Unconfined,
            timeoutMs = 50L,
        )

        val result = coordinator.launchAndConfirm(
            registerResumeListener = { _ -> { unregistered = true } },
            startActivity = { /* Simulate silent BAL drop */ },
        )

        assertTrue(result is ActivityLaunchResult.Blocked)
        assertTrue(unregistered)
    }

    @Test
    fun launchCoordinator_securityException_returnsBlockedAndUnregisters() = runBlocking {
        var unregistered = false
        val coordinator = LaunchConfirmationCoordinator(
            mainDispatcher = Dispatchers.Unconfined,
            timeoutMs = 500L,
        )

        val result = coordinator.launchAndConfirm(
            registerResumeListener = { _ -> { unregistered = true } },
            startActivity = { throw SecurityException("BAL denied") },
        )

        assertEquals(ActivityLaunchResult.Blocked("BAL denied: SecurityException"), result)
        assertTrue(unregistered)
    }

    @Test
    fun launchCoordinator_cancelled_rethrowsAndUnregisters() = runBlocking {
        var unregistered = false
        val coordinator = LaunchConfirmationCoordinator(
            mainDispatcher = Dispatchers.Unconfined,
            timeoutMs = 5_000L,
        )

        val job = async {
            coordinator.launchAndConfirm(
                registerResumeListener = { _ -> { unregistered = true } },
                startActivity = { },
            )
        }
        delay(20L)
        job.cancel(CancellationException("caller cancelled"))
        val error = runCatching { job.await() }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertTrue(unregistered)
    }

    @Test
    fun parseAllowedTargetRoute_allowsOnlyValidDetailUuid() {
        val validId = UUID.randomUUID().toString()
        assertEquals("detail/$validId", parseAllowedTargetRoute("detail/$validId"))
        assertNull(parseAllowedTargetRoute("login"))
        assertNull(parseAllowedTargetRoute("host"))
        assertNull(parseAllowedTargetRoute("detail/not-a-uuid"))
        assertNull(parseAllowedTargetRoute("detail/$validId?foo=bar"))
        assertNull(parseAllowedTargetRoute(null as String?))
    }

    @Test
    fun resolvePlayerNewIntentAction_coversFloatingRestoreInPlaceAndRecreate() {
        val b1 = UUID.randomUUID().toString()
        val b2 = UUID.randomUUID().toString()
        val e1 = UUID.randomUUID().toString()
        val e2 = UUID.randomUUID().toString()

        assertEquals(
            PlayerNewIntentAction.Ignore,
            resolvePlayerNewIntentAction(true, b1, e1, b2, e2, 0),
        )
        assertEquals(
            PlayerNewIntentAction.Ignore,
            resolvePlayerNewIntentAction(false, b1, e1, b1, e1, 0),
        )
        assertEquals(
            PlayerNewIntentAction.Ignore,
            resolvePlayerNewIntentAction(false, b1, e1, "bad", e2, 0),
        )
        assertEquals(
            PlayerNewIntentAction.SwitchEpisodeInPlace(2),
            resolvePlayerNewIntentAction(false, b1, e1, b1, e2, 2),
        )
        assertEquals(
            PlayerNewIntentAction.RecreateWithNewIntent,
            resolvePlayerNewIntentAction(false, b1, e1, b1, e2, null),
        )
        assertEquals(
            PlayerNewIntentAction.RecreateWithNewIntent,
            resolvePlayerNewIntentAction(false, b1, e1, b2, e2, 0),
        )
    }
}
