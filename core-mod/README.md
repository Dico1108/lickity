# Lickity Core (core-mod)

Companion Fabric mod for the Lickity client. Client-side only. Minecraft 1.21.1, Fabric Loader 0.20.1.
The NeoForge version is a separate build in [`../core-mod-neoforge/`](../core-mod-neoforge/README.md).

## Features

- **HUD overlay:** FPS and ping in the top-left. Toggle with **F8**. Coordinates are off by default;
  turn them on in the config screen. The HUD never shows coordinates while the server asks for
  reduced debug info, or while the game's own Reduced Debug Info option is on.
- **Config screen:** press **F9** to open it. Settings are saved to `config/lickity.json`.
- **Performance caps** (both off by default; 0 = unlimited, the vanilla behavior):
  - *Particle limit:* drops new particles once the live total reaches the limit (0 = unlimited).
  - *Block-entity distance:* skips rendering block entities farther than the limit (0 = unlimited).

None of these change gameplay or reveal information the normal view wouldn't show.

## Build

Requires JDK 21.

```powershell
./gradlew build
```

The remapped jar is written to `build/libs/`.

## Source folders

- `src/main/java`: Fabric and Minecraft code (Yarn names).
- `src/shared/java`: settings, compat registry and mixin plugin. Both builds compile this folder, so it
  must not use Minecraft or loader classes. It reaches the loader through
  `com.lickity.core.platform.Platform`, which each build provides for itself.
- `src/main/resources`: the NeoForge build also takes the language file and both mixin configs from here.
  A mixin listed in them must exist in both builds under the same class name, or the build without it
  fails to start.

## Mixin gating

`LickityMixinPlugin` applies any mixin in `com.lickity.core.compat.<modid>.*` only when a mod
with ID `<modid>` is loaded in the version range registered in `CompatRegistry`. Per-mod patches use this mechanism. Core mixins always apply.

## Not yet done

- Disabling cosmetic status-effect particles. This needs a verified render-path target and is
  deferred.
- In-game testing. The mod compiles but has not been run in Minecraft.
