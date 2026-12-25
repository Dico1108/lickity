package dev.lickity.launcher

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.lickity.launcher.config.LauncherSettings
import dev.lickity.launcher.config.Look
import java.util.Locale

@Composable
internal fun SettingsPage(state: WindowState, actions: LauncherActions) {
    val settings = state.settings
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) { SettingsFields(settings, actions) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FilledAction("Save settings") { actions.saveSettings() }
            state.settingsNotice?.let { Text(it, style = Type.body) }
        }
    }
}

@Composable
private fun SettingsFields(settings: LauncherSettings, actions: LauncherActions) {
    Column(Modifier.padding(24.dp).widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
        Text("Settings", style = Type.title)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Heading("Look")
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LookRow("Simple", "Black, with purple buttons.", Look.SIMPLE, settings, actions)
                LookRow("Scenery", "A block landscape for each entry, in dark or light mode.", Look.SCENERY, settings, actions)
            }
            Note("The look changes at once. The settings below change when you save them.")
        }
        Column {
            Heading("Memory for Minecraft: ${memoryLabel(settings.maxMemoryMb)}")
            Slider(
                value = settings.maxMemoryMb.toFloat(),
                onValueChange = { v -> actions.updateSettings { it.copy(maxMemoryMb = v.toInt()) } },
                modifier = Modifier.semantics { contentDescription = "Memory for Minecraft" },
                valueRange = LauncherSettings.MIN_MEMORY_MB.toFloat()..LauncherSettings.MAX_MEMORY_MB.toFloat(),
                steps = 27,
                // 28 tick marks would only be noise.
                colors = SliderDefaults.colors(activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
            )
            Note("Large modpacks such as ATM10 can need more than 6 GB. Leave enough for Windows and your other programs.")
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Heading("Optional mods")
            Note("For Lickity's own Fabric and NeoForge entries. Imported modpacks are not changed.")
            OptionalMod("Sodium", "PolyForm Shield license, see THIRD_PARTY.md", settings.enableSodium) { v ->
                actions.updateSettings { it.copy(enableSodium = v) }
            }
            OptionalMod("Entity Culling", "No commercial use, see THIRD_PARTY.md", settings.enableEntityCulling) { v ->
                actions.updateSettings { it.copy(enableEntityCulling = v) }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Heading("Java options")
            OutlinedTextField(
                value = settings.jvmArgs ?: LauncherSettings.DEFAULT_JVM_ARGS,
                onValueChange = { v ->
                    // Typing the defaults back stores "no override", so future default improvements still apply.
                    val override = v.takeIf { text -> text != LauncherSettings.DEFAULT_JVM_ARGS }
                    actions.updateSettings { it.copy(jvmArgs = override) }
                },
                label = { Text("Extra JVM arguments") },
                textStyle = Type.body,
                modifier = Modifier.fillMaxWidth(),
            )
            Note("Clear the field and save to go back to Lickity's defaults.")
        }
    }
}

@Composable
private fun LookRow(name: String, about: String, look: Look, settings: LauncherSettings, actions: LauncherActions) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .choice(settings.look == look, role = Role.RadioButton, chosen = colors.primaryContainer) { actions.chooseLook(look, settings.darkMode) }
            // Inside the choice, so its white outline is drawn over this edge.
            .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.medium)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(name, style = Type.body, fontWeight = FontWeight.SemiBold)
        Text(about, style = Type.small)
    }
}

@Composable
private fun OptionalMod(name: String, terms: String, on: Boolean, onChange: (Boolean) -> Unit) {
    // The whole row is the checkbox, so the label can be clicked too.
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(on, onCheckedChange = null, colors = checkboxColors())
        Column {
            Text(name, style = Type.body)
            Note(terms)
        }
    }
}

/** 6144 becomes "6 GB", and 6656 becomes "6.5 GB". An amount between the slider's steps is shown in MB. */
internal fun memoryLabel(mb: Int): String = when {
    mb % 1024 == 0 -> "${mb / 1024} GB"
    mb % 512 == 0 -> String.format(Locale.ROOT, "%.1f GB", mb / 1024.0)
    else -> "$mb MB"
}
