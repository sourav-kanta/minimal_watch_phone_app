package com.example.mw_watch_companion.BLE

import android.util.Log
import kotlinx.coroutines.channels.Channel

import com.example.mw_watch_companion.common.DataIngestor

class BleResponseHandler(private val targetMtu:Int) : DataIngestor<BleMessage>{

    init {
        require(targetMtu >= 5) { "MTU must at least be 5, got $targetMtu" }
    }

    private val readyPackets = ArrayDeque<ByteArray>()
    private var currMsg: UByteArray = UByteArray(targetMtu)
    private var wPos: Int = 0
    private val dataReady = Channel<Unit>(capacity = Channel.CONFLATED)

    init {
        wPos = 0
        // Set flag to New Packet (0)
        currMsg[wPos++] = 0u
        readyPackets.clear()
    }

    override fun ingest(message: BleMessage) {
        pack(message)
    }

    @Synchronized
    fun pack(message: BleMessage) {
        val msgData = message.serializeMessage()
        packData(msgData)
        val result = dataReady.trySend(Unit)
        if(result.isFailure) {
            Log.e("BleResponseHandler", "Unable to signal packet ready")
        }
    }

    @Synchronized
    private fun packData(data: UByteArray) {
        var offset = 0
        val totalSize = data.size

        while (offset < totalSize) {
            val remainingInPacket = currMsg.size - wPos

            if (offset == 0 && remainingInPacket < 4) {
                flushCurrentBuffer(isContinuation = false)
                continue
            }

            val bytesToWrite = minOf(totalSize - offset, remainingInPacket)

            data.copyInto(
                destination = currMsg,
                destinationOffset = wPos,
                startIndex = offset,
                endIndex = offset + bytesToWrite
            )

            wPos += bytesToWrite
            offset += bytesToWrite

            // 3. If we filled the buffer, flush it
            if (wPos >= currMsg.size) {
                val isContinuing = (offset < totalSize)
                flushCurrentBuffer(isContinuation = isContinuing)
            }
        }
    }

    private fun flushCurrentBuffer(isContinuation: Boolean) {
        if(wPos > 1) {
            val finalBytes = currMsg.sliceArray(0 until wPos).toByteArray()
            readyPackets.addLast(finalBytes)
        }

        wPos = 0
        currMsg[wPos++] = if (isContinuation) 1u else 0u
    }

    @Synchronized
    fun prepareBurst() {
        if (wPos > 1) {
            flushCurrentBuffer(isContinuation = false)
        }
    }

    @Synchronized
    fun peekNextPacket(): ByteArray? = readyPackets.firstOrNull()

    @Synchronized
    fun popNextPacket() {
        readyPackets.removeFirstOrNull()
    }

    @Synchronized
    fun hasPendingData(): Boolean = wPos > 1 || readyPackets.isNotEmpty()

    suspend fun awaitData() {
        dataReady.receive()
    }
}
