package com.redmibtgamepad

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class MainActivity : Activity(), SensorEventListener {
    companion object {
        private const val DEFAULT_PORT = 26760
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private lateinit var webView: WebView
    private lateinit var sensorManager: SensorManager
    private var gyroSensor: Sensor? = null

    @Volatile private var output: OutputStream? = null
    @Volatile private var activeConnection: Closeable? = null
    @Volatile private var connectionStatus = "Disconnected"
    @Volatile private var gyroEnabled = false
    @Volatile private var gyroSensitivity = 1.0f

    private val writeLock = Any()
    private var lastSensorTimestamp = 0L
    private var gyroAngle = 0.0f
    @Volatile private var gyroInverted = false
    private var lastGyroSend = 0L

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        webView = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(10, 13, 20))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(ControllerBridge(), "Android")
        }
        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")
    }

    private fun setStatus(message: String) {
        connectionStatus = message
        runOnUiThread {
            if (::webView.isInitialized) {
                val safe = JSONObject.quote(message)
                webView.evaluateJavascript("window.onNativeStatus && window.onNativeStatus($safe)", null)
            }
        }
    }

    private fun closeConnection() {
        synchronized(writeLock) {
            output = null
            try { activeConnection?.close() } catch (_: Exception) {}
            activeConnection = null
        }
        setStatus("Disconnected")
    }

    private fun activateConnection(
        closeable: Closeable,
        input: InputStream,
        outputStream: OutputStream,
        pin: String,
        label: String
    ) {
        synchronized(writeLock) {
            try { activeConnection?.close() } catch (_: Exception) {}
            activeConnection = closeable
            output = outputStream
        }
        sendLine("AUTH|${pin.trim()}")
        setStatus("$label connected. Checking pairing code…")

        thread(name = "controller-reader") {
            try {
                val reader = BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("OK|") -> setStatus("$label ready")
                        line.startsWith("ERR|") -> setStatus(line.substringAfter('|'))
                        line.startsWith("INFO|") -> setStatus(line.substringAfter('|'))
                    }
                }
            } catch (e: Exception) {
                if (activeConnection === closeable) setStatus("Connection ended: ${e.message ?: "disconnected"}")
            } finally {
                val endedUnexpectedly = synchronized(writeLock) {
                    if (activeConnection === closeable) {
                        output = null
                        activeConnection = null
                        true
                    } else {
                        false
                    }
                }
                try { closeable.close() } catch (_: Exception) {}
                if (endedUnexpectedly) setStatus("Connection ended: remote host closed the connection.")
            }
        }
    }

    private fun sendLine(value: String) {
        if (value.length > 160 || value.contains('\n') || value.contains('\r')) return
        val bytes = (value + "\n").toByteArray(StandardCharsets.UTF_8)
        synchronized(writeLock) {
            try {
                output?.write(bytes)
                output?.flush()
            } catch (e: Exception) {
                setStatus("Send failed: ${e.message ?: "connection lost"}")
            }
        }
    }

    private fun connectWifi(host: String, port: Int, pin: String) {
        val targetHost = host.trim()
        val targetPort = port.coerceIn(1, 65535)
        if (targetHost.isBlank() || pin.trim().isBlank()) {
            setStatus("Enter the Windows PC address and pairing code.")
            return
        }
        closeConnection()
        setStatus("Connecting to $targetHost:$targetPort…")
        thread(name = "controller-wifi-connect") {
            try {
                val socket = Socket()
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(targetHost, targetPort), 5000)
                activateConnection(socket, socket.getInputStream(), socket.getOutputStream(), pin, "Network")
            } catch (e: Exception) {
                setStatus("Network connection failed: ${e.message ?: "check IP and firewall"}")
            }
        }
    }

    private fun connectBluetooth(device: BluetoothDevice, pin: String) {
        closeConnection()
        setStatus("Connecting to ${device.name ?: "Windows PC"} over Bluetooth…")
        thread(name = "controller-bluetooth-connect") {
            var socket: BluetoothSocket? = null
            try {
                socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                socket.connect()
                activateConnection(socket, socket.inputStream, socket.outputStream, pin, "Bluetooth SPP")
            } catch (e: Exception) {
                try { socket?.close() } catch (_: Exception) {}
                setStatus("Bluetooth failed: ${e.message ?: "check the incoming COM port"}")
            }
        }
    }

    private inner class ControllerBridge {
        @JavascriptInterface
        fun connectWifi(host: String, port: Int, pin: String) {
            this@MainActivity.connectWifi(host, port, pin)
        }

        @JavascriptInterface
        fun chooseBluetooth(pin: String) {
            runOnUiThread {
                val adapter = BluetoothAdapter.getDefaultAdapter()
                if (adapter == null) {
                    setStatus("This phone has no Bluetooth adapter.")
                    return@runOnUiThread
                }
                if (!adapter.isEnabled) {
                    setStatus("Turn on Bluetooth in Android Settings first.")
                    return@runOnUiThread
                }
                val devices = try {
                    adapter.bondedDevices.toList().sortedBy { it.name ?: it.address }
                } catch (e: SecurityException) {
                    emptyList()
                }
                if (devices.isEmpty()) {
                    setStatus("Pair the PC with the phone in Android Bluetooth settings first.")
                    return@runOnUiThread
                }
                val labels = devices.map { "${it.name ?: "Bluetooth device"}  •  ${it.address}" }.toTypedArray()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Select paired Windows PC")
                    .setItems(labels) { _, index ->
                        val selected = devices[index]
                        val address = JSONObject.quote(selected.address)
                        runOnUiThread { webView.evaluateJavascript("window.onBluetoothChosen && window.onBluetoothChosen($address)", null) }
                        this@MainActivity.connectBluetooth(selected, pin)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }

        @JavascriptInterface
        fun connectBluetoothSaved(address: String, pin: String) {
            val adapter = BluetoothAdapter.getDefaultAdapter()
            if (adapter == null) {
                setStatus("Bluetooth adapter unavailable.")
                return
            }
            thread(name = "controller-bluetooth-auto") {
                try {
                    val device = adapter.bondedDevices.firstOrNull { it.address.equals(address, ignoreCase = true) }
                    if (device == null) setStatus("Saved Bluetooth PC is no longer paired.")
                    else this@MainActivity.connectBluetooth(device, pin)
                } catch (e: Exception) {
                    setStatus("Bluetooth auto-connect failed: ${e.message ?: "check pairing"}")
                }
            }
        }

        @JavascriptInterface
        fun setGyroInverted(inverted: Boolean) {
            gyroInverted = inverted
        }

        @JavascriptInterface
        fun setKeepAwake(enabled: Boolean) {
            runOnUiThread {
                if (enabled) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        @JavascriptInterface
        fun vibrate(durationMs: Int) {
            try {
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                val duration = durationMs.coerceIn(8, 80).toLong()
                if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
                else @Suppress("DEPRECATION") vibrator.vibrate(duration)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun send(packet: String) {
            sendLine(packet)
        }

        @JavascriptInterface
        fun disconnect() {
            closeConnection()
        }

        @JavascriptInterface
        fun setGyroEnabled(enabled: Boolean, sensitivity: Float) {
            gyroSensitivity = sensitivity.coerceIn(0.1f, 3.0f)
            gyroEnabled = enabled
            lastSensorTimestamp = 0L
            gyroAngle = 0f
            if (enabled) {
                val sensor = gyroSensor
                if (sensor == null) {
                    gyroEnabled = false
                    setStatus("Gyroscope sensor not available on this phone.")
                    return
                }
                sensorManager.registerListener(this@MainActivity, sensor, SensorManager.SENSOR_DELAY_GAME)
                setStatus("Gyroscope steering enabled.")
            } else {
                sensorManager.unregisterListener(this@MainActivity)
                sendLine("W|128")
                setStatus("Gyroscope steering disabled.")
            }
        }

        @JavascriptInterface
        fun centerSteering() {
            gyroAngle = 0f
            sendLine("W|128")
            runOnUiThread {
                if (::webView.isInitialized) webView.evaluateJavascript("window.setGyroAngle && window.setGyroAngle(128)", null)
            }
        }

        @JavascriptInterface
        fun getStatus(): String = connectionStatus

        @JavascriptInterface
        fun getBluetoothDevices(): String {
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return "[]"
            val array = JSONArray()
            try {
                adapter.bondedDevices.forEach { device ->
                    array.put(JSONObject().put("name", device.name ?: "Bluetooth device").put("address", device.address))
                }
            } catch (_: Exception) {}
            return array.toString()
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!gyroEnabled || event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        if (lastSensorTimestamp == 0L) {
            lastSensorTimestamp = event.timestamp
            return
        }
        val dt = ((event.timestamp - lastSensorTimestamp) / 1_000_000_000.0f).coerceIn(0f, 0.05f)
        lastSensorTimestamp = event.timestamp

        // Rotate the phone in its screen plane to steer. The Center button resets drift.
        gyroAngle = (gyroAngle + event.values[2] * dt * gyroSensitivity).coerceIn(-1.2f, 1.2f)
        val rawSteering = (128f + gyroAngle * 105f).roundToInt().coerceIn(0, 255)
        val steering = if (gyroInverted) 255 - rawSteering else rawSteering
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastGyroSend >= 16) {
            lastGyroSend = now
            sendLine("W|$steering")
            if (::webView.isInitialized) {
                runOnUiThread {
                    webView.evaluateJavascript("window.setGyroAngle && window.setGyroAngle($steering)", null)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onResume() {
        super.onResume()
        if (gyroEnabled) gyroSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        gyroEnabled = false
        sensorManager.unregisterListener(this)
        closeConnection()
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("Android")
            webView.destroy()
        }
        super.onDestroy()
    }
}
