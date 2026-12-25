package dev.lickity.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lickity.launcher.config.AzureConfig
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.config.Look
import dev.lickity.launcher.modpack.InstalledPack
import dev.lickity.launcher.modpack.ManualFile
import dev.lickity.launcher.mods.LocalMods
import dev.lickity.launcher.pack.ModLoader
import java.nio.file.Path

private const val DISCLAIMER = "NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT."

/** What the window can ask the launcher to do. */
interface LauncherActions {
    fun signIn()
    fun signOut()
    fun installMods()
    fun play()
    fun selectLoader(loader: ModLoader)
    fun selectModpack(pack: InstalledPack)
    fun refreshLocalMods()
    fun changeLocalMods(action: (Path, Set<String>) -> LocalMods.Result)
    fun importAppFolder(instanceFile: Path)
    fun importZip(zip: Path, downloads: Path = Path.of(System.getProperty("user.home"), "Downloads"))
    fun cancelImport()
    fun openPage(file: ManualFile)
    fun removeModpack(pack: InstalledPack)
    fun saveCurseForgeKey(typed: String)
    fun removeCurseForgeKey()
    fun updateSettings(transform: (LauncherSettings) -> LauncherSettings)
    fun saveSettings()
    fun chooseLook(look: Look, darkMode: Boolean)
}

/** Everything the window shows. */
data class WindowState(
    val status: String = "",
    val busy: Boolean = false,
    val gameRunning: Boolean = false,
    /** The signed-in player's name, or null. */
    val username: String? = null,
    /** False if this build has no Azure client ID, so nobody can sign in. */
    val canSignIn: Boolean = true,
    val signInCode: SignInCode? = null,
    val modsInstalled: Boolean = false,
    val log: List<LogLine> = emptyList(),
    /** Null until the mods folder has been read. */
    val mods: List<LocalMods.Entry>? = null,
    /** How many packs have been imported in this window. */
    val importsDone: Int = 0,
    /** The chosen imported pack, or null for Lickity's own pack. */
    val modpack: InstalledPack? = null,
    val modpacks: List<InstalledPack> = emptyList(),
    val pendingImport: PendingImport? = null,
    val curseForgeKey: CurseForgeKey = CurseForgeKey.NONE,
    val settings: LauncherSettings = LauncherSettings(),
    val settingsNotice: String? = null,
) {
    /** Mods, packs, and the choice of pack stay as they are while work or a game is running. */
    val canChange: Boolean get() = !busy && !gameRunning

    val loader: ModLoader get() = modpack?.loader ?: settings.loader
}

/** What the big button does. There is always one, and it is the next thing the player needs. */
internal enum class NextStep { SIGN_IN, IMPORT_AGAIN, INSTALL_MODS, PLAY, RUNNING }

internal fun nextStep(state: WindowState): NextStep = when {
    state.gameRunning -> NextStep.RUNNING
    state.modpack?.complete == false -> NextStep.IMPORT_AGAIN
    state.username == null -> NextStep.SIGN_IN
    !state.modsInstalled -> NextStep.INSTALL_MODS
    else -> NextStep.PLAY
}

internal enum class Page { ENTRY, ADD_MODPACK, SETTINGS }

/** Applies the chosen look to the whole window. */
@Composable
fun LauncherRoot() {
    val scope = rememberCoroutineScope()
    val model = remember { LauncherModel(scope) }
    // Read once: the client ID comes from the environment, the built-in value, or local.properties at launch.
    val canSignIn = remember { AzureConfig.clientId() != null }
    val state = collect(model, canSignIn)
    LickityTheme(state.settings.look, state.settings.darkMode) { LauncherScreen(state, model) }
}

@Composable
private fun collect(model: LauncherModel, canSignIn: Boolean): WindowState {
    val status by model.status.collectAsState()
    val busy by model.busy.collectAsState()
    val gameRunning by model.gameRunning.collectAsState()
    val session by model.session.collectAsState()
    val signInCode by model.signInCode.collectAsState()
    val modsInstalled by model.modsInstalled.collectAsState()
    val log by model.log.collectAsState()
    val mods by model.localMods.collectAsState()
    val modpack by model.modpack.collectAsState()
    val modpacks by model.modpacks.collectAsState()
    val importsDone by model.importsDone.collectAsState()
    val pendingImport by model.pendingImport.collectAsState()
    val curseForgeKey by model.curseForgeKey.collectAsState()
    val settings by model.settings.collectAsState()
    val settingsNotice by model.settingsNotice.collectAsState()
    return WindowState(
        status, busy, gameRunning, session?.username, canSignIn, signInCode, modsInstalled, log, mods, importsDone, modpack, modpacks,
        pendingImport, curseForgeKey, settings, settingsNotice,
    )
}

