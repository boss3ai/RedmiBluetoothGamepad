package com.redmibtgamepad

import android.bluetooth.*
import android.content.Context
import android.os.Build
import java.util.concurrent.Executor

class BluetoothHidController(private val context: Context, private val onStatus: (String) -> Unit) {
    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private var hid: BluetoothHidDevice? = null
    private var host: BluetoothDevice? = null
    private var registered = false

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, plugged: Boolean) {
            registered = plugged
            onStatus(if (plugged) "HID profile registered. Pair the PC with this phone." else "HID profile registration stopped.")
        }
        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> { host = device; onStatus("Connected to ${device.name ?: "Windows PC"}"); sendNeutral() }
                BluetoothProfile.STATE_DISCONNECTED -> { if (host?.address == device.address) host = null; onStatus("Disconnected") }
                BluetoothProfile.STATE_CONNECTING -> onStatus("Connecting…")
            }
        }
        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val data = when (id.toInt()) {
                1 -> HidReports.gamepad(0, 8, 128, 128, 128, 128)
                2 -> HidReports.mouse(0, 0, 0)
                3 -> HidReports.keyboard(0, intArrayOf())
                else -> byteArrayOf()
            }
            hid?.replyReport(device, type, id, data)
        }
        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {}
    }

    fun isBluetoothAvailable() = adapter != null

    fun start() {
        if (Build.VERSION.SDK_INT < 28) { onStatus("Android 9 (API 28) or newer is required."); return }
        val a = adapter
        if (a == null) { onStatus("This phone has no Bluetooth adapter."); return }
        if (!a.isEnabled) { onStatus("Turn on Bluetooth in Android Settings first."); return }
        onStatus("Checking Bluetooth HID peripheral support…")
        val ok = a.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                hid = proxy as BluetoothHidDevice
                val sdp = BluetoothHidDeviceAppSdpSettings("Redmi Gamepad", "Bluetooth gamepad, mouse and keyboard",
                    "Redmi Controller", BluetoothHidDevice.SUBCLASS1_COMBO, HidReports.descriptor)
                val accepted = hid?.registerApp(sdp, null, null, Executor { it.run() }, callback) ?: false
                onStatus(if (accepted) "HID registration requested. Waiting for confirmation…" else "HID registration rejected by Bluetooth stack.")
            }
            override fun onServiceDisconnected(profile: Int) { hid = null; registered = false; onStatus("Bluetooth HID service disconnected.") }
        }, BluetoothProfile.HID_DEVICE)
        if (!ok) onStatus("Could not open Bluetooth HID profile. This firmware may not support HID Device mode.")
    }

    fun pairedDevices(): List<BluetoothDevice> =
        try { adapter?.bondedDevices?.toList()?.sortedBy { it.name ?: it.address } ?: emptyList() }
        catch (_: SecurityException) { emptyList() }

    fun connect(device: BluetoothDevice) {
        if (!registered || hid == null) { onStatus("Tap Enable HID first, then connect."); return }
        host = device
        if (hid?.connect(device) != true) onStatus("Connection request failed. Pair from Windows Bluetooth settings first.")
    }
    fun sendGamepad(buttons: Int, hat: Int, x: Int = 128, y: Int = 128, rx: Int = 128, ry: Int = 128) =
        send(1, HidReports.gamepad(buttons, hat, x, y, rx, ry))
    fun sendMouse(buttons: Int, dx: Int, dy: Int, wheel: Int = 0) = send(2, HidReports.mouse(buttons, dx, dy, wheel))
    fun sendKey(modifiers: Int, keyCode: Int) =
        send(3, HidReports.keyboard(modifiers, if (keyCode == 0) intArrayOf() else intArrayOf(keyCode)))
    private fun send(id: Int, report: ByteArray) { host?.let { hid?.sendReport(it, id, report) } }
    private fun sendNeutral() = sendGamepad(0, 8)
    fun close() {
        try { hid?.unregisterApp(); adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid) } catch (_: Exception) {}
        hid = null; host = null; registered = false
    }
}