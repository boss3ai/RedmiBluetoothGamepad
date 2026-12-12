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
import android.view.Surface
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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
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
    private var rotationSensor: Sensor? = null
    private var gyroSensor: Sensor? = null
    private val trustPrefs by lazy { getSharedPreferences("controller_trust", Context.MODE_PRIVATE) }

    @Volatile private var output: OutputStream? = null
    @Volatile private var activeConnection: Closeable? = null
    @Volatile private var connectionStatus = "Disconnected"
    @Volatile private var gyroEnabled = false
    @Volatile private var gyroSensitivity = 1.0f
    @Volatile private var motionMode = "steer"

    private val writeLock = Any()
    private var lastSensorTimestamp = 0L
    private var gyroAngle = 0.0f
    private var baselineRoll: Float? = null
    @Volatile private var gyroInverted = false
    private var lastGyroSend = 0L
    private var gyroMouseCarryX = 0f
    private var gyroMouseCarryY = 0f

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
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
        label: String
    ) {
        synchronized(writeLock) {
            try { activeConnection?.close() } catch (_: Exception) {}
            activeConnection = closeable
            output = outputStream
        }
        sendLine("HELLO|${deviceIdentity()}|${deviceToken()}")
        setStatus("$label connected. Waiting for Windows approval if this is a new phone…")

        thread(name = "controller-reader") {
            try {
                val reader = BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("OK|TOKEN|") -> {
                            trustPrefs.edit().putString("device_token", line.substringAfter("OK|TOKEN|")).apply()
                            setStatus("$label ready")
                        }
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

    private fun deviceIdentity(): String {
        var id = trustPrefs.getString("device_id", null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString().replace("-", "")
            trustPrefs.edit().putString("device_id", id).apply()
        }
        return id
    }

    private fun deviceToken(): String = trustPrefs.getString("device_token", "") ?: ""

    private fun connectWifi(host: String, port: Int) {
        val targetHost = host.trim()
        val targetPort = port.coerceIn(1, 65535)
        closeConnection()
        if (targetHost.isBlank()) {
            discoverPcAndConnect(targetPort)
            return
        }
        setStatus("Connecting to $targetHost:$targetPort…")
        thread(name = "controller-wifi-connect") {
            try {
                val socket = Socket()
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(targetHost, targetPort), 5000)
                activateConnection(socket, socket.getInputStream(), socket.getOutputStream(), "Network")
            } catch (e: Exception) {
                setStatus("Network connection failed: ${e.message ?: "check IP and firewall"}")
            }
        }
    }

    private fun discoverPcAndConnect(defaultPort: Int) {
        setStatus("Searching for the Windows PC on this network…")
        thread(name = "controller-pc-discovery") {
            var foundHost: String? = null
            var foundPort = defaultPort
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.soTimeout = 1800
                    val request = "REDMI_GAMEPAD_DISCOVER".toByteArray(StandardCharsets.UTF_8)
                    socket.send(DatagramPacket(request, request.size, InetAddress.getByName("255.255.255.255"), 26761))
                    val buffer = ByteArray(512)
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val response = String(packet.data, 0, packet.length, StandardCharsets.UTF_8).trim()
                    if (response.startsWith("REDMI_GAMEPAD|")) {
                        foundHost = packet.address.hostAddress
                        foundPort = response.substringAfter('|').toIntOrNull()?.coerceIn(1, 65535) ?: defaultPort
                    }
                }
            } catch (_: Exception) {
                // A manually entered PC address remains available as a fallback.
            }
            if (foundHost.isNullOrBlank()) {
                setStatus("PC not found. Check Wi-Fi / USB tethering, or enter the PC IP manually.")
            } else {
                val hostFound = foundHost!!
                val portFound = foundPort
                runOnUiThread {
                    if (::webView.isInitialized) {
                        val safeHost = JSONObject.quote(hostFound)
                        webView.evaluateJavascript("window.onPcDiscovered && window.onPcDiscovered($safeHost,$portFound)", null)
                    }
                }
                connectWifi(hostFound, portFound)
            }
        }
    }

    private fun connectBluetooth(device: BluetoothDevice) {
        closeConnection()
        setStatus("Connecting to ${device.name ?: "Windows PC"} over Bluetooth SPP…")
        thread(name = "controller-bluetooth-connect") {
            val adapter = BluetoothAdapter.getDefaultAdapter()
            val candidates = ArrayList<BluetoothSocket>()
            var connected: BluetoothSocket? = null
            var lastError: Exception? = null
            try {
                try { adapter?.cancelDiscovery() } catch (_: Exception) {}
                try { candidates.add(device.createRfcommSocketToServiceRecord(SPP_UUID)) } catch (e: Exception) { lastError = e }
                try { candidates.add(device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)) } catch (e: Exception) { lastError = e }
                try {
                    val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    (method.invoke(device, 1) as? BluetoothSocket)?.let { candidates.add(it) }
                } catch (_: Exception) {}
                for (candidate in candidates) {
                    try {
                        try { adapter?.cancelDiscovery() } catch (_: Exception) {}
                        candidate.connect()
                        connected = candidate
                        break
                    } catch (e: Exception) {
                        lastError = e
                        try { candidate.close() } catch (_: Exception) {}
                    }
                }
                val socket = connected ?: throw (lastError ?: IllegalStateException("No Bluetooth SPP connection method succeeded"))
                activateConnection(socket, socket.inputStream, socket.outputStream, "Bluetooth SPP")
            } catch (e: Exception) {
                candidates.forEach { try { it.close() } catch (_: Exception) {} }
                setStatus("Bluetooth failed: ${e.message ?: "enable an Incoming Bluetooth COM port in Windows"}")
            }
        }
    }

    private inner class ControllerBridge {
        @JavascriptInterface
        fun connectWifi(host: String, port: Int) {
            this@MainActivity.connectWifi(host, port)
        }

        @JavascriptInterface
        fun chooseBluetooth() {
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
                        this@MainActivity.connectBluetooth(selected)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }

        @JavascriptInterface
        fun connectBluetoothSaved(address: String) {
            val adapter = BluetoothAdapter.getDefaultAdapter()
            if (adapter == null) {
                setStatus("Bluetooth adapter unavailable.")
                return
            }
            thread(name = "controller-bluetooth-auto") {
                try {
                    val device = adapter.bondedDevices.firstOrNull { it.address.equals(address, ignoreCase = true) }
                    if (device == null) setStatus("Saved Bluetooth PC is no longer paired.")
                    else this@MainActivity.connectBluetooth(device)
                } catch (e: Exception) {
                    setStatus("Bluetooth auto-connect failed: ${e.message ?: "check pairing"}")
                }
            }
        }

        @JavascriptInterface
        fun setMotionMode(mode: String) {
            motionMode = if (mode == "airmouse") "airmouse" else "steer"
            if (motionMode == "airmouse") sendLine("W|-1")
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
            gyroMouseCarryX = 0f
            gyroMouseCarryY = 0f
            if (enabled) {
                val sensor = if (motionMode == "airmouse") gyroSensor else (rotationSensor ?: gyroSensor)
                if (sensor == null) {
                    gyroEnabled = false
                    setStatus("Motion sensor not available on this phone.")
                    return
                }
                baselineRoll = null
                sensorManager.registerListener(this@MainActivity, sensor, SensorManager.SENSOR_DELAY_GAME)
                setStatus(if (motionMode == "airmouse") "Gyroscope air-mouse enabled." else "Tilt steering enabled.")
            } else {
                sensorManager.unregisterListener(this@MainActivity)
                sendLine("W|-1")
                setStatus("Motion controls disabled.")
            }
        }

        @JavascriptInterface
        fun centerSteering() = centerMotion()

        @JavascriptInterface
        fun centerMotion() {
            gyroAngle = 0f
            baselineRoll = null
            lastSensorTimestamp = 0L
            sendLine(if (motionMode == "airmouse") "W|-1" else "W|128")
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

    private fun screenAngularRates(values: FloatArray): Pair<Float, Float> {
        val rotation = windowManager.defaultDisplay.rotation
        val x = values[0]
        val y = values[1]
        return when (rotation) {
            Surface.ROTATION_90 -> Pair(y, -x)
            Surface.ROTATION_180 -> Pair(-x, -y)
            Surface.ROTATION_270 -> Pair(-y, x)
            else -> Pair(x, y)
        }
    }

    private fun wrapAngle(value: Float): Float {
        var v = value
        while (v > Math.PI) v -= (2f * Math.PI.toFloat())
        while (v < -Math.PI) v += (2f * Math.PI.toFloat())
        return v
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!gyroEnabled) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (motionMode == "airmouse") {
            if (event.sensor.type != Sensor.TYPE_GYROSCOPE) return
            if (lastSensorTimestamp == 0L) {
                lastSensorTimestamp = event.timestamp
                return
            }
            val dt = ((event.timestamp - lastSensorTimestamp) / 1_000_000_000.0f).coerceIn(0f, 0.05f)
            lastSensorTimestamp = event.timestamp
            val (screenX, screenY) = screenAngularRates(event.values)
            gyroMouseCarryX += screenY * dt * gyroSensitivity * 1550f
            gyroMouseCarryY += -screenX * dt * gyroSensitivity * 1550f
            val dx = gyroMouseCarryX.toInt().coerceIn(-127, 127)
            val dy = gyroMouseCarryY.toInt().coerceIn(-127, 127)
            if (dx != 0 || dy != 0) {
                gyroMouseCarryX -= dx
                gyroMouseCarryY -= dy
                if (now - lastGyroSend >= 8) {
                    lastGyroSend = now
                    sendLine("M|0|$dx|$dy|0")
                }
            }
            return
        }

        if (rotationSensor != null && event.sensor.type == rotationSensor?.type) {
            val matrix = FloatArray(9)
            val remapped = FloatArray(9)
            val orientation = FloatArray(3)
            SensorManager.getRotationMatrixFromVector(matrix, event.values)
            val rotation = windowManager.defaultDisplay.rotation
            when (rotation) {
                Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remapped)
                Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remapped)
                Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remapped)
                else -> System.arraycopy(matrix, 0, remapped, 0, matrix.size)
            }
            SensorManager.getOrientation(remapped, orientation)
            // The app is locked to landscape: pitch is the left/right rocking axis after remapping.
            val tilt = orientation[1]
            if (baselineRoll == null) {
                baselineRoll = tilt
                return
            }
            val relative = wrapAngle(tilt - (baselineRoll ?: tilt))
            gyroAngle = relative
            val raw = (128f + relative * gyroSensitivity * 195f).roundToInt().coerceIn(0, 255)
            val steering = if (gyroInverted) 255 - raw else raw
            if (now - lastGyroSend >= 12) {
                lastGyroSend = now
                sendLine("W|$steering")
                if (::webView.isInitialized) runOnUiThread {
                    webView.evaluateJavascript("window.setGyroAngle && window.setGyroAngle($steering)", null)
                }
            }
            return
        }

        // Fallback for devices that expose a gyroscope but no rotation-vector sensor.
        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            if (lastSensorTimestamp == 0L) {
                lastSensorTimestamp = event.timestamp
                return
            }
            val dt = ((event.timestamp - lastSensorTimestamp) / 1_000_000_000.0f).coerceIn(0f, 0.05f)
            lastSensorTimestamp = event.timestamp
            val (_, screenY) = screenAngularRates(event.values)
            gyroAngle = (gyroAngle + screenY * dt * gyroSensitivity).coerceIn(-1.2f, 1.2f)
            val raw = (128f + gyroAngle * 105f).roundToInt().coerceIn(0, 255)
            val steering = if (gyroInverted) 255 - raw else raw
            if (now - lastGyroSend >= 12) {
                lastGyroSend = now
                sendLine("W|$steering")
                if (::webView.isInitialized) runOnUiThread {
                    webView.evaluateJavascript("window.setGyroAngle && window.setGyroAngle($steering)", null)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onResume() {
        super.onResume()
        if (gyroEnabled) {
            val sensor = if (motionMode == "airmouse") gyroSensor else (rotationSensor ?: gyroSensor)
            sensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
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
