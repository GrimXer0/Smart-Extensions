package com.diy.automations.ext.pixelbuds

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Companion screen to grant Bluetooth permission, test ANC/Battery, and view RFCOMM diagnostics. */
class MainActivity : Activity() {
    private lateinit var infoView: TextView
    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 96, 44, 64)
        }

        val title = TextView(this).apply {
            text = "Smart · Pixel Buds Pro 2"
            textSize = 22f
        }
        infoView = TextView(this).apply {
            setPadding(0, 18, 0, 24)
            textSize = 14f
        }

        val permBtn = Button(this).apply {
            text = "Grant Bluetooth Permission"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 101)
                } else {
                    refreshDeviceSummary()
                }
            }
        }

        val readBtn = Button(this).apply {
            text = "Test Read Battery & ANC"
            setOnClickListener { runDiagnostic("Read Battery & ANC") { trace ->
                val s = MaestroProtocol.readBatteryAndAnc(this@MainActivity, trace)
                "Connected (${s.transport}${if (s.channelId >= 0) ", ch=${s.channelId}" else ""})\n" +
                    "Firmware: ${s.firmware.ifBlank { "—" }}\n" +
                    "ANC: ${s.ancMode}\n" +
                    "Left: ${s.leftBattery}% · Right: ${s.rightBattery}% · Case: ${s.caseBattery}%"
            } }
        }

        val ancRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 12)
        }
        listOf("ANC", "Transparency", "Adaptive", "Off").forEach { mode ->
            val btn = Button(this).apply {
                text = if (mode == "Transparency") "Aware" else mode
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    runDiagnostic("Set $mode") { trace ->
                        val transport = MaestroProtocol.setAncMode(this@MainActivity, mode, trace)
                        "ANC set to $mode via $transport!"
                    }
                }
            }
            ancRow.addView(btn)
        }

        val copyBtn = Button(this).apply {
            text = "Copy Diagnostic Log"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Pixel Buds Diagnostics", "${infoView.text}\n\n${logView.text}"))
                Toast.makeText(this@MainActivity, "Copied diagnostics", Toast.LENGTH_SHORT).show()
            }
        }

        logView = TextView(this).apply {
            setPadding(0, 24, 0, 24)
            textSize = 12f
            setTextIsSelectable(true)
            text = "Tap a test button above to inspect RFCOMM & Maestro diagnostics."
        }

        root.addView(title)
        root.addView(infoView)
        root.addView(permBtn)
        root.addView(readBtn)
        root.addView(ancRow)
        root.addView(copyBtn)
        root.addView(logView)
        scroll.addView(root)
        setContentView(scroll)

        refreshDeviceSummary()
    }

    override fun onResume() {
        super.onResume()
        refreshDeviceSummary()
    }

    private fun refreshDeviceSummary() {
        val granted = MaestroProtocol.hasBluetoothPermission(this)
        val official = MaestroProtocol.isOfficialPixelBudsAppInstalled(this)
        if (!granted) {
            infoView.text = "Bluetooth Permission: NOT GRANTED\nTap 'Grant Bluetooth Permission' first."
            return
        }
        val dev = runCatching { MaestroProtocol.inspectPairedBuds(this) }.getOrNull()
        infoView.text = if (dev == null) {
            "Bluetooth Permission: Granted\nPaired Pixel Buds: Not found (pair in Android Bluetooth settings)"
        } else {
            "Bluetooth Permission: Granted\n" +
                "Device: ${dev.name} (${dev.address})\n" +
                "Maestro UUID: ${if (dev.hasMaestroUuid) "Yes" else "No"} · Fast Pair UUID: ${if (dev.hasFastPairUuid) "Yes" else "No"}\n" +
                "Google Pixel Buds app installed: ${if (official) "Yes" else "No"}"
        }
    }

    private fun runDiagnostic(label: String, block: (MutableList<String>) -> String) {
        logView.text = "Running $label…"
        CoroutineScope(Dispatchers.IO).launch {
            val trace = mutableListOf<String>()
            val res = runCatching { block(trace) }
            withContext(Dispatchers.Main) {
                val summary = res.fold(
                    onSuccess = { "SUCCESS ($label)\n$it" },
                    onFailure = { "FAILED ($label)\n${it.message}" },
                )
                val traceStr = if (trace.isNotEmpty()) "\n\n--- Trace ---\n" + trace.joinToString("\n") else ""
                logView.text = summary + traceStr
                refreshDeviceSummary()
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Bluetooth permission granted!", Toast.LENGTH_SHORT).show()
            refreshDeviceSummary()
        }
    }
}
