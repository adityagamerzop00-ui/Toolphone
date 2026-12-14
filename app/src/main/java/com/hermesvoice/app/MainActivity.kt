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
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Spinner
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
    private lateinit var brain: RadioGroup
    private lateinit var voiceMode: RadioGroup
    private lateinit var voiceName: Spinner
    private lateinit var geminiKey: EditText
    private lateinit var groqKey: EditText
    private lateinit var tavilyKey: EditText
    private lateinit var activeMinutes: EditText
    private lateinit var toggle: Button
    private var testSpeaker: Speaker? = null

    private val voices = listOf(
        "Puck" to "Puck (male, upbeat)", "Charon" to "Charon (male, calm)", "Orus" to "Orus (male, firm)",
        "Fenrir" to "Fenrir (male, excited)", "Achird" to "Achird (friendly)", "Sadachbia" to "Sadachbia (lively)",
        "Kore" to "Kore (female, firm)", "Aoede" to "Aoede (female, breezy)", "Leda" to "Leda (female, young)",
        "Sulafat" to "Sulafat (female, warm)", "Despina" to "Despina (female, smooth)")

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
        brain = findViewById(R.id.brain)
        voiceMode = findViewById(R.id.voiceMode)
        voiceName = findViewById(R.id.voiceName)
        geminiKey = findViewById(R.id.geminiKey)
        groqKey = findViewById(R.id.groqKey)
        tavilyKey = findViewById(R.id.tavilyKey)
        activeMinutes = findViewById(R.id.activeMinutes)
        toggle = findViewById(R.id.toggle)

        wakeWord.setText(prefs.wakeWord)
        serverUrl.setText(prefs.serverUrl)
        apiKey.setText(prefs.apiKey)
        geminiKey.setText(prefs.geminiKey)
        groqKey.setText(prefs.groqKey)
        tavilyKey.setText(prefs.tavilyKey)
        activeMinutes.setText(prefs.activeMinutes.toString())
        language.check(if (prefs.language.startsWith("hi")) R.id.langHi else R.id.langEn)
        brain.check(when (prefs.brain) { "hermes" -> R.id.brainHermes; "builtin" -> R.id.brainBuiltin; else -> R.id.brainLocal })
        voiceMode.check(if (prefs.voiceMode == "phone") R.id.voicePhone else R.id.voiceHuman)
        voiceName.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, voices.map { it.second })
        voiceName.setSelection(voices.indexOfFirst { it.first == prefs.voiceName }.coerceAtLeast(0))
        brain.setOnCheckedChangeListener { _, _ -> renderBrain() }
        renderBrain()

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
        findViewById<Button>(R.id.test).setOnClickListener { testTalk() }
        findViewById<Button>(R.id.getKey).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
        }
        findViewById<Button>(R.id.getTavily).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://app.tavily.com")))
        }
        findViewById<Button>(R.id.installHermes).setOnClickListener {
            save()
            if (prefs.geminiKey.isEmpty()) {
                Toast.makeText(this, "Add your free Gemini key first", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                askPerms.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            HermesService.restart(this)
            Toast.makeText(this, "Hermes is setting up. Keep the app open and internet on.", Toast.LENGTH_LONG).show()
        }
        findViewById<Button>(R.id.hermesStop).setOnClickListener { HermesService.stop(this) }
        findViewById<Button>(R.id.hermesLog).setOnClickListener {
            val log = HermesRuntime(this).lastLog(40).ifBlank { "No log yet." }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Hermes log")
                .setMessage(log)
                .setPositiveButton("OK", null)
                .show()
        }
        val hermesStatus = findViewById<TextView>(R.id.hermesStatus)
        if (HermesRuntime(this).installed() && HermesState.status.value.startsWith("Hermes: not installed"))
            HermesState.set("Hermes: installed (not running)")
        lifecycleScope.launch { HermesState.status.collect { hermesStatus.text = it } }
        findViewById<Button>(R.id.overlay).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$packageName")))
            }
        }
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

    private fun renderBrain() {
        val id = brain.checkedRadioButtonId
        // Gemini key is always shown: it powers the human voice and the on-phone Hermes too.
        findViewById<View>(R.id.localBox).visibility = if (id == R.id.brainLocal) View.VISIBLE else View.GONE
        findViewById<View>(R.id.hermesBox).visibility = if (id == R.id.brainHermes) View.VISIBLE else View.GONE
    }

    private fun save() {
        val newWake = wakeWord.text.toString().ifBlank { "friday" }
        val newGemini = geminiKey.text.toString().trim()
        val restart = prefs.enabled && newWake != prefs.wakeWord
        if (newGemini != prefs.geminiKey) { prefs.cache("models_gemini", ""); prefs.cache("tts_models", "") }
        if (groqKey.text.toString().trim() != prefs.groqKey) prefs.cache("models_groq", "")
        prefs.wakeWord = newWake
        prefs.serverUrl = serverUrl.text.toString().ifBlank { "http://127.0.0.1:8642" }
        prefs.apiKey = apiKey.text.toString()
        prefs.geminiKey = newGemini
        prefs.groqKey = groqKey.text.toString()
        prefs.tavilyKey = tavilyKey.text.toString()
        prefs.activeMinutes = activeMinutes.text.toString().toIntOrNull() ?: 10
        prefs.language = if (language.checkedRadioButtonId == R.id.langEn) "en-IN" else "hi-IN"
        prefs.brain = when (brain.checkedRadioButtonId) {
            R.id.brainHermes -> "hermes"; R.id.brainBuiltin -> "builtin"; else -> "local"
        }
        prefs.voiceMode = if (voiceMode.checkedRadioButtonId == R.id.voicePhone) "phone" else "human"
        prefs.voiceName = voices.getOrNull(voiceName.selectedItemPosition)?.first ?: "Puck"
        if (restart) { VoiceService.stop(this); prefs.enabled = true; VoiceService.start(this) }
    }

    override fun onPause() {
        super.onPause()
        save()
    }

    override fun onDestroy() {
        testSpeaker?.shutdown()
        super.onDestroy()
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    private fun requestAndStart() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        askPerms.launch(perms.toTypedArray())
    }

    private fun startListening() {
        if (prefs.brain != "hermes" && prefs.geminiKey.isEmpty()) {
            Toast.makeText(this, "Add your free Gemini key first (tap Get free Gemini key)", Toast.LENGTH_LONG).show()
            return
        }
        prefs.enabled = true
        VoiceService.start(this)
        renderToggle()
    }

    private fun renderToggle() {
        toggle.text = if (prefs.enabled) "Stop listening" else "Start listening 24x7"
    }

    /** Asks the brain a question and speaks the answer, so the user hears the real voice. */
    private fun testTalk() {
        save()
        Toast.makeText(this, "Thinking…", Toast.LENGTH_SHORT).show()
        val speaker = testSpeaker ?: Speaker(this, prefs, lifecycleScope).also { testSpeaker = it }
        lifecycleScope.launch {
            val q = if (prefs.language.startsWith("hi")) "Mujhe ek line mein hello bolo aur apna naam batao."
                    else "Say hello in one short sentence and tell me your name."
            val reply = withContext(Dispatchers.IO) {
                try {
                    if (prefs.usesHermes()) {
                        val c = HermesClient(prefs)
                        if (!c.health()) "Hermes not reachable at ${prefs.hermesUrl()}. Tap Install / start Hermes and wait for ✓" else c.ask(q)
                    } else Brain(prefs, Tools(this@MainActivity, prefs)).ask(q)
                } catch (e: Exception) { "Error: ${e.message?.take(150)}" }
            }
            VoiceState.exchange("(test)", reply)
            if (reply.startsWith("Error") || reply.startsWith("Hermes not"))
                Toast.makeText(this@MainActivity, reply, Toast.LENGTH_LONG).show()
            else speaker.speak(reply, prefs.language)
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
