package com.example.mw_watch_companion.BLE

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.*

class BleBurstManager(private val connectionIntervalMs: Long = BleServiceParams.connInterval,
                      @Volatile private var responseHandler: BleResponseHandler) {
    private var burstJob: Job? = null
    private val burstScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    companion object {
        private const val TAG = "BleBurstManager"
        private const val MAX_WRITE_RETRIES = 5
        private const val RETRY_DELAY_MS = 15L
        private const val DATA_ACCUMULATION_DELAY_MS = 50L
    }

    // Our main objective here is to maintain a long radio
    // silence so that link layer can send MD flag as 1 from both sides
    // This will decrease the current window time and save battery on
    // both sides. We fill the controller buffer in one shot for current
    // connection window and then stay silent, even if this burst drifts over
    // time it doesnt matter as the delay is always connection interval so one
    // burst per connection window
    @Synchronized
    fun start() {
        if (burstJob?.isActive == true) return

        Log.i("BleBurstManager", "Burst loop starting")

        burstJob = burstScope.launch {
            var nextScheduledTime = 0L
            while (isActive) {
                while (isActive && !responseHandler.hasPendingData()) {
                    responseHandler.awaitData()
                }
                if (!isActive) break
                val waitBeforeBurst = maxOf(
                    DATA_ACCUMULATION_DELAY_MS,
                    nextScheduledTime - SystemClock.elapsedRealtime()
                )
                delay(waitBeforeBurst)
                if (!isActive || !responseHandler.hasPendingData()) continue
                val burstStart = SystemClock.elapsedRealtime()
                responseHandler.prepareBurst()
                var packetFailures = 0
                var abortBurst = false

                while (isActive) {
                    val packet = responseHandler.peekNextPacket() ?: break
                    when (
                        BleConnectionManager.writeCharacteristicAndWait(packet)
                    ) {
                        BleWriteResult.SUCCESS -> {
                            responseHandler.popNextPacket()
                            packetFailures = 0
                        }
                        BleWriteResult.REJECTED -> {
                            if (BleConnectionManager.connectionState != BleConnectionState.READY) {
                                abortBurst = true
                                break
                            }
                            packetFailures++
                            if (packetFailures >= MAX_WRITE_RETRIES) {
                                Log.e(TAG, "Dropping packet (${packet.size}B) after $MAX_WRITE_RETRIES failed writes")
                                responseHandler.popNextPacket()
                                packetFailures = 0
                                break
                            }
                            delay(RETRY_DELAY_MS)
                        }
                        BleWriteResult.TIMED_OUT -> {
                            // Teardown has already been scheduled, dont write further
                            abortBurst = true
                            break
                        }
                    }
                }

                if (abortBurst) return@launch
                val finishedAt = SystemClock.elapsedRealtime()
                val nextAnchor = burstStart + connectionIntervalMs

                nextScheduledTime = if (finishedAt < nextAnchor) nextAnchor else finishedAt + connectionIntervalMs
            }
        }
    }

    @Synchronized
    fun stop() {
        Log.i("BleBurstManager", "Cancelling job")
        burstJob?.cancel()
        burstJob = null
    }
}
