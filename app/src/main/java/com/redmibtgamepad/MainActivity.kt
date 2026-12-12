package com.redmibtgamepad

import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import kotlin.math.roundToInt

class MainActivity : Activity(), SensorEventListener {
    private lateinit var hid: BluetoothHidController
    private lateinit var status: TextView
    private lateinit var sensorManager: SensorManager
    private var gyro: Sensor? = null
    private var gyroEnabled = false
    private var steering = 128
    private var buttons = 0
    private var mode = "GAMEPAD"
    private var sensitivity = 1f
    private var lastSensorTimestamp = 0L
    private val bits = mapOf("A" to 0, "B" to 1, "X" to 2, "Y" to 3, "LB" to 4, "RB" to 5, "BACK" to 6, "START" to 7)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        hid = BluetoothHidController(this) { message -> runOnUiThread { if (::status.isInitialized) status.text = message } }
        buildUi()
    }

    private fun buildUi() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 10, 16, 10)
            setBackgroundColor(0xFF101318.toInt())
        }
        page.addView(TextView(this).apply {
            text = "REDMI  •  BLUETOOTH CONTROLLER"
            textSize = 20f; setTextColor(-1); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, 46))
        status = TextView(this).apply {
            text = "Ready. Enable HID to test Bluetooth peripheral support."
            textSize = 13f; setTextColor(0xFFB8C4D6.toInt()); gravity = Gravity.CENTER
        }
        page.addView(status, LinearLayout.LayoutParams(-1, 42))

        val connect = LinearLayout(this).apply { gravity = Gravity.CENTER }
        connect.addView(actionButton("ENABLE HID") { hid.start() })
        connect.addView(actionButton("PAIRED DEVICES") { showPairedDevices() })
        connect.addView(actionButton("PAIRING HELP") { showPairingHelp() })
        page.addView(connect)

        val modes = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf("GAMEPAD", "MOUSE", "KEYBOARD").forEach { name ->
            modes.addView(actionButton(name) { mode = name; renderControls() })
        }
        page.addView(modes)

        page.addView(TextView(this).apply {
            text = "Gyroscope steering sensitivity"
            setTextColor(0xFFB8C4D6.toInt()); gravity = Gravity.CENTER
        })
        val sensitivityBar = SeekBar(this).apply {
            max = 200; progress = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { sensitivity = p.coerceAtLeast(10) / 100f }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        page.addView(sensitivityBar)
        val gyroRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        gyroRow.addView(actionButton("CENTER STEERING") { steering = 128; sendSteering() })
        gyroRow.addView(actionButton("TOGGLE GYRO") {
            gyroEnabled = !gyroEnabled
            if (gyroEnabled && gyro != null) sensorManager.registerListener(this@MainActivity, gyro, SensorManager.SENSOR_DELAY_GAME)
            else sensorManager.unregisterListener(this@MainActivity)
            status.text = when { gyro == null -> "No gyroscope detected."; gyroEnabled -> "Gyroscope steering enabled."; else -> "Gyroscope steering disabled." }
        })
        page.addView(gyroRow)

        val controls = LinearLayout(this).apply {
            tag = "controller_controls"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        page.addView(controls, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
        renderControls()
    }

    private fun renderControls() {
        val root = findViewWithTag<LinearLayout>(window.decorView, "controller_controls") ?: return
        root.removeAllViews()
        when (mode) {
            "GAMEPAD" -> {
                val top = row()
                listOf("LB", "BACK", "START", "RB").forEach { name -> top.addView(holdButton(name) { down -> setButton(name, down) }) }
                root.addView(top)
                val middle = row()
                val dpad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                dpad.addView(holdButton("▲") { sendHat(if (it) 0 else 8) })
                val directions = row()
                directions.addView(holdButton("◀") { sendHat(if (it) 6 else 8) })
                directions.addView(holdButton("▼") { sendHat(if (it) 4 else 8) })
                directions.addView(holdButton("▶") { sendHat(if (it) 2 else 8) })
                dpad.addView(directions)
                middle.addView(dpad, LinearLayout.LayoutParams(0, -2, 1f))
                val face = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                face.addView(holdButton("Y") { setButton("Y", it) })
                val faceRow = row()
                faceRow.addView(holdButton("X") { setButton("X", it) })
                faceRow.addView(holdButton("B") { setButton("B", it) })
                face.addView(faceRow)
                face.addView(holdButton("A") { setButton("A", it) })
                middle.addView(face, LinearLayout.LayoutParams(0, -2, 1f))
                root.addView(middle)
                root.addView(TextView(this).apply {
                    text = "Tilt the phone to steer when Gyro is enabled."
                    setTextColor(0xFF9AA8BC.toInt()); gravity = Gravity.CENTER
                })
            }
            "MOUSE" -> {
                root.addView(TextView(this).apply { text = "Drag inside the touchpad to move the mouse"; setTextColor(-1); gravity = Gravity.CENTER })
                root.addView(TouchPad(this) { dx, dy -> hid.sendMouse(0, dx, dy) }, LinearLayout.LayoutParams(-1, 0, 1f))
                val actions = row()
                actions.addView(actionButton("LEFT CLICK") { hid.sendMouse(1, 0, 0); hid.sendMouse(0, 0, 0) })
                actions.addView(actionButton("RIGHT CLICK") { hid.sendMouse(2, 0, 0); hid.sendMouse(0, 0, 0) })
                actions.addView(actionButton("SCROLL UP") { hid.sendMouse(0, 0, 0, 1) })
                root.addView(actions)
            }
            else -> {
                root.addView(TextView(this).apply { text = "Keyboard shortcuts"; setTextColor(-1); gravity = Gravity.CENTER })
                val keys = listOf("W" to 0x1A, "A" to 0x04, "S" to 0x16, "D" to 0x07, "SPACE" to 0x2C, "ENTER" to 0x28, "ESC" to 0x29)
                keys.chunked(4).forEach { group ->
                    val r = row()
                    group.forEach { (label, code) -> r.addView(holdButton(label) { down -> hid.sendKey(0, if (down) code else 0) }) }
                    root.addView(r)
                }
            }
        }
    }

    private fun <T : View> findViewWithTag(parent: View, tag: String): T? {
        if (parent.tag == tag) return parent as? T
        if (parent is android.view.ViewGroup) for (i in 0 until parent.childCount) {
            val found = findViewWithTag<T>(parent.getChildAt(i), tag)
            if (found != null) return found
        }
        return null
    }

    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER }
    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label; textSize = 10f; setOnClickListener { action() }
    }
    private fun holdButton(label: String, action: (Boolean) -> Unit) = Button(this).apply {
        text = label; textSize = 15f; minWidth = 58
        setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> action(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> action(false)
            }
            true
        }
    }

    private fun setButton(name: String, down: Boolean) {
        val bit = bits[name] ?: return
        buttons = if (down) buttons or (1 shl bit) else buttons and (1 shl bit).inv()
        hid.sendGamepad(buttons, 8, x = steering)
    }
    private fun sendHat(value: Int) = hid.sendGamepad(buttons, value, x = steering)
    private fun sendSteering() = hid.sendGamepad(buttons, 8, x = steering)

    private fun showPairedDevices() {
        val devices = hid.pairedDevices()
        if (devices.isEmpty()) { status.text = "No paired devices. Pair this phone from Windows Bluetooth settings first."; return }
        val labels = devices.map { "${it.name ?: "Bluetooth device"}  •  ${it.address}" }
        android.app.AlertDialog.Builder(this).setTitle("Choose paired Windows PC")
            .setItems(labels.toTypedArray()) { _, index -> hid.connect(devices[index]) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showPairingHelp() {
        android.app.AlertDialog.Builder(this).setTitle("Pair with Windows 10")
            .setMessage("1. Turn on Bluetooth on Windows.\n2. Tap ENABLE HID and wait for registration.\n3. In Windows open Settings → Devices → Bluetooth & other devices → Add Bluetooth device.\n4. Select the phone if it appears.\n5. Return here, tap PAIRED DEVICES and select the PC.\n6. Run joy.cpl on Windows to test.\n\nIf HID registration fails, the phone firmware may not support Bluetooth HID Device mode.")
            .setPositiveButton("OK", null).show()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!gyroEnabled || event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        if (lastSensorTimestamp == 0L) { lastSensorTimestamp = event.timestamp; return }
        val delta = event.values[1] * (event.timestamp - lastSensorTimestamp) / 1_000_000_000f
        lastSensorTimestamp = event.timestamp
        steering = (steering + delta * 55f * sensitivity).roundToInt().coerceIn(0, 255)
        sendSteering()
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    override fun onResume() {
        super.onResume()
        lastSensorTimestamp = 0L
        if (gyroEnabled) gyro?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }
    override fun onPause() { sensorManager.unregisterListener(this); super.onPause() }
    override fun onDestroy() { hid.close(); super.onDestroy() }
}

private class TouchPad(context: android.content.Context, private val move: (Int, Int) -> Unit) : View(context) {
    private var lastX = 0f
    private var lastY = 0f
    private val paint = android.graphics.Paint(3).apply { color = 0xFF263244.toInt() }
    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        canvas.drawRoundRect(8f, 8f, width - 8f, height - 8f, 22f, 22f, paint)
        paint.color = 0xFF9AA8BC.toInt(); paint.textSize = 34f
        canvas.drawText("TOUCHPAD", width / 2f - 85f, height / 2f, paint)
        paint.color = 0xFF263244.toInt()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> { lastX = event.x; lastY = event.y; return true }
            MotionEvent.ACTION_MOVE -> {
                val dx = ((event.x - lastX) * 0.8f).toInt()
                val dy = ((event.y - lastY) * 0.8f).toInt()
                if (dx != 0 || dy != 0) move(dx.coerceIn(-127, 127), dy.coerceIn(-127, 127))
                lastX = event.x; lastY = event.y; return true
            }
        }
        return true
    }
}
