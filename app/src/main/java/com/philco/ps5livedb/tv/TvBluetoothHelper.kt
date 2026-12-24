package com.philco.ps5livedb.tv

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.InputDevice
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

object TvBluetoothHelper {
    const val REQ_BT_PERMS = 4012

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasPermissions(context: Context): Boolean =
        requiredPermissions().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    fun requestPermissions(activity: Activity) {
        val missing = requiredPermissions().filter { ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(activity, missing.toTypedArray(), REQ_BT_PERMS)
    }

    fun getConnectedHardwareGamepads(): List<String> {
        val names = mutableListOf<String>()
        for (id in InputDevice.getDeviceIds()) {
            val dev = InputDevice.getDevice(id) ?: continue
            val src = dev.sources
            if ((src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            ) {
                names.add(dev.name ?: "Gamepad #$id")
            }
        }
        return names
    }

    @SuppressLint("MissingPermission")
    fun listPairedBluetoothGamepads(context: Context): List<BluetoothDevice> {
        if (!hasPermissions(context)) return emptyList()
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = bm?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return adapter.bondedDevices.filter { dev ->
            val n = dev.name?.lowercase() ?: ""
            n.contains("dualsense") || n.contains("wireless controller") || n.contains("gamepad") || n.contains("gameuniverse") || n.contains("ps4") || n.contains("ps5")
        }
    }
}
