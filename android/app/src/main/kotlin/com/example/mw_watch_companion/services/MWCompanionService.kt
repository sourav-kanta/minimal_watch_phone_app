package com.example.mw_watch_companion.services

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import java.util.Locale
import android.util.Log

import com.example.mw_watch_companion.BLE.BleConnectionManager

class MWCompanionService : CompanionDeviceService() {

    override fun onCreate() {
        super.onCreate()
        Log.i("Companion service", "Started service")
    }

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {        
        Log.i("Comapanion_service", "Device appeared, trying to connect")
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            associationInfo.associatedDevice?.bleDevice?.device
                ?: associationInfo.associatedDevice?.bluetoothDevice
        } else {
            null
        }

        if (device != null) {
            BleConnectionManager.connect(applicationContext, device)
            return
        }

        val macAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            associationInfo.deviceMacAddress?.toString()?.uppercase(Locale.ROOT)
        } else {
            null
        }

        if (macAddress != null) {
            BleConnectionManager.connect(applicationContext, macAddress)
        } else {
            Log.e("CompanionService", "Device appeared without BluetoothDevice or MAC address")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceAppeared(address: String) {
        Log.i("Comapanion_service", "Device appeared, (Legacy API)")
        BleConnectionManager.connect(applicationContext, address.uppercase(Locale.ROOT))
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        Log.i("Comapanion_service", "Device disappeared")
        BleConnectionManager.disconnectBluetooth()
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceDisappeared(address:String) {
        Log.i("Comapanion_service", "Device disappeared (Legacy API)")
        BleConnectionManager.disconnectBluetooth()
    }

    override fun onDestroy() {
        Log.i("CompanionService", "Destroying service")
        super.onDestroy()
    }
}
