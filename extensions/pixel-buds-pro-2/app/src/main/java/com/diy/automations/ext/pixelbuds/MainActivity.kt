package com.diy.automations.ext.pixelbuds

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lightweight companion screen to grant Bluetooth permission and test Pixel Buds Pro 2 connection. */
class MainActivity : Activity() {
    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        val title = TextView(this).apply {
            text = "Smart · Pixel Buds Pro 2 Extension"
            textSize = 20f
        }
        statusView = TextView(this).apply {
            text = "Grant Nearby Devices (Bluetooth) permission so Smart can control your Pixel Buds Pro 2 via Maestro RFCOMM."
            setPadding(0, 24, 0, 32)
        }
        val permBtn = Button(this).apply {
            text = "Grant Bluetooth Permission"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 101)
                } else {
                    statusView.text = "Bluetooth permission granted on Android < 12."
                }
            }
        }
        val testBtn = Button(this).apply {
            text = "Test Read Battery & ANC"
            setOnClickListener {
                statusView.text = "Connecting to Pixel Buds…"
                CoroutineScope(Dispatchers.IO).launch {
                    val res = runCatching { MaestroProtocol.readBatteryAndAnc(this@MainActivity) }
                    withContext(Dispatchers.Main) {
                        statusView.text = res.fold(
                            onSuccess = { s ->
                                "Connected!\nANC: ${s.ancMode}\nLeft: ${s.leftBattery}% · Right: ${s.rightBattery}% · Case: ${s.caseBattery}%"
                            },
                            onFailure = { err -> "Failed: ${err.message}" },
                        )
                    }
                }
            }
        }
        root.addView(title)
        root.addView(statusView)
        root.addView(permBtn)
        root.addView(testBtn)
        setContentView(root)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            statusView.text = "Bluetooth permission granted! You can now use Pixel Buds Pro 2 actions inside Smart."
        }
    }
}