@Composable
internal fun LauncherScreen(state: WindowState, actions: LauncherActions, firstPage: Page = Page.ENTRY) {
    var page by remember { mutableStateOf(firstPage) }
    val entry = state.modpack?.id ?: state.settings.loader.name

    // An import selects its pack when it finishes, so the window shows it.
    var shown by remember { mutableStateOf(entry to state.importsDone) }
    LaunchedEffect(entry, state.importsDone) {
        if (shown != entry to state.importsDone) page = Page.ENTRY
        shown = entry to state.importsDone
    }
    // Read at once, even while a sign-in is running. Read again when work ends, because it may have changed the mods.
    LaunchedEffect(entry, page) {
        if (page == Page.ENTRY) actions.refreshLocalMods()
    }
    LaunchedEffect(state.busy) {
        if (page == Page.ENTRY && !state.busy) actions.refreshLocalMods()
    }

    // Surface paints the window background and sets the text colour for every child, so a look covers the whole window.
    Surface(Modifier.fillMaxSize().noticesKeyboard(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
        Row {
            Sidebar(state, actions, page, onPage = { page = it })
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (page) {
                        Page.ENTRY -> EntryPage(state, actions, onAddModpack = { page = Page.ADD_MODPACK })
                        Page.ADD_MODPACK -> AddModpackPage(state, actions)
                        Page.SETTINGS -> SettingsPage(state, actions)
                    }
                }
                StatusLine(state)
            }
        }
    }
}

/** The list of everything Play can start, with the account and the settings below it. */
@Composable
private fun Sidebar(
    state: WindowState,
    actions: LauncherActions,
    page: Page,
    onPage: (Page) -> Unit,
) {
    val dark = state.settings.darkMode
    Column(Modifier.width(248.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp)) {
        if (isSimple) {
            Text("Lickity", Modifier.padding(start = 12.dp, top = 10.dp, bottom = 8.dp).semantics { heading() }, style = Type.title)
        } else {
            Wordmark(MaterialTheme.colorScheme.onBackground, Modifier.padding(start = 8.dp, top = 12.dp, bottom = 16.dp).size(120.dp, 36.dp))
        }
        // The list cuts off what is outside it, so the light around the first row needs room.
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = if (isSimple) 10.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(ModLoader.entries, key = { it.name }) { loader ->
                val chosen = state.modpack == null && state.settings.loader == loader
                EntryRow(Landscape.of(loader), entryName(loader), "Performance mods", dark, chosen && page == Page.ENTRY, chosen || state.canChange) {
                    actions.selectLoader(loader)
                    onPage(Page.ENTRY)
                }
            }
            items(state.modpacks, key = { it.id }) { pack ->
                val chosen = state.modpack?.id == pack.id
                val note = if (pack.complete) "${pack.loader.displayName} modpack" else "Not fully installed"
                EntryRow(Landscape.ofModpack(pack.id), pack.label, note, dark, chosen && page == Page.ENTRY, chosen || state.canChange) {
                    actions.selectModpack(pack)
                    onPage(Page.ENTRY)
                }
            }
            item { PageRow("Add a modpack", page == Page.ADD_MODPACK) { onPage(Page.ADD_MODPACK) } }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        PageRow("Settings", page == Page.SETTINGS) { onPage(Page.SETTINGS) }
        if (!isSimple) {
            TextAction(if (dark) "Light mode" else "Dark mode", wide = true) { actions.chooseLook(state.settings.look, !dark) }
        }
        if (state.username != null) {
            Text(
                "Signed in as ${state.username}",
                Modifier.padding(start = 12.dp, top = 8.dp, bottom = if (isSimple) 8.dp else 0.dp),
                style = Type.small,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextAction("Sign out and forget", !state.busy, wide = true, onClick = actions::signOut)
        }
    }
}

internal fun entryName(loader: ModLoader) = "Lickity for ${loader.displayName}"

@Composable
private fun EntryRow(
    landscape: Landscape,
    name: String,
    note: String,
    dark: Boolean,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .choice(selected, enabled, chosen = colors.surface, onSelect = onSelect)
            .padding(horizontal = if (isSimple) 12.dp else 8.dp, vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.5f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!isSimple) {
            val ground = if (dark) colors.background else colors.onPrimaryContainer
            LandscapeView(landscape, dark, ground, block = 3.dp, Modifier.size(42.dp).clip(MaterialTheme.shapes.small))
            Spacer(Modifier.width(12.dp))
        }
        Column {
            Text(name, style = Type.body, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(note, style = Type.small, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun PageRow(name: String, selected: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(
        name,
        Modifier
            .fillMaxWidth()
            .choice(selected, chosen = colors.surface, onSelect = onSelect)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        style = Type.body,
        fontWeight = FontWeight.SemiBold,
        color = colors.primary,
    )
}

/** What the launcher is doing, or what went wrong. It is on every page, because every page starts work. */
@Composable
private fun StatusLine(state: WindowState) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        if (state.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), trackColor = colors.outlineVariant)
        } else {
            HorizontalDivider(thickness = 3.dp, color = colors.outlineVariant)
        }
        Text(
            state.status,
            Modifier.heightIn(min = 40.dp).padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = Type.body,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Text(DISCLAIMER, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), style = Type.small.copy(fontSize = 11.sp, lineHeight = 14.sp), color = colors.onSurfaceVariant)
    }
}
