package dev.lickity.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import dev.lickity.launcher.auth.MicrosoftAuth
import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.AzureConfig
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.config.SettingsStore
import dev.lickity.launcher.diagnostics.Diagnostics
import dev.lickity.launcher.install.GameInstaller
import dev.lickity.launcher.launch.GameLauncher
import dev.lickity.launcher.pack.PackManifest
import dev.lickity.launcher.runtime.JavaRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.io.IOException
import java.net.URI
import java.net.http.HttpTimeoutException
import java.util.concurrent.ConcurrentLinkedQueue

private const val DISCLAIMER = "NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT."

/** Lines kept on screen, and how often queued lines are shown. */
private const val LOG_LINES = 300
private const val LOG_REFRESH_MS = 250L

/** UI-facing state. Flows are thread-safe, so background work can update them directly. */
class LauncherModel(private val scope: CoroutineScope) {
    private val _status = MutableStateFlow("Sign in to start.")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _gameRunning = MutableStateFlow(false)
    /** True while a Minecraft process started by this launcher is still running. Play and mod changes wait for it. */
    val gameRunning: StateFlow<Boolean> = _gameRunning.asStateFlow()

    private val _session = MutableStateFlow<MicrosoftAuth.Session?>(null)
    val session: StateFlow<MicrosoftAuth.Session?> = _session.asStateFlow()

    private val _modsInstalled = MutableStateFlow(GameInstaller.modsPresent())
    /** True once the user has installed the mods for this instance. */
    val modsInstalled: StateFlow<Boolean> = _modsInstalled.asStateFlow()

    private val _deviceInstructions = MutableStateFlow<String?>(null)
    val deviceInstructions: StateFlow<String?> = _deviceInstructions.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val loadedSettings = SettingsStore.loadWithNotice()
    private val _settings = MutableStateFlow(loadedSettings.settings)
    val settings: StateFlow<LauncherSettings> = _settings.asStateFlow()

    private val _settingsNotice = MutableStateFlow(loadedSettings.notice)
    /** Shown next to Save on the Settings page. Cleared when a setting changes. */
    val settingsNotice: StateFlow<String?> = _settingsNotice.asStateFlow()

    /** Lines from the launcher and the game, waiting to be shown. Shown in batches so the window stays responsive. */
    private val pendingLines = ConcurrentLinkedQueue<String>()

    init {
        scope.launch {
            while (isActive) {
                delay(LOG_REFRESH_MS)
                flushLog()
            }
        }
    }

    fun updateSettings(transform: (LauncherSettings) -> LauncherSettings) {
        _settings.update(transform)
        _settingsNotice.value = null
    }

    fun saveSettings() {
        try {
            val checked = _settings.value.checked()
            SettingsStore.save(checked.settings)
            _settings.value = checked.settings
            _settingsNotice.value = (listOf("Saved.") + checked.notes).joinToString(" ")
            status("Settings saved to ${AppPaths.settingsFile}")
        } catch (e: Exception) {
            Diagnostics.record("save settings", e)
            _settingsNotice.value = "Not saved. Check disk space and folder permissions."
            status("Could not save settings.")
        }
    }

    private fun status(message: String) {
        _status.value = message
        appendLog(message)
    }

    private fun appendLog(line: String) {
        pendingLines.add(line)
    }

    private fun flushLog() {
        val batch = ArrayList<String>()
        while (true) {
            batch.add(pendingLines.poll() ?: break)
        }
        if (batch.isNotEmpty()) _log.update { (it + batch).takeLast(LOG_LINES) }
    }

    fun signIn() {
        if (_busy.value) return
        val clientId = AzureConfig.clientId()
        if (clientId == null) {
            // Player-facing text: setup details live in docs/AUTH.md, not in the app.
            status("Sign-in isn't available in this build yet.")
            return
        }
        _busy.value = true
        scope.launch(Dispatchers.IO) {
            try {
                status("Requesting a sign-in code from Microsoft...")
                val code = MicrosoftAuth.startDeviceFlow(clientId)
                _deviceInstructions.value = "Enter ${code.user_code} at ${code.verification_uri}"
                if (isMicrosoftLink(code.verification_uri) && Desktop.isDesktopSupported()) {
                    runCatching { Desktop.getDesktop().browse(URI(code.verification_uri)) }
                }
                status("Waiting for you to approve in the browser...")
                val msaToken = MicrosoftAuth.pollForMicrosoftToken(clientId, code)
                _deviceInstructions.value = null
                status("Signing in to Minecraft...")
                val session = MicrosoftAuth.completeSignIn(msaToken)
                _session.value = session
                status("Signed in as ${session.username}.")
            } catch (e: Exception) {
                _deviceInstructions.value = null
                Diagnostics.record("sign in", e)
                status("Sign-in failed: ${friendly(e)}")
            } finally {
                _busy.value = false
            }
        }
    }

    /** Only Microsoft's own pages are opened from the device-code response. */
    private fun isMicrosoftLink(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        return uri.scheme == "https" && (host == "microsoft.com" || host.endsWith(".microsoft.com"))
    }

    /** Installs the performance mods. A separate step from Play, because it makes the game a modded version. */
    fun installMods() {
        if (_busy.value) return
        if (_gameRunning.value) {
            status("Close Minecraft before changing mods.")
            return
        }
        _busy.value = true
        scope.launch(Dispatchers.IO) {
            try {
                val pack = PackManifest.load()
                GameInstaller(pack, ::status).installMods(_settings.value)
                _modsInstalled.value = true
                status("Mods installed.")
            } catch (e: Exception) {
                Diagnostics.record("install mods", e)
                status("Could not install mods: ${friendly(e)}")
            } finally {
                _busy.value = false
            }
        }
    }

