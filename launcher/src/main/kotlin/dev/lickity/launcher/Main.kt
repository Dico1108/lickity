package dev.lickity.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import dev.lickity.launcher.auth.MicrosoftAuth
import dev.lickity.launcher.auth.SecretVault
import dev.lickity.launcher.config.AppPaths
import dev.lickity.launcher.config.AzureConfig
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.config.SettingsStore
import dev.lickity.launcher.diagnostics.Diagnostics
import dev.lickity.launcher.install.GameInstaller
import dev.lickity.launcher.launch.GameLauncher
import dev.lickity.launcher.launch.LaunchClaim
import dev.lickity.launcher.modpack.CurseForgeApi
import dev.lickity.launcher.modpack.ImportResult
import dev.lickity.launcher.modpack.InstalledPack
import dev.lickity.launcher.modpack.ManualFile
import dev.lickity.launcher.modpack.ModpackImporter
import dev.lickity.launcher.modpack.ModpackStore
import dev.lickity.launcher.modpack.PackException
import dev.lickity.launcher.modpack.PackSupport
import dev.lickity.launcher.mods.LocalMods
import dev.lickity.launcher.pack.ModLoader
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
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.net.URI
import java.net.http.HttpTimeoutException
import java.util.concurrent.ConcurrentLinkedQueue

private const val DISCLAIMER = "NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT."

/** Lines kept on screen, and how often queued lines are shown. */
private const val LOG_LINES = 300
private const val LOG_REFRESH_MS = 250L

/** Shown when another window holds the claim on the game folder, or when that window's game is still closing. */
private const val OTHER_WINDOW_MESSAGE =
    "Another Lickity window is busy with this game folder, or Minecraft is still closing. Wait a moment, then try again."

/** Shown when another window is installing for the other mod loader. Both loaders share Java and Minecraft's files. */
private const val OTHER_INSTALL_MESSAGE = "Another Lickity window is installing files. Wait until it finishes, then try again."

/** The file that holds the saved sign-in, in the data folder. */
private const val SAVED_SIGN_IN_FILE = "signin.dpapi"

/** The file that holds the player's CurseForge API key, in the data folder. */
private const val CURSEFORGE_KEY_FILE = "curseforge.dpapi"

/** A pack with this many mods can need more memory than the default, so the player is told. */
private const val LARGE_PACK_MODS = 150
private const val LARGE_PACK_MEMORY_MB = 8192

/** Where the player's CurseForge API key comes from. A [SESSION] key could not be stored, so it lasts until the window closes. */
enum class CurseForgeKey { NONE, SAVED, SESSION, ENVIRONMENT }

