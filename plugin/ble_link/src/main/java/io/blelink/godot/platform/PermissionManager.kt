package io.blelink.godot

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings

@SuppressLint("MissingPermission")
internal class PermissionManager(private val context: Context, private val activityProvider: () -> Activity?,
    private val handler: Handler, private val statusEvent: (String) -> Unit, private val errorEvent: (String) -> Unit) {
    private val activity get() = activityProvider()
    private fun onUi(block: () -> Unit) {
        val activity = activity
        if (activity != null) activity.runOnUiThread { block() } else handler.post { block() }
    }

    fun manager() = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    fun adapter(): BluetoothAdapter? = manager()?.adapter

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        ) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun missingPermissions() =
        requiredPermissions().filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    private fun locationEnabled(): Boolean {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) manager.isLocationEnabled
        else @Suppress("DEPRECATION") Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) != 0
    }

    private fun continuePrepare(askPermissions: Boolean) {
        val activity = activity
        val adapter = adapter()
        if (activity == null || adapter == null) {
            statusEvent(getStatus())
            return
        }
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            if (askPermissions) activity.requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
            else statusEvent("permission_denied")
            return
        }
        if (!adapter.isEnabled) {
            try {
                @Suppress("DEPRECATION")
                activity.startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE)
                return
            } catch (e: Exception) {
                // Some devices have no such dialog; report the status as it is.
            }
        }
        statusEvent(getStatus())
    }

    fun getStatus(): String {
        val adapter = adapter() ?: return "unsupported"
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return "unsupported"
        if (missingPermissions().isNotEmpty()) return "permission_needed"
        if (!(try { adapter.isEnabled } catch (_: SecurityException) { return "permission_needed" })) return "bluetooth_off"
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R && !locationEnabled()) return "location_off"
        return "ready"
    }

    /** Asks for missing permissions, then to switch Bluetooth on; ends with a "status" event. */
    fun prepare() {
        onUi { continuePrepare(askPermissions = true) }
    }

    /** Opens system settings: "app" (this app's permissions), "location" or "bluetooth". */
    fun openSettings(page: String) {
        val intent = when (page) {
            "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        }
        onUi {
            try {
                (activity ?: return@onUi).startActivity(intent)
            } catch (e: Exception) {
                errorEvent("settings_unavailable")
            }
        }
    }

    fun onMainRequestPermissionsResult(requestCode: Int, permissions: Array<String>?, grantResults: IntArray?) {
        if (requestCode == REQ_PERMISSIONS) onUi { continuePrepare(askPermissions = false) }
    }

    fun onMainActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQ_ENABLE) return
        if (resultCode != Activity.RESULT_OK) {
            statusEvent(getStatus())
            return
        }
        // The adapter reports ON a moment after the system dialog closes.
        val until = SystemClock.elapsedRealtime() + 3000
        fun check() {
            if ((try { adapter()?.isEnabled } catch (_: SecurityException) { false }) == true || SystemClock.elapsedRealtime() > until) statusEvent(getStatus())
            else handler.postDelayed({ check() }, 100)
        }
        handler.post { check() }
    }

}
