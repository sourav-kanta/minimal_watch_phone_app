package com.example.mw_watch_companion.BLE

import android.bluetooth.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.UUID
import com.example.mw_watch_companion.common.Event
import com.example.mw_watch_companion.common.Events
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import android.annotation.SuppressLint

import com.example.mw_watch_companion.common.PermissionManager

@SuppressLint("MissingPermission")
object BleConnectionManager {
    @Volatile
    private var bluetoothGatt: BluetoothGatt? = null
    private var retryCount = 0
    private const val MAX_RETRIES = 5
    private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val mainHandler = Handler(Looper.getMainLooper())
    private var dataChannel: BleDataChannel = BleDataChannel()
    private var appContext: Context? = null
    private var pendingRetry: Runnable? = null
    private val writeMutex = Mutex()
    private val writeLock = Any()
    private var pendingWrite: CompletableDeferred<Int>? = null
    private val eventScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fsm = BleConnectionStateMachine(mainHandler) { _ ->
        tearDownBT(shouldRetry = true)
    }
    val connectionState: BleConnectionState
        get() = fsm.currentState

    init {
        Events.bus.subscribe<Event.NotificationSend>(eventScope) { event ->
            dataChannel.acceptNotification(event.payload)
        }

        Events.bus.subscribe<Event.MapFrameSend>(eventScope) { event ->
            if (connectionState == BleConnectionState.READY) {
                dataChannel.acceptMapFrame(event.payload, event.reqApp)
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            mainHandler.post {
                if(gatt != bluetoothGatt) return@post
                if(status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    Log.i("BleConnManager", "BLE disconnected! Tearing down gatt!")
                    tearDownBT(true )
                }
                else if(newState == BluetoothProfile.STATE_CONNECTED) {
                    if(!fsm.transitionTo(BleConnectionState.MTU_REQUESTED) || !gatt.requestMtu(BleServiceParams.maxMTU)) {
                        Log.e("BleConnManager", "Unable to request MTU. Disconnecting!")
                        tearDownBT(true)
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt?, mtu: Int, status: Int) {
            mainHandler.post {
                if(gatt == null || gatt != bluetoothGatt) return@post
                if(connectionState == BleConnectionState.MTU_REQUESTED &&
                    status == BluetoothGatt.GATT_SUCCESS && mtu >= BleServiceParams.maxMTU) {
                    if(!fsm.transitionTo(BleConnectionState.DISCOVERING_SERVICES) || !gatt.discoverServices()) {
                        Log.e("BleConnManager", "Unable to request service discovery. Disconnecting!")
                        tearDownBT(true)
                    }
                }
                else {
                    Log.e("BleConnManager", "Invalid MTU change $mtu. Disconnecting!")
                    tearDownBT(true)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
            mainHandler.post {
                if(gatt == null || gatt != bluetoothGatt) return@post
                if(connectionState == BleConnectionState.DISCOVERING_SERVICES && status == BluetoothGatt.GATT_SUCCESS) {
                    if (!fsm.transitionTo(BleConnectionState.SUBSCRIBING) ||
                        !subscribeToCharacteristic(gatt, BleServiceParams.SERVICE_UUID, BleServiceParams.TX_CHAR_UUID)
                    ) {
                        Log.e("BleManager", "Failed to subscribe to TX characteristic")
                        tearDownBT(true)
                    }
                }
                else {
                    Log.e("BleConnManager", "Unable to discover services. Disconnecting!")
                    tearDownBT(true)
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            mainHandler.post {
                if(gatt == null || gatt != bluetoothGatt) return@post
                if(connectionState == BleConnectionState.SUBSCRIBING && status == BluetoothGatt.GATT_SUCCESS &&
                   descriptor.uuid == CCCD_UUID && descriptor.characteristic.uuid == BleServiceParams.TX_CHAR_UUID) {
                    if (!fsm.transitionTo(BleConnectionState.READY)) {
                        Log.e("BleManager", "Failed to transition to ready")
                        tearDownBT(true)
                    }
                    else {
                        retryCount = 0
                        dataChannel.resume()
                    }
                }
                else {
                    Log.e("BleConnManager", "Unable to subscribe to service. Disconnecting!")
                    tearDownBT(true)
                }
            }
        }

        // Android 13+
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (gatt != bluetoothGatt || connectionState != BleConnectionState.READY) {
                Log.e("BleConnManager", "Connection not established or unknown device (${gatt.device.address}). Dropping packet")
                return
            }
            if(characteristic.uuid == BleServiceParams.TX_CHAR_UUID) {
                val rawBytes: ByteArray = value.clone()
                Log.i("BleManager", "Received notification of size ${rawBytes.size}")
                val hexData = rawBytes.joinToString(separator = " ") { String.format("%02X", it) }
                dataChannel.acceptNewPacket(rawBytes)
                Log.i("BleManager", "Data : [ $hexData ]")

            }
        }

        // Android 12
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if(characteristic.uuid == BleServiceParams.TX_CHAR_UUID) {
                characteristic.value?.let { onCharacteristicChanged(gatt, characteristic, it) }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (gatt != bluetoothGatt || characteristic.uuid != BleServiceParams.RX_CHAR_UUID) return
            synchronized(writeLock) {
                pendingWrite?.complete(status)
            }
        }

    }

    // Android 13+
    fun connect(context: Context, device: BluetoothDevice) {
        val currCtx = context.applicationContext
        if (!PermissionManager.hasBluetoothConnectPermission(currCtx)) {
            Log.e("BleConnManager", "Missing BLUETOOTH_CONNECT permission; cannot connect")
            return
        }
        mainHandler.post {
            appContext = currCtx
            if(connectionState != BleConnectionState.DISCONNECTED &&
               device.address == bluetoothGatt?.device?.address) {
                Log.w("BleConnManager", "Double connect called! Skipping")
                return@post
            }
            val deviceName = device.name ?: "Unknown device"
            Log.i("BleConnManager", "Trying to connect to $deviceName")
            // Close any existing connections
            tearDownBT(false)
            retryCount = 0
            openGatt(currCtx, device)
        }
    }

    // Android 12
    fun connect(context: Context, macid: String) {
        if (!PermissionManager.hasBluetoothConnectPermission(context)) {
            Log.e("BleConnManager", "Missing BLUETOOTH_CONNECT permission; cannot connect")
            return
        }
        val bleManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: run {
                Log.e("BleConnManager", "Unable to get BLE manager")
                return
            }

        val device = try {
            bleManager.adapter?.getRemoteDevice(macid)
        } catch (e: IllegalArgumentException) {
            Log.e("BleConnManager", "Invalid MAC address: $macid", e)
            return
        }

        if (device != null) {
            connect(context, device)
        } else {
            Log.i("BleConnManager", "Unable to fetch device")
        }
    }

    fun disconnectBluetooth() {
        mainHandler.post {
            retryCount = 0
            tearDownBT(shouldRetry = false)
        }
    }

    suspend fun writeCharacteristicAndWait(
        payload: ByteArray,
        serviceUuid: UUID = BleServiceParams.SERVICE_UUID,
        charUuid: UUID = BleServiceParams.RX_CHAR_UUID,
        timeoutMs: Long = BleServiceParams.maxWriteTimeout
    ): BleWriteResult = writeMutex.withLock {
        val gatt = bluetoothGatt ?: return@withLock BleWriteResult.REJECTED
        if (connectionState != BleConnectionState.READY) return@withLock BleWriteResult.REJECTED
        val service = gatt.getService(serviceUuid) ?: return@withLock BleWriteResult.REJECTED
        val char = service.getCharacteristic(charUuid) ?: return@withLock BleWriteResult.REJECTED

        val deferred = CompletableDeferred<Int>()
        synchronized(writeLock) {
            if (connectionState != BleConnectionState.READY || bluetoothGatt !== gatt) {
                return@withLock BleWriteResult.REJECTED
            }
            pendingWrite = deferred
        }

        val writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val queued = try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val rc = gatt.writeCharacteristic(char, payload, writeType)
                if (rc != BluetoothStatusCodes.SUCCESS) {
                    Log.w("BleConnManager", "writeCharacteristic rejected rc=$rc size=${payload.size}")
                }
                rc == BluetoothStatusCodes.SUCCESS
            } else {
                char.writeType = writeType
                char.value = payload
                val success = gatt.writeCharacteristic(char)
                if(!success) {
                    Log.w("BleConnManager", "writeCharacteristic returned false size=${payload.size}")
                }
                success
            }
        } catch (e: Exception) {
            Log.w("BleConnManager", "writeCharacteristic threw during write", e)
            false
        }

        if (!queued) {
            synchronized(writeLock) { if (pendingWrite === deferred) pendingWrite = null }
            return@withLock BleWriteResult.REJECTED
        }

        val status = try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            synchronized(writeLock) { if (pendingWrite === deferred) pendingWrite = null }
        }

        when (status) {
            BluetoothGatt.GATT_SUCCESS -> {
                Log.d("BleConnManager", "Packet sent. Size: ${payload.size} bytes")
                BleWriteResult.SUCCESS
            }
            null -> {
                Log.e("BleConnManager", "onCharacteristicWrite timed out (${timeoutMs}ms, size=${payload.size}); disconnecting!")
                mainHandler.post {
                    if (gatt === bluetoothGatt) {
                        tearDownBT(shouldRetry = true)
                    }
                }
                BleWriteResult.TIMED_OUT
            }
            else -> {
                Log.w("BleConnManager", "Write failed status=$status size=${payload.size}")
                BleWriteResult.REJECTED
            }
        }
    }

    // Subscribe to notifications on the TX char
    private fun subscribeToCharacteristic(gatt: BluetoothGatt, serviceUuid: UUID, charUuid: UUID): Boolean {
        val service = gatt.getService(serviceUuid) ?: return false
        val char = service.getCharacteristic(charUuid) ?: return false

        if(!gatt.setCharacteristicNotification(char, true)) return false
        val descriptor = char.getDescriptor(CCCD_UUID) ?: return false

        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(descriptor)
        }
    }

    // Only to be run from mainHandler thread
    private fun openGatt(ctx: Context, device: BluetoothDevice) {
        if(!fsm.transitionTo(BleConnectionState.CONNECTING)) return
        val gatt = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            device.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(ctx, false, gattCallback)
        }
        bluetoothGatt = gatt
        if (gatt == null) {
            Log.e("BleConnManager", "Unable to connect to device. Retrying!")
            tearDownBT(shouldRetry = true, fallbackDevice = device)
        }
    }

    // Only to be called from mainHandler thread
    private fun tearDownBT(shouldRetry: Boolean, fallbackDevice: BluetoothDevice? = null) {
        pendingRetry?.let { mainHandler.removeCallbacks(it) }
        pendingRetry = null
        val oldGatt = bluetoothGatt
        val device = oldGatt?.device ?: fallbackDevice
        bluetoothGatt = null
        fsm.reset()
        dataChannel.pause()
        synchronized(writeLock) {
            pendingWrite?.complete(BluetoothGatt.GATT_FAILURE)
            pendingWrite = null
        }
        oldGatt?.disconnect()
        oldGatt?.close()
        if(shouldRetry && device != null) {
            scheduleRetry(device)
        }
    }

    // only to be called from mainHaindler thread
    private fun scheduleRetry(device: BluetoothDevice) {
        val currentContext = appContext ?: return
        pendingRetry?.let { mainHandler.removeCallbacks(it) }
        pendingRetry = null
        if (retryCount >= MAX_RETRIES) {
            Log.e("BleManager", "Couldn't reconnect to device after $retryCount staggered retries")
            return
        }
        retryCount++
        val delayMs = (1 shl retryCount) * 1000L
        val runnable = Runnable {
            pendingRetry = null
            if(connectionState == BleConnectionState.DISCONNECTED) {
                openGatt(currentContext, device)
            }
        }
        pendingRetry = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }
}
