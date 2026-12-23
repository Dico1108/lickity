# Lickity

Lickity is a performance-focused Minecraft Java Edition client. It is built for speed
only: no cosmetics, no social features, no telemetry, and no gameplay advantages.

> **Status: pre-release.** The performance pack, the companion mod (`core-mod/`), the compat-patch
> framework, and the launcher (`launcher/`) are in this repository and compile. Minecraft
> starts to the title screen with the core mod on both Fabric and NeoForge, but the mod has not been tried in a world,
> and no in-game speed-up has been measured. Install-time measurements are
> in [docs/BENCHMARKS.md](docs/BENCHMARKS.md).

<!-- Screenshot placeholders: add once the HUD and launcher exist -->
<!-- ![HUD](docs/images/hud-placeholder.png) -->

## What's in the pack (Phase 1)

Minecraft **1.21.1** with **Fabric** or **NeoForge**, and these mods:

- Lithium: game logic optimizations
- FerriteCore: lower memory use
- ModernFix: faster startup and reduced memory use
- ImmediatelyFast: faster immediate-mode rendering
- spark: profiling (`/spark`)

**Optional:** Sodium (rendering performance). It is **off by default** because its license,
PolyForm Shield 1.0.0, is not open source. Enable it only if you accept those terms. See
[THIRD_PARTY.md](THIRD_PARTY.md).

**Optional:** Entity Culling (skips rendering of hidden entities). It is **off by default**
because its license forbids commercial advantage or monetary compensation. See
[THIRD_PARTY.md](THIRD_PARTY.md).

Mods are referenced, not bundled. Your launcher downloads each jar from Modrinth and checks its
SHA-512 hash.

Both loaders get the same mods. The Fabric pack also includes Fabric API, which NeoForge does not need. Fabric mods do
not work in NeoForge, or the other way around, so the launcher keeps a separate game folder for each.

## Using the pack with Prism Launcher

These steps are for the Fabric pack in `pack/`. The NeoForge pack is in `pack-neoforge/`. Its export has not been tested.

1. Install [Prism Launcher](https://prismlauncher.org/) and sign in with your Minecraft account.
2. Build the modpack file from this repository:
   ```powershell
   packwiz modrinth export
   ```
   This creates a `.mrpack` file. You need [packwiz](https://packwiz.infra.link/) installed.
   The export has been checked: it lists all eight mods, and each SHA-512 matches the pinned
   value in `pack/mods/`. Prism's import of the file has not been tested yet.
   The `.mrpack` does not include the Lickity companion mod. Build it with
   `./gradlew build` in `core-mod/` and copy `core-mod/build/libs/lickity-core-*.jar` into the
   instance's `mods` folder.
3. In Prism, choose **Add Instance → Import**, then select the `.mrpack` file.
4. Prism creates the instance and installs Fabric 0.20.1 and the mods listed above.
   Sodium is optional. Whether Prism's `.mrpack` import respects the optional flag is not yet
   tested. If Sodium gets installed when you did not want it, remove it from the instance's mods list.
5. Open the instance's **Settings → Java**:
   - Use **Java 21**. Prism can download it for you.
   - Paste the JVM flags from [docs/JVM_FLAGS.md](docs/JVM_FLAGS.md) into **Custom Java arguments**.
   - Set the memory to match: 6 GB, or 4 GB on an 8 GB machine.
6. Launch the instance.

## Launcher (in development)

The launcher in `launcher/` installs Minecraft 1.21.1, Fabric 0.20.1 or NeoForge 21.1.268, and the
pack's mods, then starts the game. Choose the mod loader in the list on the left. See [docs/NEOFORGE.md](docs/NEOFORGE.md) for
how NeoForge is installed. Building it needs JDK 21.

It can also import CurseForge modpacks that you choose, with **Add a modpack**. See [docs/MODPACKS.md](docs/MODPACKS.md).

```powershell
cd launcher
.\gradlew.bat run
```

Signing in needs a Microsoft Azure client ID. Without one, the sign-in button stays disabled. See
[docs/AUTH.md](docs/AUTH.md).

Every download is checked against a hash from a trusted source before the launcher uses it. The files that an imported
modpack brings itself, such as its configuration, have no such hash.

## Repository layout

| Path | Contents |
|------|----------|
| `pack/`, `pack-neoforge/` | packwiz metadata for the Fabric and NeoForge packs. No jars. |
| `core-mod/` | Companion Fabric mod: HUD, config screen, and optional performance caps. |
| `core-mod-neoforge/` | The same mod for NeoForge. Shares its loader-neutral code with `core-mod/`. |
| `launcher/` | Desktop launcher (Kotlin, Compose). Installs Minecraft, the mod loader, and the pack, then starts the game. |
| `docs/` | JVM flags, profiling notes, sign-in setup, NeoForge notes, CurseForge modpacks, and benchmarks. |
| `tools/` | Offline checks for the pack metadata. |
| `THIRD_PARTY.md` | License and source for every third-party mod. |
| `LICENSE` | GPL-3.0. Applies to Lickity's own code. |

## Checking the pack

```powershell
python tools/check_pack.py
```

This checks that the index and file hashes match and that every mod has a Modrinth source and
a license entry.

## License

Lickity's own code is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
Third-party mods keep their own licenses. See [THIRD_PARTY.md](THIRD_PARTY.md).

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

Lickity is an independent project and is not made by, endorsed by, or connected to Mojang or Microsoft.
Lickity is maintained by its contributors; the maintainer is responsible for this software.
Contact: dico1108@colorado.edu (for questions and reports about this project; please do not use chat or forum links).
