package com.example.mw_watch_companion.common

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.content.Context
import androidx.core.content.ContextCompat

object PermissionManager {

    const val REQUEST_CODE = 8999

    fun hasPermission(context: Context, permission: String): Boolean {
        if (permission == Manifest.permission.BLUETOOTH_CONNECT &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        ) {
            return true
        }

        return ContextCompat.checkSelfPermission(
            context,
            permission
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasLocationPermission(context: Context): Boolean {
        return hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return hasPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
    }

    fun requestStartupPermissions(activity: Activity) {
        val permissions = mutableListOf<String>()

        if (!hasLocationPermission(activity)) {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
            permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }

        if (!hasBluetoothConnectPermission(activity)) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }

        if (permissions.isNotEmpty()) {
            activity.requestPermissions(
                permissions.toTypedArray(),
                REQUEST_CODE
            )
        }
    }
}
