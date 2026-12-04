package com.ayra.ai.app.ai.providers

import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Production Circuit Breaker & LRU Cache for AI Providers (F12).
 * Prevents cascading timeouts and quota exhaustion by short-circuiting failing providers.
 * Bounded thread-safe LRU cache provides 0ms responses for duplicate prompts.
 */
class ProviderCircuitBreaker(
    private val failureThreshold: Int = 3,
    private val cooldownPeriodMs: Long = 60_000L,
    cacheCapacity: Int = 100
) {

    enum class State {
        CLOSED,     // Healthy, normal execution
        OPEN,       // Tripped, fast-fail without network call
        HALF_OPEN   // Testing single probe request
    }

    private data class ProviderStatus(
        var state: State = State.CLOSED,
        var consecutiveFailures: Int = 0,
        var lastFailureTime: Long = 0L,
        var halfOpenProbeInFlight: Boolean = false
    )

    private val providerStates = ConcurrentHashMap<AiProviderType, ProviderStatus>()
    private val channelStates = ConcurrentHashMap<String, ProviderStatus>()

    // Thread-safe Bounded LRU Cache (works across Android device and JVM Unit Tests)
    private val responseCache: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(cacheCapacity, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
                return size > cacheCapacity
            }
        }
    )

    private fun tryEnterOrCheck(status: ProviderStatus, now: Long): Boolean {
        synchronized(status) {
            return when (status.state) {
                State.CLOSED -> true
                State.OPEN -> {
                    if (now - status.lastFailureTime > cooldownPeriodMs) {
                        status.state = State.HALF_OPEN
                        status.halfOpenProbeInFlight = true
                        true
                    } else {
                        false
                    }
                }
                State.HALF_OPEN -> {
                    if (!status.halfOpenProbeInFlight) {
                        status.halfOpenProbeInFlight = true
                        true
                    } else {
                        false
                    }
                }
            }
        }
    }

    private fun markSuccess(status: ProviderStatus) {
        synchronized(status) {
            status.state = State.CLOSED
            status.consecutiveFailures = 0
            status.halfOpenProbeInFlight = false
        }
    }

    private fun markFailure(status: ProviderStatus, now: Long) {
        synchronized(status) {
            status.consecutiveFailures++
            status.lastFailureTime = now
            status.halfOpenProbeInFlight = false
            if (status.state == State.HALF_OPEN || status.consecutiveFailures >= failureThreshold) {
                status.state = State.OPEN
            }
        }
    }

    /**
     * Checks if provider is allowed to execute a request.
     * Returns true if provider is CLOSED or if cooldown elapsed and this caller acquired the single HALF_OPEN probe slot.
     */
    fun canExecute(provider: AiProviderType): Boolean {
        val status = providerStates.computeIfAbsent(provider) { ProviderStatus() }
        return tryEnterOrCheck(status, System.currentTimeMillis())
    }

    /**
     * Per-channel execution check so multiple models under the same provider
     * (e.g. NVIDIA NIM MiniMax vs GLM vs Muse) isolate their circuit states independently.
     */
    fun canExecuteChannel(channelId: String): Boolean {
        val status = channelStates.computeIfAbsent(channelId) { ProviderStatus() }
        return tryEnterOrCheck(status, System.currentTimeMillis())
    }

    /**
     * Records a successful execution. Resets failure count and closes circuit.
     */
    fun recordSuccess(provider: AiProviderType) {
        val status = providerStates.computeIfAbsent(provider) { ProviderStatus() }
        markSuccess(status)
    }

    fun recordChannelSuccess(channelId: String) {
        val status = channelStates.computeIfAbsent(channelId) { ProviderStatus() }
        markSuccess(status)
    }

    /**
     * Records a failure. If consecutive failures reach threshold or HALF_OPEN probe failed, trips circuit to OPEN.
     */
    fun recordFailure(provider: AiProviderType) {
        val status = providerStates.computeIfAbsent(provider) { ProviderStatus() }
        markFailure(status, System.currentTimeMillis())
    }

    fun recordChannelFailure(channelId: String) {
        val status = channelStates.computeIfAbsent(channelId) { ProviderStatus() }
        markFailure(status, System.currentTimeMillis())
    }

    /**
     * Immediately opens the circuit for a provider and all its known channels (e.g. HTTP 401/402/403 on keyless endpoints)
     * so subsequent fallback steps do not waste retries or latency across sibling channels.
     */
    fun tripProviderOpen(provider: AiProviderType) {
        val now = System.currentTimeMillis()
        val pStatus = providerStates.computeIfAbsent(provider) { ProviderStatus() }
        synchronized(pStatus) {
            pStatus.state = State.OPEN
            pStatus.consecutiveFailures = failureThreshold
            pStatus.lastFailureTime = now
            pStatus.halfOpenProbeInFlight = false
        }
        DefaultAiChannelRegistry.buildAllDefinitions("GENERAL_ASSISTANT", emptyMap())
            .filter { it.provider == provider }
            .forEach { tripChannelOpen(it.id) }
    }

    fun tripChannelOpen(channelId: String) {
        val now = System.currentTimeMillis()
        val cStatus = channelStates.computeIfAbsent(channelId) { ProviderStatus() }
        synchronized(cStatus) {
            cStatus.state = State.OPEN
            cStatus.consecutiveFailures = failureThreshold
            cStatus.lastFailureTime = now
            cStatus.halfOpenProbeInFlight = false
        }
    }

    /**
     * Resets the circuit state and failure history for a specific provider.
     * Invoked when the user updates or configures an API key.
     */
    fun resetProvider(provider: AiProviderType) {
        providerStates.remove(provider)
        DefaultAiChannelRegistry.buildAllDefinitions("GENERAL_ASSISTANT", emptyMap())
            .filter { it.provider == provider }
            .forEach { channelStates.remove(it.id) }
    }

    fun resetChannel(channelId: String) {
        channelStates.remove(channelId)
    }

    fun getCachedResponse(cacheKey: String): String? = responseCache[cacheKey]

    fun putCachedResponse(cacheKey: String, response: String) {
        if (response.isNotBlank()) {
            responseCache[cacheKey] = response
        }
    }

    fun clearCache() {
        responseCache.clear()
    }

    fun resetAll() {
        providerStates.clear()
        channelStates.clear()
        responseCache.clear()
    }

    fun getState(provider: AiProviderType): State {
        return providerStates[provider]?.state ?: State.CLOSED
    }
}
