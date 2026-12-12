package io.blelink.godot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.*
import android.os.ParcelUuid
import java.util.UUID

@SuppressLint("MissingPermission")
internal class PeerDiscovery(private val adapter: () -> BluetoothAdapter?,
    private val post: (() -> Unit) -> Unit, private val seen: (ScanResult) -> Unit,
    private val fail: (String) -> Unit, private val hostUnavailable: (String) -> Unit) {
    private var scanCallback: ScanCallback? = null
    private var advertiseCallback: AdvertiseCallback? = null
    fun startScan(serviceUuid: UUID) {
        stopScan()
        val scanner = adapter()?.bluetoothLeScanner ?: return fail("scan_unavailable")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                post { if (scanCallback === this) seen(result) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                val batch = results.take(128)
                post { for (result in batch) { if (scanCallback !== this) break; seen(result) } }
            }

            override fun onScanFailed(errorCode: Int) {
                post { if (scanCallback === this) fail("scan_failed_$errorCode") }
            }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(serviceUuid)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(listOf(filter), settings, callback)
            scanCallback = callback
        } catch (e: SecurityException) {
            fail("permission_revoked")
        } catch (e: Exception) {
            fail("scan_failed")
        }
    }

    fun stopScan() {
        val callback = scanCallback ?: return
        scanCallback = null
        try { adapter()?.bluetoothLeScanner?.stopScan(callback) } catch (e: Exception) {}
    }

    fun startAdvertising(serviceUuid: UUID, token: Long, info: ByteArray) {
        stopAdvertising()
        val advertiser = adapter()?.bluetoothLeAdvertiser ?: return hostUnavailable("advertise_unsupported")
        val callback = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) {
                post { if (advertiseCallback === this) hostUnavailable("advertise_failed_$errorCode") }
            }
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(serviceUuid))
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()
        val tokenBytes = byteArrayOf((token shr 24).toByte(), (token shr 16).toByte(), (token shr 8).toByte(), token.toByte())
        val response = AdvertiseData.Builder()
            .addManufacturerData(COMPANY_ID, byteArrayOf(PROTOCOL) + tokenBytes + info)
            .setIncludeDeviceName(false)
            .build()
        try {
            advertiser.startAdvertising(settings, data, response, callback)
            advertiseCallback = callback
        } catch (e: SecurityException) {
            fail("permission_revoked")
        } catch (e: Exception) {
            hostUnavailable("advertise_failed")
        }
    }

    fun stopAdvertising() {
        val callback = advertiseCallback ?: return
        advertiseCallback = null
        try { adapter()?.bluetoothLeAdvertiser?.stopAdvertising(callback) } catch (e: Exception) {}
    }

}
