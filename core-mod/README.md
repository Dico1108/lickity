# Lickity Core (core-mod)

Companion Fabric mod for the Lickity client. Client-side only. Minecraft 1.21.1, Fabric Loader 0.20.1.

## Features

- **HUD overlay:** FPS, ping, and coordinates in the top-left. Toggle with **F8**.
- **Config screen:** press **F9** to open it. Settings are saved to `config/lickity.json`.
- **Performance caps:**
  - *Particle limit:* drops new particles once the live total reaches the limit (0 = unlimited).
  - *Block-entity distance:* skips rendering block entities farther than the limit (0 = unlimited).

None of these change gameplay or reveal information the normal view wouldn't show.

## Build

Requires JDK 21.

```powershell
./gradlew build
```

The remapped jar is written to `build/libs/`.

## Mixin gating

`LickityMixinPlugin` applies any mixin in `com.lickity.core.compat.<modid>.*` only when a mod
with ID `<modid>` is loaded. Phase 3 will use this for per-mod patches. Core mixins always apply.

## Not yet done

- Disabling cosmetic status-effect particles. This needs a verified render-path target and is
  deferred.
- In-game testing. Phase 2 has only been compiled, not run.
