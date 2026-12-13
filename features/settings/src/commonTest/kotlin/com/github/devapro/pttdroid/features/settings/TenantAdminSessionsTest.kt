package com.github.devapro.pttdroid.features.settings

import com.github.devapro.pttdroid.network.TenantAdminSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class TenantAdminSessionsTest {
    @Test fun leaseSurvivesNavigationAndExpiresWithoutPanel() = runTest {
        val child = MutableStateFlow(false)
        val revoked = mutableListOf<String>()
        val sessions = TenantAdminSessions(child, backgroundScope,
            { _, _ -> TenantAdminSession("lease", 1000) },
            { _, session -> revoked += session.token }, lifetimeMs = 1000)
        runCurrent()
        sessions.login("device", "123456", false)
        val first = sessions.lease.value
        assertNotNull(first)
        // No composition lifecycle is involved: accessing the same process-owned state retains it.
        assertSame(first, sessions.lease.value)
        advanceTimeBy(999); runCurrent()
        assertSame(first, sessions.lease.value)
        advanceTimeBy(1); runCurrent()
        assertNull(sessions.lease.value)
        assertEquals(listOf("lease"), revoked)
    }

    @Test fun childModeAndExplicitLogoutRevokeEvenWithSettingsClosed() = runTest {
        val child = MutableStateFlow(false)
        var issued = 0
        val revoked = mutableListOf<String>()
        val sessions = TenantAdminSessions(child, backgroundScope,
            { _, _ -> TenantAdminSession("lease-${++issued}", 1000) },
            { _, session -> revoked += session.token })
        runCurrent()
        sessions.login("device", "123456", false)
        child.value = true; runCurrent()
        assertNull(sessions.lease.value)
        assertEquals(listOf("lease-1"), revoked)
        assertFailsWith<IllegalStateException> { sessions.login("device", "123456", false) }
        child.value = false; runCurrent()
        assertNull(sessions.lease.value)
        sessions.login("device", "123456", false)
        sessions.logout(); runCurrent()
        assertNull(sessions.lease.value)
        assertEquals(listOf("lease-1", "lease-2"), revoked)
    }

    @Test fun globalAdminIsRejectedBeforeNetworkRequest() = runTest {
        var calls = 0
        val sessions = TenantAdminSessions(MutableStateFlow(false), backgroundScope,
            { _, _ -> calls++; TenantAdminSession("lease", 1000) }, { _, _ -> })
        runCurrent()
        assertFailsWith<IllegalStateException> { sessions.login("bootstrap", "123456", true) }
        assertEquals(0, calls)
        assertNull(sessions.lease.value)
    }

    @Test fun childModeInvalidatesInFlightElevation() = runTest {
        val child = MutableStateFlow(false)
        val pending = CompletableDeferred<TenantAdminSession>()
        val revoked = mutableListOf<String>()
        val sessions = TenantAdminSessions(child, backgroundScope, { _, _ -> pending.await() },
            { _, session -> revoked += session.token })
        runCurrent()
        val login = launch {
            assertFailsWith<IllegalStateException> { sessions.login("device", "123456", false) }
        }
        runCurrent()
        child.value = true; runCurrent()
        child.value = false; runCurrent()
        pending.complete(TenantAdminSession("late", 1000))
        login.join()
        assertNull(sessions.lease.value)
        assertEquals(listOf("late"), revoked)
    }
}
