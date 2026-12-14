package com.hermesvoice.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var wakeWord: EditText
    private lateinit var serverUrl: EditText
    private lateinit var apiKey: EditText
    private lateinit var language: RadioGroup
    private lateinit var toggle: Button

    private val askPerms = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) startListening()
        else Toast.makeText(this, "Microphone permission is needed", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        wakeWord = findViewById(R.id.wakeWord)
        serverUrl = findViewById(R.id.serverUrl)
        apiKey = findViewById(R.id.apiKey)
        language = findViewById(R.id.language)
        toggle = findViewById(R.id.toggle)

        wakeWord.setText(prefs.wakeWord)
        serverUrl.setText(prefs.serverUrl)
        apiKey.setText(prefs.apiKey)
        language.check(if (prefs.language.startsWith("hi")) R.id.langHi else R.id.langEn)

        toggle.setOnClickListener {
            if (prefs.enabled) {
                prefs.enabled = false
                VoiceService.stop(this)
                renderToggle()
            } else {
                save()
                requestAndStart()
            }
        }
        findViewById<Button>(R.id.testHermes).setOnClickListener { testHermes() }
        findViewById<Button>(R.id.battery).setOnClickListener { openBatterySettings() }
        findViewById<Button>(R.id.autostart).setOnClickListener { openXiaomiAutostart() }

        val status = findViewById<TextView>(R.id.status)
        val last = findViewById<TextView>(R.id.lastExchange)
        lifecycleScope.launch { VoiceState.status.collect { status.text = it } }
        lifecycleScope.launch { VoiceState.last.collect { last.text = it } }
        renderToggle()
    }

    override fun onResume() {
        super.onResume()
        // Re-start from the foreground if the user had it on (covers "Tap to resume").
        if (prefs.enabled && hasMic()) VoiceService.start(this)
        renderToggle()
    }

    private fun save() {
        prefs.wakeWord = wakeWord.text.toString().ifBlank { "friday" }
        prefs.serverUrl = serverUrl.text.toString().ifBlank { "http://127.0.0.1:8642" }
        prefs.apiKey = apiKey.text.toString()
        prefs.language = if (language.checkedRadioButtonId == R.id.langHi) "hi-IN" else "en-IN"
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    private fun requestAndStart() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        askPerms.launch(perms.toTypedArray())
    }

    private fun startListening() {
        prefs.enabled = true
        VoiceService.start(this)
        renderToggle()
    }

    private fun renderToggle() {
        toggle.text = if (prefs.enabled) "Stop listening" else "Start listening 24x7"
    }

    private fun testHermes() {
        save()
        Toast.makeText(this, "Asking Hermes…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) {
                val client = HermesClient(prefs)
                if (!client.health()) "Hermes not reachable at ${prefs.serverUrl}. In Termux run: hermes gateway"
                else try { "Hermes says: " + client.ask("Say hello in one short sentence.") }
                catch (e: Exception) { "Hermes error: ${e.message}" }
            }
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatterySettings() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        try {
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName")))
            } else {
                // HyperOS: App info -> Battery saver -> No restrictions
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:$packageName")))
                Toast.makeText(this, "Battery saver → No restrictions", Toast.LENGTH_LONG).show()
            }
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:$packageName")))
        }
    }

    private fun openXiaomiAutostart() {
        val intent = Intent().setComponent(ComponentName(
            "com.miui.securitycenter",
            "com.miui.permcenter.autostart.AutoStartManagementActivity"))
        try {
            startActivity(intent)
            Toast.makeText(this, "Turn Autostart ON for this app", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:$packageName")))
        }
    }
}
