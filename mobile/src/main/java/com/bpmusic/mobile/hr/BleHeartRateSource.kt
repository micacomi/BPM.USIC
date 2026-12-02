package com.bpmusic.mobile.hr

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import java.util.UUID

/**
 * Standard Bluetooth Heart Rate Service, 0x180D. Works with Polar, Garmin,
 * Wahoo, Coospo and most cheap bands. No vendor SDK, no partner approval, no
 * app store politics. Build this first: it is the most reliable HR source you
 * will have, and it makes the app useful on day one to people with no supported
 * watch.
 */
class BleHeartRateSource(
    private val context: Context,
    private val deviceAddress: String,
) : HeartRateSource {

    override val id = "ble:$deviceAddress"
    override val displayName = "Bluetooth HR monitor"

    private val statusFlow = MutableStateFlow(SourceStatus.DISCONNECTED)
    override fun status(): Flow<SourceStatus> = statusFlow

    @SuppressLint("MissingPermission")
    override suspend fun isAvailable(): Boolean =
        BluetoothAdapter.getDefaultAdapter()?.isEnabled == true

    @SuppressLint("MissingPermission")
    override fun samples(): Flow<HeartRateSample> = callbackFlow {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null) {
            statusFlow.value = SourceStatus.UNAVAILABLE
            close()
            return@callbackFlow
        }
        statusFlow.value = SourceStatus.CONNECTING
        val device = adapter.getRemoteDevice(deviceAddress)

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> gatt.discoverServices()
                    BluetoothProfile.STATE_DISCONNECTED ->
                        statusFlow.value = SourceStatus.DISCONNECTED
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val characteristic = gatt.getService(HR_SERVICE)?.getCharacteristic(HR_MEASUREMENT)
                if (characteristic == null) {
                    statusFlow.value = SourceStatus.UNAVAILABLE
                    return
                }
                gatt.setCharacteristicNotification(characteristic, true)
                characteristic.getDescriptor(CCC_DESCRIPTOR)?.let { descriptor ->
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(descriptor)
                }
                statusFlow.value = SourceStatus.STREAMING
            }

            @Deprecated("Pre-API 33 callback, still needed for older devices")
            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
            ) {
                parse(characteristic.value)?.let { trySend(it) }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                parse(value)?.let { trySend(it) }
            }
        }

        val gatt = device.connectGatt(context, true, callback)
        awaitClose {
            gatt.disconnect()
            gatt.close()
            statusFlow.value = SourceStatus.DISCONNECTED
        }
    }

    /**
     * Spec layout: byte 0 is flags, bit 0 says whether the value is uint8 or
     * uint16. Assuming uint8 is the classic BLE heart rate bug, and it only
     * shows up on the straps that report above 255 or set the flag anyway.
     */
    private fun parse(data: ByteArray?): HeartRateSample? {
        if (data == null || data.isEmpty()) return null
        val flags = data[0].toInt()
        val isUint16 = (flags and 0x01) != 0
        val bpm = if (isUint16) {
            if (data.size < 3) return null
            (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
        } else {
            if (data.size < 2) return null
            data[1].toInt() and 0xFF
        }
        return HeartRateSample(bpm.toDouble(), System.currentTimeMillis(), accuracy = 3)
    }

    companion object {
        val HR_SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val HR_MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        val CCC_DESCRIPTOR: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
