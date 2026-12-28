package com.example.mw_watch_companion.BLE

import android.util.Log
import java.util.concurrent.Executors
import kotlinx.coroutines.launch
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

import com.example.mw_watch_companion.common.DataQueue
import com.example.mw_watch_companion.common.DataConsumer

class BleDataChannel (){

    val rxQueue = DataQueue<BleMessage>("WatchRxQueue")
    val txQueue = DataQueue<BleMessage>("WatchTxQueue")

    private val rxIngestor = BleRequestHandler(txQueue)
    private val txIngestor = BleResponseHandler(BleServiceParams.maxMTU - 3)

    private val rxConsumer = DataConsumer<BleMessage>(rxQueue, rxIngestor, "MWRxConsumer", true)
    private val txConsumer = DataConsumer<BleMessage>(txQueue, txIngestor, "MWTxConsumer", true)

    private val rxParser = BlePacketParser(rxQueue)
    private val txburstManager = BleBurstManager(BleServiceParams.connInterval, txIngestor)

    private val multiPacketGenerator = BleMultiPacketGenerator()

    private val rxParsingThread = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BleRxParser").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val rxParsingScope = CoroutineScope(SupervisorJob() + rxParsingThread)

    init {
        start()
    }

    /* no longer used as we only transmit at fixed MTU now

    @Synchronized
    fun updateMtu(mtu: Int) {
        if (mtu == currentMtu) {
            Log.d("BleDataChannel", "MTU unchanged ($mtu), skipping TX hotswap")
            return
        }
        currentMtu = mtu
        // Drops the current TX buffers and creates new ones
        // as we can no longer use the old packets
        // In future we may write a refuribish packet method
        // that consumes unsent packets and creates new packets
        // out of them for updated MTU
        txIngestor = BleResponseHandler(mtu)
        txConsumer.stop()
        txConsumer = DataConsumer<BleMessage>(txQueue, txIngestor, "NewMWTxConsumer")
        txConsumer.start()
        txConsumer.pause()
        txburstManager = BleBurstManager(BleServiceParams.connInterval, txIngestor)
        Log.i("BleDataChannel", "Hotswapped TX channel")
    }
    */

    @Synchronized
    fun start() {
        Log.i("BleDataChannel", "Initializing data link lanes...")
        rxConsumer.start()
        txConsumer.start()
    }

    @Synchronized
    fun pause() {
        Log.i("BleDataChannel", "Pausing data link lanes...")
        rxConsumer.pause()
        txConsumer.pause()
        txburstManager.stop()
    }

    @Synchronized
    fun resume() {
        Log.i("BleDataChannel", "Resuming data link lanes...")
        rxConsumer.resume()
        txConsumer.resume()
        txburstManager.start()
    }

    fun acceptNewPacket(rawBytes: ByteArray) {
        rxParsingScope.launch {
            rxParser.parseNextPacket(rawBytes.asUByteArray())
        }
    }

    fun acceptNotification(notification: UByteArray) {
        if(notification.size > BleServiceParams.maxMsgPayloadSize) {
            Log.e("BleDataChannel", "Notification exceeds max size : (${notification.size}). Dropping!")
            return
        }
        val hdr = BleMessageHeader(BleOpCode.NOTIFICATION_SEND.raw, 0u, notification.size.toUByte())
        val msg = BleMessage(hdr, notification)
        txQueue.push(msg)
    }

    fun acceptMapFrame(payload: UByteArray, watchApp: UByte) {
        enqueueMultichunkPacket(BleOpCode.MAPFRAME_SEND.raw, watchApp, payload)
    }

    @Synchronized
    private fun enqueueMultichunkPacket(opcode: UByte, reqApp: UByte, payload: UByteArray) {
        if (payload.isEmpty()) {
            Log.w("BleDataChannel", "Ignoring empty multichunk packet")
            return
        }
        val packets = multiPacketGenerator.generate(
            opcode = opcode,
            reqApp = reqApp,
            payload = payload
        ) ?: run {
            Log.e("BleDataChannel", "Failed to generate multichunk packet (opcode=0x%02X)".format(opcode.toInt()))
            return
        }
        for (packet in packets) {
            txQueue.push(packet)
        }
    }

}