    /** Forgets the signed-in account. The next sign-in starts from the Microsoft prompt again. */
    fun signOut() {
        if (_busy.value) return
        _session.value = null
        _deviceInstructions.value = null
        status("Signed out.")
    }

    fun play() {
        val session = _session.value ?: run {
            status("Sign in first.")
            return
        }
        if (!_modsInstalled.value) {
            status("Install the mods first.")
            return
        }
        if (_busy.value || _gameRunning.value) return
        _busy.value = true
        scope.launch(Dispatchers.IO) {
            try {
                val pack = PackManifest.load()
                val javaExe = JavaRuntime.ensureInstalled(::status)
                // Checks everything again. After the first run this is quick, and any damaged or missing file is repaired.
                val game = GameInstaller(pack, ::status).install(_settings.value)
                val command = GameLauncher.buildCommand(javaExe, game, _settings.value, session)
                status("Starting Minecraft...")
                val process = GameLauncher.start(command, game.gameDir, ::appendLog)
                _gameRunning.value = true
                process.onExit().thenRun {
                    _gameRunning.value = false
                    status("Minecraft closed. Logs are in ${AppPaths.logsDir}")
                }
                status("Minecraft is running. Logs are in ${AppPaths.logsDir}")
            } catch (e: Exception) {
                Diagnostics.record("play", e)
                status("Could not start: ${friendly(e)}")
            } finally {
                _busy.value = false
            }
        }
    }

    /** Short text for the window. The full error goes to launcher.log (see Diagnostics). */
    private fun friendly(error: Throwable): String = when (error) {
        is MicrosoftAuth.AuthException -> error.message ?: "Sign-in failed."
        is HttpTimeoutException -> "The connection timed out. Check your internet connection and try again."
        is IOException -> "A network or file error happened. Check your connection and disk space, then try again."
        else -> "Something unexpected went wrong. Details are in launcher.log in the logs folder."
    }
}

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Lickity Launcher") {
        MaterialTheme {
            LauncherScreen()
        }
    }
}

@Composable
fun LauncherScreen() {
    val scope = rememberCoroutineScope()
    val model = remember { LauncherModel(scope) }
    var showSettings by remember { mutableStateOf(false) }

    val status by model.status.collectAsState()
    val busy by model.busy.collectAsState()
    val gameRunning by model.gameRunning.collectAsState()
    val session by model.session.collectAsState()
    val modsInstalled by model.modsInstalled.collectAsState()
    val instructions by model.deviceInstructions.collectAsState()
    val log by model.log.collectAsState()
    // Read once: the client ID comes from the environment or local.properties at launch.
    val signInConfigured = remember { AzureConfig.clientId() != null }

    Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Lickity", fontSize = 28.sp)
            Spacer(Modifier.width(12.dp))
            Text(DISCLAIMER, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { showSettings = !showSettings }) {
                Text(if (showSettings) "Back" else "Settings")
            }
        }
        Spacer(Modifier.height(12.dp))

        if (showSettings) {
            SettingsPanel(model)
        } else {
            Text(status)
            instructions?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, fontSize = 18.sp)
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (session == null) {
                    Button(onClick = { model.signIn() }, enabled = !busy && signInConfigured) {
                        Text("Sign in with Microsoft")
                    }
                } else {
                    OutlinedButton(onClick = { model.installMods() }, enabled = !busy && !gameRunning) {
                        Text(if (modsInstalled) "Reinstall mods" else "Install mods")
                    }
                    Button(
                        onClick = { model.play() },
                        enabled = !busy && !gameRunning && modsInstalled,
                    ) { Text("Play") }
                    OutlinedButton(onClick = { model.signOut() }, enabled = !busy) { Text("Sign out") }
                }
            }
            Spacer(Modifier.height(16.dp))
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                items(log) { line -> Text(line, fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun SettingsPanel(model: LauncherModel) {
    val settings by model.settings.collectAsState()
    val notice by model.settingsNotice.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Memory: ${settings.maxMemoryMb} MB")
        Slider(
            value = settings.maxMemoryMb.toFloat(),
            onValueChange = { v -> model.updateSettings { it.copy(maxMemoryMb = v.toInt()) } },
            valueRange = LauncherSettings.MIN_MEMORY_MB.toFloat()..LauncherSettings.MAX_MEMORY_MB.toFloat(),
            steps = 27,
        )
        OutlinedTextField(
            value = settings.jvmArgs ?: LauncherSettings.DEFAULT_JVM_ARGS,
            onValueChange = { v ->
                // Typing the defaults back stores "no override", so future default improvements still apply.
                val override = v.takeIf { text -> text != LauncherSettings.DEFAULT_JVM_ARGS }
                model.updateSettings { it.copy(jvmArgs = override) }
            },
            label = { Text("Extra JVM arguments") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = settings.enableSodium,
                onCheckedChange = { v -> model.updateSettings { it.copy(enableSodium = v) } },
            )
            Text("Sodium (PolyForm Shield license, see THIRD_PARTY.md)")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = settings.enableEntityCulling,
                onCheckedChange = { v -> model.updateSettings { it.copy(enableEntityCulling = v) } },
            )
            Text("Entity Culling (no commercial use, see THIRD_PARTY.md)")
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { model.saveSettings() }) { Text("Save") }
            notice?.let { Text(it) }
        }
    }
}
