package io.blelink.godot

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import java.util.UUID

@SuppressLint("MissingPermission")
internal class BlePeripheral(private val context: Context, private val manager: () -> BluetoothManager?,
    private val post: (() -> Unit) -> Unit, private val canClaim: () -> Boolean,
    private val onAvailable: () -> Unit, private val onClaim: (Int) -> Unit,
    private val onMtu: (Int) -> Unit, private val onFrame: (ByteArray) -> Unit,
    private val onComplete: (Int) -> Unit, private val onUnavailable: (String) -> Unit,
    private val onLost: (String) -> Unit) : FrameTransport {
    private var server: BluetoothGattServer? = null
    private var serverTx: BluetoothGattCharacteristic? = null
    private var serverDevice: BluetoothDevice? = null
    private val hostMtu = HashMap<String, Int>()
    private val subscriptions = HashSet<String>()
    private var generation = 0L
    fun openServer(serviceUuid: UUID) {
        close()
        val current = generation
        val callback = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
                post {
                    if (current != generation || server == null || !canClaim()) return@post
                    if (status == BluetoothGatt.GATT_SUCCESS) onAvailable() else onUnavailable("server_failed_$status")
                }
            }

            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                post { if (current == generation) hostConnection(device, status, newState) }
            }

            override fun onMtuChanged(device: BluetoothDevice, value: Int) {
                post {
                    if (current != generation) return@post
                    if (hostMtu.size < 128 || device.address in hostMtu) hostMtu[device.address] = value.coerceIn(23, 517)
                    if (device == serverDevice) onMtu(value.coerceIn(23, 517))
                }
            }

            override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
                preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
                val requested = value?.copyOf()
                post {
                    if (current != generation) return@post
                    val valid = responseNeeded && descriptor.uuid == CCCD_UUID && !preparedWrite && offset == 0 &&
                        (requested?.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE) == true ||
                         requested?.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) == true) &&
                        (serverDevice == device || (serverDevice == null && canClaim())) &&
                        (requested?.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) == true || subscriptions.size < MAX_GATT_CANDIDATES || device.address in subscriptions)
                    val responded = responseNeeded && server?.sendResponse(device, requestId,
                        if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, 0, null) == true
                    if (valid && responded) {
                        if (requested!!.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)) subscriptions.add(device.address)
                        else subscriptions.remove(device.address)
                        if (device == serverDevice && device.address !in subscriptions) onLost("subscription_disabled")
                    } else if (valid && device == serverDevice) onLost("descriptor_response_failed")
                }
            }

            override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
                post {
                    if (current != generation) return@post
                    val value = if (device.address in subscriptions) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    val valid = descriptor.uuid == CCCD_UUID && offset in 0..value.size
                    server?.sendResponse(device, requestId, if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, offset, if (valid) value.copyOfRange(offset, value.size) else null)
                }
            }

            override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
                preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
                val frame = value?.copyOf()
                post {
                    if (current != generation) return@post
                    val valid = characteristic.uuid == RX_UUID && !preparedWrite && offset == 0 && responseNeeded &&
                        frame != null && frame.size in FrameCodec.HEADER..minOf((hostMtu[device.address] ?: 23) - 3, 512) && device.address in subscriptions &&
                        (device == serverDevice || (serverDevice == null && canClaim() && FrameCodec.firstHello(frame)))
                    val responded = if (responseNeeded) server?.sendResponse(device, requestId, if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, 0, null) == true else false
                    if (valid && responded) hostReceive(device, frame!!)
                    else if (valid && device == serverDevice) onLost("write_response_failed")
                }
            }

            override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
                post { if (current == generation) server?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null) }
            }

            override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
                post { if (current == generation) server?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null) }
            }

            override fun onNotificationSent(device: BluetoothDevice, status: Int) {
                post {
                    if (current != generation || device != serverDevice) return@post
                    onComplete(status)
                }
            }
        }
        val opened = manager()?.openGattServer(context, callback) ?: return onUnavailable("server_failed")
        val service = BluetoothGattService(serviceUuid, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val rx = BluetoothGattCharacteristic(RX_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE)
        val tx = BluetoothGattCharacteristic(TX_UUID, BluetoothGattCharacteristic.PROPERTY_INDICATE, BluetoothGattCharacteristic.PERMISSION_READ)
        tx.addDescriptor(BluetoothGattDescriptor(CCCD_UUID, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(rx)
        service.addCharacteristic(tx)
        server = opened
        serverTx = tx
        if (!opened.addService(service)) onUnavailable("server_failed")
    }

    private fun hostConnection(device: BluetoothDevice, status: Int, newState: Int) {
        if (newState != BluetoothProfile.STATE_DISCONNECTED && status == BluetoothGatt.GATT_SUCCESS) return
        hostMtu.remove(device.address)
        subscriptions.remove(device.address)
        if (device == serverDevice) onLost(if (status == BluetoothGatt.GATT_SUCCESS) "peer_left" else "connect_failed_$status")
    }

    private fun hostReceive(device: BluetoothDevice, frame: ByteArray) {
        if (serverDevice == null) {
            if (!FrameCodec.firstHello(frame) || !canClaim()) return
            serverDevice = device
            // GATT connection callbacks also report unrelated accessories. Only
            // restrict this service's subscriptions; do not disconnect other devices.
            subscriptions.retainAll(setOf(device.address))
            onClaim(hostMtu[device.address] ?: 23)
        } else if (device != serverDevice) return
        onFrame(frame)
    }
    override fun submit(frame: ByteArray): Boolean {
        val s = server ?: return false
        val device = serverDevice ?: return false
        val tx = serverTx ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            s.notifyCharacteristicChanged(device, tx, true, frame) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            tx.value = frame
            @Suppress("DEPRECATION")
            s.notifyCharacteristicChanged(device, tx, true)
        }
    }

    fun close() {
        generation++
        val old = server
        val device = serverDevice
        server = null; serverTx = null; serverDevice = null
        hostMtu.clear(); subscriptions.clear()
        old?.let { s ->
            device?.let { try { s.cancelConnection(it) } catch (_: Exception) {} }
            try { s.clearServices() } catch (_: Exception) {}
            try { s.close() } catch (_: Exception) {}
        }
    }
}
