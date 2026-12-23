package dev.lickity.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lickity.launcher.modpack.CurseForgeApi
import dev.lickity.launcher.modpack.InstalledPack
import dev.lickity.launcher.modpack.ModpackImporter
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Path

/** Imports CurseForge modpacks, and lists the ones already imported. Lickity suggests none; the player brings their own. */
@Composable
internal fun ModpacksPage(model: LauncherModel, status: String, busy: Boolean, gameRunning: Boolean) {
    val packs by model.modpacks.collectAsState()
    val pending by model.pendingImport.collectAsState()
    val key by model.curseForgeKey.collectAsState()
    var removing by remember { mutableStateOf<InstalledPack?>(null) }
    val canChange = !busy && !gameRunning

    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(status, fontSize = 14.sp)
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        pending?.let { waiting -> manualFiles(model, waiting, canChange) }
        item { ImportFromApp(model, canChange) }
        item { ImportFromZip(model, key, busy, canChange) }
        item { Text("Imported modpacks", fontSize = 20.sp) }
        if (packs.isEmpty()) item { Text("None yet.", fontSize = 14.sp) }
        items(packs, key = { it.id }) { pack ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(pack.label)
                    val state = if (pack.complete) "${pack.managedNames().size} mods" else "not fully installed, import it again"
                    Note("${pack.loader.displayName} ${pack.loaderVersion}, $state")
                }
                OutlinedButton(onClick = { removing = pack }, enabled = canChange) { Text("Remove") }
            }
        }
    }

    removing?.let { pack ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${pack.label}?") },
            text = { Text("This deletes the modpack's folder, including its worlds and screenshots. It cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    model.removeModpack(pack)
                }) { Text("Delete modpack and worlds") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun ImportFromApp(model: LauncherModel, canChange: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Import from the CurseForge app", fontSize = 20.sp)
        Note(
            "Needs no key. Install the pack in the CurseForge app, then open its folder there and choose the file " +
                "${ModpackImporter.INSTANCE_FILE}. The files are copied, and the CurseForge app's folder is not changed.",
        )
        Button(onClick = { chooseInstanceFile()?.let(model::importAppFolder) }, enabled = canChange) { Text("Choose ${ModpackImporter.INSTANCE_FILE}") }
    }
}

@Composable
private fun ImportFromZip(model: LauncherModel, savedKey: CurseForgeKey, busy: Boolean, canChange: Boolean) {
    var key by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Import a CurseForge modpack zip", fontSize = 20.sp)
        Note(
            "The zip lists its mods, and Lickity downloads them from CurseForge. CurseForge requires an API key for that. Use " +
                "your own key from console.curseforge.com, and do not share it.",
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (savedKey == CurseForgeKey.ENVIRONMENT) {
                Text("Using the API key from ${CurseForgeApi.KEY_VARIABLE}.")
            } else if (savedKey != CurseForgeKey.NONE) {
                Text(if (savedKey == CurseForgeKey.SAVED) "API key saved." else "API key in use until you close Lickity.")
                OutlinedButton(onClick = { model.removeCurseForgeKey() }, enabled = !busy) { Text("Remove key") }
            } else {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("CurseForge API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        model.saveCurseForgeKey(key)
                        key = ""
                    },
                    enabled = !busy && key.isNotBlank(),
                ) { Text("Save key") }
            }
        }
        Button(onClick = { chooseFile("Choose a CurseForge modpack zip", "*.zip")?.let { model.importZip(it) } }, enabled = canChange) {
            Text("Choose a modpack zip")
        }
    }
}

/** The files that only the player can download, with the way to go on once they have them. */
private fun LazyListScope.manualFiles(model: LauncherModel, waiting: PendingImport, canChange: Boolean) {
    item {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${waiting.packName} needs ${waiting.files.size} more files", fontSize = 20.sp)
            Note(
                "The authors of these files let players download them only from the CurseForge site. Download each one, then " +
                    "continue. Lickity finds them in your Downloads folder.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { model.importZip(waiting.zip) }, enabled = canChange) { Text("Continue") }
                OutlinedButton(
                    onClick = {
                        chooseFile("Choose any of the files you downloaded", "*.*")?.parent?.let { model.importZip(waiting.zip, listOf(it)) }
                    },
                    enabled = canChange,
                ) { Text("I saved them in another folder") }
                OutlinedButton(onClick = { model.cancelImport() }, enabled = canChange) { Text("Cancel import") }
            }
        }
    }
    items(waiting.files) { file ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(file.fileName, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { model.openPage(file) }, enabled = file.page != null) { Text("Open page") }
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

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
