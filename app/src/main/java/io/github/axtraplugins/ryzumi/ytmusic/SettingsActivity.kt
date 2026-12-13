package io.github.axtraplugins.ryzumi.ytmusic

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import frb.axtra.network.NetKind
import frb.axtra.network.NetResult
import frb.axtra.network.NetworkHost
import io.github.axtraplugins.ryzumi.ytmusic.config.AudioQuality
import io.github.axtraplugins.ryzumi.ytmusic.config.PrefsYtMusicConfig
import io.github.axtraplugins.ryzumi.ytmusic.config.StreamClientPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight settings & diagnostics screen in plain Android Views (no Compose / AppCompat).
 * Opened by Axtra MP via `frb.axtra.network.action.SETTINGS` or directly from the launcher.
 */
class SettingsActivity : Activity() {
    private lateinit var config: PrefsYtMusicConfig
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var hostStatusView: TextView
    private lateinit var openHostButton: Button
    private lateinit var qualitySpinner: Spinner
    private lateinit var clientSpinner: Spinner
    private lateinit var offlineCacheCheckBox: CheckBox
    private lateinit var cookieInput: EditText
    private lateinit var testButton: Button
    private lateinit var testOutputView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        config = PrefsYtMusicConfig(this)

        hostStatusView = findViewById(R.id.host_status)
        openHostButton = findViewById(R.id.btn_open_host)
        qualitySpinner = findViewById(R.id.spinner_quality)
        clientSpinner = findViewById(R.id.spinner_client)
        offlineCacheCheckBox = findViewById(R.id.checkbox_offline_cache)
        cookieInput = findViewById(R.id.input_cookie)
        testButton = findViewById(R.id.btn_test)
        testOutputView = findViewById(R.id.test_output)

        setupQualitySpinner()
        setupClientSpinner()
        setupOfflineCacheToggle()
        setupCookieControls()
        setupSelfTest()
    }

    override fun onResume() {
        super.onResume()
        refreshHostStatus()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshHostStatus() {
        val status = NetworkHost.status(this)
        hostStatusView.setText(
            when (status) {
                NetworkHost.Status.READY -> R.string.host_ready
                NetworkHost.Status.MISSING -> R.string.host_missing
                NetworkHost.Status.TOO_OLD -> R.string.host_too_old
            },
        )
        val host = NetworkHost.preferred(this)
        val intent = host?.let { NetworkHost.openIntent(it) }
        if (intent != null && status == NetworkHost.Status.READY) {
            openHostButton.visibility = View.VISIBLE
            openHostButton.setOnClickListener {
                runCatching { startActivity(intent) }
            }
        } else {
            openHostButton.visibility = View.GONE
        }
    }

    private fun setupQualitySpinner() {
        val values = AudioQuality.entries
        val labels = listOf(
            getString(R.string.quality_auto),
            getString(R.string.quality_high),
            getString(R.string.quality_low),
        )
        qualitySpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        qualitySpinner.setSelection(values.indexOf(config.audioQuality).coerceAtLeast(0))
        qualitySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                config.audioQuality = values[position]
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun setupClientSpinner() {
        val values = StreamClientPreference.entries
        val labels = listOf(
            getString(R.string.client_auto),
            getString(R.string.client_android_vr),
            getString(R.string.client_visionos),
            getString(R.string.client_ios),
        )
        clientSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        clientSpinner.setSelection(values.indexOf(config.streamClient).coerceAtLeast(0))
        clientSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                config.streamClient = values[position]
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun setupOfflineCacheToggle() {
        offlineCacheCheckBox.isChecked = config.allowOfflineCache
        offlineCacheCheckBox.setOnCheckedChangeListener { _, isChecked ->
            config.allowOfflineCache = isChecked
        }
    }

    private fun setupCookieControls() {
        cookieInput.setText(config.cookie.orEmpty())
        findViewById<Button>(R.id.btn_save_cookie).setOnClickListener {
            val raw = cookieInput.text?.toString()?.trim().orEmpty()
            config.cookie = raw
            val messageRes = if (raw.isNotEmpty() && !hasRequiredAuthCookie(raw)) {
                R.string.cookie_saved_incomplete
            } else {
                R.string.cookie_saved
            }
            Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show()
        }
        findViewById<Button>(R.id.btn_clear_cookie).setOnClickListener {
            cookieInput.setText("")
            config.cookie = null
            Toast.makeText(this, R.string.cookie_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    private fun hasRequiredAuthCookie(cookie: String): Boolean {
        val keys = cookie.split(';')
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx > 0) part.substring(0, idx).trim() else null
            }
            .toSet()
        val hasSapisid = "__Secure-3PAPISID" in keys || "SAPISID" in keys || "__Secure-1PAPISID" in keys
        val hasSession = "__Secure-3PSID" in keys || "__Secure-1PSID" in keys || "SID" in keys
        return hasSapisid && hasSession
    }

    private fun setupSelfTest() {
        testButton.setOnClickListener {
            testButton.isEnabled = false
            testOutputView.setText(R.string.test_running)
            scope.launch {
                val report = withContext(Dispatchers.IO) { runDiagnostics() }
                testOutputView.text = report
                testButton.isEnabled = true
            }
        }
    }

    private suspend fun runDiagnostics(): String {
        val source = YtMusicNetworkSource(config)
        val sb = StringBuilder()
        try {
            val t0 = System.currentTimeMillis()
            val results = source.search("Rick Astley Never Gonna Give You Up", NetKind.SONGS)
            val searchMs = System.currentTimeMillis() - t0
            val firstSong = results.filterIsInstance<NetResult.Song>().firstOrNull()?.track
                ?: return "Search returned 0 songs (${searchMs} ms)"

            sb.appendLine("Search OK (${searchMs} ms, ${results.size} hits)")
            sb.appendLine("Track: ${firstSong.title} - ${firstSong.artist ?: "Unknown"}")
            sb.appendLine("URI: ${firstSong.uri}")

            val t1 = System.currentTimeMillis()
            val stream = source.stream(firstSong.uri)
            val streamMs = System.currentTimeMillis() - t1
            sb.appendLine("Stream OK (${streamMs} ms)")
            sb.appendLine("Format: ${stream.mimeType} @ ${stream.bitrate / 1000} kbps")
            sb.append("Expires in: ${stream.expiresInSec} s")
        } catch (e: Exception) {
            sb.append("Failed: ${e.javaClass.simpleName}: ${e.message}")
        }
        return sb.toString()
    }
}
