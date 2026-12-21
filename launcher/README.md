# Lickity Launcher

Desktop launcher for Lickity. Kotlin and Compose Multiplatform for Windows, macOS, and Linux.

## What it does

1. **Signs in** with your Microsoft account (device-code flow). See [docs/AUTH.md](../docs/AUTH.md).
2. **Installs** Minecraft 1.21.1, Fabric Loader 0.20.1, and a Java 21 runtime (Temurin, from
   Adoptium). Every file is checked against a hash before it is used.
3. **Installs the pack's mods** from [pack.json](src/main/resources/pack.json). Optional mods
   (Sodium, Entity Culling) are installed only if you turn them on in Settings.
4. **Launches** the game with the JVM flags from [docs/JVM_FLAGS.md](../docs/JVM_FLAGS.md) and
   the memory setting you choose.

## Run it from source

You need JDK 21.

1. Set your Azure client ID. Either set the environment variable:
   ```powershell
   $env:LICKITY_AZURE_CLIENT_ID = "your-client-id"
   ```
   or create `launcher/local.properties` (gitignored):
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
| `instances/1.21.1/` | Game directory, mods, saves, and config |
| `runtime/` | Temurin Java 21 |
| `logs/` | Game output, one file per launch |
| `settings.json` | Your settings (no secrets) |

## Updating the pack

The launcher's mod list is generated from the packwiz pack. After changing anything in `pack/`:

```powershell
python tools/export_launcher_pack.py
```

`python tools/check_pack.py` fails if `pack.json` is out of date.

## Known limits

- Sign-in tokens are kept in memory. You sign in again each time you open the launcher.
- Sign-in needs an Azure client ID that Mojang has approved for Minecraft services. See
  docs/AUTH.md.
- The game has not been launched end to end in this environment. The installer and command
  builder are unit-tested, and the metadata formats were checked against live Mojang data, but
  a real sign-in and launch still needs to be tested on a machine with a valid client ID.
- Packaging (`./gradlew packageMsi`, `packageDmg`, `packageDeb`) is configured but not run.