/** An import that waits for the player to download [files] in the browser. */
data class PendingImport(val zip: Path, val packName: String, val files: List<ManualFile>)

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

    /** The sign-in kept on this computer, encrypted for the current Windows account. Empty on other systems. */
    private val vault: SecretVault = SecretVault.forThisSystem(AppPaths.dataDir.resolve(SAVED_SIGN_IN_FILE))

    private val _localMods = MutableStateFlow<List<LocalMods.Entry>>(emptyList())
    /** The mods in the game folder, pack and local, for the Mods tab. Reload with [refreshLocalMods]. */
    val localMods: StateFlow<List<LocalMods.Entry>> = _localMods.asStateFlow()

    private val _deviceInstructions = MutableStateFlow<String?>(null)
    val deviceInstructions: StateFlow<String?> = _deviceInstructions.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val loadedSettings = SettingsStore.loadWithNotice()
    private val _settings = MutableStateFlow(loadedSettings.settings)
    val settings: StateFlow<LauncherSettings> = _settings.asStateFlow()

    private val packStore = ModpackStore(AppPaths.modpacksDir)

    private val _modpacks = MutableStateFlow<List<InstalledPack>>(emptyList())
    /** The CurseForge packs the player imported. */
    val modpacks: StateFlow<List<InstalledPack>> = _modpacks.asStateFlow()

    private val _modpack = MutableStateFlow(_settings.value.modpack?.let(packStore::find))
    /** The imported pack that Play starts, or null for Lickity's own pack. */
    val modpack: StateFlow<InstalledPack?> = _modpack.asStateFlow()

    private val _pendingImport = MutableStateFlow<PendingImport?>(null)
    val pendingImport: StateFlow<PendingImport?> = _pendingImport.asStateFlow()

    private val curseForgeKeyFile = AppPaths.dataDir.resolve(CURSEFORGE_KEY_FILE)
    private val curseForgeVault = SecretVault.forThisSystem(curseForgeKeyFile, "saved CurseForge key")

    /** A key that this system cannot store. It lasts until the window closes. */
    @Volatile
    private var curseForgeKeyForNow: String? = null

    private val _curseForgeKey = MutableStateFlow(curseForgeKeyInUse())
    val curseForgeKey: StateFlow<CurseForgeKey> = _curseForgeKey.asStateFlow()

    /** Held while the settings file and [_settings] change together. An import selects its pack from a background thread. */
    private val settingsLock = Any()

    /** The game folder of the chosen pack or mod loader. The choice cannot change while work or a game is running. */
    private val gameDir: Path
        get() = _modpack.value?.let { packStore.gameDir(it.id) } ?: AppPaths.gameDir(_settings.value.loader)

    private val _modsInstalled = MutableStateFlow(isReady())
    /** True once the chosen pack's mods are installed. */
    val modsInstalled: StateFlow<Boolean> = _modsInstalled.asStateFlow()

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
        // Crash reports from earlier sessions can hold an access token. Clean them once, off the UI thread.
        scope.launch(Dispatchers.IO) {
            _modpacks.value = packStore.list()
            val packFolders = _modpacks.value.map { packStore.gameDir(it.id) }
            (ModLoader.entries.map(AppPaths::gameDir) + packFolders).forEach(::redactCrashReportsIfIdle)
        }
        // Signs in again from the sign-in saved on this computer, so the player does not approve in the browser each time.
        AzureConfig.clientId()?.let { clientId ->
            if (!_busy.value) {
                _busy.value = true
                signInFromSavedAccount(clientId)
            }
        }
    }

    /**
     * Cleans the crash reports in [gameDir]. It runs only while this window can take the folder's claim and no game
     * is running there. A game that a closed window left running holds no claim, so its lock is checked as well. A game
     * that is starting or running is never rewritten underneath.
     */
    private fun redactCrashReportsIfIdle(gameDir: Path) {
        if (!Files.isDirectory(gameDir)) return
        val claim = runCatching { LaunchClaim.tryAcquire(gameDir) }.getOrNull() ?: return
        try {
            if (GameLauncher.isGameRunning(gameDir)) return
            GameLauncher.redactCrashReports(gameDir)
        } finally {
            claim.release()
        }
    }

    /**
     * What the window shows when another window holds the game folder's claim. If that window is running Minecraft, the
     * player must close the game there. Otherwise the other window is installing, so waiting is the right advice.
     */
    private fun busyMessage(): String =
        if (GameLauncher.isGameRunning(gameDir)) {
            "Minecraft is running from another Lickity window. Close it there, then try again."
        } else {
            OTHER_WINDOW_MESSAGE
        }

    /**
     * The claim on the data folder. Each loader has its own game folder and claim, but Java, Minecraft's files, and the
     * record of verified files are shared, so only one window may install at a time. Returns null, with a message in the
     * window, if another window holds it.
     */
    private fun claimSharedFiles(): LaunchClaim? =
        LaunchClaim.tryAcquire(AppPaths.dataDir) ?: run {
            status(OTHER_INSTALL_MESSAGE)
            null
        }

    fun updateSettings(transform: (LauncherSettings) -> LauncherSettings) {
        _settings.update(transform)
        _settingsNotice.value = null
    }

    /** Switches to Lickity's own pack for [loader]. */
    fun selectLoader(loader: ModLoader) {
        if (_busy.value || _gameRunning.value || (loader == _settings.value.loader && _modpack.value == null)) return
        if (choose(loader, null)) status("${loader.displayName} is selected. It has its own mods, worlds, and options.")
    }

    /** Switches to an imported pack. The mod loader chosen for Lickity's own pack is kept for later. */
    fun selectModpack(pack: InstalledPack) {
        if (_busy.value || _gameRunning.value || pack.id == _modpack.value?.id) return
        if (choose(_settings.value.loader, pack)) status("${pack.label} is selected. It has its own mods, worlds, and options.")
    }

    /**
     * Changes what Play starts. The choice is saved at once, because the rest of the window follows it. Other settings that
     * were changed but not saved stay unsaved. Returns false, with a message in the window, if it could not be saved.
     */
    private fun choose(loader: ModLoader, pack: InstalledPack?): Boolean = synchronized(settingsLock) {
        _settings.update { it.copy(loader = loader, modpack = pack?.id) }
        _modpack.value = pack
        _modsInstalled.value = isReady()
        // The list belongs to the other game folder until it is read again.
        _localMods.value = emptyList()
        try {
            SettingsStore.saveLoader(loader, modpack = pack?.id)
            true
        } catch (e: Exception) {
            Diagnostics.record("save mod loader", e)
            status("${pack?.label ?: loader.displayName} is selected, but the choice could not be saved for next time.")
            false
        }
    }

    /** True if the chosen pack's mods are in place, so the game can start. */
    private fun isReady(): Boolean = _modpack.value?.complete ?: GameInstaller.modsPresent(gameDir)

    /** The jars in the chosen game folder that belong to its pack. */
    private fun managedNames(): Set<String> = _modpack.value?.managedNames() ?: GameInstaller.managedNames(gameDir)

    fun saveSettings() {
        try {
            val checked = synchronized(settingsLock) {
                _settings.value.checked().also {
                    SettingsStore.save(it.settings)
                    _settings.value = it.settings
                }
            }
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
                val tokens = MicrosoftAuth.pollForMicrosoftToken(clientId, code)
                _deviceInstructions.value = null
                status("Signing in to Minecraft...")
                val session = MicrosoftAuth.completeSignIn(tokens.accessToken)
                _session.value = session
                // Remembered only after the whole sign-in works, so a failed account is never saved.
                val remembered = remember(tokens.refreshToken)
                status(
                    if (remembered) {
                        "Signed in as ${session.username}. This computer remembers the sign-in, so you won't need to approve " +
                            "in the browser next time. Sign out to forget it."
                    } else {
                        "Signed in as ${session.username}. This computer could not remember the sign-in, so you will need " +
                            "to approve in the browser next time."
                    },
                )
            } catch (e: Exception) {
                _deviceInstructions.value = null
                Diagnostics.record("sign in", e)
                status("Sign-in failed: ${friendly(e)}")
            } finally {
                _busy.value = false
            }
        }
    }

    /** Saves the refresh token for the next start. A failure is logged and does not undo the sign-in. */
    private fun remember(refreshToken: String?): Boolean {
        if (refreshToken == null) return false
        return try {
            vault.save(refreshToken)
            true
        } catch (e: Exception) {
            Diagnostics.record("remember sign-in", e)
            false
        }
    }

    /**
     * Signs in from the saved refresh token. The caller has set [_busy]. An expired sign-in is removed, and the player is
     * asked to sign in again. Any other failure keeps the saved sign-in, so a later start can try again.
     */
    private fun signInFromSavedAccount(clientId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val saved = readSavedAccount() ?: return@launch
                status("Signing in from the sign-in saved on this computer...")
                val tokens = MicrosoftAuth.refreshMicrosoftToken(clientId, saved)
                // Microsoft may replace the refresh token, and the old one can stop working, so the new one is stored first.
                tokens.refreshToken?.let { vault.save(it) }
                status("Signing in to Minecraft...")
                val session = MicrosoftAuth.completeSignIn(tokens.accessToken)
                _session.value = session
                status("Signed in as ${session.username}, from the sign-in saved on this computer.")
            } catch (e: MicrosoftAuth.AuthException) {
                if (e.reauthRequired) {
                    forgetSavedAccount()
                    status("The sign-in saved on this computer has expired. Sign in with Microsoft again.")
                } else {
                    Diagnostics.record("sign in from saved account", e)
                    status("Could not sign in from the saved sign-in: ${friendly(e)}")
                }
            } catch (e: Exception) {
                Diagnostics.record("sign in from saved account", e)
                status("Could not sign in from the saved sign-in: ${friendly(e)}")
            } finally {
                _busy.value = false
            }
        }
    }

    /** The saved refresh token, or null if there is none. A saved sign-in that cannot be decrypted is removed. */
    private fun readSavedAccount(): String? = try {
        vault.load()
    } catch (e: IOException) {
        Diagnostics.record("read saved sign-in", e)
        forgetSavedAccount()
        status("The sign-in saved on this computer could not be read, so it was removed. Sign in with Microsoft.")
        null
    }

    /** Removes the saved sign-in. Returns false if the file could not be removed, which the caller reports. */
    private fun forgetSavedAccount(): Boolean = try {
        vault.clear()
        true
    } catch (e: Exception) {
        Diagnostics.record("forget saved sign-in", e)
        false
    }

    /** Only Microsoft's own pages are opened from the device-code response. */
    private fun isMicrosoftLink(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        return uri.scheme == "https" && (host == "microsoft.com" || host.endsWith(".microsoft.com"))
    }

    /** Installs the performance mods. A separate step from Play, because it makes the game a modded version. */
    fun installMods() {
        // An imported pack has its own mods. Lickity's are never added to it.
        if (_busy.value || _modpack.value != null) return
        if (_gameRunning.value) {
            status("Close Minecraft before changing mods.")
            return
        }
        _busy.value = true
        scope.launch(Dispatchers.IO) {
            var claim: LaunchClaim? = null
            var installClaim: LaunchClaim? = null
            try {
                // The claim keeps another window from changing the mods, or starting Minecraft, at the same time.
                val acquired = LaunchClaim.tryAcquire(gameDir)
                if (acquired == null) {
                    status(busyMessage())
                    return@launch
                }
                claim = acquired
                if (GameLauncher.isGameRunning(gameDir)) {
                    status("Close Minecraft before changing mods.")
                    return@launch
                }
                val pack = PackManifest.load(_settings.value.loader)
                installClaim = claimSharedFiles() ?: return@launch
                GameInstaller(pack, ::status).installMods(_settings.value)
                _modsInstalled.value = true
                status("Mods installed.")
            } catch (e: Exception) {
                Diagnostics.record("install mods", e)
                status("Could not install mods: ${friendly(e)}")
            } finally {
                installClaim?.release()
                claim?.release()
                _busy.value = false
            }
        }
    }

    /** Signs out and removes the sign-in saved on this computer. The next sign-in asks for approval in the browser again. */
    fun signOut() {
        if (_busy.value) return
        _session.value = null
        _deviceInstructions.value = null
        if (forgetSavedAccount()) {
            status("Signed out. The sign-in saved on this computer has been removed.")
        } else {
            status("Signed out, but the saved sign-in could not be removed. Delete signin.dpapi in the Lickity data folder.")
        }
    }

    /** Reloads the list of mods in the game folder for the Mods tab. */
    fun refreshLocalMods() {
        scope.launch(Dispatchers.IO) {
            try {
                // Read once, so the folder and the pack's list always belong to the same pack.
                val pack = _modpack.value
                val dir = gameDir
                val managed = pack?.managedNames() ?: GameInstaller.managedNames(dir)
                val mods = LocalMods.list(dir.resolve("mods"), managed)
                if (dir == gameDir) _localMods.value = mods
            } catch (e: Exception) {
                Diagnostics.record("list mods", e)
                status("Could not read the mods folder: ${friendly(e)}")
            }
        }
    }

    /** Adds, turns on or off, or removes a local mod. Runs under the game folder's claim, like installing mods. */
    fun changeLocalMods(action: (Path, Set<String>) -> LocalMods.Result) {
        if (_busy.value) return
        if (_gameRunning.value) {
            status("Close Minecraft before changing mods.")
            return
        }
        _busy.value = true
        scope.launch(Dispatchers.IO) {
            var claim: LaunchClaim? = null
            try {
                val acquired = LaunchClaim.tryAcquire(gameDir)
                if (acquired == null) {
                    status(busyMessage())
                    return@launch
                }
                claim = acquired
                if (GameLauncher.isGameRunning(gameDir)) {
                    status("Close Minecraft before changing mods.")
                    return@launch
                }
                _modpack.value?.let(::readAgain)
                val modsDir = gameDir.resolve("mods")
                when (val result = action(modsDir, managedNames())) {
                    is LocalMods.Result.Done -> status(result.message)
                    is LocalMods.Result.Refused -> status(result.reason)
                }
                _localMods.value = LocalMods.list(modsDir, managedNames())
            } catch (e: Exception) {
                Diagnostics.record("change mods", e)
                status("Could not change mods: ${friendly(e)}")
            } finally {
                claim?.release()
                _busy.value = false
            }
        }
    }

    /** Imports a CurseForge modpack zip. [searchFolders] are looked through for files the player downloaded by hand. */
    fun importZip(zip: Path, searchFolders: List<Path> = listOf(downloadsFolder())) = runImport { importer ->
        val key = readCurseForgeKey()
        val result = importer.importZip(zip, key?.let(::CurseForgeApi), searchFolders)
        if (result is ImportResult.NeedsFiles) _pendingImport.value = PendingImport(zip, result.packName, result.files)
        result
    }

    /** Imports a pack that the CurseForge app installed. [instanceFile] is the minecraftinstance.json in its folder. */
    fun importAppFolder(instanceFile: Path) = runImport { it.importAppFolder(instanceFile) }

    private fun runImport(work: (ModpackImporter) -> ImportResult) = changePacks("import modpack", "Could not import the modpack") {
        when (val result = work(ModpackImporter(packStore, ::status))) {
            is ImportResult.Installed -> {
                val pack = result.pack
                // Another pack can still be waiting for its files. Its downloads are kept until it is installed or cancelled.
                _pendingImport.update { waiting -> waiting?.takeIf { it.packName != pack.name } }
                if (_pendingImport.value == null) runCatching { ModpackImporter(packStore, ::status).discardDownloads() }
                val saved = choose(_settings.value.loader, pack)
                result.notes.forEach(::appendLog)
                val unsaved = if (saved) "" else " The choice could not be saved for next time."
                status("Installed ${pack.label}. It is selected on the Play tab.$unsaved${memoryAdvice(pack)}")
            }
            is ImportResult.NeedsFiles ->
                status("${result.packName} needs ${result.files.size} files that you must download yourself. See the Modpacks tab.")
        }
    }

    private fun memoryAdvice(pack: InstalledPack): String {
        val memory = _settings.value.maxMemoryMb
        val asked = pack.recommendedMemoryMb
        return when {
            asked != null && asked > memory -> " The pack asks for $asked MB of memory, and Settings allows $memory MB."
            asked == null && pack.managedNames().size >= LARGE_PACK_MODS && memory < LARGE_PACK_MEMORY_MB ->
                " A pack this large may need more than the $memory MB of memory that Settings allows."
            else -> ""
        }
    }

    /** Gives up an import that waits for files, and removes what it downloaded. */
    fun cancelImport() = changePacks("cancel import", "Could not remove the downloaded files") {
        _pendingImport.value = null
        ModpackImporter(packStore, ::status).discardDownloads()
        status("Import cancelled.")
    }

    /** Deletes an imported pack with its worlds. The window asks the player first. */
    fun removeModpack(pack: InstalledPack) = changePacks("remove modpack", "Could not remove ${pack.label}") {
        val dir = packStore.gameDir(pack.id)
        val claim = LaunchClaim.tryAcquire(dir) ?: throw PackException(ModpackImporter.PACK_BUSY)
        try {
            if (GameLauncher.isGameRunning(dir)) throw PackException("Minecraft is running from this modpack. Close it first.")
            if (_modpack.value?.id == pack.id) choose(_settings.value.loader, null)
            packStore.deleteContents(pack.id)
        } finally {
            claim.release()
        }
        packStore.deleteEmpty(pack.id)
        status("Removed ${pack.label}.")
    }

    /** Runs [work] in the background with the claim on the shared files, and reloads the list of packs afterwards. */
    private fun changePacks(name: String, failure: String, work: () -> Unit) {
        if (_busy.value) return
        if (_gameRunning.value) {
            status("Close Minecraft before changing modpacks.")
            return
        }
        _busy.value = true
        scope.launch(Dispatchers.IO) {
            var installClaim: LaunchClaim? = null
            try {
                installClaim = claimSharedFiles() ?: return@launch
                work()
            } catch (e: Exception) {
                Diagnostics.record(name, e)
                status("$failure: ${friendly(e)}")
            } finally {
                runCatching { reloadModpacks() }.onFailure { Diagnostics.record("list modpacks", it) }
                // The Mods tab may be open, and its list belongs to the folder that has just changed.
                refreshLocalMods()
                installClaim?.release()
                _busy.value = false
            }
        }
    }

    /** Reads the packs again. The chosen one may have been updated, or left incomplete by an import that failed. */
    private fun reloadModpacks() {
        _modpacks.value = packStore.list()
        _modpack.update { chosen -> chosen?.let { packStore.find(it.id) } }
        _modsInstalled.value = isReady()
    }

    /**
     * The chosen pack's record as it is on disk now. The caller holds the folder's claim. Another Lickity window may have
     * updated or removed the pack since this one read it, and a pack that is not fully installed must not start.
     */
    private fun readAgain(chosen: InstalledPack): InstalledPack {
        val current = packStore.find(chosen.id)
        if (current != null && current.complete) {
            _modpack.value = current
            _modpacks.update { packs -> packs.map { if (it.id == current.id) current else it } }
            _modsInstalled.value = isReady()
            return current
        }
        reloadModpacks()
        // If the pack is gone, the window now shows another game folder, so its list of mods must not stay.
        _localMods.value = emptyList()
        refreshLocalMods()
        throw PackException(
            if (current == null) {
                "${chosen.label} is no longer installed."
            } else {
                "${chosen.label} is not fully installed. Import it again on the Modpacks tab."
            },
        )
    }

    /** Stores the player's CurseForge API key, encrypted where the system can. */
    fun saveCurseForgeKey(typed: String) {
        val key = typed.trim()
        if (_busy.value) return
        if (!CurseForgeApi.isUsableKey(key)) {
            status("That is not a CurseForge API key. Copy the whole key, without spaces.")
            return
        }
        _busy.value = true
        scope.launch(Dispatchers.IO) {
            try {
                curseForgeVault.save(key)
                curseForgeKeyForNow = null
                status("CurseForge API key saved, encrypted for your account on this computer.")
            } catch (e: Exception) {
                Diagnostics.record("save CurseForge key", e)
                curseForgeKeyForNow = key
                status("The CurseForge API key could not be stored on this computer, so it is used only until you close Lickity.")
            } finally {
                _curseForgeKey.value = curseForgeKeyInUse()
                _busy.value = false
            }
        }
    }

    fun removeCurseForgeKey() {
        if (_busy.value) return
        curseForgeKeyForNow = null
        try {
            curseForgeVault.clear()
        } catch (e: Exception) {
            Diagnostics.record("remove CurseForge key", e)
            status("The key could not be removed. Delete $CURSEFORGE_KEY_FILE in the Lickity data folder.")
            return
        }
        _curseForgeKey.value = curseForgeKeyInUse()
        status("CurseForge API key removed.")
    }

    /** The same order as [readCurseForgeKey]. */
    private fun curseForgeKeyInUse(): CurseForgeKey = when {
        curseForgeKeyFromEnvironment() != null -> CurseForgeKey.ENVIRONMENT
        curseForgeKeyForNow != null -> CurseForgeKey.SESSION
        Files.exists(curseForgeKeyFile) -> CurseForgeKey.SAVED
        else -> CurseForgeKey.NONE
    }

    private fun curseForgeKeyFromEnvironment(): String? =
        System.getenv(CurseForgeApi.KEY_VARIABLE)?.trim()?.takeIf(CurseForgeApi::isUsableKey)

    private fun readCurseForgeKey(): String? = curseForgeKeyFromEnvironment() ?: curseForgeKeyForNow ?: try {
        curseForgeVault.load()
    } catch (e: IOException) {
        throw PackException("The saved CurseForge API key could not be read. Remove it on the Modpacks tab and enter it again.", e)
    }

    private fun downloadsFolder(): Path = Path.of(System.getProperty("user.home"), "Downloads")

    /** Opens the page of a file that the player must download. Only pages on CurseForge's own site are opened. */
    fun openPage(file: ManualFile) {
        val page = file.page ?: return
        if (ModpackImporter.isCurseForgePage(page) && Desktop.isDesktopSupported()) {
            runCatching { Desktop.getDesktop().browse(URI(page)) }.onFailure { status("Could not open the browser. The page is $page") }
        }
    }

    /** The checks for an imported pack before it starts. Missing mods are reported, not repaired: the player may have removed them. */
    private fun checkModpack(pack: InstalledPack) {
        PackSupport.check(pack.minecraft, "${pack.loader.name.lowercase()}-${pack.loaderVersion}")
        val missing = packStore.missingMods(pack)
        if (missing.isNotEmpty()) {
            appendLog("${missing.size} of the pack's mods are missing: ${missing.joinToString(", ")}. Import the pack again to restore them.")
        }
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
            var claim: LaunchClaim? = null
            var installClaim: LaunchClaim? = null
            // Set once the game has taken the claim. Until then this window releases it on the way out.
            var handedToGame = false
            try {
                // Taken before anything else, so two windows can never prepare or start Minecraft in one folder at once.
                val acquired = LaunchClaim.tryAcquire(gameDir)
                if (acquired == null) {
                    status(busyMessage())
                    return@launch
                }
                claim = acquired
                // This launcher only knows the games it started, so a game from another launcher window is checked for here.
                if (GameLauncher.isGameRunning(gameDir)) {
                    status("Minecraft is already running, or its lock file cannot be read. Close Minecraft before starting another copy.")
                    return@launch
                }
                val modpack = _modpack.value?.let(::readAgain)
                val pack = if (modpack == null) {
                    PackManifest.load(_settings.value.loader)
                } else {
                    checkModpack(modpack)
                    // Only the game and the loader are installed. An imported pack never gets Lickity's own mods.
                    PackManifest.load(modpack.loader).copy(mods = emptyList())
                }
                installClaim = claimSharedFiles() ?: return@launch
                val javaExe = JavaRuntime.ensureInstalled(::status)
                // Checks everything again. After the first run this is quick, and any damaged or missing file is repaired.
                val game = GameInstaller(pack, gameDir, ::status).install(_settings.value, javaExe)
                installClaim.release()
                val left = _settings.value.removedJvmOptions()
                if (left.isNotEmpty()) appendLog("Left out of the JVM options: ${left.joinToString(" ")}")
                val command = GameLauncher.buildCommand(javaExe, game, _settings.value, session)
                status("Starting Minecraft...")
                val process = GameLauncher.start(command, game.gameDir, acquired, ::appendLog)
                handedToGame = true
                _gameRunning.value = true
                status("Minecraft is running. Logs are in ${AppPaths.logsDir}")
                // Attached last. If the game has already exited, this runs at once, and its "closed" message must be the one shown.
                process.onExit().thenRun {
                    _gameRunning.value = false
                    status("Minecraft closed. Logs are in ${AppPaths.logsDir}")
                }
            } catch (e: Exception) {
                Diagnostics.record("play", e)
                status("Could not start: ${friendly(e)}")
            } finally {
                installClaim?.release()
                if (!handedToGame) claim?.release()
                _busy.value = false
            }
        }
    }

    /** Short text for the window. The full error goes to launcher.log (see Diagnostics). */
    private fun friendly(error: Throwable): String = when (error) {
        is MicrosoftAuth.AuthException -> error.message ?: "Sign-in failed."
        is PackException -> error.message
        is HttpTimeoutException -> "The connection timed out. Check your internet connection and try again."
        is IOException -> "A network or file error happened. Check your connection and disk space, then try again."
        else -> "Something unexpected went wrong. Details are in launcher.log in the logs folder."
    }
}

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Lickity Launcher") {
        LauncherRoot()
    }
}

