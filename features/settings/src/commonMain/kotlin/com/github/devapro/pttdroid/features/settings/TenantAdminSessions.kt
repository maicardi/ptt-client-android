package com.github.devapro.pttdroid.features.settings

import com.github.devapro.pttdroid.network.TenantAdminSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class PreviewLease(val token: String, val session: TenantAdminSession, val superAdmin: Boolean) {
    override fun toString() = "PreviewLease(superAdmin=$superAdmin, credentials=<redacted>)"
}

/** Process-scoped elevation, independent of the settings composition. Never persists PIN/session. */
internal class TenantAdminSessions(
    childMode: Flow<Boolean>,
    private val scope: CoroutineScope,
    private val elevate: suspend (String, String) -> TenantAdminSession,
    private val revoke: suspend (String, TenantAdminSession) -> Unit,
    private val lifetimeMs: Long = 14 * 60_000L,
) {
    private val stateLock = Mutex()
    private val loginLock = Mutex()
    private val _lease = MutableStateFlow<PreviewLease?>(null)
    val lease = _lease.asStateFlow()
    private var adult = false
    private var generation = 0L
    private var expiry: Job? = null

    init {
        scope.launch {
            childMode.distinctUntilChanged().collect { child ->
                stateLock.withLock {
                    adult = !child
                    if (child) invalidateLocked()
                }
            }
        }
    }

    suspend fun login(token: String, pin: String, superAdmin: Boolean) = loginLock.withLock {
        check(!superAdmin) { "Global administration is available only in the web portal" }
        val stamp = stateLock.withLock {
            check(adult) { "Administrative access requires adult mode" }
            invalidateLocked()
            generation
        }
        val session = elevate(token, pin)
        val candidate = PreviewLease(token, session, superAdmin)
        var accepted = false
        try {
            stateLock.withLock {
                // Invalidate pending logins on child mode or logout, even if adult mode returns.
                check(adult && generation == stamp) { "Administrative login no longer allowed" }
                _lease.value = candidate
                accepted = true
                expiry = scope.launch {
                    delay(lifetimeMs)
                    stateLock.withLock {
                        if (generation == stamp) invalidateLocked()
                    }
                }
            }
        } finally {
            if (!accepted) withContext(NonCancellable) { revokeSafely(candidate) }
        }
    }

    suspend fun logout() = stateLock.withLock { invalidateLocked() }

    // Must run under stateLock. Revocation is best effort; server has its own hard expiry.
    private fun invalidateLocked() {
        generation++
        expiry?.cancel()
        expiry = null
        val old = _lease.value
        _lease.value = null
        if (old != null) scope.launch { revokeSafely(old) }
    }

    private suspend fun revokeSafely(old: PreviewLease) {
        try { revoke(old.token, old.session) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* server session expires automatically */ }
    }
}
