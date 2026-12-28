package com.example.mw_watch_companion.BLE

import android.os.Handler
import android.util.Log

class BleConnectionStateMachine(
    private val handler: Handler,
    private val onTimeout: (BleConnectionState) -> Unit
) {
    companion object {
        private const val TAG = "BleConnFSM"
        private const val STEP_TIMEOUT_MS = 10_000L
    }

    @Volatile
    var currentState: BleConnectionState = BleConnectionState.DISCONNECTED
        private set

    private var activeTimeout: Runnable? = null
    private var generation: Long = 0L

    @Synchronized
    fun transitionTo(next: BleConnectionState): Boolean {
        val curr = currentState
        if (next == BleConnectionState.DISCONNECTED) {
            resetLocked()
            return true
        }

        val valid = when (curr) {
            BleConnectionState.DISCONNECTED -> next == BleConnectionState.CONNECTING
            BleConnectionState.CONNECTING -> next == BleConnectionState.MTU_REQUESTED
            BleConnectionState.MTU_REQUESTED -> next == BleConnectionState.DISCOVERING_SERVICES
            BleConnectionState.DISCOVERING_SERVICES -> next == BleConnectionState.SUBSCRIBING
            BleConnectionState.SUBSCRIBING -> next == BleConnectionState.READY
            BleConnectionState.READY -> false
        }

        if (!valid) {
            Log.e(TAG, "Invalid transition: ${curr.name} -> ${next.name}")
            return false
        }

        cancelTimeoutLocked()
        currentState = next
        val gen = ++generation
        Log.i(TAG, "State: ${curr.name} -> ${next.name}")

        if (next != BleConnectionState.READY) {
            val runnable = Runnable { handleTimeout(next, gen) }
            activeTimeout = runnable
            handler.postDelayed(runnable, STEP_TIMEOUT_MS)
        }
        return true
    }

    @Synchronized
    fun reset() {
        resetLocked()
    }

    private fun resetLocked() {
        val prev = currentState
        cancelTimeoutLocked()
        generation++
        currentState = BleConnectionState.DISCONNECTED
        if (prev != BleConnectionState.DISCONNECTED) {
            Log.i(TAG, "State: ${prev.name} -> DISCONNECTED")
        }
    }

    private fun cancelTimeoutLocked() {
        activeTimeout?.let { handler.removeCallbacks(it) }
        activeTimeout = null
    }

    private fun handleTimeout(expectedState: BleConnectionState, expectedGen: Long) {
        val shouldFire = synchronized(this) {
            if (currentState == expectedState && generation == expectedGen) {
                activeTimeout = null
                true
            } else {
                false
            }
        }
        if (shouldFire) {
            Log.w(TAG, "Watchdog expired in state ${expectedState.name}")
            onTimeout(expectedState)
        }
    }
}