/** Holds the light or dark choice and applies it to the whole window. Starts in light mode. */
@Composable
fun LauncherRoot() {
    var dark by remember { mutableStateOf(false) }
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        LauncherScreen(dark = dark, onToggleDark = { dark = !dark })
    }
}

/** The screens of the launcher window, shown as tabs. */
private enum class Page { Play, Mods, Modpacks, Settings }

@Composable
fun LauncherScreen(dark: Boolean = false, onToggleDark: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val model = remember { LauncherModel(scope) }
    var page by remember { mutableStateOf(Page.Play) }

    val status by model.status.collectAsState()
    val busy by model.busy.collectAsState()
    val gameRunning by model.gameRunning.collectAsState()
    val session by model.session.collectAsState()
    val modsInstalled by model.modsInstalled.collectAsState()
    val instructions by model.deviceInstructions.collectAsState()
    val log by model.log.collectAsState()
    val localMods by model.localMods.collectAsState()
    val modpack by model.modpack.collectAsState()
    val modpacks by model.modpacks.collectAsState()
    val settings by model.settings.collectAsState()
    // Read once: the client ID comes from the environment, the built-in value, or local.properties at launch.
    val signInConfigured = remember { AzureConfig.clientId() != null }

    LaunchedEffect(page) {
        if (page == Page.Mods) model.refreshLocalMods()
    }

    // Surface paints the window background and sets the text colour for every child, so dark mode covers the whole window.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Lickity", fontSize = 32.sp)
                Text(DISCLAIMER, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = onToggleDark) { Text(if (dark) "Light mode" else "Dark mode") }
        }
        TabRow(selectedTabIndex = page.ordinal) {
            Page.entries.forEach { p ->
                Tab(selected = page == p, onClick = { page = p }, text = { Text(p.name) })
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (page) {
                Page.Play -> Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LoaderChoice(
                        selected = settings.loader.takeIf { modpack == null },
                        enabled = !busy && !gameRunning,
                        onSelect = model::selectLoader,
                    )
                    if (modpacks.isNotEmpty()) {
                        ModpackChoice(modpacks, modpack?.id, enabled = !busy && !gameRunning, onSelect = model::selectModpack)
                    }
                    if (modpack?.complete == false) {
                        Text("This modpack was not fully installed. Import it again on the Modpacks tab.", fontSize = 14.sp)
                    }
                    Surface(
                        tonalElevation = 2.dp,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(status, fontSize = 16.sp)
                            instructions?.let { Text(it, fontSize = 18.sp) }
                            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (session == null) {
                            Button(onClick = { model.signIn() }, enabled = !busy && signInConfigured) {
                                Text("Sign in with Microsoft")
                            }
                        } else {
                            if (modpack == null) {
                                OutlinedButton(onClick = { model.installMods() }, enabled = !busy && !gameRunning) {
                                    Text(if (modsInstalled) "Reinstall pack mods" else "Install pack mods")
                                }
                            }
                            Button(
                                onClick = { model.play() },
                                enabled = !busy && !gameRunning && modsInstalled,
                            ) { Text("Play") }
                            OutlinedButton(onClick = { model.signOut() }, enabled = !busy) { Text("Sign out and forget") }
                        }
                    }
                    Text("Activity", fontSize = 14.sp)
                    LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        items(log) { line -> Text(line, fontSize = 12.sp) }
                    }
                }
                Page.Mods -> {
                    val loader = modpack?.loader ?: settings.loader
                    ModsPage(model, modpack?.label ?: loader.displayName, loader, localMods, busy, gameRunning)
                }
                Page.Modpacks -> ModpacksPage(model, status, busy, gameRunning)
                Page.Settings -> SettingsPanel(model)
            }
        }
    }
    }
}

