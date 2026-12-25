# Lickity Launcher

Desktop launcher for Lickity. Kotlin and Compose Multiplatform for Windows, macOS, and Linux.

## What it does

1. **Signs in** with your Microsoft account (device-code flow). See [docs/AUTH.md](../docs/AUTH.md).
2. **Installs** Minecraft 1.21.1, Fabric Loader 0.20.1 or NeoForge 21.1.268, and a Java 21 runtime (Temurin, from
   Adoptium). Each game and runtime file is checked against a hash before it is used. The hashes
   come from the Mojang version manifest and version files, the Adoptium lookup, the Fabric profile,
   and the launcher's pack list (for the mods). Two Fabric libraries whose profile entries give no
   hash are checked against hashes built into the launcher. So is the NeoForge installer, which lists the hashes of
   NeoForge's own files. The first NeoForge start also builds its patched game files, which takes about a minute (see
   [docs/NEOFORGE.md](../docs/NEOFORGE.md)). The version manifest, the Adoptium lookup,
   and the Fabric profile are fetched over HTTPS and have no hash of their own. Files verified earlier
   are checked by size and modification time on later starts instead of being hashed again. The Java
   runtime, the native libraries, and the Fabric profile are flushed to disk before they are used or
   recorded. The game jar, libraries, assets, and version file are not flushed before they are
   recorded. After a power cut, a file can keep its size and modification
   time while its data is lost, and the next check would accept it. To check the game files again,
   delete `.lickity-verified` in `%APPDATA%\Lickity\` (Windows). The Java runtime and the native
   libraries are trusted by their own completion markers, so that file does not cover them. Delete
   `runtime\` or `minecraft\natives\` to have either one installed again.
3. **Installs the pack's mods** from [pack.json](src/main/resources/pack.json) (Fabric) or
   [pack-neoforge.json](src/main/resources/pack-neoforge.json) (NeoForge). Optional mods
   (Sodium, Entity Culling) are installed only if you turn them on in Settings.
4. **Imports CurseForge modpacks** that you choose, each into its own game folder. See
   [docs/MODPACKS.md](../docs/MODPACKS.md).
5. **Launches** the game with the JVM flags from [docs/JVM_FLAGS.md](../docs/JVM_FLAGS.md) and
   the memory setting you choose. Only one Lickity window at a time can prepare, start, or change
   the mods in a game folder, and only one can install files at a time. A second window reports that another window is busy. Lickity also
   refuses to start a second copy while one is running, including one that another window started.

## How it looks

The window is black, with light gray text and dark purple buttons that light up under the pointer. **Settings** has a second
look, Scenery, with a block landscape for each entry. Scenery is dark at first, and the list on the left has a button for light mode.
The launcher remembers both choices.

## Run it from source

You need JDK 21.

1. Set your Azure client ID. Either set the environment variable:
   ```powershell
   $env:LICKITY_AZURE_CLIENT_ID = "your-client-id"
   ```
   or create `launcher/local.properties` (gitignored). The launcher reads this file only when it is
   started with `./gradlew run`:
   ```properties
   azure.clientId=your-client-id
   ```
2. Run the launcher:
   ```powershell
   ./gradlew run
   ```

Run the tests with `./gradlew test`.

## Where files go

| Path | Contents |
|------|----------|
| `%APPDATA%\Lickity\` (Windows) | Everything below |
| `minecraft/` | Client jar, libraries, natives, assets (shared Mojang content) |
| `instances/1.21.1/` | Fabric game directory: mods, saves, and config |
| `instances/1.21.1-neoforge/` | The same for NeoForge |
| `instances/modpacks/<pack>/` | The same for each imported CurseForge modpack |
| `runtime/` | Temurin Java 21 |
| `logs/` | Game output, one file per launch |
| `settings.json` | Your settings (no secrets) |
| `signin.dpapi` | Windows only: the saved Microsoft sign-in, encrypted for your account. Delete it, or use Sign out and forget, to remove it. |
| `curseforge.dpapi` | Windows only: your CurseForge API key, if you saved one, encrypted for your account. |
| `.lickity-verified` | Records of game files already checked, so later starts can skip hashing them. Delete it to check those files again. The Java runtime and the natives have their own completion markers and are not covered. |

## Updating the pack

The launcher's mod list is generated from the packwiz packs. After changing anything in `pack/` or `pack-neoforge/`:

```powershell
python tools/export_launcher_pack.py
```

`python tools/check_pack.py` fails if `pack.json` or `pack-neoforge.json` is out of date.

## Known limits

- On Windows, the Microsoft refresh token is kept in `signin.dpapi` in the data folder, encrypted with your Windows account (DPAPI). Only that account can decrypt it, and it stops working on another computer. Sign out and forget removes it. The Minecraft session is not saved, so each start asks Microsoft for a new one. On macOS and Linux nothing is saved, so you approve in the browser each time.
- The game receives the sign-in token on its command line. The launcher leaves out the JVM options it knows would write
  that command line to a file or to the output, but it does not filter options set in environment variables, such as
  `JDK_JAVA_OPTIONS`. See [docs/JVM_FLAGS.md](../docs/JVM_FLAGS.md).
- Sign-in needs an Azure client ID that Mojang has approved for Minecraft services. See
  docs/AUTH.md.
- The game has not been started with a real sign-in yet. With a placeholder account in Minecraft's demo mode, both
  loaders were installed and started to the title screen on Windows.
- Packaging (`./gradlew packageMsi`, `packageDmg`, `packageDeb`) is configured but not run.
- If the Lickity window is force-closed in the moment between Minecraft starting and Lickity recording it, a second
  window cannot see the game and can start another copy. Keep one window open while Minecraft runs.
