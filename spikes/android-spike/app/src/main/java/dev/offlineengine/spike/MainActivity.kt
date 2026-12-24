package dev.offlineengine.spike

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Minimal test UI: choose transport and role, start/stop, watch live stats, share logs. */
class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var transportBle: RadioButton
    private lateinit var roleHost: RadioButton
    private lateinit var label: EditText
    private lateinit var packetSize: EditText
    private lateinit var rate: EditText
    private lateinit var sending: CheckBox
    private lateinit var headset: CheckBox
    private lateinit var manualWifi: EditText
    private lateinit var status: TextView
    private lateinit var rangeJoin: CheckBox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        fun title(text: String) = TextView(this).apply { this.text = text; setTypeface(null, Typeface.BOLD); setPadding(0, pad / 2, 0, 0) }

        root.addView(TextView(this).apply {
            text = "Quick test (3 min): tap one here, and the SAME test on the iPhone. Android hosts, iPhone joins. " +
                "Keep the phones about 1 m apart. Result shows here when done."
            setPadding(0, 0, 0, pad / 2)
        })
        root.addView(Button(this).apply {
            text = "Quick test: Bluetooth"
            setOnClickListener { startQuick(TransportKind.BLE) }
        })
        root.addView(Button(this).apply {
            text = "Quick test: Wi-Fi hotspot"
            setOnClickListener { startQuick(TransportKind.WIFI) }
        })
        root.addView(title("Range test (12 min per link)"))
        root.addView(TextView(this).apply {
            text = "Disconnect headsets. Start side by side: tap the same link on both phones. Then one rider stands and " +
                "the other walks. A beep means: go to the next stop (10 m, 30 m, 50 m, 50 m). Both carry the phone where " +
                "the screen says. At each stop, keep walking slowly in a small circle."
        })
        rangeJoin = CheckBox(this).apply { text = "This phone joins (another Android hosts)" }
        root.addView(rangeJoin)
        root.addView(Button(this).apply {
            text = "Range test: Bluetooth"
            setOnClickListener { startRange(TransportKind.BLE) }
        })
        root.addView(Button(this).apply {
            text = "Range test: Wi-Fi hotspot"
            setOnClickListener { startRange(TransportKind.WIFI) }
        })
        root.addView(title("Advanced"))
        root.addView(title("Transport"))
        val transports = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        transportBle = RadioButton(this).apply { text = "BLE L2CAP"; id = View.generateViewId() }
        val transportWifi = RadioButton(this).apply { text = "Wi-Fi hotspot + UDP"; id = View.generateViewId() }
        transports.addView(transportBle); transports.addView(transportWifi); transportBle.isChecked = true
        root.addView(transports)

        root.addView(title("Role"))
        val roles = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        roleHost = RadioButton(this).apply { text = "Host"; id = View.generateViewId() }
        val roleMember = RadioButton(this).apply { text = "Member"; id = View.generateViewId() }
        roles.addView(roleHost); roles.addView(roleMember); roleMember.isChecked = true
        root.addView(roles)

        label = EditText(this).apply { hint = "Device label (e.g. A1-pixel8)"; setText(Build.MODEL.replace(' ', '-')) }
        packetSize = EditText(this).apply { hint = "Packet bytes"; setText("70"); inputType = InputType.TYPE_CLASS_NUMBER }
        rate = EditText(this).apply { hint = "Packets/s"; setText("50"); inputType = InputType.TYPE_CLASS_NUMBER }
        sending = CheckBox(this).apply { text = "Send traffic (off = listen only)"; isChecked = true }
        headset = CheckBox(this).apply { text = "Headset load (call-mode audio, HFP)" }
        manualWifi = EditText(this).apply {
            hint = "Wi-Fi member only, optional: ssid / pass / host IP on 3 lines"
            minLines = 2
        }
        root.addView(title("Settings"))
        listOf(label, packetSize, rate, sending, headset, manualWifi).forEach(root::addView)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply { text = "Start"; setOnClickListener { startSession() } })
        buttons.addView(Button(this).apply { text = "Stop"; setOnClickListener { SpikeService.stop(this@MainActivity) } })
        buttons.addView(Button(this).apply { text = "Share logs"; setOnClickListener { shareLogs() } })
        root.addView(buttons)

        status = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f; setTextIsSelectable(true) }
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onStart() {
        super.onStart()
        AppVisibility.visible = true
        ui.post(refresh)
    }

    override fun onStop() {
        AppVisibility.visible = false
        ui.removeCallbacks(refresh)
        super.onStop()
    }

    private val refresh = object : Runnable {
        override fun run() {
            val s = SpikeService.current
            status.text = when {
                SpikeService.lastError != null -> "ERROR: ${SpikeService.lastError}\n\n${s?.lastLine ?: ""}"
                s == null && SpikeService.lastResult != null -> "Test finished\n\n${SpikeService.lastResult}"
                s == null -> "Not running."
                else -> s.lastLine
            }
            ui.postDelayed(this, 1_000)
        }
    }

    private fun requiredPermissions(): List<String> {
        val p = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            p += listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            p += listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            p += listOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
        }
        if (headset.isChecked) p += Manifest.permission.RECORD_AUDIO
        return p.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    /** A one-tap test, kept while the permission dialogs are open. */
    private var pendingTest: SpikeConfig? = null

    private fun deviceLabel() = label.text.toString().ifBlank { Build.MODEL }

    /** Quick test: Android always hosts, 3 minutes, default traffic, verdict at the end. */
    private fun startQuick(transport: TransportKind) {
        pendingTest = SpikeConfig(transport, Role.HOST, deviceLabel(), durationS = QUICK_TEST_S, quick = true)
        startSession()
    }

    /** Range test: the walk of [RangeTest]; it ends by itself. */
    private fun startRange(transport: TransportKind) {
        val role = if (rangeJoin.isChecked) Role.MEMBER else Role.HOST
        pendingTest = SpikeConfig(transport, role, deviceLabel(), range = true)
        startSession()
    }

    private fun startSession() {
        val missing = requiredPermissions()
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
            return
        }
        pendingTest?.let {
            pendingTest = null
            SpikeService.start(this, it)
            return
        }
        val config = SpikeConfig(
            transport = if (transportBle.isChecked) TransportKind.BLE else TransportKind.WIFI,
            role = if (roleHost.isChecked) Role.HOST else Role.MEMBER,
            label = deviceLabel(),
            packetSize = packetSize.text.toString().toIntOrNull()?.coerceIn(Packet.HEADER_SIZE, 1000) ?: 70,
            rateHz = rate.text.toString().toIntOrNull()?.coerceIn(1, 200) ?: 50,
            sending = sending.isChecked,
            headsetLoad = headset.isChecked,
            manualWifi = manualWifi.text.toString(),
        )
        SpikeService.start(this, config)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            startSession()
        } else {
            status.text = "Permissions denied: ${permissions.zip(grantResults.toTypedArray()).filter { it.second != 0 }.map { it.first }}"
        }
    }

    /** Zips every session folder into one file and opens the share sheet. */
    private fun shareLogs() {
        val root = getExternalFilesDir("logs") ?: return
        val sessions = root.listFiles()?.filter(File::isDirectory).orEmpty()
        if (sessions.isEmpty()) {
            status.text = "No logs yet."
            return
        }
        val zip = File(root, "oe-spike-logs-${Build.MODEL.replace(Regex("[^A-Za-z0-9]"), "_")}.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for (dir in sessions) for (file in dir.listFiles().orEmpty()) {
                out.putNextEntry(ZipEntry("${dir.name}/${file.name}"))
                file.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.logs", zip)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share ${sessions.size} sessions"))
    }

    companion object {
        const val QUICK_TEST_S = 180
    }
}