/** Chooses between the mod loaders. Each has its own game folder, so switching never mixes their mods. */
@Composable
private fun LoaderChoice(selected: ModLoader?, enabled: Boolean, onSelect: (ModLoader) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Mod loader", modifier = Modifier.padding(end = 8.dp))
        ModLoader.entries.forEach { loader ->
            RadioChoice(loader.displayName, selected = loader == selected, enabled = enabled) { onSelect(loader) }
        }
    }
}

/** Chooses one of the imported modpacks instead of Lickity's own pack. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModpackChoice(packs: List<InstalledPack>, selectedId: String?, enabled: Boolean, onSelect: (InstalledPack) -> Unit) {
    FlowRow(verticalArrangement = Arrangement.Center) {
        Text("Modpack", modifier = Modifier.padding(end = 8.dp, top = 8.dp))
        packs.forEach { pack ->
            RadioChoice(pack.label, selected = pack.id == selectedId, enabled = enabled) { onSelect(pack) }
        }
    }
}

@Composable
private fun RadioChoice(label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(end = 16.dp),
    ) {
        // The whole row is the button, so the label can be clicked too.
        RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(8.dp))
        Text(label)
    }
}

@Composable
private fun ModsPage(
    model: LauncherModel,
    packName: String,
    loader: ModLoader,
    mods: List<LocalMods.Entry>,
    busy: Boolean,
    gameRunning: Boolean,
) {
    val canChange = !busy && !gameRunning
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Mods in your $packName game folder", fontSize = 20.sp)
        Text(
            "Mods you add run with the same access as Minecraft. Only add mods you trust, from their official source.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    chooseJar(loader)?.let { file ->
                        model.changeLocalMods { dir, managed -> LocalMods.addFile(file, dir, managed, loader) }
                    }
                },
                enabled = canChange,
            ) { Text("Add a mod (.jar or .zip)") }
            OutlinedButton(onClick = { model.refreshLocalMods() }, enabled = !busy) { Text("Refresh") }
        }
        if (mods.isEmpty()) {
            Text("No mods yet. Install pack mods on the Play tab, or add your own jar here.", fontSize = 14.sp)
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(mods, key = { it.fileName }) { mod ->
                ModRow(
                    mod = mod,
                    canChange = canChange,
                    onToggle = { on ->
                        model.changeLocalMods { dir, managed -> LocalMods.setEnabled(dir, mod.fileName, on, managed) }
                    },
                    onRemove = {
                        model.changeLocalMods { dir, managed -> LocalMods.remove(dir, mod.fileName, managed) }
                    },
                )
            }
        }
    }
}

@Composable
private fun ModRow(mod: LocalMods.Entry, canChange: Boolean, onToggle: (Boolean) -> Unit, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        val label = mod.fileName.removeSuffix(LocalMods.DISABLED_SUFFIX)
        Text(if (mod.enabled) label else "$label (off)", modifier = Modifier.weight(1f))
        if (mod.managed) {
            Text("From the pack", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Checkbox(checked = mod.enabled, onCheckedChange = onToggle, enabled = canChange)
            OutlinedButton(onClick = onRemove, enabled = canChange) { Text("Remove") }
        }
    }
}

/** Asks for a mod .jar or .zip with the system file dialog. Returns null if the player cancels. */
private fun chooseJar(loader: ModLoader): Path? {
    val dialog = FileDialog(null as Frame?, "Choose a ${loader.displayName} mod (.jar or .zip)", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.endsWith(".jar", ignoreCase = true) || name.endsWith(".zip", ignoreCase = true) }
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name).toPath()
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
