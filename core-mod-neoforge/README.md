# Lickity Core for NeoForge (core-mod-neoforge)

NeoForge version of the [Fabric mod](../core-mod/README.md), with the same features, keys and settings file.
Client-side only. Minecraft 1.21.1, NeoForge 21.1 (built against 21.1.268). The settings screen also opens
from the Config button in the mods list.

The mod ID is `lickity_core`, because NeoForge mod IDs cannot contain a hyphen.

## Build

Requires JDK 21 and the `core-mod/` folder next to this one.

```powershell
./gradlew build
```

The jar is written to `build/libs/`. The first build downloads and recompiles Minecraft, which takes a few
minutes. On Windows it fails with "The directory name is invalid" if the path to this folder is very long.
Use a shorter path in that case.

## Source folders

- `src/main/java`: NeoForge and Minecraft code (Mojang names), including this build's `Platform` class.
- `../core-mod/src/shared/java`: settings, compat registry and mixin plugin, shared with the Fabric build.
- `../core-mod/src/main/resources`: the language file and both mixin configs. The configs name the mixin
  classes, so a mixin must have the same class name in both builds.

## Not yet done

- Testing in a world. Minecraft starts to the title screen with the mod and the whole NeoForge pack installed, but the
  HUD, keys and settings screen have not been tried in the game.
