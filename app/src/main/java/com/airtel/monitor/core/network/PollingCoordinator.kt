package com.airtel.monitor.core.network

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class PollingMode {
    /** Standard dashboard polling (cmd 18/401/205 + device list + 20s slow cache). */
    NORMAL,
    /** Antenna alignment mode (1s cmd 205 only). */
    ALIGNMENT
}

/**
 * Single owner of polling timers. Automatically stops when the app leaves foreground
 * (via ProcessLifecycleOwner) or when the user pauses telemetry.
 */
class PollingCoordinator(
    private val pollIntervalProvider: () -> Long,
    private val onNormalTick: suspend (forceSlow: Boolean) -> Unit,
    private val onAlignmentTick: suspend () -> Unit = {},
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    attachProcessLifecycle: Boolean = true
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val stateLock = Any()
    private val tickMutex = Mutex()
    private var loopJob: Job? = null

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val _mode = MutableStateFlow(PollingMode.NORMAL)
    val mode: StateFlow<PollingMode> = _mode.asStateFlow()

    private val forceSlowNext = AtomicBoolean(true)
    private val nextAlignmentToken = AtomicLong(1L)
    private val activeAlignmentTokens = mutableSetOf<Long>()

    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            onForegroundChanged(true)
        }

        override fun onStop(owner: LifecycleOwner) {
            onForegroundChanged(false)
        }
    }

    init {
        if (attachProcessLifecycle) {
            // Must register on main thread per ProcessLifecycleOwner contract.
            CoroutineScope(Dispatchers.Main.immediate).launch {
                ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
            }
        }
    }

    fun onForegroundChanged(inForeground: Boolean) {
        synchronized(stateLock) {
            if (_isAppInForeground.value == inForeground) return
            _isAppInForeground.value = inForeground
            syncLoopLocked()
        }
    }

    fun setPaused(paused: Boolean) {
        synchronized(stateLock) {
            if (_isPaused.value == paused) return
            _isPaused.value = paused
            syncLoopLocked()
        }
    }

    fun togglePause(): Boolean = synchronized(stateLock) {
        val next = !_isPaused.value
        _isPaused.value = next
        syncLoopLocked()
        next
    }

    fun setMode(newMode: PollingMode) {
        synchronized(stateLock) {
            if (newMode == PollingMode.NORMAL) {
                activeAlignmentTokens.clear()
            }
            if (_mode.value == newMode) return
            _mode.value = newMode
            restartLoopLocked()
        }
    }

    fun acquireAlignmentMode(): Long = synchronized(stateLock) {
        val token = nextAlignmentToken.getAndIncrement()
        activeAlignmentTokens.add(token)
        if (_mode.value != PollingMode.ALIGNMENT) {
            _mode.value = PollingMode.ALIGNMENT
            restartLoopLocked()
        }
        token
    }

    fun releaseAlignmentMode(token: Long) {
        synchronized(stateLock) {
            activeAlignmentTokens.remove(token)
            if (activeAlignmentTokens.isEmpty() && _mode.value != PollingMode.NORMAL) {
                _mode.value = PollingMode.NORMAL
                restartLoopLocked()
            }
        }
    }

    fun onIntervalChanged() {
        synchronized(stateLock) {
            restartLoopLocked()
        }
    }

    fun triggerImmediateRefresh(includeSlow: Boolean = true) {
        if (includeSlow) forceSlowNext.set(true)
        scope.launch {
            runOneTick()
        }
    }

    private fun syncLoopLocked() {
        val shouldRun = _isAppInForeground.value && !_isPaused.value
        if (shouldRun) {
            if (loopJob?.isActive != true) {
                startLoopLocked()
            }
        } else {
            loopJob?.cancel()
            loopJob = null
        }
    }

    private fun restartLoopLocked() {
        loopJob?.cancel()
        loopJob = null
        syncLoopLocked()
    }

    private fun startLoopLocked() {
        loopJob = scope.launch {
            while (isActive && _isAppInForeground.value && !_isPaused.value) {
                runOneTick()
                val delayMs = when (_mode.value) {
                    PollingMode.ALIGNMENT -> 2000L
                    PollingMode.NORMAL -> pollIntervalProvider().coerceAtLeast(500L)
                }
                delay(delayMs)
            }
        }
    }

    private suspend fun runOneTick() {
        tickMutex.withLock {
            try {
                when (_mode.value) {
                    PollingMode.ALIGNMENT -> onAlignmentTick()
                    PollingMode.NORMAL -> {
                        val forceSlow = forceSlowNext.getAndSet(false)
                        onNormalTick(forceSlow)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep polling alive if a single tick encounters an unexpected runtime error.
            }
        }
    }

    fun shutdown() {
        synchronized(stateLock) {
            loopJob?.cancel()
            loopJob = null
            activeAlignmentTokens.clear()
        }
    }
}
