# NeoForge

The launcher can install NeoForge 21.1.268 for Minecraft 1.21.1 instead of Fabric. Choose it on the Play tab. Each
loader has its own game folder, so mods, worlds, and options are separate.

## How it is installed

Fabric is downloaded ready to use. NeoForge changes Minecraft's own code, and Minecraft may not be redistributed, so
NeoForge's installer builds the changed files on the player's computer. The launcher reads the steps from that installer
and runs them itself. Nothing is used before it is checked:

| Input | Checked against |
|-------|-----------------|
| NeoForge installer jar | SHA-256 built into the launcher |
| Libraries and install tools | SHA-1 listed in the installer |
| Minecraft client and Mojang's name mappings | SHA-1 in Mojang's version metadata |
| The three jars the steps build | Digests built into the launcher |

The steps run with the launcher's own Java, in a temporary folder. The finished jars are moved into
`minecraft/libraries/` only after they match. This happens once and takes about a minute. Later starts reuse the jars
and work offline.

A jar's own hash can change with the Java version that compresses it, so the digest for a built jar covers the names and
contents of the files inside. The steps gave the same result in two runs on Windows and one on Linux. macOS has not been
tested.

## Mods

Mods added on the Mods tab must be made for the chosen loader. A mod for the other loader is refused with a message that
says which loader it is for.

## Changing the NeoForge version

1. Set `neoforge` in `pack-neoforge/pack.toml`, then run `python tools/export_launcher_pack.py`.
2. Add the version to `PINS` in
   [NeoForgeInstaller.kt](../launcher/src/main/kotlin/dev/lickity/launcher/install/NeoForgeInstaller.kt). Take the
   installer's SHA-256 from `https://maven.neoforged.net` (the `.sha256` file next to the installer jar), and put any text
   as the three jar digests.
3. In `launcher/`, run the install check. It fails, and the message lists the real digests:
   ```powershell
   $env:LICKITY_INSTALL_CHECK = "1"; .\gradlew.bat cleanTest test --tests "*InstallCheckTests*" -i
   ```
   This installs into the launcher's real data folder.
4. Put those digests in `PINS` and run the check again. Run it on a second operating system too, to confirm the digests
   are the same there.
5. Set the same version in `core-mod-neoforge/gradle.properties` and build it.
