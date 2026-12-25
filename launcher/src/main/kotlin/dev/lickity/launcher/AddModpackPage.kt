package dev.lickity.launcher

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.lickity.launcher.modpack.CurseForgeApi
import dev.lickity.launcher.modpack.ModpackImporter
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Path

/** Imports CurseForge modpacks. Lickity suggests none; the player brings their own. */
@Composable
internal fun AddModpackPage(state: WindowState, actions: LauncherActions) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
        item { Text("Add a modpack", Modifier.padding(top = 24.dp), style = Type.title) }
        state.pendingImport?.let { waiting -> item { ManualFiles(waiting, state.canChange, actions) } }
        item { ImportFromApp(state.canChange, actions) }
        item { ImportFromZip(state, actions) }
        item {
            Note(
                "Lickity runs Minecraft 1.21.1 modpacks for NeoForge and Fabric. To update a pack you already have, import the new version " +
                    "here. Your worlds and options stay, but back up your worlds first.",
                Modifier.padding(bottom = 24.dp),
            )
        }
    }
}

@Composable
private fun ImportFromApp(canChange: Boolean, actions: LauncherActions) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("From the CurseForge app")
        Body(
            "Install the pack in the CurseForge app first. Then open its folder and choose the file ${ModpackImporter.INSTANCE_FILE}. " +
                "Lickity copies the mods and settings, and leaves the CurseForge folder as it is.",
        )
        Body("Worlds are not copied. To bring one along, copy its folder from saves yourself.")
        FilledAction("Choose ${ModpackImporter.INSTANCE_FILE}", canChange) { chooseInstanceFile()?.let(actions::importAppFolder) }
    }
}

@Composable
private fun ImportFromZip(state: WindowState, actions: LauncherActions) {
    var key by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("From a modpack zip")
        Body(
            "The zip only lists its mods, so Lickity downloads them from CurseForge. That needs your own API key from " +
                "console.curseforge.com. Do not share the key.",
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when (state.curseForgeKey) {
                CurseForgeKey.ENVIRONMENT -> Body("Using the API key from ${CurseForgeApi.KEY_VARIABLE}.")
                CurseForgeKey.NONE -> {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text("CurseForge API key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.width(360.dp),
                    )
                    QuietAction("Save key", !state.busy && key.isNotBlank()) {
                        actions.saveCurseForgeKey(key)
                        key = ""
                    }
                }
                CurseForgeKey.SAVED, CurseForgeKey.SESSION -> {
                    Body(if (state.curseForgeKey == CurseForgeKey.SAVED) "Your API key is saved." else "Your API key is used until you close Lickity.")
                    QuietAction("Remove key", !state.busy) { actions.removeCurseForgeKey() }
                }
            }
        }
        FilledAction("Choose a modpack zip", state.canChange) {
            chooseFile("Choose a CurseForge modpack zip", "*.zip")?.let { actions.importZip(it) }
        }
    }
}

/** The files that only the player can download, with the way to go on once they have them. */
@Composable
private fun ManualFiles(waiting: PendingImport, canChange: Boolean, actions: LauncherActions) {
    val edge = if (isSimple) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer, border = edge) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Heading("Files left to download for ${waiting.packName}: ${waiting.files.size}")
            Body(
                "The authors of these files allow downloads only from the CurseForge site. Download each file, then continue. Lickity " +
                    "looks in your Downloads folder.",
            )
            Column(verticalArrangement = Arrangement.spacedBy(if (isSimple) 8.dp else 0.dp)) {
                waiting.files.forEach { file ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(file.fileName, Modifier.weight(1f), style = Type.body)
                        TextAction("Open page", file.page != null) { actions.openPage(file) }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(if (isSimple) 10.dp else 0.dp)) {
                FilledAction("Continue", canChange) { actions.importZip(waiting.zip) }
                QuietAction("Look in another folder", canChange) {
                    chooseFile("Choose any of the files you downloaded", "*.*")?.parent?.let { actions.importZip(waiting.zip, it) }
                }
                QuietAction("Cancel import", canChange) { actions.cancelImport() }
            }
        }
    }
}

private fun chooseInstanceFile(): Path? {
    // Where the CurseForge app keeps its packs unless the player moved them.
    val usual = File(System.getProperty("user.home"), "curseforge/minecraft/Instances")
    return chooseFile("Choose ${ModpackImporter.INSTANCE_FILE} in the pack's folder", ModpackImporter.INSTANCE_FILE, usual.takeIf { it.isDirectory })
}

/** Asks for a file with the system dialog. [pattern] fills the name field, which is how Windows filters the list. */
private fun chooseFile(title: String, pattern: String, folder: File? = null): Path? {
    val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
    folder?.let { dialog.directory = it.path }
    dialog.file = pattern
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name).toPath()
}
