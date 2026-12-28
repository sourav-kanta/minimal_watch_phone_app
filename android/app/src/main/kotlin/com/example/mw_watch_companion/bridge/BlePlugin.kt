package com.example.mw_watch_companion.bridge

import android.app.Activity
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.bluetooth.BluetoothDevice
import android.os.Build
import android.os.Parcelable
import java.util.Locale
import android.util.Log
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.PluginRegistry
import androidx.core.content.ContextCompat

import com.example.mw_watch_companion.BLE.BleConnectionManager
import com.example.mw_watch_companion.common.PermissionManager
import com.example.mw_watch_companion.services.NavigationService

class BlePlugin: FlutterPlugin, MethodChannel.MethodCallHandler, EventChannel.StreamHandler,
                 ActivityAware, PluginRegistry.ActivityResultListener,
                 PluginRegistry.RequestPermissionsResultListener {
    private lateinit var methodChannel: MethodChannel
    private lateinit var eventChannel: EventChannel
    private var eventSink: EventChannel.EventSink? = null
    private var activity: Activity? = null
    private var pendingResult: MethodChannel.Result? = null
    private val COMPANION_REQ_CODE = 8998
    private var pendingPermissionResult: MethodChannel.Result? = null
    private var activityBinding: ActivityPluginBinding? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        methodChannel = MethodChannel(binding.binaryMessenger, "com.example.mw_watch_companion/methods")
        methodChannel.setMethodCallHandler(this)

        eventChannel = EventChannel(binding.binaryMessenger, "com.example.mw_watch_companion/events")
        eventChannel.setStreamHandler(this)

    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "startCompanionAssociation" -> {
                if (activity == null) {
                    result.error("NO_ACTIVITY", "Valid activity framework instance unavailable", null)
                    return
                }
                if (pendingResult != null) {
                    result.error(
                        "ASSOCIATION_IN_PROGRESS",
                        "A companion association is already in progress",
                        null
                    )
                    return
                }
                pendingResult = result
                disassociateOldDevices()
                launchCompanionPicker()
            }
            "requestStartupPermissions" -> {
                val currentActivity = activity
                if (currentActivity == null) {
                    result.error(
                        "NO_ACTIVITY",
                        "Activity unavailable",
                        null
                    )
                    return
                }
                if (pendingPermissionResult != null) {
                    result.error(
                        "REQUEST_IN_PROGRESS",
                        "A permission request is already in progress",
                        null
                    )
                    return
                }
                if (PermissionManager.hasLocationPermission(currentActivity) &&
                    PermissionManager.hasBluetoothConnectPermission(currentActivity)
                ) {
                    result.success(
                        mapOf(
                            "location" to true,
                            "bluetoothConnect" to true,
                            "fineLocation" to PermissionManager.hasPermission(
                                currentActivity,
                                android.Manifest.permission.ACCESS_FINE_LOCATION
                            )
                        )
                    )
                    return
                }
                pendingPermissionResult = result
                PermissionManager.requestStartupPermissions(currentActivity)
            }
            "startNavigation" -> {
                val currentActivity = activity
                if (currentActivity == null) {
                    result.error("NO_ACTIVITY", "Activity unavailable", null)
                    return
                }
                if (!PermissionManager.hasLocationPermission(currentActivity)) {
                    result.error(
                        "NAVIGATION_PERMISSION",
                        "Location permission is required for navigation",
                        null
                    )
                    return
                }
                val args = call.arguments as? Map<*, *>
                val latitude = (args?.get("latitude") as? Number)?.toDouble()
                val longitude = (args?.get("longitude") as? Number)?.toDouble()

                if (latitude == null || longitude == null ||
                    !latitude.isFinite() || !longitude.isFinite() ||
                    latitude !in -90.0..90.0 ||
                    longitude !in -180.0..180.0
                ) {
                    result.error("INVALID_DESTINATION", "Invalid destination coordinates", null)
                    return
                }
                val intent = Intent(currentActivity, NavigationService::class.java).apply {
                    action = NavigationService.ACTION_START
                    putExtra(NavigationService.EXTRA_DEST_LAT, latitude)
                    putExtra(NavigationService.EXTRA_DEST_LON, longitude)
                }

                try {
                    ContextCompat.startForegroundService(currentActivity, intent)
                    result.success(null)
                } catch (e: SecurityException) {
                    result.error("NAVIGATION_PERMISSION", e.message, null)
                } catch (e: Exception) {
                    result.error("NAVIGATION_START_FAILED", e.message, null)
                }
            }
            "stopNavigation" -> {
                val currentActivity = activity
                if (currentActivity == null) {
                    result.error("NO_ACTIVITY", "Activity unavailable", null)
                    return
                }
                currentActivity.stopService(Intent(currentActivity, NavigationService::class.java))
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    private fun disassociateOldDevices() {
        Log.i("BlePlugin", "Deleting old associations")
        BleConnectionManager.disconnectBluetooth()
        val deviceManager = activity?.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
                            ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            for (info in deviceManager.myAssociations) {
                deviceManager.disassociate(info.id)
                Log.i("BlePlugin", "Cleared association id=${info.id} mac=${info.deviceMacAddress}")
            }
        } else {
            val associations = deviceManager.associations ?: return
            for (address in associations) {
                deviceManager.disassociate(address)
                Log.i("BlePlugin", "Cleared association $address")
            }
        }
    }

    private fun launchCompanionPicker() {
        Log.i("Plugin", "Selecting new device")
        val ctx = activity ?: run {
            pendingResult?.error("NO_ACTIVITY", "Activity unavailable", null)
            pendingResult = null
            return
        }
        val manager = ctx.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
            ?: run {
                pendingResult?.error("NO_CDM", "CompanionDeviceManager unavailable", null)
                pendingResult = null
                return
            }
        val filter = BluetoothLeDeviceFilter.Builder().build()
        val request = AssociationRequest.Builder()
            .setDeviceProfile(AssociationRequest.DEVICE_PROFILE_WATCH)
            .addDeviceFilter(filter)
            .setSingleDevice(false)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.associate(request, ctx.mainExecutor, object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) {
                    launchIntentSender(intentSender)
                }
                override fun onFailure(error: CharSequence?) {
                    Log.e("BlePlugin", "Error : " + error.toString())
                    pendingResult?.error("ASSOCIATION_ERROR", error?.toString(), null)
                    pendingResult = null
                }
            })
        } else {
            manager.associate(request, object : CompanionDeviceManager.Callback() {
                override fun onDeviceFound(launcher: android.content.IntentSender) {
                    launchIntentSender(launcher)
                }
                override fun onFailure(error: CharSequence?) {
                    Log.e("BlePlugin", "Error : " + error.toString())
                    pendingResult?.error("ASSOCIATION_ERROR", error?.toString(), null)
                    pendingResult = null
                }
            }, null)
        }
    }

    private fun launchIntentSender(intentSender: IntentSender) {
        val currentActivity = activity
        if (currentActivity == null) {
            pendingResult?.error("NO_ACTIVITY", "Activity unavailable", null)
            pendingResult = null
            return
        }
        try {
            currentActivity.startIntentSenderForResult(
                intentSender, COMPANION_REQ_CODE, null, 0, 0, 0
            )
        } catch (e: IntentSender.SendIntentException) {
            Log.e("BlePlugin", "Failed to launch companion picker", e)
            pendingResult?.error("ASSOCIATION_ERROR", e.message, null)
            pendingResult = null
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode == COMPANION_REQ_CODE) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                var device: BluetoothDevice? = null
                var macAddress: String? = null

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val info = data.getParcelableExtra(
                        CompanionDeviceManager.EXTRA_ASSOCIATION,
                        android.companion.AssociationInfo::class.java
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        device = info?.associatedDevice?.bleDevice?.device
                            ?: info?.associatedDevice?.bluetoothDevice
                    }
                    macAddress = device?.address
                        ?: info?.deviceMacAddress?.toString()?.uppercase(Locale.ROOT)
                } else {
                    val extra: Parcelable? = data.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE)
                    device = when (extra) {
                        is ScanResult -> extra.device
                        is BluetoothDevice -> extra
                        else -> null
                    }
                    macAddress = device?.address
                }

                if (macAddress != null) {
                    pendingResult?.success(macAddress)
                    Log.i("BlePlugin", "Associated device: $macAddress")
                    val ctx = activity
                    if (ctx != null) {
                        if (device != null) {
                            BleConnectionManager.connect(ctx, device)
                        } else {
                            BleConnectionManager.connect(ctx, macAddress)
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val deviceManager = activity?.getSystemService(CompanionDeviceManager::class.java)
                        deviceManager?.startObservingDevicePresence(macAddress)
                    }
                } else {
                    pendingResult?.error("NULL_DEVICE", "Failed to parse hardware device details", null)
                }
            } else {
                pendingResult?.error("CANCELLED", "User rejected association request", null)
            }
            pendingResult = null
            return true
        }
        return false
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ): Boolean {
        if (requestCode != PermissionManager.REQUEST_CODE) {
            return false
        }

        val currentActivity = activity
        if (currentActivity == null) {
            pendingPermissionResult?.error("NO_ACTIVITY", "Activity unavailable", null)
            pendingPermissionResult = null
            return true
        }
        pendingPermissionResult?.success(
            mapOf(
                "location" to PermissionManager.hasLocationPermission(currentActivity),
                "fineLocation" to PermissionManager.hasPermission(
                    currentActivity,
                    android.Manifest.permission.ACCESS_FINE_LOCATION
                ),
                "bluetoothConnect" to PermissionManager.hasBluetoothConnectPermission(currentActivity)
            )
        )
        pendingPermissionResult = null
        return true
    }

    private fun attachActivity(binding: ActivityPluginBinding) {
        detachActivityListeners()
        activityBinding = binding
        activity = binding.activity
        binding.addActivityResultListener(this)
        binding.addRequestPermissionsResultListener(this)
    }

    private fun detachActivityListeners() {
        activityBinding?.removeActivityResultListener(this)
        activityBinding?.removeRequestPermissionsResultListener(this)
        activityBinding = null
        activity = null
    }

    override fun onAttachedToActivity(b: ActivityPluginBinding) {
        attachActivity(b)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        detachActivityListeners()
    }

    override fun onReattachedToActivityForConfigChanges(b: ActivityPluginBinding) {
        attachActivity(b)
    }

    override fun onDetachedFromActivity() {
        pendingResult?.error(
            "NO_ACTIVITY",
            "Activity detached during companion association",
            null
        )
        pendingResult = null
        pendingPermissionResult?.error(
            "NO_ACTIVITY",
            "Activity detached during permission request",
            null
        )
        pendingPermissionResult = null
        detachActivityListeners()
    }


    override fun onListen(a: Any?, e: EventChannel.EventSink?) { eventSink = e }
    override fun onCancel(a: Any?) { eventSink = null }
    override fun onDetachedFromEngine(b: FlutterPlugin.FlutterPluginBinding) {
        methodChannel.setMethodCallHandler(null)
        eventChannel.setStreamHandler(null)
    }
}
