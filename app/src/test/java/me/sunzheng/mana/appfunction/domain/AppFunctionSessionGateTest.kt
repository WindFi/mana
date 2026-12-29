package me.sunzheng.mana.appfunction.domain

import androidx.appfunctions.AppFunctionPermissionRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFunctionSessionGateTest {

    @Test
    fun requireValidSession_blankHost_throwsPermissionRequired() = runBlocking {
        var verified = false
        val gate = DefaultAppFunctionSessionGate(
            hostProvider = { "   " },
            userNameProvider = { "alice" },
            verifySession = {
                verified = true
                true
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching { gate.requireValidSession() }.exceptionOrNull()
        assertTrue(error is AppFunctionPermissionRequiredException)
        assertFalse(verified)
    }

    @Test
    fun requireValidSession_invalidHost_throwsPermissionRequiredWithoutLeakingHost() = runBlocking {
        val rawHost = "not-a-valid-uri"
        val gate = DefaultAppFunctionSessionGate(
            hostProvider = { rawHost },
            userNameProvider = { "alice" },
            verifySession = { true },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching { gate.requireValidSession() }.exceptionOrNull()
        assertTrue(error is AppFunctionPermissionRequiredException)
        assertFalse(error!!.message.orEmpty().contains(rawHost))
    }

    @Test
    fun requireValidSession_expiredOrMissingCredential_throwsPermissionRequired() = runBlocking {
        val configuredHost = "https://media.test/"
        var capturedOrigin: String? = null
        val gate = DefaultAppFunctionSessionGate(
            hostProvider = { configuredHost },
            userNameProvider = { "alice" },
            verifySession = { origin ->
                capturedOrigin = origin
                false
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching { gate.requireValidSession() }.exceptionOrNull()
        assertTrue(error is AppFunctionPermissionRequiredException)
        assertEquals("http://media.test", capturedOrigin)
        assertFalse(error!!.message.orEmpty().contains("media.test"))
    }

    @Test
    fun requireValidSession_blankUserName_throwsPermissionRequired() = runBlocking {
        val gate = DefaultAppFunctionSessionGate(
            hostProvider = { "https://media.test/" },
            userNameProvider = { "" },
            verifySession = { true },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching { gate.requireValidSession() }.exceptionOrNull()
        assertTrue(error is AppFunctionPermissionRequiredException)
    }

    @Test
    fun requireValidSession_validSession_returnsNormalizedSession() = runBlocking {
        val gate = DefaultAppFunctionSessionGate(
            hostProvider = { " https://media.test/ " },
            userNameProvider = { " alice " },
            verifySession = { origin -> origin == "http://media.test" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val session = gate.requireValidSession()
        assertEquals("https://media.test/", session.host)
        assertEquals("http://media.test", session.origin)
        assertEquals("alice", session.userName)
    }
}
