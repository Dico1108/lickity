package dev.lickity.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lickity.launcher.mods.LocalMods
import dev.lickity.launcher.pack.ModLoader
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.nio.file.Path

/** With more mods than this, the list has a search field. */
private const val SEARCH_FROM = 12

private enum class Section(val title: String) { MODS("Mods"), LOG("Log") }

/** The chosen entry: its land in the scenery look, the big button, its mods, and the log. */
@Composable
internal fun EntryPage(state: WindowState, actions: LauncherActions, onAddModpack: () -> Unit) {
    val pack = state.modpack
    val entry = pack?.id ?: state.settings.loader.name
    val landscape = remember(entry) { pack?.let { Landscape.ofModpack(it.id) } ?: Landscape.of(state.settings.loader) }
    var section by remember { mutableStateOf(Section.MODS) }
    var removing by remember(entry) { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The sign-in code needs the room more than the picture does.
        val sceneHeight = (maxHeight * if (state.signInCode == null) 0.33f else 0.2f).coerceIn(80.dp, 260.dp)
        Column {
            if (!isSimple) {
                val ground = MaterialTheme.colorScheme.background
                LandscapeView(landscape, state.settings.darkMode, ground, block = 8.dp, Modifier.fillMaxWidth().height(sceneHeight))
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 20.dp, top = if (isSimple) 24.dp else 4.dp, bottom = if (isSimple) 20.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(pack?.label ?: entryName(state.settings.loader), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(summary(state), style = Type.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                NextButton(state, actions, onAddModpack)
            }
            state.signInCode?.let { CodePanel(it) }
            val edge = if (isSimple) 20.dp else 12.dp
            Row(Modifier.fillMaxWidth().padding(start = edge, end = edge, bottom = if (isSimple) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                Section.entries.forEach { s -> SectionTab(s.title, section == s) { section = s } }
                Spacer(Modifier.weight(1f))
                if (pack != null) {
                    TextAction("Remove modpack", state.canChange, danger = true) { removing = true }
                } else if (state.modsInstalled && state.username != null) {
                    TextAction("Reinstall mods", state.canChange, onClick = actions::installMods)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            when (section) {
                Section.MODS -> ModList(state, actions, entry)
                Section.LOG -> Log(state.log)
            }
        }
    }

    if (removing && pack != null) {
        AlertDialog(
            onDismissRequest = { removing = false },
            // Black on black needs an edge.
            modifier = if (isSimple) Modifier.noticesKeyboard().border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.extraLarge) else Modifier,
            title = { Text("Remove ${pack.label}?") },
            text = { Text("This deletes the modpack's folder, including its worlds and screenshots. It cannot be undone.") },
            confirmButton = {
                TextAction("Delete modpack and worlds", danger = true) {
                    removing = false
                    actions.removeModpack(pack)
                }
            },
            dismissButton = { TextAction("Keep") { removing = false } },
        )
    }
}

private fun summary(state: WindowState): String {
    val pack = state.modpack ?: return "Minecraft 1.21.1 with Lickity's performance mods."
    if (!pack.complete) return "This modpack was not fully installed."
    return "Minecraft ${pack.minecraft} on ${pack.loader.displayName}, with ${pack.managedNames().size} mods from the pack."
}

@Composable
private fun SectionTab(title: String, selected: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (isSimple) {
        Text(
            title,
            Modifier.choice(selected, chosen = colors.surface, onSelect = onSelect).padding(horizontal = 18.dp, vertical = 6.dp),
            style = Type.body,
        )
        return
    }
    Text(
        title,
        Modifier
            .selectable(selected, role = Role.Tab, onClick = onSelect)
            .drawBehind {
                val line = 4.dp.toPx()
                if (selected) drawRect(colors.primary, Offset(12.dp.toPx(), size.height - line), Size(size.width - 24.dp.toPx(), line))
            }
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
        style = Type.heading,
        color = if (selected) colors.onBackground else colors.onSurfaceVariant,
    )
}

@Composable
private fun NextButton(state: WindowState, actions: LauncherActions, onAddModpack: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        when (nextStep(state)) {
            NextStep.SIGN_IN -> BigButton("Sign in with Microsoft", !state.busy && state.canSignIn, actions::signIn)
            NextStep.IMPORT_AGAIN -> BigButton("Import again", !state.busy, onAddModpack)
            NextStep.INSTALL_MODS -> BigButton("Install mods", !state.busy, actions::installMods)
            NextStep.PLAY -> BigButton("Play", !state.busy, actions::play)
            NextStep.RUNNING -> BigButton("Minecraft is open", false) {}
        }
        if (nextStep(state) == NextStep.SIGN_IN && !state.canSignIn) Note("Sign-in is not set up in this build.")
    }
}

@Composable
private fun CodePanel(code: SignInCode) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        SelectionContainer(Modifier.weight(1f)) {
            Column {
                Text("Enter this code at ${code.link}", style = Type.body)
                Text(code.code, style = Type.title, letterSpacing = 3.sp)
            }
        }
        FilledAction("Copy code") {
            runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(code.code), null) }
        }
    }
}

