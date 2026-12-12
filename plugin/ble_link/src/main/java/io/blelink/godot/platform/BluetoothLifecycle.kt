package io.blelink.godot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler

@SuppressLint("MissingPermission")
internal class BluetoothLifecycle(private val context: Context, private val handler: Handler,
    private val missingPermissions: () -> List<String>, private val post: (() -> Unit) -> Unit,
    private val lose: (String) -> Unit) {
    private var generation = 0L
    private var stateReceiver: BroadcastReceiver? = null
    private var permissionCheck: Runnable? = null
    fun start() { stop(); watchAdapter(); watchPermissions(generation) }
    fun stop() {
        generation++
        permissionCheck?.let { handler.removeCallbacks(it) }; permissionCheck = null
        stateReceiver?.let { try { context.unregisterReceiver(it) } catch (_: IllegalArgumentException) {} catch (_: SecurityException) {} }
        stateReceiver = null
    }
    private fun watchPermissions(current: Long) {
        val task = Runnable {
            if (current == generation) {
                val missing = try { missingPermissions().isNotEmpty() } catch (_: SecurityException) { true }
                if (missing) lose("permission_revoked") else watchPermissions(current)
            }
        }
        permissionCheck = task
        handler.postDelayed(task, 2000)
    }

    private fun watchAdapter() {
        val current = generation
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val state = intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                    post { if (current == generation) lose("bluetooth_off") }
                }
            }
        }
        context.registerReceiver(receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        stateReceiver = receiver
    }

}
