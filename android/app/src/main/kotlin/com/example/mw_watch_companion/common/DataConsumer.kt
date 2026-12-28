package com.example.mw_watch_companion.common

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DataConsumer<T>(
    private val targetQueue: DataQueue<T>,
    private val ingestor: DataIngestor<T>,
    private val consumerName: String = "GenericConsumer",
    startPaused: Boolean = false
) {
    private var job:Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val paused = MutableStateFlow(startPaused)

    @Synchronized
    fun start() {
        if(job?.isActive == true) return
        val channel = targetQueue.getReceiveChannel()
        job = scope.launch {
            Log.i("DataConsumer", "[$consumerName] Worker started.")
            while (isActive) {
                paused.first { !it }
                val item = channel.receive()
                paused.first { !it }
                try {
                    Log.d("MessageConsumer", "[$consumerName] Ingesting new message")
                    ingestor.ingest(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("DataConsumer", "[$consumerName] Error", e)
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        Log.i("MessageConsumer", "[$consumerName] Initiated job cancelletion")
    }

    fun pause() {
        if (paused.compareAndSet(expect = false, update = true)) {
            Log.w("MessageConsumer", "[$consumerName] Gate closed. Incoming items will buffer in channel.")
        }
    }

    fun resume() {
        if (paused.compareAndSet(expect = true, update = false)) {
            Log.i("MessageConsumer", "[$consumerName] Gate opened. Releasing pipeline.")
        }
    }
}