@Composable
private fun ModList(state: WindowState, actions: LauncherActions, entry: String) {
    var search by remember(entry) { mutableStateOf("") }
    val all = state.mods.orEmpty()
    val found = remember(all, search) { all.filter { it.fileName.contains(search.trim(), ignoreCase = true) } }
    val (fromPack, own) = found.partition { it.managed }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        item {
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledAction("Add a mod", state.canChange) {
                    val loader = state.loader
                    chooseJar(loader)?.let { file -> actions.changeLocalMods { dir, managed -> LocalMods.addFile(file, dir, managed, loader) } }
                }
                QuietAction("Refresh", !state.busy) { actions.refreshLocalMods() }
                // It stays while it holds text, or a shorter list would be filtered with no way to clear it.
                if (all.size > SEARCH_FROM || search.isNotEmpty()) SearchField(search, { search = it }, Modifier.weight(1f).widthIn(max = 320.dp))
            }
            Note(
                "Add .jar or .zip files made for ${state.loader.displayName}. A mod can do anything Minecraft can on this computer, so " +
                    "get it from its official page.",
                Modifier.padding(vertical = 10.dp),
            )
        }
        when {
            state.mods == null -> Unit
            all.isEmpty() -> item {
                val next = if (state.modpack == null) " Lickity's own are added when you choose Install mods, after you sign in." else ""
                Body("There are no mods here yet.$next", Modifier.padding(vertical = 8.dp))
            }
            found.isEmpty() -> item { Body("No mod file name contains \"${search.trim()}\".", Modifier.padding(vertical = 12.dp)) }
        }
        group("Added by you", own) { OwnModRow(it, state.canChange, actions) }
        group("From the pack", fromPack) { ModName(it, Modifier.padding(vertical = 5.dp)) }
        item { Text("", Modifier.height(16.dp)) }
    }
}

/** As high as the buttons beside it, which Material's own field is not. */
@Composable
private fun SearchField(text: String, onChange: (String) -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        text,
        onChange,
        modifier.semantics { contentDescription = "Find a mod" },
        singleLine = true,
        textStyle = Type.body.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        decorationBox = { field ->
            Box(
                Modifier
                    .height(40.dp)
                    .background(colors.surface, MaterialTheme.shapes.medium)
                    .border(1.dp, colors.outline, MaterialTheme.shapes.medium)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) Text("Find a mod", style = Type.body, color = colors.onSurfaceVariant)
                field()
            }
        },
    )
}

private fun LazyListScope.group(title: String, mods: List<LocalMods.Entry>, row: @Composable (LocalMods.Entry) -> Unit) {
    if (mods.isEmpty()) return
    item(key = title) { Heading("$title (${mods.size})", Modifier.padding(top = 16.dp, bottom = 6.dp)) }
    items(mods, key = { it.fileName }) { row(it) }
}

@Composable
private fun OwnModRow(mod: LocalMods.Entry, canChange: Boolean, actions: LauncherActions) {
    val name = mod.shownName
    Row(Modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Switch(
            mod.enabled,
            { on -> actions.changeLocalMods { dir, managed -> LocalMods.setEnabled(dir, mod.fileName, on, managed) } },
            Modifier.semantics { contentDescription = "Use $name" },
            enabled = canChange,
            colors = switchColors(),
        )
        ModName(mod, Modifier.weight(1f))
        TextAction("Remove", canChange) { actions.changeLocalMods { dir, managed -> LocalMods.remove(dir, mod.fileName, managed) } }
    }
}

@Composable
private fun ModName(mod: LocalMods.Entry, modifier: Modifier) = Text(
    if (mod.enabled) mod.shownName else "${mod.shownName} (off)",
    modifier,
    style = Type.body,
    color = if (mod.enabled) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
)

private val LocalMods.Entry.shownName: String get() = fileName.removeSuffix(LocalMods.DISABLED_SUFFIX)

/** The newest line is at the bottom, and the list stays there unless the player scrolls up. */
@Composable
private fun Log(lines: List<LogLine>) {
    if (lines.isEmpty()) {
        Body("Nothing has happened yet. Lines from Lickity and Minecraft appear here.", Modifier.padding(24.dp))
        return
    }
    val list = rememberLazyListState()
    // The keys hold the list on the line being read. At the bottom, that would keep it from following the newest line.
    SideEffect {
        if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
    }
    SelectionContainer {
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp),
            list,
            reverseLayout = true,
            verticalArrangement = Arrangement.Top,
        ) {
            items(lines.asReversed(), key = { it.id }) { Text(it.text, Modifier.padding(vertical = 1.dp), style = Type.small) }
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
